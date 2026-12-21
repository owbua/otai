package io.github.owbua.otai.io

import io.github.owbua.otai.data.RecipeJson
import io.github.owbua.otai.data.model.KitchenState
import io.github.owbua.otai.data.model.Recipe
import io.github.owbua.otai.data.normalized
import kotlinx.serialization.SerializationException

internal typealias EntryReader = (String) -> (() -> ByteArray)?

class ImportedRecipe(
    val recipe: Recipe,
    photo: ByteArray?,
    val sourceName: String,
    private val loadPhoto: (() -> ByteArray)? = null,
) {
    private val inlinePhoto = photo
    val photo get() = inlinePhoto ?: loadPhoto?.invoke()

    /** Foto kommt ungeprüft aus einem Archiv (Backup) – nicht schon aufbereitet wie beim Web-Import. */
    val photoFromArchive get() = inlinePhoto == null && loadPhoto != null
}

data class ImportProblem(val sourceName: String, val message: String)

class ImportBatch(
    val recipes: List<ImportedRecipe>,
    val problems: List<ImportProblem>,
    /** Wochenplan, Einkaufsliste und Vorrat aus einem Backup. */
    val kitchens: List<KitchenState> = emptyList(),
    /** Fotos aus Rezept-Paketen – werden erst nach dem Import über die ID zugeordnet. */
    val packagePhotos: List<PackagePhoto> = emptyList(),
    /** Paketname → IDs der Rezepte im Paket (für die Foto-Zuordnung). */
    val packageRecipeIds: Map<String, Set<String>> = emptyMap(),
) {
    val kitchen get() = kitchens.singleOrNull()
    val isPackage get() = packageRecipeIds.isNotEmpty()

    operator fun plus(other: ImportBatch) = ImportBatch(
        recipes + other.recipes,
        problems + other.problems,
        kitchens + other.kitchens,
        packagePhotos + other.packagePhotos,
        packageRecipeIds + other.packageRecipeIds,
    )

    companion object {
        val EMPTY = ImportBatch(emptyList(), emptyList())
    }
}

/**
 * Liest Rezeptdateien (.json), Rezept-Pakete (.zip mit rezepte.json + fotos/) und otai-Backups
 * (.zip mit Ordner rezepte). Rein JVM, ohne Android-Abhängigkeiten.
 */
object RecipeImporter {
    /** Höchstzahl an Rezepten je Datei bzw. Archiv – weit über jedem echten Kochbuch. */
    const val MAX_RECIPES = 5_000

    fun read(fileName: String, bytes: ByteArray): ImportBatch =
        ImportFiles(null).use { it.read(fileName, bytes.inputStream()) }

    fun readJson(sourceName: String, text: String): ImportBatch {
        val decoded = try {
            RecipeJson.decodeDocument(text)
        } catch (e: SerializationException) {
            return ImportBatch(emptyList(), listOf(ImportProblem(sourceName, "Kein gültiges Rezept-JSON: ${e.shortMessage()}")))
        } catch (e: IllegalArgumentException) {
            return ImportBatch(emptyList(), listOf(ImportProblem(sourceName, "Kein gültiges Rezept-JSON: ${e.shortMessage()}")))
        }
        val ok = mutableListOf<ImportedRecipe>()
        val problems = mutableListOf<ImportProblem>()
        if (decoded.size > MAX_RECIPES) {
            problems += ImportProblem(sourceName, "Mehr als $MAX_RECIPES Rezepte – nur die ersten $MAX_RECIPES werden gelesen")
        }
        decoded.take(MAX_RECIPES).forEachIndexed { i, raw ->
            val label = if (decoded.size > 1) "$sourceName (#${i + 1})" else sourceName
            val error = validate(raw)
            if (error != null) problems += ImportProblem(label, error)
            else ok += ImportedRecipe(raw.normalized(), null, label)
        }
        return ImportBatch(ok, problems)
    }

    internal fun readZip(
        sourceName: String,
        names: Set<String>,
        getEntry: EntryReader,
    ): ImportBatch {
        // Ein Rezept mit Titel „Rezepte“ heißt im Backup selbst rezepte/rezepte.json.
        val backup = RecipeExporter.KITCHEN_FILE in names ||
            ("rezepte/rezepte.json" in names && names.none { it.startsWith("rezepte/fotos/") })
        val base = if (backup) null else RecipePackage.findBase(names)
        return if (base != null) readPackage(sourceName, base, names, getEntry)
        else readBackup(sourceName, names, getEntry)
    }

    /** Rezept-Paket: rezepte.json + fotos/<id>.<ext>; Fotos werden nach dem Import zugeordnet. */
    private fun readPackage(sourceName: String, base: String, names: Set<String>, getEntry: EntryReader): ImportBatch {
        val json = getEntry(base + RecipePackage.RECIPES_FILE)?.invoke()
            ?: return ImportBatch(emptyList(), listOf(ImportProblem("$sourceName/${RecipePackage.RECIPES_FILE}", "Datei ist größer als 20 MB")))
        val batch = readJson("$sourceName/${RecipePackage.RECIPES_FILE}", json.decodeToString())
        // Ein evtl. vorhandenes photo-Feld gilt im Paket nicht – Fotos kommen aus fotos/
        val recipes = batch.recipes.map { ImportedRecipe(it.recipe.copy(photo = null), null, it.sourceName) }
        val photos = mutableListOf<PackagePhoto>()
        val problems = batch.problems.toMutableList()
        for (name in names) {
            if (!name.startsWith(base + RecipePackage.PHOTO_DIR)) continue
            val data = getEntry(name)
            val file = name.removePrefix(base + RecipePackage.PHOTO_DIR)
            val label = "$sourceName/${RecipePackage.PHOTO_DIR}$file"
            val ext = file.substringAfterLast('.', "").lowercase()
            when {
                '/' in file -> problems += ImportProblem(label, "Unterordner in fotos/ werden nicht unterstützt")
                ext !in RecipePackage.PHOTO_EXTENSIONS -> problems += ImportProblem(label, "Kein unterstütztes Bildformat (jpg, jpeg, png, webp)")
                data == null -> problems += ImportProblem(label, "Datei ist größer als 20 MB")
                else -> photos += PackagePhoto(sourceName, file, file.substringBeforeLast('.'), data)
            }
        }
        return ImportBatch(
            recipes, problems,
            packagePhotos = photos,
            packageRecipeIds = mapOf(sourceName to recipes.mapTo(LinkedHashSet()) { it.recipe.id }),
        )
    }

    /** Backup aus „Alle exportieren“: Ordner rezepte (JSON), Ordner fotos (über das photo-Feld), kueche.json. */
    private fun readBackup(sourceName: String, names: Set<String>, getEntry: EntryReader): ImportBatch {
        val recipes = mutableListOf<ImportedRecipe>()
        val problems = mutableListOf<ImportProblem>()
        var kitchen: KitchenState? = null
        // Jedes Foto gehört zu genau einem Rezept: ein Eintrag, auf den viele Rezepte zeigen,
        // würde sonst beim Wiederherstellen vielfach auf den Speicher geschrieben.
        val usedPhotos = HashSet<String>()
        var truncated = false
        for (name in names) {
            if (!name.endsWith(".json", ignoreCase = true) || name.startsWith("fotos/")) continue
            val label = "$sourceName/$name"
            val bytes = getEntry(name)
            if (bytes == null) {
                problems += ImportProblem(label, "Datei ist größer als 20 MB")
                continue
            }
            val text = bytes().decodeToString()
            if (name == RecipeExporter.KITCHEN_FILE) {
                try {
                    kitchen = RecipeJson.json.decodeFromString(KitchenState.serializer(), text)
                } catch (e: IllegalArgumentException) {
                    problems += ImportProblem(label, "Küchendaten nicht lesbar: ${e.shortMessage()}")
                }
                continue
            }
            val batch = readJson(label, text)
            problems += batch.problems
            for (item in batch.recipes) {
                if (recipes.size >= MAX_RECIPES) {
                    if (!truncated) problems += ImportProblem(sourceName, "Mehr als $MAX_RECIPES Rezepte – der Rest wird nicht gelesen")
                    truncated = true
                    break
                }
                val photo = item.recipe.photo?.let { file ->
                    val path = "fotos/$file"
                    if (path !in names) {
                        problems += ImportProblem("$sourceName/$path", "Foto fehlt im Backup")
                        null
                    } else if (!usedPhotos.add(path)) {
                        problems += ImportProblem("$sourceName/$path", "Foto gehört schon zu einem anderen Rezept")
                        null
                    } else getEntry(path).also {
                        if (it == null) problems += ImportProblem("$sourceName/$path", "Foto ist größer als 20 MB")
                    }
                }
                recipes += ImportedRecipe(item.recipe, null, item.sourceName, photo)
            }
        }
        if (recipes.isEmpty() && kitchen == null && problems.isEmpty()) {
            problems += ImportProblem(sourceName, "Das Archiv enthält weder rezepte.json noch Rezepte im Ordner rezepte/")
        }
        return ImportBatch(recipes, problems, listOfNotNull(kitchen))
    }

    fun validate(recipe: Recipe): String? {
        val major = recipe.format.substringAfter('/', "1").toIntOrNull()
        return when {
            !recipe.format.startsWith("kochbuch-rezept") -> "Unbekanntes Format „${recipe.format}“"
            major != null && major > 1 -> "Formatversion ${recipe.format} ist neuer als diese App"
            recipe.title.isBlank() -> "Titel fehlt"
            recipe.ingredients.none { it.name.isNotBlank() } && recipe.steps.none { it.text.isNotBlank() } ->
                "Weder Zutaten noch Zubereitungsschritte vorhanden"
            else -> null
        }
    }

    private fun Exception.shortMessage(): String =
        (message ?: javaClass.simpleName).lineSequence().first().take(160)
}
