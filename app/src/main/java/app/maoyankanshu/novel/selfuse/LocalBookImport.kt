package app.maoyankanshu.novel.selfuse

import android.content.Context
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.SequenceInputStream
import java.nio.charset.StandardCharsets

/** SAF local TXT / EPUB import helpers (call off the main thread for large files if needed). */
object LocalBookImport {
    /**
     * Personal-use ceiling. TXT imports above the full-decode comfort zone stream
     * through [fromStreamToFile] with O(buffer) memory; the cap only guards against
     * absurd inputs the in-memory reader could never paginate.
     */
    private const val MAX_IMPORT_BYTES = 512 * 1024 * 1024

    /** Leading bytes used for BOM / charset detection on the streaming path. */
    private const val CHARSET_SAMPLE_BYTES = 64 * 1024

    /** Standard EPUB MIME from SAF / DocumentsUI (optional parameters allowed). */
    const val MIME_EPUB: String = "application/epub+zip"

    /**
     * MIME types for [androidx.activity.result.contract.ActivityResultContracts.OpenDocument].
     * Chat / Downloads providers often label TXT as octet-stream or generic * / *;
     * restricting to text/plain hides those files from the picker.
     */
    @JvmField
    val OPEN_DOCUMENT_MIME_TYPES: Array<String> = arrayOf(
        "text/plain",
        MIME_EPUB,
        "application/octet-stream",
        "*/*",
    )

    data class Imported(
        val title: String,
        val author: String,
        val text: String,
        /** Optional EPUB cover bytes (JPEG/PNG/…); null for TXT or missing cover. */
        val coverBytes: ByteArray? = null,
        /** EPUB native TOC / heading outline; empty for TXT. */
        val outline: List<EpubReader.OutlineEntry> = emptyList(),
    )

    /**
     * Streaming TXT import result: [file] is a UTF-8 transcode in the cache dir.
     * The caller moves it into the library (LibraryStore.addFile) and must delete
     * it if it still exists afterwards.
     */
    data class ImportedFile(
        val title: String,
        val author: String,
        val file: File,
    )

    /**
     * True when the display name ends with `.epub` (any case) or [mimeType] is
     * [MIME_EPUB] (with optional `;…` parameters). Extension and MIME are OR'd so
     * providers that omit the filename extension still import as EPUB.
     */
    fun isEpub(rawName: String?, mimeType: String? = null): Boolean {
        if (rawName != null && rawName.lowercase().endsWith(".epub")) return true
        val mime = mimeType?.trim()?.lowercase() ?: return false
        // type/subtype only; ignore "; …" parameters and surrounding spaces
        val base = mime.substringBefore(';').trim()
        return base == MIME_EPUB
    }

    fun fromStream(
        stream: InputStream,
        rawName: String?,
        defaultName: String,
        authorEpub: String,
        authorTxt: String,
        mimeType: String? = null,
    ): Imported {
        var name = defaultName
        if (!rawName.isNullOrEmpty()) {
            name = rawName.replaceFirst(Regex("\\.[^.]+$"), "")
        }
        val epub = isEpub(rawName, mimeType)
        val boundedStream = BoundedInputStream(stream, MAX_IMPORT_BYTES.toLong())
        val content: String
        var title = name
        var author = if (epub) authorEpub else authorTxt
        var coverBytes: ByteArray? = null
        var outline: List<EpubReader.OutlineEntry> = emptyList()
        try {
            if (epub) {
                // EpubReader enforces its own retained/streamed caps and skips
                // illustrations; the TXT byte cap must not apply to EPUB streams.
                val book = EpubReader.readBook(stream)
                content = book.text
                // Prefer OPF dc:title / dc:creator when non-blank; else filename/default + authorEpub.
                val embeddedTitle = book.title?.trim().orEmpty()
                if (embeddedTitle.isNotEmpty()) title = embeddedTitle
                val embeddedAuthor = book.author?.trim().orEmpty()
                if (embeddedAuthor.isNotEmpty()) author = embeddedAuthor
                coverBytes = book.coverImage
                outline = book.outline
            } else {
                content = readText(boundedStream)
            }
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: Exception) {
            throw IllegalArgumentException(e.message ?: "failed to read book", e)
        }
        if (content.trim().isEmpty()) throw IllegalArgumentException("empty")
        return Imported(
            title = title,
            author = author,
            text = content,
            coverBytes = coverBytes,
            outline = outline,
        )
    }

    fun queryDisplayName(context: Context, uri: Uri): String? {
        if (uri.scheme == "content") {
            try {
                context.contentResolver.query(
                    uri,
                    arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (index >= 0) {
                            val name = cursor.getString(index)
                            if (!name.isNullOrEmpty()) return name
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        return uri.lastPathSegment
    }

    /** ContentResolver MIME, or null if unknown / unavailable. */
    fun queryMimeType(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.getType(uri)
        } catch (_: Exception) {
            null
        }
    }

    fun fromUri(
        context: Context,
        uri: Uri,
        defaultName: String,
        authorEpub: String,
        authorTxt: String,
    ): Imported {
        val raw = queryDisplayName(context, uri)
        val mime = queryMimeType(context, uri)
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("null stream")
        return stream.use {
            fromStream(it, raw, defaultName, authorEpub, authorTxt, mimeType = mime)
        }
    }

    /**
     * Streaming TXT import for large files: detect charset from a leading sample,
     * then transcode to a UTF-8 temp file with O(buffer) memory — no full-file
     * byte[] / String allocation. EPUB must keep using [fromUri].
     */
    fun fromUriToFile(
        context: Context,
        uri: Uri,
        defaultName: String,
        authorTxt: String,
    ): ImportedFile {
        val raw = queryDisplayName(context, uri)
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("null stream")
        val target = File.createTempFile("import_", ".txt", context.cacheDir)
        return stream.use {
            try {
                fromStreamToFile(it, raw, defaultName, authorTxt, target)
            } catch (e: Exception) {
                target.delete()
                throw e
            }
        }
    }

    /** [fromUriToFile] core; JVM-testable with any [InputStream] and target file. */
    fun fromStreamToFile(
        stream: InputStream,
        rawName: String?,
        defaultName: String,
        authorTxt: String,
        target: File,
    ): ImportedFile {
        var name = defaultName
        if (!rawName.isNullOrEmpty()) {
            name = rawName.replaceFirst(Regex("\\.[^.]+$"), "")
        }
        val sample = ByteArray(CHARSET_SAMPLE_BYTES)
        var sampleLen = 0
        while (sampleLen < sample.size) {
            val n = stream.read(sample, sampleLen, sample.size - sampleLen)
            if (n == -1) break
            sampleLen += n
        }
        val head = sample.copyOf(sampleLen)
        val charset = PlainTextDecoder.detectCharset(head)
        val bom = PlainTextDecoder.bomLength(head)
        // Re-prepend the sample (minus BOM) so multi-byte chars spanning the
        // sample boundary decode intact; cap counts sample bytes too.
        val capped = BoundedInputStream(stream, MAX_IMPORT_BYTES.toLong(), sampleLen.toLong())
        val combined = SequenceInputStream(ByteArrayInputStream(head, bom, head.size - bom), capped)
        var hasContent = false
        try {
            InputStreamReader(combined, charset).use { reader ->
                OutputStreamWriter(FileOutputStream(target), StandardCharsets.UTF_8).use { writer ->
                    val buffer = CharArray(16384)
                    var count: Int
                    while (reader.read(buffer).also { count = it } != -1) {
                        if (!hasContent) {
                            for (i in 0 until count) {
                                if (!buffer[i].isWhitespace()) {
                                    hasContent = true
                                    break
                                }
                            }
                        }
                        writer.write(buffer, 0, count)
                    }
                }
            }
        } catch (e: IllegalArgumentException) {
            target.delete()
            throw e
        } catch (e: Exception) {
            target.delete()
            throw IllegalArgumentException(e.message ?: "failed to read book", e)
        }
        if (!hasContent) {
            target.delete()
            throw IllegalArgumentException("empty")
        }
        return ImportedFile(title = name, author = authorTxt, file = target)
    }

    fun readText(stream: InputStream): String {
        val capacity = try {
            val avail = stream.available()
            if (avail > 0) avail else 16384
        } catch (_: Exception) {
            16384
        }
        val output = ByteArrayOutputStream(capacity)
        val buffer = ByteArray(16384)
        var count: Int
        while (stream.read(buffer).also { count = it } != -1) {
            output.write(buffer, 0, count)
        }
        return PlainTextDecoder.decode(output.toByteArray())
    }

    private class BoundedInputStream(
        private val delegate: InputStream,
        private val maxBytes: Long,
        initialRead: Long = 0L,
    ) : InputStream() {
        private var totalRead = initialRead

        override fun read(): Int {
            val b = delegate.read()
            if (b != -1) {
                totalRead++
                if (totalRead > maxBytes) {
                    throw IllegalArgumentException("file too large, max 512MB")
                }
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val n = delegate.read(b, off, len)
            if (n > 0) {
                totalRead += n
                if (totalRead > maxBytes) {
                    throw IllegalArgumentException("file too large, max 512MB")
                }
            }
            return n
        }

        override fun close() {
            delegate.close()
        }
    }
}
