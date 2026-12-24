package app.maoyankanshu.novel.selfuse.ui.reader

import android.content.Context
import app.maoyankanshu.novel.selfuse.TextBase64
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Sidecar outline cache: books/{id}.toc next to the book body.
 *
 * Large books must not re-run the heading regex on every open. The cache is
 * keyed by a cheap content signature (length + head/tail sample hashes) and is
 * regenerable, so it is excluded from backups and deleted with the book.
 * Plain-text rows keep this JVM-testable without Android JSON stubs.
 */
object ChapterIndexStore {
    private const val VERSION = "v2"
    private const val SAMPLE_CHARS = 2048

    fun fileFor(context: Context, bookId: String): File =
        File(File(context.filesDir, "books"), "$bookId.toc")

    /** Authoritative EPUB outline sidecar (native TOC / headings), not regenerable by regex. */
    fun outlineFileFor(context: Context, bookId: String): File =
        File(File(context.filesDir, "books"), "$bookId.outline")

    fun load(context: Context, bookId: String, text: String, fullTextLabel: String = "全文"): List<Chapter> =
        loadFiles(outlineFileFor(context, bookId), fileFor(context, bookId), text, fullTextLabel)

    /** Testable core: authoritative outline wins, then regex cache, then fresh scan. */
    fun loadFiles(outline: File?, cache: File, text: String, fullTextLabel: String = "全文"): List<Chapter> {
        if (outline != null && outline.isFile) {
            val parsed = runCatching { parseCache(outline, signature(text)) }.getOrNull()
            if (parsed != null) return parsed
        }
        return loadFrom(cache, text, fullTextLabel)
    }

    /** Persist an import-time outline (EPUB native TOC); wins over regex scanning on open. */
    fun saveAuthoritative(context: Context, bookId: String, text: String, chapters: List<Chapter>) {
        saveAuthoritativeTo(outlineFileFor(context, bookId), text, chapters)
    }

    fun saveAuthoritativeTo(file: File, text: String, chapters: List<Chapter>) {
        if (chapters.isEmpty()) return
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(serialize(signature(text), chapters))
        }
    }

    fun loadFrom(cache: File, text: String, fullTextLabel: String = "全文"): List<Chapter> {
        val sig = signature(text)
        if (cache.isFile) {
            val cached = runCatching { parseCache(cache, sig) }.getOrNull()
            if (cached != null) return cached
        }
        val chapters = ChapterIndex.findChapters(text, fullTextLabel)
        runCatching {
            cache.parentFile?.mkdirs()
            cache.writeText(serialize(sig, chapters))
        }
        return chapters
    }

    private fun parseCache(cache: File, sig: String): List<Chapter>? {
        val lines = cache.readLines()
        if (lines.isEmpty() || lines[0] != "$VERSION|$sig") return null
        val chapters = ArrayList<Chapter>(lines.size - 1)
        var previousStart = -1
        for (i in 1 until lines.size) {
            val row = lines[i]
            if (row.isEmpty()) continue
            val parts = row.split("|", limit = 3)
            if (parts.size != 3) return null
            val start = parts[0].toInt()
            val level = parts[1].toInt()
            if (start <= previousStart) return null
            previousStart = start
            val title = String(TextBase64.decode(parts[2]), StandardCharsets.UTF_8)
            chapters.add(Chapter(title, start, level))
        }
        return chapters.ifEmpty { null }
    }

    private fun serialize(sig: String, chapters: List<Chapter>): String {
        val sb = StringBuilder()
        sb.append(VERSION).append('|').append(sig).append('\n')
        for (chapter in chapters) {
            sb.append(chapter.start).append('|').append(chapter.level).append('|')
                .append(TextBase64.encode(chapter.title.toByteArray(StandardCharsets.UTF_8)))
                .append('\n')
        }
        return sb.toString()
    }

    fun delete(context: Context, bookId: String) {
        runCatching { fileFor(context, bookId).delete() }
        runCatching { outlineFileFor(context, bookId).delete() }
    }

    /** Cheap content signature: length plus head/tail sample hashes. */
    fun signature(text: String): String {
        val head = text.substring(0, minOf(SAMPLE_CHARS, text.length))
        val tail = text.substring(maxOf(0, text.length - SAMPLE_CHARS))
        return "${text.length}:${head.hashCode()}:${tail.hashCode()}"
    }
}