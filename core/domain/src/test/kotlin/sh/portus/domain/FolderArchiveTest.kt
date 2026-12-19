package sh.portus.domain

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import sh.portus.domain.contract.InMemoryRandomAccessSink
import sh.portus.domain.model.RemotePath
import sh.portus.domain.service.FolderArchive
import sh.portus.domain.service.ZipArchiveWriter
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

class FolderArchiveTest {

    private val modified = LocalDateTime.of(2026, 12, 19, 10, 30, 42).toInstant(ZoneOffset.UTC).toEpochMilli()

    @Test
    fun `archives are named after the folder and never hidden`() {
        assertEquals("fotos.zip", FolderArchive.fileNameFor(RemotePath.of("/home/ferox/fotos")))
        assertEquals("config.zip", FolderArchive.fileNameFor(RemotePath.of("/home/ferox/.config")))
        assertEquals("raiz.zip", FolderArchive.fileNameFor(RemotePath.ROOT))
    }

    @Test
    fun `folders, deflated and stored files read back with their times and unix permissions`() {
        val sink = InMemoryRandomAccessSink()
        val zip = ZipArchiveWriter(sink, ZoneOffset.UTC)
        val text = "línea de log\n".repeat(400).toByteArray()
        val photo = ByteArray(5000) { (it * 7).toByte() }
        zip.addFolder("srv/", modified, 0x1ED)
        zip.beginFile("srv/app.log", modified, 0x180, compress = true, sizeHint = text.size.toLong()).write(text)
        zip.finishFile()
        zip.beginFile("srv/foto.jpg", modified, 0x1A4, compress = false, sizeHint = photo.size.toLong()).write(photo)
        zip.finishFile()
        val bytes = sink.toByteArray(zip.finish())

        val entries = readWithZipFile(bytes)
        assertEquals(listOf("srv/", "srv/app.log", "srv/foto.jpg"), entries.map { it.first.name })
        assertArrayEquals(text, entries[1].second)
        assertArrayEquals(photo, entries[2].second)
        assertEquals(ZipEntry.DEFLATED, entries[1].first.method)
        assertEquals(ZipEntry.STORED, entries[2].first.method)
        assertEquals(LocalDateTime.of(2026, 12, 19, 10, 30, 42), entries[1].first.timeLocal, "DOS time, 2 s steps")
        assertEquals(readWithStream(bytes), entries.map { it.first.name to it.second.toList() })

        val modes = unixModes(bytes)
        assertEquals(0x41ED, modes["srv/"], "folder: S_IFDIR | 0755")
        assertEquals(0x8180, modes["srv/app.log"], "file: S_IFREG | 0600 as on the server")
        assertEquals(0x81A4, modes["srv/foto.jpg"])
    }

    @Test
    fun `an entry written again shorter than its failed attempt still leaves a clean archive`() {
        val sink = InMemoryRandomAccessSink()
        val zip = ZipArchiveWriter(sink, ZoneOffset.UTC)
        zip.addFolder("d/", modified, 0x1ED)
        zip.beginFile("d/a.txt", modified, 0x1A4, compress = true, sizeHint = 5).write("hello".toByteArray())
        zip.finishFile()

        val mark = zip.position
        zip.beginFile("d/b.bin", modified, 0x1A4, compress = false, sizeHint = 100_000)
            .write(ByteArray(100_000) { it.toByte() })
        zip.rewindTo(mark)
        val second = ByteArray(10) { 1 }
        zip.beginFile("d/b.bin", modified, 0x1A4, compress = false, sizeHint = 10).write(second)
        zip.finishFile()
        val length = zip.finish()

        assertEquals(sink.toByteArray().size.toLong(), length, "the central directory must still end the file")
        val entries = readWithZipFile(sink.toByteArray(length))
        assertEquals(listOf("d/", "d/a.txt", "d/b.bin"), entries.map { it.first.name })
        assertArrayEquals("hello".toByteArray(), entries[1].second)
        assertArrayEquals(second, entries[2].second)
        assertEquals(readWithStream(sink.toByteArray(length)), entries.map { it.first.name to it.second.toList() })
    }

    @Test
    fun `zip64 sizes in local and central headers read back`() {
        val sink = InMemoryRandomAccessSink()
        val zip = ZipArchiveWriter(sink, ZoneOffset.UTC, zip64LocalThreshold = 0L)
        val big = ByteArray(70_000) { (it % 251).toByte() }
        zip.addFolder("x/", modified, 0x1ED)
        zip.beginFile("x/big.bin", modified, 0x1A4, compress = true, sizeHint = big.size.toLong()).write(big)
        zip.finishFile()
        zip.beginFile("x/raw.mp4", modified, 0x1A4, compress = false, sizeHint = -1L).write(big)
        zip.finishFile()
        val bytes = sink.toByteArray(zip.finish())

        val entries = readWithZipFile(bytes)
        assertArrayEquals(big, entries[1].second)
        assertArrayEquals(big, entries[2].second)
        assertEquals(readWithStream(bytes), entries.map { it.first.name to it.second.toList() })
    }

    /** Central-directory reader (what file managers use). */
    private fun readWithZipFile(bytes: ByteArray): List<Pair<ZipEntry, ByteArray>> {
        val file = File.createTempFile("portus-archive", ".zip")
        try {
            file.writeBytes(bytes)
            return ZipFile(file).use { zf ->
                zf.entries().toList().map { entry -> entry to zf.getInputStream(entry).use { it.readBytes() } }
            }
        } finally {
            file.delete()
        }
    }

    /** Streaming reader: walks the local headers one after another. */
    private fun readWithStream(bytes: ByteArray): List<Pair<String, List<Byte>>> =
        ZipInputStream(bytes.inputStream()).use { zin ->
            generateSequence { zin.nextEntry }.map { it.name to zin.readBytes().toList() }.toList()
        }

    /** External attributes (high 16 bits = st_mode) of each central directory record. */
    private fun unixModes(bytes: ByteArray): Map<String, Int> {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val end = bytes.size - 22
        var pos = buf.getInt(end + 16)
        val modes = LinkedHashMap<String, Int>()
        while (buf.getInt(pos) == 0x02014b50) {
            val nameLength = buf.getShort(pos + 28).toInt() and 0xFFFF
            val extraLength = buf.getShort(pos + 30).toInt() and 0xFFFF
            val commentLength = buf.getShort(pos + 32).toInt() and 0xFFFF
            val name = String(bytes, pos + 46, nameLength, Charsets.UTF_8)
            modes[name] = buf.getInt(pos + 38) ushr 16
            pos += 46 + nameLength + extraLength + commentLength
        }
        return modes
    }
}
