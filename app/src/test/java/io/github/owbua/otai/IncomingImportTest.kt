package io.github.owbua.otai

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.owbua.otai.data.RecipeJson
import io.github.owbua.otai.data.model.KitchenState
import io.github.owbua.otai.data.model.ShoppingItem
import io.github.owbua.otai.io.RecipeExporter
import io.github.owbua.otai.io.web.WebFetcher
import io.github.owbua.otai.ui.ImportExportViewModel
import io.github.owbua.otai.ui.IncomingDecision
import io.github.owbua.otai.util.Photos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

/** Dateien aus anderen Apps: erst Nachfrage, dann Import – Fotos aus Backups werden aufbereitet. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class IncomingImportTest {
    private lateinit var app: OtaiApplication

    @Before fun setUp() {
        Photos.dispatcher = Dispatchers.Main // Robolectrics Grafik nur auf dem Main-Thread
        app = ApplicationProvider.getApplicationContext()
    }

    @After fun tearDown() { Photos.dispatcher = Dispatchers.IO }

    private fun idleUntil(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 30_000
        while (!cond()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.currentTimeMillis() < end) { "Timeout: $what" }
            Thread.sleep(10)
        }
    }

    private fun backup(kitchen: KitchenState, vararg extra: Pair<String, ByteArray>): Uri {
        val zip = ByteArrayOutputStream().also { RecipeExporter.writeZip(it, listOf(TestData.bauerntopf), { null }, kitchen) }.toByteArray()
        val entries = java.util.zip.ZipInputStream(zip.inputStream()).use { z ->
            generateSequence { z.nextEntry }.map { it.name to z.readBytes() }.toList()
        }
        val file = File(app.cacheDir, "fremd-${System.nanoTime()}.zip").apply { writeBytes(zipOf(*(entries + extra).toTypedArray())) }
        return Uri.fromFile(file)
    }

    @Test fun `Datei aus anderer App wird erst nach Bestaetigung importiert`() {
        val vm = ImportExportViewModel(app)
        val uri = backup(KitchenState(manualItems = listOf(ShoppingItem("x", "Fremdartikel"))))

        vm.importUris(listOf(uri), fromOtherApp = true)
        idleUntil("Nachfrage") { vm.state.value.incoming != null }
        val incoming = vm.state.value.incoming!!
        assertEquals(listOf("Bauerntopf"), incoming.recipeTitles)
        assertEquals(1, incoming.kitchen!!.shopping)
        assertNull("noch nichts gespeichert", runBlocking { app.repository.get("bauerntopf") })

        // Abbrechen: nichts übernommen
        vm.resolveIncoming(null)
        idleUntil("Abbruch") { vm.state.value.incoming == null && !vm.state.value.busy }
        assertNull(runBlocking { app.repository.get("bauerntopf") })

        // „Nur Rezepte“: Rezept ja, Küchendaten nein
        vm.importUris(listOf(uri), fromOtherApp = true)
        idleUntil("Nachfrage 2") { vm.state.value.incoming != null }
        vm.resolveIncoming(IncomingDecision.RECIPES_ONLY)
        idleUntil("Import") { runBlocking { app.repository.all() }.any { it.id == "bauerntopf" } && !vm.state.value.busy }
        assertTrue(runBlocking { app.kitchen.current() }.manualItems.none { it.name == "Fremdartikel" })
    }

    @Test fun `eigener Import ueber die Einstellungen fragt nicht nach`() {
        val vm = ImportExportViewModel(app)
        val file = File(app.cacheDir, "eigen.json").apply { writeText(RecipeJson.encode(TestData.hackPilz)) }
        vm.importUris(listOf(Uri.fromFile(file)))
        idleUntil("Import") { runBlocking { app.repository.all() }.any { it.id == TestData.hackPilz.id } }
        assertNull(vm.state.value.incoming)
    }

    @Test fun `Backup-Foto wird wie jedes Foto als JPEG gespeichert, Nicht-Bilder verworfen`() {
        val png = Bitmap.createBitmap(3200, 2000, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(154, 69, 33)) }
            .let { b -> ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }
        val withPhoto = TestData.bauerntopf.copy(id = "mit-foto", photo = "a.png")
        val junk = TestData.bauerntopf.copy(id = "ohne-foto", photo = "b.jpg")
        val file = File(app.cacheDir, "backup.zip").apply {
            writeBytes(zipOf(
                "kueche.json" to "{}".encodeToByteArray(),
                "rezepte/a.json" to RecipeJson.encode(withPhoto).encodeToByteArray(),
                "rezepte/b.json" to RecipeJson.encode(junk).encodeToByteArray(),
                "fotos/a.png" to png,
                "fotos/b.jpg" to ByteArray(1024 * 1024),
            ))
        }
        val vm = ImportExportViewModel(app)
        vm.importUris(listOf(Uri.fromFile(file)))
        idleUntil("Import") { runBlocking { app.repository.all() }.count { it.id == "mit-foto" || it.id == "ohne-foto" } == 2 && !vm.state.value.busy }
        val stored = app.repository.photoFile(runBlocking { app.repository.get("mit-foto") }!!.photo)
        assertNotNull(stored)
        assertEquals("jpeg", WebFetcher.sniffImage(stored!!.readBytes()))
        assertNull(runBlocking { app.repository.get("ohne-foto") }!!.photo)
        assertTrue(vm.state.value.problems.any { it.message == "Foto ist kein lesbares Bild" })
    }
}
