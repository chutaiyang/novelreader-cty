package app.maoyankanshu.novel.selfuse.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** JVM tests for the sidecar outline cache (no Android framework types). */
class ChapterIndexStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val sampleText =
        "第一卷 风起\n第一章 少年\n正文内容。\n第二章 离别\n正文内容。\n第二卷 云涌\n第三章 重逢\n正文内容。"

    @Test
    fun loadFrom_roundTripsThroughCache() {
        val cache = tempFolder.newFile("book.toc")
        val first = ChapterIndexStore.loadFrom(cache, sampleText)
        assertTrue(cache.isFile)
        val second = ChapterIndexStore.loadFrom(cache, sampleText)
        assertEquals(first, second)
        assertEquals(ChapterIndex.findChapters(sampleText), second)
    }

    @Test
    fun loadFrom_contentChangeInvalidatesCache() {
        val cache = tempFolder.newFile("book.toc")
        ChapterIndexStore.loadFrom(cache, sampleText)
        val changed = sampleText + "\n第四章 远行\n新的正文。"
        val loaded = ChapterIndexStore.loadFrom(cache, changed)
        assertEquals(ChapterIndex.findChapters(changed), loaded)
    }

    @Test
    fun loadFrom_corruptCacheFallsBackToScan() {
        val cache = tempFolder.newFile("book.toc")
        cache.writeText("garbage\nnot|a|valid\u0000row")
        val loaded = ChapterIndexStore.loadFrom(cache, sampleText)
        assertEquals(ChapterIndex.findChapters(sampleText), loaded)
    }

    @Test
    fun loadFrom_noHeadingsUsesProvidedLabel() {
        val cache = tempFolder.newFile("book.toc")
        val loaded = ChapterIndexStore.loadFrom(cache, "没有标题的纯正文。", fullTextLabel = "全文")
        assertEquals(1, loaded.size)
        assertEquals("全文", loaded[0].title)
        assertEquals(0, loaded[0].start)
    }

    @Test
    fun signature_differsOnLengthAndContent() {
        val a = ChapterIndexStore.signature(sampleText)
        val b = ChapterIndexStore.signature(sampleText + "x")
        assertTrue(a != b)
    }

    @Test
    fun authoritativeOutlineWinsOverRegexScan() {
        val cache = tempFolder.newFile("book.toc")
        val outline = tempFolder.newFile("book.outline")
        val plain = "没有章节标题的纯正文内容。"
        // Regex cache would yield the single fallback node.
        val regex = ChapterIndexStore.loadFrom(cache, plain)
        assertEquals(1, regex.size)
        val native = listOf(Chapter("卷一", 0, 0), Chapter("第一章", 3, 1))
        ChapterIndexStore.saveAuthoritativeTo(outline, plain, native)
        assertEquals(native, ChapterIndexStore.loadFiles(outline, cache, plain))
        // Signature mismatch (text changed) falls back to regex cache/scan.
        val changed = plain + "追加"
        assertEquals(ChapterIndex.findChapters(changed), ChapterIndexStore.loadFiles(outline, cache, changed))
    }
}