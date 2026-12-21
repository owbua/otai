package io.github.owbua.otai.io

import io.github.owbua.otai.data.RecipeJson
import io.github.owbua.otai.data.model.KitchenState
import io.github.owbua.otai.data.model.Recipe
import io.github.owbua.otai.data.slugify
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Schreibt Rezepte als einzelne JSON-Datei oder als ZIP-Backup (Ordner „rezepte“ mit JSON-Dateien und „fotos“). */
object RecipeExporter {

    fun jsonFileName(recipe: Recipe) = slugify(recipe.title) + ".json"

    fun writeJson(out: OutputStream, recipe: Recipe) {
        // Einzeldatei enthält kein Foto → Verweis entfernen
        out.write(RecipeJson.encode(recipe.copy(photo = null)).encodeToByteArray())
    }

    fun writeZip(out: OutputStream, recipes: List<Recipe>, photoFile: (String) -> File?, kitchen: KitchenState? = null) {
        ZipOutputStream(out).use { zip ->
            val used = HashSet<String>()
            // Nächster freier Zähler je Slug: bei vielen gleichnamigen Rezepten linear statt quadratisch.
            val nextSuffix = HashMap<String, Int>()
            val photos = HashSet<String>()
            for (recipe in recipes.sortedBy { it.title.lowercase() }) {
                val slug = slugify(recipe.title)
                var name = slug
                if (!used.add(name)) {
                    var i = nextSuffix[slug] ?: 2
                    while (!used.add("$slug-$i")) i++
                    name = "$slug-$i"
                    nextSuffix[slug] = i + 1
                }
                // Zeigen zwei Rezepte auf dieselbe Fotodatei, steht sie nur einmal im Archiv
                // (ein doppelter ZIP-Eintrag ließe sonst das ganze Backup scheitern).
                val photo = recipe.photo?.takeIf { it !in photos }?.let(photoFile)?.takeIf { it.isFile }
                zip.putNextEntry(ZipEntry("rezepte/$name.json"))
                zip.write(RecipeJson.encode(recipe).encodeToByteArray())
                zip.closeEntry()
                if (photo != null) {
                    photos += recipe.photo!!
                    zip.putNextEntry(ZipEntry("fotos/${recipe.photo}"))
                    photo.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
            if (kitchen != null) {
                zip.putNextEntry(ZipEntry(KITCHEN_FILE))
                zip.write(RecipeJson.json.encodeToString(KitchenState.serializer(), kitchen).encodeToByteArray())
                zip.closeEntry()
            }
        }
    }

    const val KITCHEN_FILE = "kueche.json"

    /** Dateiname im Paket nur für unbedenkliche IDs (keine Pfadteile). */
    private val SAFE_ID = Regex("[A-Za-z0-9._-]+")

    /**
     * Rezept-Paket schreiben: `rezepte.json` (Array) und `fotos/<id>.jpg` – genau das Format,
     * das der Paket-Import wieder einliest.
     */
    fun writePackage(out: OutputStream, recipes: List<Recipe>, photoFile: (String) -> File?) {
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(RecipePackage.RECIPES_FILE))
            zip.write(RecipeJson.encodeList(recipes.map { it.copy(photo = null) }).encodeToByteArray())
            zip.closeEntry()
            for (r in recipes) {
                if (!r.id.matches(SAFE_ID) || r.id.startsWith(".")) continue
                val photo = r.photo?.let(photoFile)?.takeIf { it.isFile } ?: continue
                zip.putNextEntry(ZipEntry(RecipePackage.PHOTO_DIR + r.id + ".jpg"))
                photo.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    fun packageFileName(recipes: List<Recipe>): String =
        if (recipes.size == 1) slugify(recipes.single().title) + ".zip" else "otai-${recipes.size}-rezepte.zip"
}
