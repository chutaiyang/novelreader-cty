package app.maoyankanshu.novel.selfuse.ui.reader

import java.util.regex.Pattern
import kotlin.math.roundToInt

/**
 * Chapter heading at a character offset in plain TXT/EPUB body text.
 *
 * [level] carries the outline hierarchy inferred from the heading wording:
 * 卷/部/篇 → [LEVEL_VOLUME], 章/回 (and front/back matter) → [LEVEL_CHAPTER],
 * 节 → [LEVEL_SECTION]. The flat list stays offset-ordered; the tree is derived
 * by [ChapterIndex.buildOutline].
 */
data class Chapter(
    val title: String,
    val start: Int,
    val level: Int = LEVEL_CHAPTER,
) {
    companion object {
        const val LEVEL_VOLUME = 0
        const val LEVEL_CHAPTER = 1
        const val LEVEL_SECTION = 2
    }
}

/**
 * Detect chapter headings in offline TXT/EPUB plain text (same approach as the legacy reader,
 * expanded for English Chapter/Prologue/Epilogue). Pure JVM-safe regex — minSdk 23.
 *
 * Recognized line-start headings (after optional leading spaces):
 * - Volume tier: `第…卷/部/篇`
 * - Chapter tier: `第…章/回`, `Chapter` + Arabic/Roman numerals, `Prologue`/`Epilogue`,
 *   Chinese front/back matter (序章、序言、楔子、前言、尾声、后记)
 * - Section tier: `第…节`
 *
 * Not matched (false positives): mid-sentence lines like
 * `the chapter begins here` or `Prologue is mentioned in this paragraph`.
 */
object ChapterIndex {
    /**
     * Chapter ordinal must be numeric (Chinese or Arabic). The old `.{1,18}`
     * matched prose like 「第一次回到家乡」/「第二天回来」 as chapters.
     */
    private const val ORDINAL = "[0-9一二三四五六七八九十百千零两〇]{1,8}"

    /** Horizontal whitespace only — `\s*` could cross blank lines and mis-anchor. */
    private const val LEAD = "^[ \\t\\u3000]*"
    private const val HWS = "[ \\t\\u3000]"
    private const val SEP = "[ \\t\\u3000:：、．.—\\-]"

    /** Title tail cap: real heading lines are short; prose paragraphs are not. */
    private const val TAIL = ".{0,30}$"

    private val VOLUME_PATTERN: Pattern = Pattern.compile(
        "(?m)" + LEAD + "第" + ORDINAL + "(?:[卷篇]|部(?!分))" + TAIL,
        Pattern.UNICODE_CASE,
    )

    /**
     * Line-anchored. Latin keywords use local `(?i:…)` so Roman/title capital checks stay exact.
     * Roman digits: I V X L C D M (case-insensitive). Front/back matter keywords
     * require end-of-line or a separator so prose like 「序章里写道」 is not a heading.
     */
    private val CHAPTER_PATTERN: Pattern = Pattern.compile(
        "(?m)" + LEAD + "(?:" +
            "第" + ORDINAL + "[章回]" + TAIL +
            // Chapter 1 / Chapter IV — The Gate (not bare "chapter" in a sentence)
            "|(?i:Chapter)" + HWS + "+(?:\\d+|(?i:[IVXLCDM]+))\\b.{0,40}$" +
            // Prologue/Epilogue heading only: EOL, punct title, or Capitalized title word
            "|(?i:Prologue)(?:" + HWS + "*$|" + HWS + "*[-—:.]" + HWS + "*.{0,40}$|" + HWS + "+(?=\\p{Lu}).{0,40}$)" +
            "|(?i:Epilogue)(?:" + HWS + "*$|" + HWS + "*[-—:.]" + HWS + "*.{0,40}$|" + HWS + "+(?=\\p{Lu}).{0,40}$)" +
            "|序章(?:" + HWS + "*$|" + SEP + ".{0,30}$)" +
            "|序言(?:" + HWS + "*$|" + SEP + ".{0,30}$)" +
            "|楔子(?:" + HWS + "*$|" + SEP + ".{0,30}$)" +
            "|前言(?:" + HWS + "*$|" + HWS + "+.{0,30}$)" +
            "|尾声(?:" + HWS + "*$|" + SEP + ".{0,30}$)" +
            "|后记(?:" + HWS + "*$|" + SEP + ".{0,30}$)" +
            ")",
        Pattern.UNICODE_CASE,
    )

    private val SECTION_PATTERN: Pattern = Pattern.compile(
        "(?m)" + LEAD + "第" + ORDINAL + "节" + TAIL,
        Pattern.UNICODE_CASE,
    )

    fun findChapters(text: String, fullTextLabel: String = "全文"): List<Chapter> {
        if (text.isEmpty()) {
            return listOf(Chapter(fullTextLabel, 0))
        }
        val found = ArrayList<Chapter>()
        fun collect(pattern: Pattern, level: Int) {
            val matcher = pattern.matcher(text)
            while (matcher.find()) {
                val title = matcher.group().trim()
                if (title.isEmpty()) continue
                found.add(Chapter(title, matcher.start(), level))
            }
        }
        collect(VOLUME_PATTERN, Chapter.LEVEL_VOLUME)
        collect(CHAPTER_PATTERN, Chapter.LEVEL_CHAPTER)
        collect(SECTION_PATTERN, Chapter.LEVEL_SECTION)
        // Stable sort keeps volume priority when two tiers match the same line.
        found.sortBy { it.start }
        val chapters = ArrayList<Chapter>(found.size)
        for (chapter in found) {
            // Skip duplicate starts (overlapping / same line edge cases).
            if (chapters.isNotEmpty() && chapters[chapters.lastIndex].start == chapter.start) continue
            // Keep starts strictly increasing.
            if (chapters.isNotEmpty() && chapter.start <= chapters[chapters.lastIndex].start) continue
            chapters.add(chapter)
        }
        if (chapters.isEmpty()) chapters.add(Chapter(fullTextLabel, 0))
        return chapters
    }

    /** One outline tree node: index into the flat chapter list plus nested children. */
    data class OutlineNode(
        val chapterIndex: Int,
        val children: List<OutlineNode>,
    )

    /**
     * Build the volume → chapter → section tree from the offset-ordered flat list.
     * A node nests under the nearest preceding heading with a strictly smaller level.
     */
    fun buildOutline(chapters: List<Chapter>): List<OutlineNode> {
        if (chapters.isEmpty()) return emptyList()
        class MutNode(val index: Int, val children: MutableList<MutNode>)
        val roots = ArrayList<MutNode>()
        val stack = ArrayList<MutNode>()
        for (i in chapters.indices) {
            val level = chapters[i].level
            while (stack.isNotEmpty() && chapters[stack.last().index].level >= level) {
                stack.removeAt(stack.lastIndex)
            }
            val node = MutNode(i, ArrayList())
            if (stack.isEmpty()) roots.add(node) else stack.last().children.add(node)
            stack.add(node)
        }
        fun freeze(node: MutNode): OutlineNode =
            OutlineNode(node.index, node.children.map(::freeze))
        return roots.map(::freeze)
    }

    /**
     * Flat indices that are real reading units (chapter tier or deeper).
     * Books without any chapter-tier heading fall back to every heading.
     */
    fun readingUnitIndices(chapters: List<Chapter>): List<Int> {
        val units = chapters.indices.filter { chapters[it].level >= Chapter.LEVEL_CHAPTER }
        return units.ifEmpty { chapters.indices.toList() }
    }

    /** Next reading unit strictly after [current]; stays on the last unit at the end. */
    fun nextReadingUnitIndex(chapters: List<Chapter>, current: Int): Int {
        val units = readingUnitIndices(chapters)
        if (units.isEmpty()) return current
        return units.firstOrNull { it > current } ?: units.last()
    }

    /** Previous reading unit strictly before [current]; stays on the first unit at the start. */
    fun prevReadingUnitIndex(chapters: List<Chapter>, current: Int): Int {
        val units = readingUnitIndices(chapters)
        if (units.isEmpty()) return current
        return units.lastOrNull { it < current } ?: units.first()
    }

    /** Index of the volume heading containing [chapterIndex], or -1 outside any volume. */
    fun volumeIndexFor(chapters: List<Chapter>, chapterIndex: Int): Int {
        if (chapters.isEmpty()) return -1
        for (i in chapterIndex.coerceIn(0, chapters.lastIndex) downTo 0) {
            if (chapters[i].level == Chapter.LEVEL_VOLUME) return i
        }
        return -1
    }

    /** Raw heading line starts — drives heading-aware unwrap and chapter page breaks. */
    fun headingStarts(chapters: List<Chapter>): Set<Int> =
        chapters.mapTo(HashSet()) { it.start }

    /**
     * Index of the chapter whose [Chapter.start] is the greatest value ≤ [offset].
     * Empty list → 0; negative [offset] treated as 0.
     */
    fun chapterAtOffset(chapters: List<Chapter>, offset: Int): Int {
        if (chapters.isEmpty()) return 0
        val o = if (offset < 0) 0 else offset
        var selected = 0
        for (i in 1 until chapters.size) {
            if (chapters[i].start > o) break
            selected = i
        }
        return selected
    }

    /**
     * Lazy list index to scroll to when opening the TOC (current chapter).
     * Empty list → 0; out-of-range [currentChapter] is clamped.
     */
    fun tocScrollIndex(currentChapter: Int, chapterCount: Int): Int {
        if (chapterCount <= 0) return 0
        return currentChapter.coerceIn(0, chapterCount - 1)
    }

    /**
     * Map a vertical scrub fraction (0 = first chapter, 1 = last) to a chapter index.
     * Used by the TOC side rail so a quick drag can jump 1 → 20 → 30 instantly.
     */
    fun tocIndexForScrubFraction(fraction: Float, chapterCount: Int): Int {
        if (chapterCount <= 0) return 0
        if (chapterCount == 1) return 0
        val f = fraction.coerceIn(0f, 1f)
        return (f * (chapterCount - 1)).roundToInt().coerceIn(0, chapterCount - 1)
    }

    /**
     * Inverse of [tocIndexForScrubFraction]: chapter index → rail fraction 0…1.
     */
    fun tocScrubFractionForIndex(index: Int, chapterCount: Int): Float {
        if (chapterCount <= 1) return 0f
        val i = index.coerceIn(0, chapterCount - 1)
        return i.toFloat() / (chapterCount - 1).toFloat()
    }

    /**
     * Sparse tick labels along a long TOC scrub rail (e.g. 1, 20, 40 … last).
     * 1-based chapter numbers for display. At most [maxTicks] labels.
     */
    fun tocScrubTickLabels(chapterCount: Int, maxTicks: Int = 6): List<Int> {
        if (chapterCount <= 0) return emptyList()
        if (chapterCount == 1) return listOf(1)
        val cap = maxTicks.coerceAtLeast(2)
        if (chapterCount <= cap) {
            return (1..chapterCount).toList()
        }
        val labels = LinkedHashSet<Int>()
        labels.add(1)
        for (i in 1 until cap - 1) {
            val frac = i.toFloat() / (cap - 1)
            labels.add((frac * (chapterCount - 1)).roundToInt() + 1)
        }
        labels.add(chapterCount)
        return labels.sorted()
    }
}