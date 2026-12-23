package app.maoyankanshu.novel.selfuse.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM unit tests for chapter detection (TXT/EPUB plain text, minSdk 23 safe). */
class ChapterIndexTest {

    @Test
    fun findChapters_emptyBody_returnsFullTextLabel() {
        val chapters = ChapterIndex.findChapters("", fullTextLabel = "全文")
        assertEquals(1, chapters.size)
        assertEquals("全文", chapters[0].title)
        assertEquals(0, chapters[0].start)
    }

    @Test
    fun findChapters_detectsChapterHuiAndJuanStyleHeadings() {
        val text = """
            前言内容
            
            第一章 开端
            正文甲
            
            第2章 发展
            正文乙
            
            第 三 回 高潮
            正文丙
            
            第1卷 上
            正文丁
        """.trimIndent()
        val chapters = ChapterIndex.findChapters(text)
        assertTrue("expected ≥3 chapters, got ${chapters.map { it.title }}", chapters.size >= 3)
        assertTrue(chapters.any { it.title.contains("章") || it.title.contains("回") })
        assertTrue(chapters.any { it.title.contains("卷") })
        assertStrictlyIncreasingStarts(chapters)
    }

    @Test
    fun findChapters_englishChapterAndCaseInsensitive() {
        val text = """
            Intro line
            
            Chapter 1 Opening
            body a
            
            CHAPTER 2 Rising
            body b
            
            chapter 3 Climax
            body c
        """.trimIndent()
        val chapters = ChapterIndex.findChapters(text)
        assertEquals(3, chapters.size)
        assertTrue(chapters[0].title.startsWith("Chapter 1", ignoreCase = true))
        assertTrue(chapters[1].title.startsWith("CHAPTER 2", ignoreCase = true) ||
            chapters[1].title.startsWith("Chapter 2", ignoreCase = true))
        assertTrue(chapters[2].title.startsWith("chapter 3", ignoreCase = true))
        assertTrue(chapters[0].start > 0)
        assertStrictlyIncreasingStarts(chapters)
    }

    @Test
    fun findChapters_englishChapterRomanNumerals() {
        val text = """
            Preface blurb
            
            Chapter IV — The Gate
            body of four
            
            Chapter XII The Road
            body of twelve
            
            chapter ix lower roman
            body of nine
        """.trimIndent()
        val chapters = ChapterIndex.findChapters(text)
        assertEquals(3, chapters.size)
        assertTrue(chapters[0].title.contains("Chapter IV", ignoreCase = true))
        assertTrue(chapters[0].title.contains("The Gate"))
        assertTrue(chapters[1].title.contains("XII", ignoreCase = true))
        assertTrue(chapters[2].title.contains("ix", ignoreCase = true))
        assertTrue(chapters[0].start > 0)
        assertStrictlyIncreasingStarts(chapters)
        assertEquals(0, ChapterIndex.chapterAtOffset(chapters, chapters[0].start))
        assertEquals(1, ChapterIndex.chapterAtOffset(chapters, chapters[1].start + 3))
        assertEquals(2, ChapterIndex.chapterAtOffset(chapters, chapters[2].start))
    }

    @Test
    fun findChapters_rejectsSentenceFalsePositives() {
        // Not a heading: "chapter" mid-sentence / no numeral; "Prologue is …" sentence.
        val text = """
            the chapter begins here
            and more text about chapters in general.
            Prologue is mentioned in this paragraph
            so we keep reading.
        """.trimIndent()
        val chapters = ChapterIndex.findChapters(text, fullTextLabel = "全文")
        assertEquals(1, chapters.size)
        assertEquals("全文", chapters[0].title)
        assertEquals(0, chapters[0].start)
    }

    @Test
    fun findChapters_prologueAndEpilogue() {
        val text = """
            Prologue Dawn
            start
            
            Chapter 1 Mid
            middle
            
            Epilogue Dusk
            end
        """.trimIndent()
        val chapters = ChapterIndex.findChapters(text)
        assertEquals(3, chapters.size)
        assertTrue(chapters[0].title.startsWith("Prologue", ignoreCase = true))
        assertTrue(chapters[1].title.startsWith("Chapter 1", ignoreCase = true))
        assertTrue(chapters[2].title.startsWith("Epilogue", ignoreCase = true))
        assertEquals(0, chapters[0].start)
        assertStrictlyIncreasingStarts(chapters)
        assertEquals(0, ChapterIndex.chapterAtOffset(chapters, 0))
        assertEquals(1, ChapterIndex.chapterAtOffset(chapters, chapters[1].start))
        assertEquals(2, ChapterIndex.chapterAtOffset(chapters, chapters[2].start + 1))
    }

    @Test
    fun findChapters_prologueAloneAndWithPunctuationTitle() {
        val text = """
            Prologue
            a
            
            Epilogue: The End
            b
        """.trimIndent()
        val chapters = ChapterIndex.findChapters(text)
        assertEquals(2, chapters.size)
        assertEquals("Prologue", chapters[0].title)
        assertTrue(chapters[1].title.startsWith("Epilogue", ignoreCase = true))
    }

    @Test
    fun findChapters_chineseFrontAndBackMatter() {
        val text = """
            楔子 引子
            a
            
            第一章 正文
            b
            
            尾声 收束
            c
        """.trimIndent()
        val chapters = ChapterIndex.findChapters(text)
        assertEquals(3, chapters.size)
        assertTrue(chapters[0].title.startsWith("楔子"))
        assertTrue(chapters[1].title.contains("第一章"))
        assertTrue(chapters[2].title.startsWith("尾声"))
        assertStrictlyIncreasingStarts(chapters)
    }

    @Test
    fun findChapters_mixedChineseAndEnglishEpubStyle() {
        val text = """
            Prologue
            intro
            
            第一章 相遇
            中文
            
            Chapter 2 Farewell
            english
            
            后记
            notes
        """.trimIndent()
        val chapters = ChapterIndex.findChapters(text)
        assertEquals(4, chapters.size)
        assertEquals(0, chapters[0].start)
        assertStrictlyIncreasingStarts(chapters)
        // chapterAtOffset across mixed headings
        assertEquals(0, ChapterIndex.chapterAtOffset(chapters, chapters[0].start))
        assertEquals(1, ChapterIndex.chapterAtOffset(chapters, chapters[1].start + 2))
        assertEquals(2, ChapterIndex.chapterAtOffset(chapters, chapters[2].start))
        assertEquals(3, ChapterIndex.chapterAtOffset(chapters, chapters[3].start + 10))
    }

    @Test
    fun findChapters_trimsWhitespaceOnTitle() {
        val text = "  第一章 测试  \n内容"
        val chapters = ChapterIndex.findChapters(text)
        assertEquals(1, chapters.size)
        assertEquals("第一章 测试", chapters[0].title)
    }

    @Test
    fun findChapters_noHeading_returnsFullTextAtZero() {
        val text = "just a short paragraph without headings.\nline two."
        val chapters = ChapterIndex.findChapters(text, fullTextLabel = "全文")
        assertEquals(1, chapters.size)
        assertEquals("全文", chapters[0].title)
        assertEquals(0, chapters[0].start)
    }

    @Test
    fun chapterAtOffset_selectsLastChapterNotPastOffset() {
        val chapters = listOf(
            Chapter("第一章", 0),
            Chapter("第二章", 100),
            Chapter("第三章", 200),
        )
        assertEquals(0, ChapterIndex.chapterAtOffset(chapters, 0))
        assertEquals(0, ChapterIndex.chapterAtOffset(chapters, 50))
        assertEquals(1, ChapterIndex.chapterAtOffset(chapters, 100))
        assertEquals(1, ChapterIndex.chapterAtOffset(chapters, 150))
        assertEquals(2, ChapterIndex.chapterAtOffset(chapters, 200))
        assertEquals(2, ChapterIndex.chapterAtOffset(chapters, 9999))
    }

    @Test
    fun chapterAtOffset_emptyList_returnsZero() {
        assertEquals(0, ChapterIndex.chapterAtOffset(emptyList(), 42))
    }

    @Test
    fun chapterAtOffset_negativeOffset_treatedAsZero() {
        val chapters = listOf(Chapter("A", 0), Chapter("B", 10))
        assertEquals(0, ChapterIndex.chapterAtOffset(chapters, -5))
    }

    @Test
    fun tocScrollIndex_clampsToCurrentChapter() {
        assertEquals(0, ChapterIndex.tocScrollIndex(0, 0))
        assertEquals(0, ChapterIndex.tocScrollIndex(5, 0))
        assertEquals(0, ChapterIndex.tocScrollIndex(-1, 10))
        assertEquals(0, ChapterIndex.tocScrollIndex(0, 10))
        assertEquals(7, ChapterIndex.tocScrollIndex(7, 10))
        assertEquals(9, ChapterIndex.tocScrollIndex(99, 10))
        // Mid-book open: TOC should scroll to reading chapter, not always 0.
        assertEquals(42, ChapterIndex.tocScrollIndex(42, 200))
    }

    @Test
    fun tocIndexForScrubFraction_mapsRailToChapterInstantly() {
        assertEquals(0, ChapterIndex.tocIndexForScrubFraction(0f, 0))
        assertEquals(0, ChapterIndex.tocIndexForScrubFraction(0.5f, 1))
        // 100 chapters (indices 0..99): top / mid / bottom feel like 1 / 50 / 100.
        assertEquals(0, ChapterIndex.tocIndexForScrubFraction(0f, 100))
        assertEquals(99, ChapterIndex.tocIndexForScrubFraction(1f, 100))
        // 0.5 * 99 = 49.5 → rounds to 50 (1-based chapter ~51).
        assertEquals(50, ChapterIndex.tocIndexForScrubFraction(0.5f, 100))
        // Quick scrub 1 → 20 → 30 (1-based display → 0-based index).
        assertEquals(19, ChapterIndex.tocIndexForScrubFraction(19f / 99f, 100))
        assertEquals(29, ChapterIndex.tocIndexForScrubFraction(29f / 99f, 100))
        assertEquals(0, ChapterIndex.tocIndexForScrubFraction(-1f, 50))
        assertEquals(49, ChapterIndex.tocIndexForScrubFraction(2f, 50))
    }

    @Test
    fun tocScrubFractionForIndex_roundTripsEndpoints() {
        assertEquals(0f, ChapterIndex.tocScrubFractionForIndex(0, 1), 0.001f)
        assertEquals(0f, ChapterIndex.tocScrubFractionForIndex(0, 100), 0.001f)
        assertEquals(1f, ChapterIndex.tocScrubFractionForIndex(99, 100), 0.001f)
        val mid = ChapterIndex.tocScrubFractionForIndex(50, 101)
        assertEquals(50, ChapterIndex.tocIndexForScrubFraction(mid, 101))
    }

    @Test
    fun tocScrubTickLabels_sparseForLongBooks() {
        assertEquals(emptyList<Int>(), ChapterIndex.tocScrubTickLabels(0))
        assertEquals(listOf(1), ChapterIndex.tocScrubTickLabels(1))
        assertEquals(listOf(1, 2, 3), ChapterIndex.tocScrubTickLabels(3, maxTicks = 6))
        val ticks = ChapterIndex.tocScrubTickLabels(200, maxTicks = 6)
        assertEquals(1, ticks.first())
        assertEquals(200, ticks.last())
        assertTrue(ticks.size <= 6)
        assertTrue(ticks == ticks.sorted())
    }

    @Test
    fun findChapters_assignsHierarchyLevels() {
        val text = "第一卷 风起\n第一章 少年\n正文。\n第一节 出生\n正文。\n第二章 离别\n正文。\n第二卷 云涌\n第三章 重逢\n正文。"
        val chapters = ChapterIndex.findChapters(text)
        assertEquals(6, chapters.size)
        assertEquals(Chapter.LEVEL_VOLUME, chapters[0].level)
        assertEquals(Chapter.LEVEL_CHAPTER, chapters[1].level)
        assertEquals(Chapter.LEVEL_SECTION, chapters[2].level)
        assertEquals(Chapter.LEVEL_CHAPTER, chapters[3].level)
        assertEquals(Chapter.LEVEL_VOLUME, chapters[4].level)
        assertEquals(Chapter.LEVEL_CHAPTER, chapters[5].level)
        assertStrictlyIncreasingStarts(chapters)
    }

    @Test
    fun buildOutline_nestsVolumesChaptersSections() {
        val text = "第一卷 风起\n第一章 少年\n正文。\n第一节 出生\n正文。\n第二章 离别\n正文。\n第二卷 云涌\n第三章 重逢\n正文。"
        val chapters = ChapterIndex.findChapters(text)
        val outline = ChapterIndex.buildOutline(chapters)
        assertEquals(2, outline.size)
        assertEquals(2, outline[0].children.size)
        assertEquals(1, outline[0].children[0].children.size)
        assertEquals(0, outline[0].children[1].children.size)
        assertEquals(1, outline[1].children.size)
        assertEquals(0, outline[1].children[0].children.size)
    }

    @Test
    fun readingUnitNavigation_skipsVolumeHeadings() {
        val text = "第一卷 风起\n第一章 少年\n正文。\n第一节 出生\n正文。\n第二章 离别\n正文。\n第二卷 云涌\n第三章 重逢\n正文。"
        val chapters = ChapterIndex.findChapters(text)
        assertEquals(listOf(1, 2, 3, 5), ChapterIndex.readingUnitIndices(chapters))
        assertEquals(1, ChapterIndex.nextReadingUnitIndex(chapters, 0))
        assertEquals(5, ChapterIndex.nextReadingUnitIndex(chapters, 3))
        assertEquals(3, ChapterIndex.prevReadingUnitIndex(chapters, 5))
        assertEquals(1, ChapterIndex.prevReadingUnitIndex(chapters, 1))
        assertEquals(5, ChapterIndex.nextReadingUnitIndex(chapters, 5))
    }

    @Test
    fun volumeIndexFor_findsContainingVolume() {
        val text = "第一卷 风起\n第一章 少年\n正文。\n第二卷 云涌\n第二章 重逢\n正文。"
        val chapters = ChapterIndex.findChapters(text)
        assertEquals(0, ChapterIndex.volumeIndexFor(chapters, 1))
        assertEquals(2, ChapterIndex.volumeIndexFor(chapters, 3))
        val flat = ChapterIndex.findChapters("第一章 A\n正文\n第二章 B\n正文")
        assertEquals(-1, ChapterIndex.volumeIndexFor(flat, 1))
        assertEquals(1, ChapterIndex.nextReadingUnitIndex(flat, 0))
    }

    @Test
    fun findChapters_rejectsProseFalsePositives() {
        val text = "第一次回到家乡，他想起了许多往事。\n" +
            "第二天回来的时候，天已经黑了。\n" +
            "第一部分的内容主要介绍背景。\n" +
            "第一百次回顾这段历史，他感慨万千。\n" +
            "序章里写道，一切皆有定数。\n" +
            "尾声渐渐响起，众人散去。\n" +
            "后记部分由作者补充完成。\n" +
            "第一节课的铃声响起，学生们走进教室。"
        // 第一节课 is still structurally a section heading; everything else must not match.
        val chapters = ChapterIndex.findChapters(text)
        assertEquals(1, chapters.size)
        assertEquals("第一节课的铃声响起，学生们走进教室。", chapters[0].title)
        assertEquals(Chapter.LEVEL_SECTION, chapters[0].level)
    }

    @Test
    fun findChapters_numericOrdinalsAndSeparators() {
        val text = "第一卷 风起\n第1章 少年\n第一百二十三章 长路\n第三节 细节\n" +
            "Chapter IV — The Gate\n楔子\n前言 序\n尾声：终章\n后记——完"
        val chapters = ChapterIndex.findChapters(text)
        assertEquals(9, chapters.size)
        assertEquals(Chapter.LEVEL_VOLUME, chapters[0].level)
        assertEquals(Chapter.LEVEL_CHAPTER, chapters[1].level)
        assertEquals(Chapter.LEVEL_CHAPTER, chapters[2].level)
        assertEquals(Chapter.LEVEL_SECTION, chapters[3].level)
        assertEquals(Chapter.LEVEL_CHAPTER, chapters[4].level)
        assertEquals(Chapter.LEVEL_CHAPTER, chapters[5].level)
        assertEquals(Chapter.LEVEL_CHAPTER, chapters[8].level)
        assertStrictlyIncreasingStarts(chapters)
    }

    private fun assertStrictlyIncreasingStarts(chapters: List<Chapter>) {
        for (i in 1 until chapters.size) {
            assertTrue(
                "starts must increase: ${chapters.map { it.start }}",
                chapters[i].start > chapters[i - 1].start,
            )
        }
    }
}
