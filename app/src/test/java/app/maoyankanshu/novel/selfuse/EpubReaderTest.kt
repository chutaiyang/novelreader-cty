package app.maoyankanshu.novel.selfuse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * JVM unit tests for [EpubReader]: encoding (BOM / UTF-16 / XML), spine order, HTML/NBSP.
 * minSdk 23 safe — pure Java helpers, no Android APIs.
 */
class EpubReaderTest {

    private val CONTAINER = """<?xml version="1.0"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>"""

    @Test
    fun decodeText_utf8Bom() {
        val body = "UTF-8 BOM 正文"
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            body.toByteArray(StandardCharsets.UTF_8)
        assertEquals(body, EpubReader.decodeText(bytes))
    }

    @Test
    fun decodeText_utf16LeBom() {
        val body = "UTF-16LE 章节"
        val bom = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val payload = body.toByteArray(Charset.forName("UTF-16LE"))
        assertEquals(body, EpubReader.decodeText(bom + payload))
    }

    @Test
    fun decodeText_utf16BeBom() {
        val body = "UTF-16BE 章节"
        val bom = byteArrayOf(0xFE.toByte(), 0xFF.toByte())
        val payload = body.toByteArray(Charset.forName("UTF-16BE"))
        assertEquals(body, EpubReader.decodeText(bom + payload))
    }

    @Test
    fun decodeText_utf32LeBom() {
        val body = "UTF-32LE 章节正文"
        val bom = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x00)
        val payload = body.toByteArray(Charset.forName("UTF-32LE"))
        assertEquals(body, EpubReader.decodeText(bom + payload))
    }

    @Test
    fun decodeText_utf32BeBom() {
        val body = "UTF-32BE 章节正文"
        val bom = byteArrayOf(0x00, 0x00, 0xFE.toByte(), 0xFF.toByte())
        val payload = body.toByteArray(Charset.forName("UTF-32BE"))
        assertEquals(body, EpubReader.decodeText(bom + payload))
    }

    @Test
    fun decodeText_utf32LeBomOnly_empty() {
        val bom = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x00)
        assertEquals("", EpubReader.decodeText(bom))
    }

    @Test
    fun decodeText_utf32LeNotMisreadAsUtf16() {
        val body = "无NUL"
        val bom = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x00)
        val payload = body.toByteArray(Charset.forName("UTF-32LE"))
        val decoded = EpubReader.decodeText(bom + payload)
        assertEquals(body, decoded)
        assertFalse(decoded.contains('\u0000'))
    }

    @Test
    fun decodeText_nullAndEmpty_returnEmpty() {
        assertEquals("", EpubReader.decodeText(null))
        assertEquals("", EpubReader.decodeText(ByteArray(0)))
    }

    @Test
    fun decodeText_utf16LeXmlSignatureWithoutBom() {
        val xml = "<?xml version=\"1.0\"?><p>十六位</p>"
        val bytes = xml.toByteArray(Charset.forName("UTF-16LE"))
        assertFalse(bytes[0] == 0xFF.toByte())
        assertEquals(xml, EpubReader.decodeText(bytes))
    }

    @Test
    fun decodeText_xmlEncodingDeclarationUtf8() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?><html><body>声明编码</body></html>"""
        assertEquals(xml, EpubReader.decodeText(xml.toByteArray(StandardCharsets.UTF_8)))
    }

    @Test
    fun decodeText_plainUtf8Default() {
        assertEquals("你好", EpubReader.decodeText("你好".toByteArray(StandardCharsets.UTF_8)))
    }

    @Test
    fun stripHtml_nbspNamedAndNumericToU0020() {
        assertEquals("a b", EpubReader.stripHtml("<p>a&nbsp;b</p>"))
        assertEquals("a b", EpubReader.stripHtml("<p>a&#160;b</p>"))
        assertEquals("a b", EpubReader.stripHtml("<p>a&#xA0;b</p>"))
        assertFalse(EpubReader.stripHtml("<p>a&#160;b</p>").contains('\u00A0'))
    }

    @Test
    fun stripHtml_entitiesAndBlockTags() {
        val html = "<p>A&amp;B&quot;C&quot;</p><br/><div>Line&lt;two&gt;</div>"
        assertEquals("A&B\"C\"\n\nLine<two>", EpubReader.stripHtml(html))
    }

    @Test
    fun stripHtml_paragraphsAndHeadingsKeepBoundaries() {
        val html = "<h1>第一章 标题</h1><p>段落一。</p><p>段落二。</p>"
        assertEquals("第一章 标题\n\n段落一。\n\n段落二。", EpubReader.stripHtml(html))
    }

    @Test
    fun decodeHtmlEntities_quotAmp() {
        assertEquals(
            "A & B \"ok\"",
            EpubReader.decodeHtmlEntities("A &amp; B &quot;ok&quot;"),
        )
    }

    @Test
    fun spineFiles_xhtmlHtmlInPackageOrder() {
        val opf = """
            <package>
              <manifest>
                <item id="c2" href="b.xhtml" media-type="application/xhtml+xml"/>
                <item id="c1" href="a.html" media-type="text/html"/>
                <item id="css" href="style.css" media-type="text/css"/>
              </manifest>
              <spine>
                <itemref idref="c1"/>
                <itemref idref="c2"/>
              </spine>
            </package>
        """.trimIndent()
        val spine = EpubReader.spineFiles(opf, "OEBPS/content.opf")
        assertEquals(listOf("OEBPS/a.html", "OEBPS/b.xhtml"), spine)
    }

    @Test
    fun spineFiles_skipsNonHtml() {
        val opf = """
            <package>
              <manifest>
                <item id="n" href="nav.ncx" media-type="application/x-dtbncx+xml"/>
                <item id="c" href="ch.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine>
                <itemref idref="n"/>
                <itemref idref="c"/>
              </spine>
            </package>
        """.trimIndent()
        assertEquals(listOf("OEBPS/ch.xhtml"), EpubReader.spineFiles(opf, "OEBPS/content.opf"))
    }

    @Test
    fun read_followsSpineNotZipOrder() {
        // ZIP stores second.html first; spine is first → second.
        // stripHtml turns </p> into \n then trims; join must be single \n, not \n\n.
        val zip = buildEpub(
            chaptersInZipOrder = listOf(
                "OEBPS/second.html" to "<p>第二</p>",
                "OEBPS/first.html" to "<p>第一</p>",
            ),
            spineIdRefs = listOf("first", "second"),
            manifest = listOf(
                "first" to "first.html",
                "second" to "second.html",
            ),
            chapterCharset = StandardCharsets.UTF_8,
            withBom = false,
        )
        val text = EpubReader.read(ByteArrayInputStream(zip))
        assertTrue("spine order", text.indexOf("第一") < text.indexOf("第二"))
        assertTrue("blank line between chapters", text.contains("\n\n"))
        assertEquals("第一\n\n第二", text)
    }

    @Test
    fun read_utf16LeChapterWithBom() {
        val body = "UTF-16 书页"
        val zip = buildEpub(
            chaptersInZipOrder = listOf("OEBPS/chap1.html" to body),
            spineIdRefs = listOf("c1"),
            manifest = listOf("c1" to "chap1.html"),
            chapterCharset = Charset.forName("UTF-16LE"),
            withBom = true,
        )
        val text = EpubReader.read(ByteArrayInputStream(zip))
        assertTrue(text.contains(body))
    }

    @Test
    fun read_htmlEntitiesInChapter() {
        val zip = buildEpub(
            chaptersInZipOrder = listOf(
                "OEBPS/chap1.html" to "Hello&nbsp;&amp;&nbsp;&quot;EPUB&quot;",
            ),
            spineIdRefs = listOf("c1"),
            manifest = listOf("c1" to "chap1.html"),
            chapterCharset = StandardCharsets.UTF_8,
            withBom = false,
        )
        val text = EpubReader.read(ByteArrayInputStream(zip))
        assertEquals("Hello & \"EPUB\"", text)
    }

    @Test
    fun parsePackageMetadata_dcPrefixAndEntities() {
        val opf = """
            <package>
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>A&amp;B &quot;Title&quot;</dc:title>
                <dc:creator>Jane&nbsp;Doe</dc:creator>
              </metadata>
            </package>
        """.trimIndent()
        val meta = EpubReader.parsePackageMetadata(opf)
        assertEquals("A&B \"Title\"", meta[0])
        assertEquals("Jane Doe", meta[1])
    }

    @Test
    fun parsePackageMetadata_unprefixedAndMissing() {
        val withTitleOnly = """
            <metadata>
              <title xmlns="http://purl.org/dc/elements/1.1/">Only Title</title>
            </metadata>
        """.trimIndent()
        val meta = EpubReader.parsePackageMetadata(withTitleOnly)
        assertEquals("Only Title", meta[0])
        assertEquals(null, meta[1])

        val empty = EpubReader.parsePackageMetadata("<package/>")
        assertEquals(null, empty[0])
        assertEquals(null, empty[1])
    }

    @Test
    fun parsePackageMetadata_skipsBlankTitle() {
        val opf = """
            <metadata>
              <dc:title>   </dc:title>
              <dc:title>Second</dc:title>
              <dc:creator>Auth</dc:creator>
            </metadata>
        """.trimIndent()
        val meta = EpubReader.parsePackageMetadata(opf)
        assertEquals("Second", meta[0])
        assertEquals("Auth", meta[1])
    }

    @Test
    fun readBook_returnsMetadataAndText() {
        val zip = buildEpub(
            chaptersInZipOrder = listOf("OEBPS/chap1.html" to "<p>Chapter body</p>"),
            spineIdRefs = listOf("c1"),
            manifest = listOf("c1" to "chap1.html"),
            chapterCharset = StandardCharsets.UTF_8,
            withBom = false,
            dcTitle = "Embedded Title",
            dcCreator = "Embedded Author",
        )
        val book = EpubReader.readBook(ByteArrayInputStream(zip))
        assertEquals("Embedded Title", book.title)
        assertEquals("Embedded Author", book.author)
        assertTrue(book.text.contains("Chapter body"))
        // read() remains text-only compatible
        assertEquals(book.text, EpubReader.read(ByteArrayInputStream(zip)))
    }

    @Test
    fun looksLikeImage_jpegPngGifWebp() {
        assertTrue(EpubReader.looksLikeImage(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0x00)))
        assertTrue(EpubReader.looksLikeImage(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)))
        assertTrue(EpubReader.looksLikeImage("GIF89a".toByteArray(StandardCharsets.US_ASCII)))
        val webp = ByteArray(12)
        "RIFF".toByteArray().copyInto(webp, 0)
        "WEBP".toByteArray().copyInto(webp, 8)
        assertTrue(EpubReader.looksLikeImage(webp))
        assertFalse(EpubReader.looksLikeImage("not-an-image".toByteArray()))
        assertFalse(EpubReader.looksLikeImage(byteArrayOf(1, 2)))
    }

    @Test
    fun resolveCoverHref_epub2MetaAndEpub3Properties() {
        val opf2 = """
            <package>
              <metadata><meta name="cover" content="cov"/></metadata>
              <manifest>
                <item id="cov" href="images/c.jpg" media-type="image/jpeg"/>
                <item id="c1" href="ch.html" media-type="application/xhtml+xml"/>
              </manifest>
            </package>
        """.trimIndent()
        assertEquals("OEBPS/images/c.jpg", EpubReader.resolveCoverHref(opf2, "OEBPS/content.opf"))

        val opf3 = """
            <package>
              <manifest>
                <item id="cov" href="cover.png" media-type="image/png" properties="cover-image"/>
              </manifest>
            </package>
        """.trimIndent()
        assertEquals("OEBPS/cover.png", EpubReader.resolveCoverHref(opf3, "OEBPS/content.opf"))
        assertEquals(null, EpubReader.resolveCoverHref("<package/>", "OEBPS/content.opf"))
    }

    @Test
    fun extractCoverBytes_rejectsOversizedAndMissing() {
        val png = minimalPngBytes()
        val files = mapOf("OEBPS/cover.png" to png)
        val opf = """
            <package>
              <manifest>
                <item id="cov" href="cover.png" media-type="image/png" properties="cover-image"/>
              </manifest>
            </package>
        """.trimIndent()
        val ok = EpubReader.extractCoverBytes(files, opf, "OEBPS/content.opf")
        assertTrue(ok != null && ok.contentEquals(png))

        val huge = ByteArray(EpubReader.MAX_COVER_BYTES + 1) { 0xFF.toByte() }
        huge[0] = 0xFF.toByte()
        huge[1] = 0xD8.toByte()
        val filesHuge = mapOf("OEBPS/cover.png" to huge)
        assertEquals(null, EpubReader.extractCoverBytes(filesHuge, opf, "OEBPS/content.opf"))

        assertEquals(null, EpubReader.extractCoverBytes(emptyMap(), opf, "OEBPS/content.opf"))
    }

    @Test
    fun maxBytes_epubKeepsOwn32MiBZipGuard() {
        // EPUB keeps its own zip-expansion guard; the TXT import ceiling was
        // raised separately to 512 MiB in the personal-use build.
        assertEquals(32 * 1024 * 1024, EpubReader.MAX_BYTES)
    }

    private fun minimalPngBytes(): ByteArray =
        java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
        )

    @Test
    fun readAllBounded_rejectsWhenEntryExceeds32MiB() {
        val payload = ByteArray(EpubReader.MAX_BYTES + 1) { 1 }
        val total = longArrayOf(0L)
        val ex = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            EpubReader.readAllBounded(ByteArrayInputStream(payload), total)
        }
        assertTrue(ex.message?.contains("file too large") == true)
        assertTrue(ex.message?.contains("32MB") == true)
    }

    @Test
    fun readAllBounded_rejectsWhenTotalExceeds32MiB() {
        val chunk = ByteArray(1024) { 2 }
        val total = longArrayOf(EpubReader.MAX_BYTES - 512L)
        val ex = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            EpubReader.readAllBounded(ByteArrayInputStream(chunk), total)
        }
        assertTrue(ex.message?.contains("file too large") == true)
    }

    @Test
    fun readAllBounded_allowsWithinLimit() {
        val payload = byteArrayOf(1, 2, 3, 4, 5)
        val total = longArrayOf(0L)
        val out = EpubReader.readAllBounded(ByteArrayInputStream(payload), total)
        assertEquals(5, out.size)
        assertEquals(5L, total[0])
    }

    @Test
    fun read_oversizedStoredEntryThrowsIllegalArgumentException() {
        // STORED entry larger than 32 MiB: fail-fast via ZipEntry.getSize() or stream cap.
        val oversized = ByteArray(EpubReader.MAX_BYTES + 1024)
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write(
                """<?xml version="1.0"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>""".toByteArray(StandardCharsets.UTF_8),
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zip.write(
                """<?xml version="1.0" encoding="utf-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="2.0">
  <manifest>
    <item id="c1" href="chap1.html" media-type="application/xhtml+xml"/>
  </manifest>
  <spine>
    <itemref idref="c1"/>
  </spine>
</package>""".toByteArray(StandardCharsets.UTF_8),
            )
            zip.closeEntry()

            val entry = ZipEntry("OEBPS/chap1.html")
            entry.method = ZipEntry.STORED
            entry.size = oversized.size.toLong()
            val crc = java.util.zip.CRC32()
            crc.update(oversized)
            entry.crc = crc.value
            zip.putNextEntry(entry)
            zip.write(oversized)
            zip.closeEntry()
        }

        val ex = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            EpubReader.read(ByteArrayInputStream(baos.toByteArray()))
        }
        assertTrue(ex.message?.contains("file too large") == true)
        assertTrue(ex.message?.contains("32MB") == true)
    }

    @Test
    fun read_navTocProvidesOutlineWithLevels() {
        val zip = zipOf(
            listOf(
                "META-INF/container.xml" to CONTAINER,
                "OEBPS/content.opf" to """
                    <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                      <manifest>
                        <item id="c1" href="chap1.xhtml" media-type="application/xhtml+xml"/>
                        <item id="c2" href="chap2.xhtml" media-type="application/xhtml+xml"/>
                        <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                      </manifest>
                      <spine><itemref idref="c1"/><itemref idref="c2"/></spine>
                    </package>
                """.trimIndent(),
                "OEBPS/nav.xhtml" to """
                    <html xmlns:epub="http://www.idpf.org/2007/ops"><body>
                    <nav epub:type="toc"><ol>
                      <li><a href="chap1.xhtml">卷一 起始</a>
                        <ol><li><a href="chap2.xhtml">第一章 少年</a></li></ol>
                      </li>
                    </ol></nav></body></html>
                """.trimIndent(),
                "OEBPS/chap1.xhtml" to "<h1>不同标题</h1><p>正文一。</p>",
                "OEBPS/chap2.xhtml" to "<p>正文二。</p>",
            ),
        )
        val book = EpubReader.readBook(ByteArrayInputStream(zip))
        assertEquals(2, book.outline.size)
        assertEquals("卷一 起始", book.outline[0].title)
        assertEquals(0, book.outline[0].level)
        assertEquals(0, book.outline[0].start)
        assertEquals("第一章 少年", book.outline[1].title)
        assertEquals(1, book.outline[1].level)
        assertEquals(book.text.indexOf("第一章 少年"), book.outline[1].start)
        assertTrue(book.text.contains("卷一 起始\n\n不同标题\n\n正文一。"))
        assertTrue(book.text.contains("第一章 少年\n\n正文二。"))
    }

    @Test
    fun read_ncxTocFallbackWithNesting() {
        val zip = zipOf(
            listOf(
                "META-INF/container.xml" to CONTAINER,
                "OEBPS/content.opf" to """
                    <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
                      <manifest>
                        <item id="c1" href="chap1.xhtml" media-type="application/xhtml+xml"/>
                        <item id="c2" href="chap2.xhtml" media-type="application/xhtml+xml"/>
                        <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                      </manifest>
                      <spine><itemref idref="c1"/><itemref idref="c2"/></spine>
                    </package>
                """.trimIndent(),
                "OEBPS/toc.ncx" to """
                    <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/"><navMap>
                      <navPoint id="n1"><navLabel><text>卷一</text></navLabel><content src="chap1.xhtml"/>
                        <navPoint id="n2"><navLabel><text>第一章</text></navLabel><content src="chap2.xhtml"/></navPoint>
                      </navPoint>
                    </navMap></ncx>
                """.trimIndent(),
                "OEBPS/chap1.xhtml" to "<p>正文一。</p>",
                "OEBPS/chap2.xhtml" to "<p>正文二。</p>",
            ),
        )
        val book = EpubReader.readBook(ByteArrayInputStream(zip))
        assertEquals(2, book.outline.size)
        assertEquals("卷一", book.outline[0].title)
        assertEquals(0, book.outline[0].level)
        assertEquals("第一章", book.outline[1].title)
        assertEquals(1, book.outline[1].level)
        assertEquals(book.text.indexOf("第一章\n\n"), book.outline[1].start)
    }

    @Test
    fun read_headingFallbackOutlineWhenNoToc() {
        val zip = zipOf(
            listOf(
                "META-INF/container.xml" to CONTAINER,
                "OEBPS/content.opf" to """
                    <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                      <manifest>
                        <item id="c1" href="chap1.xhtml" media-type="application/xhtml+xml"/>
                        <item id="c2" href="chap2.xhtml" media-type="application/xhtml+xml"/>
                      </manifest>
                      <spine><itemref idref="c1"/><itemref idref="c2"/></spine>
                    </package>
                """.trimIndent(),
                "OEBPS/chap1.xhtml" to "<h2>第三章 重逢</h2><p>正文一。</p>",
                "OEBPS/chap2.xhtml" to "<p>无标题正文。</p>",
            ),
        )
        val book = EpubReader.readBook(ByteArrayInputStream(zip))
        assertEquals(1, book.outline.size)
        assertEquals("第三章 重逢", book.outline[0].title)
        assertEquals(0, book.outline[0].start)
        assertTrue(book.text.startsWith("第三章 重逢\n\n正文一。"))
        assertTrue(book.text.endsWith("无标题正文。"))
    }

    @Test
    fun read_illustratedEpubSkipsImagesAndImports() {
        val files = mutableListOf<Pair<String, ByteArray>>(
            "META-INF/container.xml" to CONTAINER.toByteArray(StandardCharsets.UTF_8),
            "OEBPS/content.opf" to """
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                  <manifest>
                    <item id="c1" href="chap1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="img0" href="img0.png" media-type="image/png" properties="cover-image"/>
                  </manifest>
                  <spine><itemref idref="c1"/></spine>
                </package>
            """.trimIndent().toByteArray(StandardCharsets.UTF_8),
            "OEBPS/chap1.xhtml" to "<h1>第一章 标题</h1><p>正文内容。</p>".toByteArray(StandardCharsets.UTF_8),
        )
        val png = ByteArray(1024 * 1024)
        png[0] = 0x89.toByte(); png[1] = 'P'.code.toByte(); png[2] = 'N'.code.toByte(); png[3] = 'G'.code.toByte()
        for (i in 0 until 40) files.add("OEBPS/img$i.png" to png)
        files.add("OEBPS/font.ttf" to ByteArray(40 * 1024 * 1024))
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            for ((name, content) in files) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content)
                zip.closeEntry()
            }
        }
        val book = EpubReader.readBook(ByteArrayInputStream(baos.toByteArray()))
        assertTrue(book.text.contains("正文内容。"))
        assertEquals(1, book.outline.size)
        assertNotNull(book.coverImage)
    }

    private fun zipOf(files: List<Pair<String, String>>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            for ((name, content) in files) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun buildEpub(
        chaptersInZipOrder: List<Pair<String, String>>,
        spineIdRefs: List<String>,
        manifest: List<Pair<String, String>>,
        chapterCharset: Charset,
        withBom: Boolean,
        dcTitle: String? = null,
        dcCreator: String? = null,
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write(
                """<?xml version="1.0"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>""".toByteArray(StandardCharsets.UTF_8),
            )
            zip.closeEntry()

            val manifestXml = manifest.joinToString("\n") { (id, href) ->
                """    <item id="$id" href="$href" media-type="application/xhtml+xml"/>"""
            }
            val spineXml = spineIdRefs.joinToString("\n") { id ->
                """    <itemref idref="$id"/>"""
            }
            val metadata = buildString {
                if (dcTitle != null || dcCreator != null) {
                    append("  <metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n")
                    if (dcTitle != null) append("    <dc:title>$dcTitle</dc:title>\n")
                    if (dcCreator != null) append("    <dc:creator>$dcCreator</dc:creator>\n")
                    append("  </metadata>\n")
                }
            }
            zip.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zip.write(
                """<?xml version="1.0" encoding="utf-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="2.0">
$metadata  <manifest>
$manifestXml
  </manifest>
  <spine>
$spineXml
  </spine>
</package>""".toByteArray(StandardCharsets.UTF_8),
            )
            zip.closeEntry()

            for ((path, content) in chaptersInZipOrder) {
                zip.putNextEntry(ZipEntry(path))
                val html = if (content.trimStart().startsWith("<")) {
                    content
                } else {
                    "<html><body><p>$content</p></body></html>"
                }
                val payload = html.toByteArray(chapterCharset)
                when {
                    withBom && chapterCharset.name().equals("UTF-16LE", ignoreCase = true) -> {
                        zip.write(byteArrayOf(0xFF.toByte(), 0xFE.toByte()))
                        zip.write(payload)
                    }
                    withBom && chapterCharset.name().equals("UTF-16BE", ignoreCase = true) -> {
                        zip.write(byteArrayOf(0xFE.toByte(), 0xFF.toByte()))
                        zip.write(payload)
                    }
                    withBom && chapterCharset == StandardCharsets.UTF_8 -> {
                        zip.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
                        zip.write(payload)
                    }
                    else -> zip.write(payload)
                }
                zip.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
