package dev.airi.core.data

import dev.airi.core.AiriToolException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLConnection
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * File access confined to [root]. Paths are agent-facing and relative to the root
 * ("/Download/a.txt" and "Download/a.txt" are the same). Anything resolving outside the
 * root, or into a [denied] subtree, is refused.
 */
class RootedFileController(
    private val root: File,
    override val rootLabel: String,
    private val denied: List<String> = listOf("Android/data", "Android/obb"),
) : FileController {

    private val canonicalRoot: File = root.canonicalFile

    fun resolve(path: String): File {
        val clean = path.trim().removePrefix(rootLabel).trimStart('/')
        val f = File(canonicalRoot, clean).canonicalFile
        val rel = f.relativeToOrNull(canonicalRoot)?.invariantSeparatorsPath
        if (rel == null || rel.startsWith("..")) {
            throw AiriToolException("OUT_OF_SCOPE", "'$path' is outside $rootLabel")
        }
        if (denied.any { rel == it || rel.startsWith("$it/") }) {
            throw AiriToolException("OUT_OF_SCOPE", "'$path' is in a protected folder")
        }
        return f
    }

    private fun File.agentPath(): String = "/" + relativeTo(canonicalRoot).invariantSeparatorsPath

    private fun File.entry() = FileEntry(agentPath(), isDirectory, if (isDirectory) 0 else length(), lastModified())

    override suspend fun list(path: String, limit: Int): List<FileEntry> = withContext(Dispatchers.IO) {
        val dir = resolve(path)
        if (!dir.isDirectory) throw AiriToolException("NOT_FOUND", "'$path' is not a folder")
        (dir.listFiles() ?: emptyArray())
            .filter { runCatching { resolve(it.agentPath()) }.isSuccess }
            .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
            .take(limit)
            .map { it.entry() }
    }

    override suspend fun read(path: String, maxBytes: Int): FileContent = withContext(Dispatchers.IO) {
        val f = resolve(path)
        if (!f.isFile) throw AiriToolException("NOT_FOUND", "'$path' is not a file")
        val size = f.length()
        val bytes = f.inputStream().use { readUpTo(it, maxBytes) }
        val truncated = size > bytes.size
        val mime = URLConnection.guessContentTypeFromName(f.name) ?: "application/octet-stream"
        val text = if (mime.startsWith("image/") || mime.startsWith("audio/") || mime.startsWith("video/")) null else decodeUtf8(bytes, truncated)
        if (text != null) {
            FileContent.Text(f.agentPath(), size, if (mime == "application/octet-stream") "text/plain" else mime, text, truncated)
        } else {
            FileContent.Binary(f.agentPath(), size, mime, bytes, truncated)
        }
    }

    override suspend fun write(path: String, bytes: ByteArray, mode: WriteMode): FileEntry = withContext(Dispatchers.IO) {
        val f = resolve(path)
        if (f.isDirectory) throw AiriToolException("BAD_ARGS", "'$path' is a folder")
        when (mode) {
            WriteMode.CREATE -> {
                if (f.exists()) throw AiriToolException("EXISTS", "'$path' already exists; use mode=overwrite or append")
                f.parentFile?.mkdirs()
                f.writeBytes(bytes)
            }
            WriteMode.OVERWRITE -> { f.parentFile?.mkdirs(); f.writeBytes(bytes) }
            WriteMode.APPEND -> { f.parentFile?.mkdirs(); f.appendBytes(bytes) }
        }
        f.entry()
    }

    override suspend fun search(query: String, under: String, limit: Int): List<FileEntry> = withContext(Dispatchers.IO) {
        val start = resolve(under)
        val q = query.lowercase()
        start.walkTopDown()
            .onEnter { d -> !d.name.startsWith(".") && runCatching { resolve(d.agentPath()) }.isSuccess }
            .filter { it != start && it.name.lowercase().contains(q) }
            .take(limit)
            .map { it.entry() }
            .toList()
    }

    // InputStream.readNBytes is API 33+ on Android; minSdk is 30.
    private fun readUpTo(input: java.io.InputStream, max: Int): ByteArray {
        val buf = ByteArray(max)
        var n = 0
        while (n < max) {
            val r = input.read(buf, n, max - n)
            if (r < 0) break
            n += r
        }
        return if (n == max) buf else buf.copyOf(n)
    }

    private fun decodeUtf8(bytes: ByteArray, truncated: Boolean): String? {
        if (bytes.any { it == 0.toByte() }) return null
        // A truncated read may split a multi-byte character; drop up to 3 trailing bytes.
        for (cut in 0..(if (truncated) 3 else 0)) {
            val dec = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            try {
                return dec.decode(ByteBuffer.wrap(bytes, 0, bytes.size - cut)).toString()
            } catch (_: CharacterCodingException) {
            }
        }
        return null
    }
}
