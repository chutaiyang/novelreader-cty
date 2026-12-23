package app.maoyankanshu.novel.selfuse

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * Plain TXT body decoding with BOM detection (shared by local and remote import).
 *
 * Order: UTF-32 LE/BE BOM (before UTF-16, since UTF-32LE starts with FF FE) →
 * UTF-16 LE/BE BOM → UTF-8 BOM strip → strict UTF-8, or GB18030 when the byte stream is
 * actually malformed as UTF-8. UTF-32 uses guarded [Charset.forName] for minSdk 23 / host JVM
 * variance.
 */
object PlainTextDecoder {

    fun decode(data: ByteArray): String {
        if (data.isEmpty()) return ""

        // UTF-32LE BOM: FF FE 00 00 — must precede UTF-16LE (FF FE).
        if (isUtf32LeBom(data)) {
            charsetOrNull("UTF-32LE")?.let { cs ->
                return String(data, 4, data.size - 4, cs)
            }
            // Charset unavailable: strip BOM; do not treat as UTF-16LE.
            return decodeUtf8OrGb(data, 4)
        }

        // UTF-32BE BOM: 00 00 FE FF
        if (isUtf32BeBom(data)) {
            charsetOrNull("UTF-32BE")?.let { cs ->
                return String(data, 4, data.size - 4, cs)
            }
            return decodeUtf8OrGb(data, 4)
        }

        // UTF-16LE BOM: FF FE
        if (data.size >= 2 &&
            (data[0].toInt() and 0xff) == 0xff &&
            (data[1].toInt() and 0xff) == 0xfe
        ) {
            return String(data, 2, data.size - 2, Charset.forName("UTF-16LE"))
        }

        // UTF-16BE BOM: FE FF
        if (data.size >= 2 &&
            (data[0].toInt() and 0xff) == 0xfe &&
            (data[1].toInt() and 0xff) == 0xff
        ) {
            return String(data, 2, data.size - 2, Charset.forName("UTF-16BE"))
        }

        val offset =
            if (data.size >= 3 &&
                (data[0].toInt() and 0xff) == 0xef &&
                (data[1].toInt() and 0xff) == 0xbb &&
                (data[2].toInt() and 0xff) == 0xbf
            ) {
                3
            } else {
                0
            }
        return decodeUtf8OrGb(data, offset)
    }

    /** Pure helpers for tests and [EpubReader] alignment. */
    fun isUtf32LeBom(data: ByteArray): Boolean =
        data.size >= 4 &&
            (data[0].toInt() and 0xff) == 0xff &&
            (data[1].toInt() and 0xff) == 0xfe &&
            (data[2].toInt() and 0xff) == 0x00 &&
            (data[3].toInt() and 0xff) == 0x00

    fun isUtf32BeBom(data: ByteArray): Boolean =
        data.size >= 4 &&
            (data[0].toInt() and 0xff) == 0x00 &&
            (data[1].toInt() and 0xff) == 0x00 &&
            (data[2].toInt() and 0xff) == 0xfe &&
            (data[3].toInt() and 0xff) == 0xff

    /**
     * BOM byte count for streaming import: the caller skips these bytes before
     * wrapping the remainder in an [java.io.InputStreamReader] with [detectCharset].
     * Same precedence as [decode] (UTF-32 before UTF-16LE).
     */
    fun bomLength(data: ByteArray): Int = when {
        isUtf32LeBom(data) || isUtf32BeBom(data) -> 4
        data.size >= 2 &&
            (data[0].toInt() and 0xff) == 0xff &&
            (data[1].toInt() and 0xff) == 0xfe -> 2
        data.size >= 2 &&
            (data[0].toInt() and 0xff) == 0xfe &&
            (data[1].toInt() and 0xff) == 0xff -> 2
        data.size >= 3 &&
            (data[0].toInt() and 0xff) == 0xef &&
            (data[1].toInt() and 0xff) == 0xbb &&
            (data[2].toInt() and 0xff) == 0xbf -> 3
        else -> 0
    }

    /**
     * Charset decision from a leading byte sample (streaming import). Mirrors
     * [decode]: BOM charsets win; otherwise strict UTF-8, falling back to GB18030.
     * A multi-byte sequence cut by the sample end is excluded from the UTF-8
     * validity probe so a valid UTF-8 file is not misdetected as GB18030.
     */
    fun detectCharset(data: ByteArray): Charset {
        if (data.isEmpty()) return StandardCharsets.UTF_8
        if (isUtf32LeBom(data)) return charsetOrNull("UTF-32LE") ?: StandardCharsets.UTF_8
        if (isUtf32BeBom(data)) return charsetOrNull("UTF-32BE") ?: StandardCharsets.UTF_8
        val bom = bomLength(data)
        if (bom == 2) {
            return if ((data[0].toInt() and 0xff) == 0xff) {
                Charset.forName("UTF-16LE")
            } else {
                Charset.forName("UTF-16BE")
            }
        }
        val offset = if (bom == 3) 3 else 0
        val end = utf8ProbeEnd(data, offset)
        if (end <= offset) return StandardCharsets.UTF_8
        val utf8 = StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            utf8.decode(ByteBuffer.wrap(data, offset, end - offset))
            StandardCharsets.UTF_8
        } catch (_: CharacterCodingException) {
            Charset.forName("GB18030")
        }
    }

    /**
     * End index for the UTF-8 validity probe: drop a trailing incomplete
     * multi-byte sequence (at most 3 continuation bytes back to its lead byte).
     */
    private fun utf8ProbeEnd(data: ByteArray, start: Int): Int {
        var end = data.size
        var i = end - 1
        while (i >= start && i >= end - 4 && (data[i].toInt() and 0xC0) == 0x80) {
            i--
        }
        if (i >= start && i >= end - 4) {
            val lead = data[i].toInt() and 0xFF
            val expected = when {
                lead < 0x80 -> 1
                lead in 0xC0..0xDF -> 2
                lead in 0xE0..0xEF -> 3
                lead in 0xF0..0xF7 -> 4
                else -> 1
            }
            if (i + expected > end) end = i
        }
        return end
    }

    private fun decodeUtf8OrGb(data: ByteArray, offset: Int): String {
        if (offset >= data.size) return ""
        val utf8 = StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            utf8.decode(ByteBuffer.wrap(data, offset, data.size - offset)).toString()
        } catch (_: CharacterCodingException) {
            String(data, offset, data.size - offset, Charset.forName("GB18030"))
        }
    }

    private fun charsetOrNull(name: String): Charset? =
        try {
            Charset.forName(name)
        } catch (_: Exception) {
            null
        }
}
