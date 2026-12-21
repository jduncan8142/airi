package dev.airi.core

import dev.airi.core.data.FileContent
import dev.airi.core.data.RootedFileController
import dev.airi.core.data.WriteMode
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class FilesTest {
    private val root = createTempDirectory("airi-files").toFile()
    private val fc = RootedFileController(root, "/sdcard")

    private fun code(block: suspend () -> Unit) = assertFailsWith<AiriToolException> { runBlocking { block() } }.code

    @Test
    fun blocksTraversalAndProtectedFolders() {
        File(root, "Android/data/x").mkdirs()
        assertEquals("OUT_OF_SCOPE", code { fc.list("/../", 10) })
        assertEquals("OUT_OF_SCOPE", code { fc.read("/Download/../../etc/passwd", 10) })
        assertEquals("OUT_OF_SCOPE", code { fc.list("/Android/data", 10) })
        assertEquals("OUT_OF_SCOPE", code { fc.write("Android/obb/x", byteArrayOf(1), WriteMode.CREATE) })
        // Protected folders are not listed under their parent either.
        File(root, "Android/media").mkdirs()
        assertEquals(listOf("/Android/media"), runBlocking { fc.list("/Android", 10) }.map { it.path })
    }

    @Test
    fun writeReadModes() = runBlocking {
        fc.write("/sdcard/Download/a.txt", "héllo".toByteArray(), WriteMode.CREATE)
        assertEquals("EXISTS", code { fc.write("Download/a.txt", byteArrayOf(), WriteMode.CREATE) })
        fc.write("Download/a.txt", " world".toByteArray(), WriteMode.APPEND)
        val c = fc.read("/Download/a.txt", 1000)
        assertIs<FileContent.Text>(c)
        assertEquals("héllo world", c.text)
        // Truncation inside a multi-byte character still decodes as text.
        val t = fc.read("/Download/a.txt", 2)
        assertIs<FileContent.Text>(t)
        assertEquals("h", t.text)
        assertTrue(t.truncated)
    }

    @Test
    fun binaryAndImages(): Unit = runBlocking {
        fc.write("/Pictures/p.png", byteArrayOf(-119, 80, 78, 71), WriteMode.CREATE)
        fc.write("/bin.dat", byteArrayOf(0, 1, 2), WriteMode.CREATE)
        assertEquals("image/png", fc.read("/Pictures/p.png", 100).mime)
        assertIs<FileContent.Binary>(fc.read("/Pictures/p.png", 100))
        assertIs<FileContent.Binary>(fc.read("/bin.dat", 100))
    }

    @Test
    fun searchSkipsHiddenAndProtected() = runBlocking {
        fc.write("/Documents/report.pdf", byteArrayOf(1), WriteMode.CREATE)
        File(root, ".hidden").mkdirs(); File(root, ".hidden/report2.pdf").writeText("x")
        File(root, "Android/data/app").mkdirs(); File(root, "Android/data/app/report3.pdf").writeText("x")
        assertEquals(listOf("/Documents/report.pdf"), fc.search("report", "/", 10).map { it.path })
    }
}
