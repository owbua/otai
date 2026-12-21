package io.github.owbua.otai.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.owbua.otai.OtaiApplication
import io.github.owbua.otai.data.ConflictMode
import io.github.owbua.otai.data.ImportSummary
import io.github.owbua.otai.io.ImportBatch
import io.github.owbua.otai.io.ImportFiles
import io.github.owbua.otai.io.ImportProblem
import io.github.owbua.otai.io.ImportedRecipe
import io.github.owbua.otai.io.RecipeExporter
import io.github.owbua.otai.io.RecipeImporter
import io.github.owbua.otai.io.RecipePackage
import io.github.owbua.otai.io.web.JsonLdRecipeParser
import io.github.owbua.otai.io.web.NoRecipeFoundException
import io.github.owbua.otai.io.web.WebRecipe
import io.github.owbua.otai.io.web.WebFetcher
import io.github.owbua.otai.util.Photos
import io.github.owbua.otai.util.WebViewHtml
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDate

class PendingImport(val conflicts: List<ImportedRecipe>) {
    internal val decision = CompletableDeferred<ConflictMode?>()
}

/** Was eine andere App an otai geschickt hat – wird erst nach Bestätigung übernommen. */
class IncomingImport(
    val recipeTitles: List<String>,
    /** Einträge aus kueche.json (Wochenplan, Einkauf, Vorrat, Grundzutaten); null = keine Küchendaten. */
    val kitchen: KitchenCounts?,
) {
    internal val decision = CompletableDeferred<IncomingDecision?>()
}

data class KitchenCounts(val plan: Int, val shopping: Int, val pantry: Int, val staples: Int)

enum class IncomingDecision {
    /** Rezepte und Küchendaten übernehmen. */
    ALL,
    /** Nur die Rezepte, Wochenplan/Einkauf/Vorrat bleiben unverändert. */
    RECIPES_ONLY,
}

/** Ergebnis eines Rezept-Paket-Imports für die Zusammenfassung. */
data class PackageResult(
    val imported: Int,
    val replaced: Int,
    val photosAssigned: Int,
    /** Alles, was nicht übernommen wurde – mit Grund. */
    val skipped: List<ImportProblem>,
)

data class ImportExportState(
    val busy: Boolean = false,
    val pending: PendingImport? = null,
    /** Empfangene Datei oder geteilter Text aus einer anderen App, wartet auf Bestätigung. */
    val incoming: IncomingImport? = null,
    val problems: List<ImportProblem> = emptyList(),
    val packageResult: PackageResult? = null,
)

/** Import und Export – activity-weit, damit auch per „Öffnen mit“ empfangene Dateien landen. */
class ImportExportViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = (app as OtaiApplication).repository
    private val kitchenRepo = (app as OtaiApplication).kitchen
    private val _state = MutableStateFlow(ImportExportState())
    val state = _state.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    private val _share = Channel<Intent>(Channel.BUFFERED)
    val shareIntents = _share.receiveAsFlow()

    /** Nach einem Einzelimport (Web oder geteilter Text) direkt das Rezept öffnen. */
    private val _open = Channel<String>(Channel.BUFFERED)
    val openRecipe = _open.receiveAsFlow()

    /** Rezept von einer Webseite (schema.org/Recipe, z. B. Chefkoch) inkl. Foto importieren. */
    fun importFromUrl(rawUrl: String) {
        val url = WebFetcher.findUrl(rawUrl.trim()) ?: rawUrl.trim().takeIf { it.isNotEmpty() }?.let { "https://$it" }
        if (url == null) { message("Kein gültiger Link"); return }
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            val result = runCatching {
                val web = parsePage(url)
                val photo = web.imageUrl?.let { img -> runCatching { downloadPhoto(img, url) } }
                if (photo?.isFailure == true) photoWarning = webError(photo.exceptionOrNull()!!)
                ImportedRecipe(web.recipe, photo?.getOrNull(), url)
            }
            _state.update { it.copy(busy = false) }
            result.fold(
                onSuccess = { item ->
                    val error = RecipeImporter.validate(item.recipe)
                    if (error != null) _messages.send("Import nicht möglich: $error")
                    else startImport(ImportBatch(listOf(item), emptyList()), openSingle = true)
                },
                onFailure = { e -> _messages.send(webError(e)) },
            )
        }
    }

    /** Bereits geladenes Web-Rezept (z. B. aus „Überrasch mich“) samt Foto ins Kochbuch übernehmen. */
    fun importWebRecipe(web: io.github.owbua.otai.io.web.WebRecipe, url: String, prefetchedPhoto: ByteArray? = null) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            val photo = prefetchedPhoto?.let { Result.success(it) } ?: web.imageUrl?.let { img -> runCatching { downloadPhoto(img, url) } }
            if (photo?.isFailure == true) photoWarning = webError(photo.exceptionOrNull()!!)
            _state.update { it.copy(busy = false) }
            val item = ImportedRecipe(web.recipe, photo?.getOrNull(), url)
            val error = RecipeImporter.validate(item.recipe)
            if (error != null) _messages.send("Import nicht möglich: $error")
            else startImport(ImportBatch(listOf(item), emptyList()), openSingle = true)
        }
    }

    /** Hinweis, wenn das Rezept ohne Foto importiert wurde (wird an die Erfolgsmeldung angehängt). */
    private var photoWarning: String? = null

    /** Bild laden, prüfen und als JPEG aufbereiten; mehrere Strategien, WebView als Rückfall. */
    private suspend fun downloadPhoto(imageUrl: String, pageUrl: String): ByteArray =
        io.github.owbua.otai.util.WebImageLoader.loadJpeg(getApplication(), imageUrl, pageUrl)

    /** JSON-Text, z. B. direkt aus der Claude-App an otai geteilt. */
    fun importJsonText(text: String, fromOtherApp: Boolean = false) = viewModelScope.launch {
        val batch = withContext(Dispatchers.Default) { RecipeImporter.readJson("Geteilter Text", text) }
        _state.update { it.copy(problems = batch.problems) }
        if (batch.recipes.isNotEmpty()) startImport(batch, openSingle = batch.recipes.size == 1, fromOtherApp = fromOtherApp)
    }

    /** Foto von der Originalseite (source.url) nachladen. */
    fun loadPhotoFromSource(id: String) = viewModelScope.launch {
        val recipe = repo.get(id) ?: return@launch
        val url = recipe.source?.url ?: run { _messages.send("Keine Quelle hinterlegt"); return@launch }
        _state.update { it.copy(busy = true) }
        val photo = runCatching {
            val img = parsePage(url).imageUrl ?: throw java.io.IOException("Die Seite enthält kein Rezeptfoto")
            downloadPhoto(img, url)
        }
        _state.update { it.copy(busy = false) }
        photo.fold(
            onSuccess = { repo.setPhoto(id, it); _messages.send("Foto geladen") },
            onFailure = { _messages.send(webError(it)) },
        )
    }

    /**
     * Erst direkter Abruf (schnell, ohne JavaScript); blockt die Seite das oder fehlen die Daten,
     * wird sie wie im Browser in einer unsichtbaren WebView geladen.
     */
    private suspend fun parsePage(url: String): WebRecipe {
        val direct = withContext(Dispatchers.IO) { runCatching { JsonLdRecipeParser.parse(WebFetcher.fetchHtml(url), url) } }
        direct.getOrNull()?.let { return it }
        val viaBrowser = runCatching { JsonLdRecipeParser.parse(WebViewHtml.load(getApplication(), url), url) }
        return viaBrowser.getOrElse { e ->
            // aussagekräftigsten Fehler melden
            throw if (e is NoRecipeFoundException || direct.exceptionOrNull() == null) e else direct.exceptionOrNull()!!
        }
    }

    private fun webError(e: Throwable) = when (e) {
        is NoRecipeFoundException -> e.message!!
        is java.net.UnknownHostException -> "Keine Internetverbindung oder unbekannte Adresse"
        is java.net.SocketTimeoutException, is kotlinx.coroutines.TimeoutCancellationException -> "Zeitüberschreitung beim Laden der Seite"
        else -> "Laden fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}"
    }

    private suspend fun startImport(batch: ImportBatch, openSingle: Boolean, fromOtherApp: Boolean = false) {
        repo.all()
        if (_state.value.pending != null || _state.value.incoming != null) {
            _messages.send("Bitte zuerst den laufenden Import abschließen")
            return
        }
        @Suppress("NAME_SHADOWING")
        var batch = batch
        if (fromOtherApp) {
            // Von außen (Öffnen mit / Teilen an otai) nie still übernehmen – erst zeigen, was kommt.
            val incoming = IncomingImport(batch.recipes.map { it.recipe.title }, batch.kitchenCounts())
            _state.update { it.copy(busy = false, incoming = incoming) }
            val decision = incoming.decision.await()
            _state.update { it.copy(incoming = null) }
            when (decision) {
                null -> { photoWarning = null; _state.update { it.copy(problems = emptyList()) }; return }
                IncomingDecision.RECIPES_ONLY -> batch = batch.withoutKitchen()
                IncomingDecision.ALL -> Unit
            }
            if (batch.recipes.isEmpty() && batch.kitchens.isEmpty()) return
        }
        val conflicts = repo.conflicts(batch.recipes)
        val mode = if (conflicts.isEmpty()) ConflictMode.COPY else {
            val pending = PendingImport(conflicts)
            _state.update { it.copy(busy = false, pending = pending) }
            val decision = pending.decision.await()
            _state.update { it.copy(pending = null) }
            decision ?: run { photoWarning = null; return }
        }
        finishImport(batch, mode, openSingle)
    }

    /** @param fromOtherApp Datei kam per „Öffnen mit“/„Teilen an“ – vor dem Import nachfragen. */
    fun importUris(uris: List<Uri>, fromOtherApp: Boolean = false) {
        if (uris.isEmpty()) return
        if (_state.value.busy || _state.value.pending != null || _state.value.incoming != null) {
            message("Bitte zuerst den laufenden Import abschließen")
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(busy = true, problems = emptyList()) }
            try {
                ImportFiles(getApplication<Application>().cacheDir).use { files ->
                    val batch = withContext(Dispatchers.IO) {
                        uris.fold(ImportBatch.EMPTY) { acc, uri -> acc + readUri(uri, files) }
                    }
                    // Bei Rezept-Paketen stehen Fehler in der Zusammenfassung.
                    if (!batch.isPackage) _state.update { it.copy(problems = batch.problems) }
                    if (batch.recipes.isEmpty() && batch.kitchens.isEmpty() && !batch.isPackage) {
                        if (batch.problems.isEmpty()) _messages.send("Keine Rezepte gefunden")
                        return@launch
                    }
                    startImport(batch, openSingle = false, fromOtherApp = fromOtherApp)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.send("Import unvollständig: ${e.message ?: "Lesefehler"}")
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun resolveConflicts(mode: ConflictMode?) {
        _state.value.pending?.decision?.complete(mode)
    }

    /** Antwort auf die Nachfrage bei Dateien aus anderen Apps; null = abbrechen. */
    fun resolveIncoming(decision: IncomingDecision?) {
        _state.value.incoming?.decision?.complete(decision)
    }

    fun dismissProblems() = _state.update { it.copy(problems = emptyList()) }

    fun dismissPackageResult() = _state.update { it.copy(packageResult = null) }

    private suspend fun finishImport(batch: ImportBatch, mode: ConflictMode, openSingle: Boolean) {
        _state.update { it.copy(busy = true) }
        val summary = withContext(Dispatchers.IO) {
            // Fotos aus Backups wie alle anderen Fotos aufbereiten: geprüft, verkleinert, neu als JPEG.
            // So hängt die gespeicherte Größe vom Bild ab und nicht von dem, was in der Datei steht.
            val imported = repo.import(batch.recipes, mode) { bytes ->
                withContext(Photos.dispatcher) { Photos.jpegFromBytes(bytes) }
            }
            for (kitchen in batch.kitchens) {
                kitchenRepo.merge(kitchen, repo.all().mapTo(HashSet()) { it.id }, imported.idMap)
            }
            imported
        }
        if (batch.isPackage) {
            val result = assignPackagePhotos(batch, summary)
            _state.update { it.copy(busy = false, packageResult = result) }
            return
        }
        _state.update { it.copy(busy = false, problems = it.problems + summary.photoProblems) }
        _messages.send(summary.message(batch.problems.size + summary.photoProblems.size) + (photoWarning?.let { " – ohne Foto: $it" } ?: ""))
        photoWarning = null
        if (openSingle && summary.ids.size == 1) _open.send(summary.ids.single())
    }

    /**
     * Fotos aus Rezept-Paketen nach dem Import über den Dateinamen (= Rezept-ID) zuordnen und
     * genauso speichern wie über den Button „Foto“ ([Photos.jpegFromBytes] → [RecipeRepository.setPhoto]).
     */
    private suspend fun assignPackagePhotos(batch: ImportBatch, summary: ImportSummary): PackageResult {
        val plan = RecipePackage.planPhotos(batch.packagePhotos, batch.packageRecipeIds, summary.idMap)
        val skipped = (batch.problems + summary.photoProblems).toMutableList()
        batch.recipes.filter { it.recipe.id !in summary.idMap }.forEach {
            skipped += ImportProblem("Rezept „${it.recipe.title}“", "Existiert bereits – übersprungen")
        }
        skipped += plan.skipped
        var assigned = 0
        for (a in plan.assignments) {
            val label = "${a.photo.packageName}/${RecipePackage.PHOTO_DIR}${a.photo.fileName}"
            val bytes = try {
                withContext(Dispatchers.IO) { a.photo.bytes }
            } catch (e: IOException) {
                skipped += ImportProblem(label, "Foto nicht lesbar: ${e.message}")
                continue
            }
            val jpeg = withContext(Photos.dispatcher) { Photos.jpegFromBytes(bytes) }
            if (jpeg == null) {
                val format = WebFetcher.sniffImage(bytes)?.uppercase() ?: "unbekanntes Format"
                skipped += ImportProblem(label, "Bild konnte nicht gelesen werden ($format)")
            } else {
                repo.setPhoto(a.targetId, jpeg)
                assigned++
            }
        }
        return PackageResult(summary.added + summary.replaced, summary.replaced, assigned, skipped)
    }

    private fun ImportSummary.message(errors: Int): String {
        val parts = buildList {
            val imported = added + replaced
            add(if (imported == 1) "1 Rezept importiert" else "$imported Rezepte importiert")
            if (replaced > 0) add("$replaced ersetzt")
            if (skipped > 0) add("$skipped übersprungen")
            if (errors > 0) add(if (errors == 1) "1 Fehler" else "$errors Fehler")
        }
        return parts.joinToString(", ")
    }

    private fun readUri(uri: Uri, files: ImportFiles): ImportBatch {
        val resolver = getApplication<Application>().contentResolver
        val name = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment ?: "Datei"
        return try {
            resolver.openInputStream(uri)?.use { files.read(name, it) }
                ?: ImportBatch(emptyList(), listOf(ImportProblem(name, "Datei konnte nicht geöffnet werden")))
        } catch (e: Exception) {
            ImportBatch(emptyList(), listOf(ImportProblem(name, e.message ?: "Lesefehler")))
        }
    }

    // --- Export ----------------------------------------------------------------------------------

    fun backupFileName() = "otai-backup-${LocalDate.now()}.zip"

    fun exportAll(target: Uri) = viewModelScope.launch {
        val recipes = repo.all()
        val kitchen = kitchenRepo.current()
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                getApplication<Application>().contentResolver.openOutputStream(target, "wt")!!.use { out ->
                    RecipeExporter.writeZip(out, recipes, { repo.photoFile(it) }, kitchen)
                }
            }.isSuccess
        }
        _messages.send(if (ok) "${recipes.size} Rezepte exportiert" else "Export fehlgeschlagen")
    }

    fun exportRecipe(id: String, target: Uri) = viewModelScope.launch {
        val recipe = repo.get(id) ?: return@launch
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                getApplication<Application>().contentResolver.openOutputStream(target, "wt")!!.use { out ->
                    RecipeExporter.writeJson(out, recipe)
                }
            }.isSuccess
        }
        _messages.send(if (ok) "„${recipe.title}“ exportiert" else "Export fehlgeschlagen")
    }

    /** Ausgewählte Rezepte als Rezept-Paket (rezepte.json + fotos/<id>.jpg) speichern. */
    fun exportPackage(ids: List<String>, target: Uri) = viewModelScope.launch {
        val recipes = repo.all().filter { it.id in ids }
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                getApplication<Application>().contentResolver.openOutputStream(target, "wt")!!.use { out ->
                    RecipeExporter.writePackage(out, recipes) { repo.photoFile(it) }
                }
            }.isSuccess
        }
        _messages.send(if (ok) (if (recipes.size == 1) "1 Rezept exportiert" else "${recipes.size} Rezepte exportiert") else "Export fehlgeschlagen")
    }

    suspend fun packageFileName(ids: List<String>) = RecipeExporter.packageFileName(repo.all().filter { it.id in ids })

    /** Ausgewählte Rezepte als Rezept-Paket teilen. */
    fun sharePackage(ids: List<String>) = viewModelScope.launch {
        val recipes = repo.all().filter { it.id in ids }
        if (recipes.isEmpty()) return@launch
        val app = getApplication<Application>()
        val uri = withContext(Dispatchers.IO) {
            val dir = File(app.cacheDir, "share").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val file = File(dir, RecipeExporter.packageFileName(recipes))
            file.outputStream().use { RecipeExporter.writePackage(it, recipes) { name -> repo.photoFile(name) } }
            FileProvider.getUriForFile(app, "${app.packageName}.files", file)
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, if (recipes.size == 1) recipes.single().title else "${recipes.size} Rezepte")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        _share.send(Intent.createChooser(send, "Rezepte teilen"))
    }

    fun shareRecipe(id: String) = viewModelScope.launch {
        val recipe = repo.get(id) ?: return@launch
        val app = getApplication<Application>()
        val uri = withContext(Dispatchers.IO) {
            val dir = File(app.cacheDir, "share").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val file = File(dir, RecipeExporter.jsonFileName(recipe))
            file.outputStream().use { RecipeExporter.writeJson(it, recipe) }
            FileProvider.getUriForFile(app, "${app.packageName}.files", file)
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, recipe.title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        _share.send(Intent.createChooser(send, "Rezept teilen"))
    }

    fun recipeFileName(id: String, title: String) = RecipeExporter.jsonFileName(
        io.github.owbua.otai.data.model.Recipe(id = id, title = title),
    )

    fun message(text: String) = viewModelScope.launch { _messages.send(text) }
}

private fun ImportBatch.kitchenCounts(): KitchenCounts? = kitchens.takeIf { it.isNotEmpty() }?.let { k ->
    KitchenCounts(
        plan = k.sumOf { it.plan.size },
        shopping = k.sumOf { it.manualItems.size },
        pantry = k.sumOf { it.pantry.size },
        staples = k.sumOf { it.staples.size },
    )
}

private fun ImportBatch.withoutKitchen() = ImportBatch(recipes, problems, emptyList(), packagePhotos, packageRecipeIds)
