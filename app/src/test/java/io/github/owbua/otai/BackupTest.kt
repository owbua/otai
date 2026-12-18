package io.github.owbua.otai

import io.github.owbua.otai.data.ConflictMode
import io.github.owbua.otai.data.KitchenRepository
import io.github.owbua.otai.data.RecipeJson
import io.github.owbua.otai.data.RecipeRepository
import io.github.owbua.otai.data.RecipeStore
import io.github.owbua.otai.data.model.KitchenState
import io.github.owbua.otai.data.model.PlanEntry
import io.github.owbua.otai.domain.ShoppingPlanner
import io.github.owbua.otai.io.ImportFiles
import io.github.owbua.otai.io.ImportedRecipe
import io.github.owbua.otai.io.RecipeExporter
import io.github.owbua.otai.io.RecipeImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.zip.ZipOutputStream

class BackupTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun backupNamedRezepteRestoresPlanAndShoppingChecksEvenAsCopy() = runTest {
        val today = LocalDate.of(2026, 11, 16)
        val recipe = TestData.hackPilz.copy(title = "Rezepte")
        val key = "plan:hackfleisch|g"
        val state = KitchenState(
            plan = listOf(PlanEntry("entry", today.toString(), recipe.id, 4)),
            checkedPlanKeys = setOf(key),
        )
        val zip = ByteArrayOutputStream()
        RecipeExporter.writeZip(zip, listOf(recipe, TestData.bauerntopf), { null }, state)
        val batch = RecipeImporter.read("backup.zip", zip.toByteArray())
        assertFalse(batch.isPackage)
        assertTrue(batch.problems.isEmpty())
        assertEquals(2, batch.recipes.size)
        val dir = tmp.newFolder()
        val repo = RecipeRepository(RecipeStore(dir), backgroundScope, Dispatchers.Unconfined)
        val kitchen = KitchenRepository(dir, backgroundScope, Dispatchers.Unconfined)
        repo.import(batch.recipes, ConflictMode.COPY)
        val copy = repo.import(batch.recipes, ConflictMode.COPY)
        kitchen.update { it.copy(checkedPlanKeys = setOf("plan:reis|g")) }
        kitchen.merge(batch.kitchen!!, repo.all().map { it.id }.toSet(), copy.idMap)
        val restored = KitchenRepository(dir, backgroundScope, Dispatchers.Unconfined).current()
        assertEquals(copy.idMap[recipe.id], restored.plan.single().recipeId)
        assertEquals(setOf(key, "plan:reis|g"), restored.checkedPlanKeys)
        assertTrue(ShoppingPlanner.build(restored, repo.all(), today).single { it.key == key }.checked)
    }

    @Test fun reportsBrokenKitchenAndMissingPhoto() {
        val r = TestData.bauerntopf.copy(photo = "missing.jpg")
        val batch = RecipeImporter.read("backup.zip", zipOf(
            "rezepte/r.json" to RecipeJson.encode(r).encodeToByteArray(),
            "kueche.json" to "{".encodeToByteArray(),
        ))
        assertEquals(r.id, batch.recipes.single().recipe.id)
        assertEquals(setOf("backup.zip/kueche.json", "backup.zip/fotos/missing.jpg"), batch.problems.map { it.sourceName }.toSet())
    }

    @Test fun damagedPhotoDoesNotReplaceExistingPhotoOrStopImport() = runTest {
        val dir = tmp.newFolder()
        val repo = RecipeRepository(RecipeStore(dir), backgroundScope, Dispatchers.Unconfined)
        val r = TestData.hackPilz
        val oldPhoto = byteArrayOf(1, 2, 3)
        repo.import(listOf(ImportedRecipe(r, oldPhoto, "original")), ConflictMode.COPY)
        val bad = ImportedRecipe(r, null, "backup.zip/pfanne.json") { throw java.io.IOException("CRC") }
        val good = ImportedRecipe(TestData.bauerntopf, null, "backup.zip/topf.json")
        val result = repo.import(listOf(bad, good), ConflictMode.REPLACE)
        assertEquals(bad.sourceName, result.photoProblems.single().sourceName)
        assertEquals(2, repo.all().size)
        assertArrayEquals(oldPhoto, repo.photoFile(repo.get(r.id)!!.photo)!!.readBytes())
    }

    @Test fun largeArchiveLoadsPhotosOneAtATime() {
        val zip = tmp.newFile("backup.zip")
        val cache = tmp.newFolder()
        val data = ByteArray(5 * 1024 * 1024)
        val random = java.util.Random(37)
        val recipes = (1..21).map { TestData.hackPilz.copy(id = "r$it", title = "Rezept $it", photo = "$it.jpg") }
        // Unkomprimiert, damit auch die ZIP über der früheren Grenze von 100 MiB liegt.
        ZipOutputStream(zip.outputStream().buffered()).use { out ->
            out.setLevel(0)
            for (r in recipes) {
                out.putNextEntry(java.util.zip.ZipEntry("rezepte/${r.id}.json"))
                out.write(RecipeJson.encode(r).encodeToByteArray())
                out.putNextEntry(java.util.zip.ZipEntry("fotos/${r.photo}"))
                random.nextBytes(data)
                out.write(data)
            }
        }
        assertTrue(zip.length() > 100L * 1024 * 1024)
        ImportFiles(cache).use { files ->
            val batch = zip.inputStream().use { files.read("backup.zip", it) }
            assertEquals(recipes.size, batch.recipes.size)
            assertTrue(batch.problems.isEmpty())
            assertArrayEquals(data, batch.recipes.single { it.recipe.id == "r21" }.photo)
        }
        assertTrue(cache.listFiles()!!.isEmpty())
    }
}
