package io.github.owbua.otai.io

import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Geöffnete ZIPs bleiben bis zur Konfliktentscheidung verfügbar. Die App liest Fotos
 * einzeln aus dem Cache. Ohne Cache-Verzeichnis materialisiert read() alle Daten
 * für die Kurzform RecipeImporter.read(name, bytes).
 */
class ImportFiles(private val cacheDir: File?) : Closeable {
    private val archives = mutableListOf<ZipFile>()
    private var requiredSpace = 0L

    fun read(name: String, input: InputStream): ImportBatch {
        val stream = input.buffered()
        stream.mark(4)
        val zip = stream.read() == 0x50 && stream.read() == 0x4b && stream.read() == 3 && stream.read() == 4
        stream.reset()
        if (!zip) {
            val text = stream.readLimited(MAX_JSON).decodeToString()
            return RecipeImporter.readJson(name, text)
        }

        // Dokumentanbieter liefern oft nur einen Stream. ZipFile benötigt wahlfreien Zugriff.
        val file = File.createTempFile("otai-import-", ".zip", cacheDir)
        val archive = try {
            file.outputStream().use { stream.copyTo(it, 64 * 1024) }
            ZipFile(file, ZipFile.OPEN_READ or ZipFile.OPEN_DELETE)
        } catch (e: Exception) {
            file.delete()
            throw e
        }
        archives += archive
        require(archive.size() <= 20_000) { "Zu viele Dateien im Archiv" }
        val entries = archive.entries().asSequence().filterNot { it.isDirectory || RecipePackage.isJunk(it.name) }
            .associateBy { it.name }
        val free = file.parentFile!!.usableSpace
        // Fester Rahmen statt „bis der Speicher voll ist“: höchstens 1 GiB und höchstens die Hälfte des freien Platzes.
        val budget = if (free == 0L) MAX_TOTAL else minOf(MAX_TOTAL, free / 2)
        var jsonBytes = 0L
        return RecipeImporter.readZip(name, entries.keys) { path ->
            val entry = entries.getValue(path)
            if (entry.size !in 0..MAX_ENTRY) null
            else {
                if (path.endsWith(".json", ignoreCase = true)) {
                    jsonBytes += entry.size
                    require(jsonBytes <= MAX_JSON) { "Rezeptdaten sind größer als 100 MB" }
                }
                requiredSpace += entry.size
                require(requiredSpace <= budget) {
                    if (budget < MAX_TOTAL) "Zu wenig freier Speicher zum Wiederherstellen" else "Archiv ist zu groß (max. ${MAX_TOTAL / 1024 / 1024} MB)"
                }
                val read = { archive.readChecked(entry) }
                if (cacheDir == null) inMemory(read()) else read
            }
        }
    }

    private fun inMemory(bytes: ByteArray): () -> ByteArray = { bytes }

    private fun ZipFile.readChecked(entry: ZipEntry): ByteArray {
        val bytes = ByteArray(entry.size.toInt())
        DataInputStream(getInputStream(entry)).use {
            it.readFully(bytes)
            if (it.read() != -1) throw IOException("Ungültige Dateigröße: ${entry.name}")
        }
        if (CRC32().apply { update(bytes) }.value != entry.crc) {
            throw IOException("Beschädigte Datei im Archiv: ${entry.name}")
        }
        return bytes
    }

    override fun close() {
        archives.forEach { runCatching { it.close() } }
    }

    private companion object {
        const val MAX_JSON = 100L * 1024 * 1024
        const val MAX_ENTRY = 20L * 1024 * 1024
        const val MAX_TOTAL = 1024L * 1024 * 1024

        fun InputStream.readLimited(limit: Long): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = read(buffer)
                if (n < 0) break
                require(out.size().toLong() + n <= limit) { "Datei ist größer als erwartet (max. ${limit / 1024 / 1024} MB)" }
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        }
    }
}
