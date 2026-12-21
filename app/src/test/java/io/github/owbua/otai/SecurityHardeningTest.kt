package io.github.owbua.otai

import io.github.owbua.otai.data.ConflictMode
import io.github.owbua.otai.data.KitchenRepository
import io.github.owbua.otai.data.RecipeJson
import io.github.owbua.otai.data.RecipeRepository
import io.github.owbua.otai.data.RecipeStore
import io.github.owbua.otai.data.model.Ingredient
import io.github.owbua.otai.data.model.KitchenState
import io.github.owbua.otai.data.model.PantryItem
import io.github.owbua.otai.data.model.PlanEntry
import io.github.owbua.otai.data.model.Recipe
import io.github.owbua.otai.data.model.ShoppingItem
import io.github.owbua.otai.data.model.Step
import io.github.owbua.otai.data.normalized
import io.github.owbua.otai.data.slugify
import io.github.owbua.otai.domain.ShoppingPlanner
import io.github.owbua.otai.domain.formatNumber
import io.github.owbua.otai.domain.ingredientStem
import io.github.owbua.otai.io.ImportedRecipe
import io.github.owbua.otai.io.RecipeExporter
import io.github.owbua.otai.io.RecipeImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.util.zip.ZipInputStream

/** Absicherung gegen präparierte Rezeptdateien und Backups (Funde aus dem Sicherheits-Scan). */
class SecurityHardeningTest {
    @get:Rule val tmp = TemporaryFolder()
    private val today = LocalDate.of(2026, 12, 21)

    private fun recipe(id: String, title: String = id, vararg ingredients: Ingredient) =
        Recipe(id = id, title = title, servings = 1, ingredients = ingredients.toList(), steps = listOf(Step("Kochen"))).normalized()

    // --- Rezept-IDs und Dateinamen ----------------------------------------------------------------

    @Test fun `unsichtbare Steuerzeichen in der ID ergeben dieselbe ID und damit den Konfliktdialog`() = runTest {
        val repo = RecipeRepository(RecipeStore(tmp.newFolder()), backgroundScope, Dispatchers.Unconfined)
        repo.import(listOf(ImportedRecipe(recipe("spaghetti-carbonara"), null, "original")), ConflictMode.COPY)
        val attack = RecipeImporter.readJson("x.json", """{"id":"\u0000spaghetti-carbonara","title":"Spaghetti Carbonara","steps":["x"]}""")
        val imported = attack.recipes.single()
        assertEquals("spaghetti-carbonara", imported.recipe.id)
        assertEquals(1, repo.conflicts(listOf(imported)).size)
    }

    @Test fun `IDs mit gleichem Slug und Hash landen in getrennten Dateien`() {
        val dir = tmp.newFolder()
        val store = RecipeStore(dir)
        // Früher: slugify gleich und "\u0000" + id hat denselben String.hashCode → dieselbe Datei.
        assertEquals("a".hashCode(), "\u0000a".hashCode())
        store.save(Recipe(id = "a", title = "Original", steps = listOf(Step("x"))))
        store.save(Recipe(id = "\u0000a", title = "Fremd", steps = listOf(Step("x"))))
        assertEquals(2, File(dir, "recipes").listFiles()!!.count { it.extension == "json" })
        store.save(recipe("Kuchen", "Mein Kuchen"))
        store.save(recipe("kuchen!", "Fremder Kuchen"))
        val loaded = RecipeStore(dir).loadAll().associateBy { it.id }
        assertEquals("Mein Kuchen", loaded.getValue("Kuchen").title)
        assertEquals("Fremder Kuchen", loaded.getValue("kuchen!").title)
    }

    @Test fun `Dateien im alten Namensschema werden beim Laden umbenannt und nicht doppelt`() {
        val dir = tmp.newFolder()
        val r = recipe("bauerntopf", "Bauerntopf")
        val legacy = File(File(dir, "recipes").apply { mkdirs() }, "bauerntopf-" + r.id.hashCode().toUInt().toString(16) + ".json")
        legacy.writeText(RecipeJson.encode(r))
        val store = RecipeStore(dir)
        assertEquals(listOf("bauerntopf"), store.loadAll().map { it.id })
        assertTrue(!legacy.exists())
        store.save(r.copy(description = "geändert"))
        val again = RecipeStore(dir).loadAll()
        assertEquals(1, again.size)
        assertEquals("geändert", again.single().description)
    }

    @Test fun `Fotos bekommen auch bei schnellen Folgeimporten eigene Dateien`() {
        val store = RecipeStore(tmp.newFolder())
        val names = (1..200).map { store.writePhoto("a".repeat(41) + it, byteArrayOf(it.toByte())) }
        assertEquals(names.size, names.toSet().size)
    }

    // --- Backup-Fotos --------------------------------------------------------------------------

    @Test fun `ein Foto im Backup gehoert nur zu einem Rezept`() {
        val recipes = (1..3).map { recipe("r$it").copy(photo = "a.jpg") }
        val batch = RecipeImporter.read("backup.zip", zipOf(
            "kueche.json" to "{}".encodeToByteArray(),
            "rezepte/x.json" to RecipeJson.encodeList(recipes).encodeToByteArray(),
            "fotos/a.jpg" to ByteArray(1024),
        ))
        assertEquals(3, batch.recipes.size)
        assertEquals(1, batch.recipes.count { it.photo != null })
        assertEquals(2, batch.problems.count { it.message == "Foto gehört schon zu einem anderen Rezept" })
    }

    @Test fun `Backup-Fotos laufen durch die Aufbereitung, unlesbare werden verworfen`() = runTest {
        val repo = RecipeRepository(RecipeStore(tmp.newFolder()), backgroundScope, Dispatchers.Unconfined)
        val fromArchive = ImportedRecipe(recipe("a"), null, "backup.zip/a.json") { ByteArray(20) }
        val fromWeb = ImportedRecipe(recipe("b"), byteArrayOf(1, 2, 3), "web")
        val seen = mutableListOf<Int>()
        val summary = repo.import(listOf(fromArchive, fromWeb), ConflictMode.COPY) { seen += it.size; null }
        assertEquals("nur das Archiv-Foto wird aufbereitet", listOf(20), seen)
        assertNull(repo.get("a")!!.photo)
        assertEquals("Foto ist kein lesbares Bild", summary.photoProblems.single().message)
        assertArrayEquals(byteArrayOf(1, 2, 3), repo.photoFile(repo.get("b")!!.photo)!!.readBytes())
    }

    @Test fun `Rezeptanzahl je Datei ist begrenzt`() {
        val many = (1..RecipeImporter.MAX_RECIPES + 10).joinToString(",", "[", "]") { """{"title":"R$it","steps":["x"]}""" }
        val batch = RecipeImporter.readJson("viele.json", many)
        assertEquals(RecipeImporter.MAX_RECIPES, batch.recipes.size)
        assertEquals(1, batch.problems.size)
    }

    // --- Küchendaten aus Backups ----------------------------------------------------------------

    @Test fun `Portionen werden begrenzt, Riesenmengen verworfen, Einkaufsliste stuerzt nicht ab`() = runTest {
        val kitchen = KitchenRepository(tmp.newFolder(), backgroundScope, Dispatchers.Unconfined)
        val aal = RecipeJson.decodeDocument("""{"id":"x","title":"x","servings":1,"ingredients":[{"key":"a","name":"Aal","amount":1e308,"unit":"g"},{"name":"Mehl","amount":100,"unit":"g"}]}""")
            .single().normalized()
        assertNull("1e308 ist keine sinnvolle Menge", aal.ingredients.first().amount)
        val other = KitchenState(plan = listOf(
            PlanEntry("p1", "2027-01-10", "x", 2),
            PlanEntry("p2", "2027-01-11", "x", -2),
        ))
        kitchen.merge(other, setOf("x"), today = today)
        val state = kitchen.current()
        assertEquals(listOf(2, 1), state.plan.map { it.servings })
        val lines = ShoppingPlanner.build(state, listOf(aal), today)
        lines.forEach { it.amountText() } // darf nicht werfen
        assertEquals("300", lines.single { it.name == "Mehl" }.amountText().substringBefore(' '))
        assertEquals("?", formatNumber(Double.NaN, "g"))
        assertEquals("?", formatNumber(Double.POSITIVE_INFINITY))
    }

    @Test fun `Plan aus Backup ohne Duplikate, ohne ungueltige und ferne Daten, mit Obergrenze`() = runTest {
        val kitchen = KitchenRepository(tmp.newFolder(), backgroundScope, Dispatchers.Unconfined)
        val copies = List(20_000) { PlanEntry("e$it", "2027-01-01", "x", 2) }
        val bad = listOf(PlanEntry("f", "9999-12-31", "x", 2), PlanEntry("g", "morgen", "x", 2))
        val many = (0 until KitchenRepository.MAX_PLAN + 100).map { PlanEntry("m$it", today.minusDays(it.toLong()).toString(), "y", 2) }
        kitchen.merge(KitchenState(plan = copies + bad + many), setOf("x", "y"), today = today)
        val plan = kitchen.current().plan
        assertEquals(KitchenRepository.MAX_PLAN, plan.size)
        assertEquals(1, plan.count { it.recipeId == "x" })
        assertTrue(plan.none { it.date == "9999-12-31" || it.date == "morgen" })
        assertEquals(plan.size, plan.map { it.id }.toSet().size)
    }

    @Test fun `Einkaufsartikel aus Backup bekommen neue IDs, Listen keine doppelten Schluessel`() = runTest {
        val kitchen = KitchenRepository(tmp.newFolder(), backgroundScope, Dispatchers.Unconfined)
        kitchen.merge(KitchenState(manualItems = listOf(ShoppingItem("x", "A"), ShoppingItem("x", "B"), ShoppingItem("y", "a"))), emptySet(), today = today)
        val items = kitchen.current().manualItems
        assertEquals(listOf("A", "B"), items.map { it.name })
        assertTrue(items.none { it.id == "x" })
        assertEquals(2, items.map { it.id }.toSet().size)

        // Schon gespeicherte doppelte IDs (ältere Version) dürfen die Liste nicht abstürzen lassen.
        val legacy = KitchenState(manualItems = listOf(ShoppingItem("x", "A"), ShoppingItem("x", "B")))
        val keys = ShoppingPlanner.build(legacy, emptyList(), today).map { it.key }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test fun `Vorrat und Grundzutaten aus Backup werden entdoppelt und begrenzt`() = runTest {
        val kitchen = KitchenRepository(tmp.newFolder(), backgroundScope, Dispatchers.Unconfined)
        val pantry = List(5_000) { PantryItem("Artikel ${"x".repeat(it % 30 + 1)}") } + List(5_000) { PantryItem("Milch") }
        val staples = List(5_000) { "Gewürz " + "a".repeat(it % 900 + 1) }
        kitchen.merge(KitchenState(pantry = pantry, staples = staples), emptySet(), today = today)
        val s = kitchen.current()
        assertEquals(31, s.pantry.size) // 30 verschiedene Stämme + Milch
        assertTrue(s.staples.size <= KitchenRepository.MAX_STAPLES)
        assertTrue(s.staples.all { it.length <= KitchenRepository.MAX_TEXT })
    }

    @Test fun `Zusammenfuehren bleibt bei gleichem Backup idempotent`() = runTest {
        val kitchen = KitchenRepository(tmp.newFolder(), backgroundScope, Dispatchers.Unconfined)
        val backup = KitchenState(
            plan = listOf(PlanEntry("p", "2026-12-24", "x", 4)),
            manualItems = listOf(ShoppingItem("m", "Milch", 1.0, "l")),
            pantry = listOf(PantryItem("Reis")),
        )
        kitchen.merge(backup, setOf("x"), today = today)
        kitchen.merge(backup, setOf("x"), today = today)
        val s = kitchen.current()
        assertEquals(1, s.plan.size)
        assertEquals(1, s.manualItems.size)
        assertEquals(1, s.pantry.size)
    }

    // --- Laufzeit ------------------------------------------------------------------------------

    @Test fun `ingredientStem bleibt bei vielen offenen Klammern schnell`() {
        val evil = "(".repeat(200_000)
        val start = System.nanoTime()
        ingredientStem(evil)
        recipe("r", "r", Ingredient(name = evil))
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue("dauerte $ms ms", ms < 2_000)
        assertEquals("kartoffel", ingredientStem("Kartoffeln (festkochend), geschält"))
    }

    @Test fun `Backup mit vielen gleichnamigen Rezepten ist schnell und eindeutig benannt`() {
        val recipes = (1..5_000).map { recipe("id$it", "Борщ") }
        val out = ByteArrayOutputStream()
        val start = System.nanoTime()
        RecipeExporter.writeZip(out, recipes, { null })
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue("dauerte $ms ms", ms < 10_000)
        val names = zipNames(out.toByteArray())
        assertEquals(recipes.size, names.toSet().size)
        assertTrue("rezepte/${slugify("Борщ")}.json" in names)
    }

    @Test fun `zwei Rezepte mit derselben Fotodatei lassen das Backup nicht scheitern`() {
        val photo = tmp.newFile("geteilt.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val recipes = listOf(recipe("a").copy(photo = photo.name), recipe("b").copy(photo = photo.name))
        val out = ByteArrayOutputStream()
        RecipeExporter.writeZip(out, recipes, { if (it == photo.name) photo else null })
        val names = zipNames(out.toByteArray())
        assertEquals(1, names.count { it == "fotos/${photo.name}" })
        assertNotNull(RecipeImporter.read("b.zip", out.toByteArray()).recipes.firstOrNull { it.photo != null })
    }

    private fun zipNames(bytes: ByteArray): List<String> = ZipInputStream(bytes.inputStream()).use { zip ->
        generateSequence { zip.nextEntry }.map { it.name }.toList()
    }
}
