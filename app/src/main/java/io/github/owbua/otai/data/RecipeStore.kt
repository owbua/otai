package io.github.owbua.otai.data

import io.github.owbua.otai.data.model.Recipe
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * Speichert jedes Rezept als eigene JSON-Datei – im selben Format wie Import/Export.
 * Fotos liegen als JPEG daneben.
 */
class RecipeStore(baseDir: File) {
    private val recipesDir = File(baseDir, "recipes").apply { mkdirs() }
    val photosDir = File(baseDir, "photos").apply { mkdirs() }

    /**
     * Lädt alle Rezepte. Dateien mit dem früheren Namensschema (32-Bit-`hashCode`, bei dem zwei IDs
     * auf dieselbe Datei fallen konnten) werden dabei auf den eindeutigen Namen umbenannt.
     */
    fun loadAll(): List<Recipe> {
        val seen = HashSet<String>()
        return recipesDir.listFiles { f -> f.extension == "json" }.orEmpty().sortedBy { it.name }.mapNotNull { file ->
            val recipe = runCatching { RecipeJson.decode(file.readText()).normalized() }.getOrNull() ?: return@mapNotNull null
            if (!seen.add(recipe.id)) return@mapNotNull null
            val target = fileFor(recipe.id)
            if (file.name != target.name && !target.exists()) file.renameTo(target)
            recipe
        }
    }

    fun save(recipe: Recipe) {
        val target = fileFor(recipe.id)
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(RecipeJson.encode(recipe))
        if (!tmp.renameTo(target)) {
            target.delete()
            tmp.renameTo(target)
        }
    }

    fun delete(recipe: Recipe) {
        fileFor(recipe.id).delete()
        recipe.photo?.let { photoFile(it)?.delete() }
    }

    fun photoFile(name: String): File? {
        if (name.contains('/') || name.contains("..")) return null
        return File(photosDir, name)
    }

    /** Neuer, eindeutiger Dateiname je Foto – unabhängig davon, wie schnell nacheinander gespeichert wird. */
    fun writePhoto(recipeId: String, bytes: ByteArray, extension: String = "jpg"): String {
        val safeId = slugify(recipeId)
        while (true) {
            val name = "$safeId-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}.$extension"
            val file = File(photosDir, name)
            if (!file.createNewFile()) continue
            file.writeBytes(bytes)
            return name
        }
    }

    /** Dateiname aus Slug (lesbar) und SHA-256 der vollständigen ID (eindeutig). */
    private fun fileFor(id: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(id.encodeToByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(recipesDir, slugify(id) + "-" + hash + ".json")
    }
}
