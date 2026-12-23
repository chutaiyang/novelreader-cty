package app.maoyankanshu.novel.selfuse.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end JVM reproduction of the reader text pipeline on realistic novel
 * text: heading detection -> heading-aware unwrap -> offset mapping -> heading
 * display ranges, for both full-body and mid-book page slices.
 */
class ReaderPipelineReproTest {

    private fun novelText(chapters: Int): String {
        val sb = StringBuilder()
        sb.append("第一卷 风起青萍\n")
        for (c in 1..chapters) {
            sb.append("第${c}章 标题$c\n")
            for (p in 1..6) {
                sb.append("　　这是第${c}章的第${p}段正文，描写了一段相当长的场景与对话，用来模拟真实小说的段落密度。\n")
                // hard-wrapped continuation line (no indent, single newline)
                sb.append("这一行是硬换行的 continuation，没有缩进。\n")
            }
        }
        return sb.toString()
    }

    @Test
    fun fullPipeline_noContentLossAndRangesAlign() {
        val text = novelText(30)
        val chapters = ChapterIndex.findChapters(text)
        assertTrue(chapters.size >= 31)
        val headings = ChapterIndex.headingStarts(chapters)

        val mapping = PageIndex.unwrapHardLineBreaksWithRawOffsets(text, headings)
        // No character loss: dropping only \r and some \n.
        assertEquals(
            text.replace("\r", "").replace("\n", ""),
            mapping.text.replace("\n", ""),
        )
        val ranges = PageIndex.headingDisplayRanges(mapping, headings)
        assertEquals(chapters.size, ranges.size)
        // Whole-paragraph convention: ranges must coincide with indent ranges
        // exactly (Compose rejects partially overlapping ParagraphStyles).
        val indentRanges = PageIndex.paragraphIndentRanges(mapping.text, indentFirstParagraph = true)
        for ((i, range) in ranges.withIndex()) {
            val line = mapping.text.substring(range.first, range.last + 1)
            assertEquals(chapters[i].title + "\n", line)
            assertEquals(chapters[i].start, mapping.rawOffset(range.first))
            assertTrue(
                "heading range must match an indent paragraph boundary",
                indentRanges.any { it.start == range.first && it.endExclusive == range.last + 1 },
            )
        }
    }

    @Test
    fun pageSlice_midBook_headingRangesStayLocal() {
        val text = novelText(30)
        val chapters = ChapterIndex.findChapters(text)
        val headings = ChapterIndex.headingStarts(chapters)
        // Simulate a virtual page slice starting mid-paragraph.
        val pageStart = text.length / 2
        val pageEnd = (pageStart + 900).coerceAtMost(text.length)
        val pageBody = text.substring(pageStart, pageEnd)
        val relHeadings = headings
            .mapNotNull { h ->
                val rel = h - pageStart
                if (rel in 0 until pageBody.length) rel else null
            }
            .toSet()
        val mapping = PageIndex.unwrapHardLineBreaksWithRawOffsets(pageBody, relHeadings)
        assertEquals(
            pageBody.replace("\r", "").replace("\n", ""),
            mapping.text.replace("\n", ""),
        )
        val ranges = PageIndex.headingDisplayRanges(mapping, relHeadings)
        for (range in ranges) {
            assertTrue(range.first >= 0)
            assertTrue(range.last + 1 <= mapping.text.length)
            val line = mapping.text.substring(range.first, range.last + 1)
            assertTrue(line.startsWith("第") || line.contains("章"))
        }
    }

    @Test
    fun fallbackHeadingAtZero_doesNotBreakUnwrap() {
        // Before chapters load, headingStarts = {0} (full-text fallback node).
        val text = novelText(3)
        val mapping = PageIndex.unwrapHardLineBreaksWithRawOffsets(text, setOf(0))
        assertEquals(
            text.replace("\r", "").replace("\n", ""),
            mapping.text.replace("\n", ""),
        )
        val ranges = PageIndex.headingDisplayRanges(mapping, setOf(0))
        assertEquals(1, ranges.size)
        assertEquals(0, ranges[0].first)
    }

    @Test
    fun headingWithoutBlankLine_staysOwnParagraph() {
        // The user's core complaint: title glued to prose when no blank line.
        val text = "上一章的结尾。\n第五章 突如其来的变故\n他推开门，看见了她。\n第六章 离去\n风停了。"
        val chapters = ChapterIndex.findChapters(text)
        val headings = ChapterIndex.headingStarts(chapters)
        val mapping = PageIndex.unwrapHardLineBreaksWithRawOffsets(text, headings)
        assertTrue(mapping.text.contains("\n第五章 突如其来的变故\n"))
        assertTrue(mapping.text.contains("\n第六章 离去\n"))
    }

    @Test
    fun readerParagraphStyles_satisfyComposeDisjointRule() {
        // Mirrors the AnnotatedString constructor validation in ui-text 1.7.5:
        // paragraph styles sorted by start, each start >= previous end,
        // end <= text.length. Identical or overlapping ranges throw at runtime.
        val text = novelText(30)
        val chapters = ChapterIndex.findChapters(text)
        val headings = ChapterIndex.headingStarts(chapters)
        val mapping = PageIndex.unwrapHardLineBreaksWithRawOffsets(text, headings)
        val headingRanges = PageIndex.headingDisplayRanges(mapping, headings)
        val indentRanges = PageIndex.paragraphIndentRanges(mapping.text, indentFirstParagraph = true)

        for (styles in listOf(
            PageIndex.readerParagraphStyles(indentRanges, headingRanges),
            PageIndex.readerParagraphStyles(emptyList(), headingRanges),
            PageIndex.readerParagraphStyles(indentRanges, emptyList()),
        )) {
            var prevEnd = -1
            for (style in styles) {
                assertTrue("paragraph styles must be disjoint", style.start >= prevEnd)
                assertTrue(style.endExclusive <= mapping.text.length)
                prevEnd = style.endExclusive
            }
        }
        val merged = PageIndex.readerParagraphStyles(indentRanges, headingRanges)
        assertEquals(chapters.size, merged.count { it.heading })
    }
}