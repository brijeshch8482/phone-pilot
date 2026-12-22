package dev.phonepilot.core

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.zip.GZIPInputStream

/** Unpacks .tar.gz files. Android has no built-in reader that keeps links and permissions. */
object Archive {
    /**
     * @param rename maps an entry's path to where it should go under [target], or null to skip it.
     * @param progress receives the number of unpacked bytes.
     */
    fun extract(input: InputStream, target: File, rename: (String) -> String? = { it }, progress: (Long) -> Unit = {}) {
        val tar = GZIPInputStream(input, 1 shl 16)
        val root = target.canonicalFile
        val header = ByteArray(512)
        var longName: String? = null
        var longLink: String? = null
        var total = 0L
        while (true) {
            if (!readFully(tar, header, allowEnd = true) || header.all { it == 0.toByte() }) return
            val size = number(header, 124, 12)
            val type = header[156].toInt().toChar()
            if (type == 'L' || type == 'K' || type == 'x' || type == 'g') {
                if (size > 1_000_000) throw IOException("Bad archive")
                val data = ByteArray(size.toInt()).also { readFully(tar, it) }
                skipPadding(tar, size)
                when (type) {
                    'L' -> longName = text(data, 0, data.size)
                    'K' -> longLink = text(data, 0, data.size)
                    'x' -> pax(data).let { p -> p["path"]?.let { longName = it }; p["linkpath"]?.let { longLink = it } }
                }
                continue
            }
            val prefix = if (String(header, 257, 6, Charsets.ISO_8859_1) == "ustar\u0000") text(header, 345, 155) else ""
            val name = longName ?: listOf(prefix, text(header, 0, 100)).filter { it.isNotEmpty() }.joinToString("/")
            val link = longLink ?: text(header, 157, 100)
            longName = null
            longLink = null
            val path = rename(name.removePrefix("./").trimEnd('/'))
            val file = path?.let { resolve(root, it) }
            when {
                file == null || file == root -> skip(tar, size)
                type == '5' -> {
                    if (Files.isSymbolicLink(file.toPath())) throw IOException("Bad archive: $name")
                    file.mkdirs()
                }
                type == '2' -> {
                    replace(file)
                    Files.createSymbolicLink(file.toPath(), File(link).toPath())
                }
                type == '1' -> {
                    // Android does not allow hard links; a copy works the same here.
                    val source = resolve(root, rename(link.removePrefix("./")) ?: throw IOException("Bad link: $name"))
                    replace(file)
                    Files.copy(source.toPath(), file.toPath(), StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS)
                }
                type == '0' || type == '\u0000' -> {
                    replace(file)
                    file.outputStream().use { out ->
                        val buffer = ByteArray(1 shl 16)
                        var left = size
                        while (left > 0) {
                            val n = tar.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                            if (n < 0) throw EOFException("The download is incomplete")
                            out.write(buffer, 0, n)
                            left -= n
                            total += n
                            progress(total)
                        }
                    }
                    if (number(header, 100, 8) and 0b001_001_001 != 0L) file.setExecutable(true, false)
                }
                else -> skip(tar, size) // Device files are not needed.
            }
            skipPadding(tar, size)
        }
    }

    /** Refuses entries that would land outside [root], including through a link. */
    private fun resolve(root: File, path: String): File {
        val file = File(root, path)
        if (path.split('/').any { it == ".." }) throw IOException("Bad path: $path")
        if (file != root) {
            // Follow links in the parent, as writing the file would.
            val parent = file.parentFile!!.canonicalFile
            if (parent != root && !parent.path.startsWith(root.path + "/")) throw IOException("Bad path: $path")
            return File(parent, file.name)
        }
        return file
    }

    private fun replace(file: File) {
        file.parentFile?.mkdirs()
        if (Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS) && (Files.isSymbolicLink(file.toPath()) || !file.isDirectory)) {
            Files.delete(file.toPath())
        }
    }

    private fun pax(data: ByteArray): Map<String, String> {
        val out = HashMap<String, String>()
        var at = 0
        while (at < data.size) {
            val space = (at until data.size).firstOrNull { data[it] == ' '.code.toByte() } ?: break
            val length = String(data, at, space - at).toIntOrNull() ?: break
            if (length <= space - at || at + length > data.size) break
            val pair = String(data, space + 1, at + length - space - 2)
            out[pair.substringBefore('=')] = pair.substringAfter('=')
            at += length
        }
        return out
    }

    private fun text(b: ByteArray, from: Int, length: Int): String {
        var end = from
        while (end < from + length && b[end] != 0.toByte()) end++
        return String(b, from, end - from)
    }

    private fun number(b: ByteArray, from: Int, length: Int): Long {
        if (b[from].toInt() and 0x80 != 0) { // Binary form, for large files.
            var v = (b[from].toInt() and 0x7f).toLong()
            for (i in from + 1 until from + length) v = (v shl 8) or (b[i].toLong() and 0xff)
            return v
        }
        return text(b, from, length).trim().ifEmpty { "0" }.toLongOrNull(8) ?: throw IOException("Bad archive")
    }

    private fun readFully(input: InputStream, b: ByteArray, allowEnd: Boolean = false): Boolean {
        var at = 0
        while (at < b.size) {
            val n = input.read(b, at, b.size - at)
            if (n < 0) {
                if (allowEnd && at == 0) return false
                throw EOFException("The download is incomplete")
            }
            at += n
        }
        return true
    }

    private fun skip(input: InputStream, count: Long) {
        val buffer = ByteArray(1 shl 14)
        var left = count
        while (left > 0) {
            val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (n < 0) throw EOFException("The download is incomplete")
            left -= n
        }
    }

    private fun skipPadding(input: InputStream, size: Long) = skip(input, (512 - size % 512) % 512)
}
