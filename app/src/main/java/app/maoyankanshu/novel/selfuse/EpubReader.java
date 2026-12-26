package app.maoyankanshu.novel.selfuse;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Minimal EPUB reader that follows the package spine (XHTML/HTML) instead of ZIP entry order.
 * Decodes chapter bytes via UTF-8/UTF-16 BOM, UTF-16 XML signature, or XML {@code encoding=},
 * then strips tags and HTML entities (including NBSP). Pure Java — minSdk 23 + JVM unit tests.
 *
 * <p>Retained text/metadata is capped at {@link #MAX_RETAINED_BYTES} (512 MiB) with a
 * {@link #MAX_BYTES} per-entry guard; total streamed bytes are capped at
 * {@link #MAX_STREAM_BYTES}. Illustrations and fonts are skipped (only a small
 * cover-candidate allowance is retained), so illustrated EPUBs far larger than
 * the old 32 MiB total cap import with bounded memory.
 */
public final class EpubReader {
    /** Per-entry cap for retained text/metadata entries (legacy 32 MiB guard). */
    public static final int MAX_BYTES = 32 * 1024 * 1024;
    /** Total retained (text + metadata + cover allowance) cap. */
    public static final long MAX_RETAINED_BYTES = 512L * 1024 * 1024;
    /** Total streamed cap, bounds zip-bomb work even for skipped entries. */
    public static final long MAX_STREAM_BYTES = 2L * 1024 * 1024 * 1024;
    /** Illustrations are skipped; only a small cover-candidate allowance is retained. */
    public static final long MAX_RETAINED_IMAGE_BYTES = 8L * 1024 * 1024;

    private static final String TOO_LARGE = "file too large, max 32MB";
    private static final String TOO_LARGE_RETAINED = "file too large, max 512MB";
    private static final String TOO_LARGE_STREAM = "file too large, max 2048MB";

    private static final Pattern ENTITY_PATTERN =
            Pattern.compile("&(#x[0-9a-fA-F]+|#\\d+|[A-Za-z][A-Za-z0-9]+);");
    private static final Pattern XML_ENCODING =
            Pattern.compile("(?is)<\\?xml[^>]*encoding\\s*=\\s*['\"]([^'\"]+)['\"]");
    private static final Pattern ITEM_TAG = Pattern.compile("(?is)<item\\b([^>]*)>");
    private static final Pattern ITEMREF_TAG = Pattern.compile("(?is)<itemref\\b([^>]*)>");
    private static final Pattern ROOTFILE_TAG = Pattern.compile("(?is)<rootfile\\b([^>]*)>");
    private static final Pattern ATTR_PATTERN =
            Pattern.compile("([A-Za-z_:][-A-Za-z0-9_:.]*)\\s*=\\s*(['\"])(.*?)\\2", Pattern.DOTALL);
    /**
     * Dublin Core title/creator, prefix-tolerant: {@code dc:title}, {@code title},
     * {@code opf:dc:title}-style local names ending in title/creator.
     */
    private static final Pattern DC_TITLE = Pattern.compile(
            "(?is)<(?:[\\w.-]+:)?title(?:\\s[^>]*)?>(.*?)</(?:[\\w.-]+:)?title\\s*>");
    private static final Pattern DC_CREATOR = Pattern.compile(
            "(?is)<(?:[\\w.-]+:)?creator(?:\\s[^>]*)?>(.*?)</(?:[\\w.-]+:)?creator\\s*>");

    // Block-structure patterns: paragraph/heading boundaries must survive extraction,
    // otherwise the reader's hard-wrap unwrap glues the whole book into one blob.
    private static final Pattern SCRIPT_REMOVE = Pattern.compile("(?is)<script[^>]*>.*?</script>");
    private static final Pattern STYLE_REMOVE = Pattern.compile("(?is)<style[^>]*>.*?</style>");
    private static final Pattern HEAD_REMOVE = Pattern.compile("(?is)<head\\b[^>]*>.*?</head>");
    private static final Pattern H_OPEN = Pattern.compile("(?is)<h([1-6])\\b[^>]*>");
    private static final Pattern H_CLOSE = Pattern.compile("(?is)</h[1-6]\\s*>");
    private static final Pattern BLOCK_TAG = Pattern.compile(
            "(?is)</?(?:p|div|li|ul|ol|blockquote|section|article|header|footer|aside|nav"
                    + "|table|tr|figure|figcaption|pre|br|hr)\\b[^>]*>");
    private static final Pattern CELL_TAG = Pattern.compile("(?is)</?(?:td|th)\\b[^>]*>");
    private static final Pattern ANY_TAG = Pattern.compile("(?s)<[^>]+>");
    private static final char HEADING_MARK = '\u0001';

    private static final Pattern NAV_SECTION = Pattern.compile(
            "(?is)<nav\\b[^>]*epub:type\\s*=\\s*[\"'][^\"']*toc[^\"']*[\"'][^>]*>(.*?)</nav\\s*>");
    private static final Pattern NAV_TOKEN = Pattern.compile(
            "(?is)<(ol|ul)\\b[^>]*>|</(ol|ul)\\s*>|<(li)\\b[^>]*>|</(li)\\s*>|<a\\b([^>]*)>(.*?)</a>");
    private static final Pattern NCX_TOKEN = Pattern.compile(
            "(?is)<navPoint\\b[^>]*>|</navPoint\\s*>|<content\\b([^>]*)/>|<text>(.*?)</text>");

    private static final Map<String, String> NAMED_ENTITIES = namedEntities();

    /** Max embedded cover image size (reject oversized / zip-bomb style cover refs). */
    public static final int MAX_COVER_BYTES = 2 * 1024 * 1024;

    private static final Pattern META_TAG = Pattern.compile("(?is)<meta\\b([^>]*)>");

    /**
     * EPUB package + chapter text. [title]/[author] may be null when OPF omits them
     * (callers should fall back to filename / default labels).
     * [coverImage] is raw JPEG/PNG/GIF/WebP bytes or null when missing/oversized/invalid.
     */
    public static final class Book {
        public final String title;
        public final String author;
        public final String text;
        public final byte[] coverImage;
        /** Native TOC / heading outline (title + char offset into [text] + level); may be empty. */
        public final List<OutlineEntry> outline;

        public Book(String title, String author, String text) {
            this(title, author, text, null, new ArrayList<>());
        }

        public Book(String title, String author, String text, byte[] coverImage) {
            this(title, author, text, coverImage, new ArrayList<>());
        }

        public Book(String title, String author, String text, byte[] coverImage, List<OutlineEntry> outline) {
            this.title = title;
            this.author = author;
            this.text = text == null ? "" : text;
            this.coverImage = coverImage;
            this.outline = outline == null ? new ArrayList<>() : outline;
        }
    }

    /** One outline node: heading title, char offset in the extracted text, hierarchy level. */
    public static final class OutlineEntry {
        public final String title;
        public final int start;
        public final int level;

        public OutlineEntry(String title, int start, int level) {
            this.title = title;
            this.start = start;
            this.level = level;
        }
    }

    /** TOC row resolved to a package path. */
    private static final class TocEntry {
        final String href;
        final String title;
        final int level;

        TocEntry(String href, String title, int level) {
            this.href = href;
            this.title = title;
            this.level = level;
        }
    }

    /** Per-document extraction result: paragraph lines + which lines are headings. */
    private static final class DocBlocks {
        final List<String> lines = new ArrayList<>();
        final List<Integer> headingLines = new ArrayList<>();
    }

    private EpubReader() { }

    /** Spine text only (source-compatible with existing callers). */
    public static String read(InputStream source) throws Exception {
        return readBook(source).text;
    }

    /**
     * Read package metadata ({@code dc:title} / {@code dc:creator}) and spine chapter text.
     * Metadata values have HTML/XML entities decoded; blank after trim → null.
     */
    public static Book readBook(InputStream source) throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>();
        long totalRetained = 0L;
        long totalStreamed = 0L;
        long retainedImages = 0L;
        try (ZipInputStream zip = new ZipInputStream(source)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                String name = normalize(entry.getName());
                long declared = entry.getSize();
                if (declared > 0) {
                    totalStreamed += declared;
                    if (totalStreamed > MAX_STREAM_BYTES) {
                        throw new IllegalArgumentException(TOO_LARGE_STREAM);
                    }
                }
                if (isImageName(name)) {
                    // Illustrations dominate illustrated EPUBs; keep only a small
                    // cover-candidate allowance so memory stays bounded by text.
                    // Sequential ZIP reads may report size -1 (data descriptor), so
                    // judge by actual bytes read, capped at the cover size.
                    if (declared > MAX_COVER_BYTES
                            || retainedImages + Math.max(declared, 0L) > MAX_RETAINED_IMAGE_BYTES) {
                        zip.closeEntry();
                        continue;
                    }
                    try {
                        long[] imageTotal = new long[] { 0L };
                        byte[] data = readBounded(zip, imageTotal, MAX_COVER_BYTES, MAX_COVER_BYTES);
                        if (retainedImages + data.length <= MAX_RETAINED_IMAGE_BYTES) {
                            retainedImages += data.length;
                            files.put(name, data);
                        }
                    } catch (IllegalArgumentException oversizedImage) {
                        // Image bigger than the cover allowance: skip, keep importing.
                    }
                    zip.closeEntry();
                    continue;
                }
                if (!isHtml(name) && !isXmlName(name)) {
                    // Fonts / css / js etc. are never needed for text extraction.
                    zip.closeEntry();
                    continue;
                }
                if (declared > MAX_BYTES) {
                    throw new IllegalArgumentException(TOO_LARGE);
                }
                long[] total = new long[] { totalRetained };
                byte[] data = readBounded(zip, total, MAX_BYTES, MAX_RETAINED_BYTES);
                totalRetained = total[0];
                files.put(name, data);
                zip.closeEntry();
            }
        }
        String container = decodeText(files.get("META-INF/container.xml"));
        String opfPath = findRootFile(container);
        if (opfPath == null || !files.containsKey(opfPath)) {
            for (String name : files.keySet()) {
                if (name.toLowerCase(Locale.ROOT).endsWith(".opf")) {
                    opfPath = name;
                    break;
                }
            }
        }
        String opfXml = opfPath == null ? "" : decodeText(files.get(opfPath));
        String[] meta = parsePackageMetadata(opfXml);
        List<String> chapters = opfPath == null
                ? new ArrayList<>()
                : spineFiles(opfXml, opfPath);
        if (chapters.isEmpty()) {
            for (String name : files.keySet()) {
                if (isHtml(name)) chapters.add(name);
            }
        }

        // Spine order; blocks separated by blank lines so paragraph/heading boundaries
        // survive the reader's hard-wrap unwrap. Outline from native TOC or headings.
        Map<String, TocEntry> tocByFile = new LinkedHashMap<>();
        for (TocEntry entry : parseToc(files, opfXml, opfPath)) {
            if (!tocByFile.containsKey(entry.href)) tocByFile.put(entry.href, entry);
        }
        StringBuilder result = new StringBuilder();
        List<OutlineEntry> outline = new ArrayList<>();
        for (String chapter : chapters) {
            byte[] data = files.get(normalize(chapter));
            if (data == null) continue;
            DocBlocks doc = extractDoc(decodeText(data));
            if (doc.lines.isEmpty()) continue;
            String joined = joinLines(doc.lines);
            TocEntry te = tocByFile.get(normalize(chapter));
            String title = null;
            int level = 1;
            int titleOffset = 0;
            String docText = joined;
            if (te != null) {
                title = te.title;
                level = te.level;
                if (!doc.lines.get(0).equals(title)) {
                    docText = title + "\n\n" + joined;
                }
            } else if (!doc.headingLines.isEmpty()) {
                int h = doc.headingLines.get(0);
                title = doc.lines.get(h);
                titleOffset = lineOffset(doc, h);
            }
            if (result.length() > 0) result.append("\n\n");
            int docStart = result.length();
            result.append(docText);
            if (title != null) {
                outline.add(new OutlineEntry(title, docStart + titleOffset, level));
                int prependShift = docText.length() - joined.length();
                for (int h : doc.headingLines) {
                    // Native TOC is authoritative: the doc's first heading is the same
                    // chapter under a different wording — do not double-list it.
                    if (te != null && h == doc.headingLines.get(0)) continue;
                    int start = docStart + prependShift + lineOffset(doc, h);
                    if (start == docStart + titleOffset) continue;
                    outline.add(new OutlineEntry(doc.lines.get(h), start, Math.min(level + 1, 2)));
                }
            }
        }
        String text = result.toString().trim();
        byte[] cover = extractCoverBytes(files, opfXml, opfPath);
        return new Book(meta[0], meta[1], text, cover, outline);
    }

    private static int lineOffset(DocBlocks doc, int lineIndex) {
        int offset = 0;
        for (int i = 0; i < lineIndex; i++) offset += doc.lines.get(i).length() + 2;
        return offset;
    }

    /**
     * Package-private for JVM tests: first non-blank dc:title / dc:creator from OPF XML.
     * Returns {@code {titleOrNull, authorOrNull}}; entities decoded, inner tags stripped.
     */
    static String[] parsePackageMetadata(String opf) {
        if (opf == null || opf.isEmpty()) return new String[] { null, null };
        String title = firstDcField(DC_TITLE, opf);
        String author = firstDcField(DC_CREATOR, opf);
        return new String[] { title, author };
    }

    /**
     * Resolve cover item href from OPF (EPUB3 {@code properties=cover-image} or EPUB2
     * {@code meta name=cover}). Package-private for JVM tests.
     */
    static String resolveCoverHref(String opf, String opfPath) {
        if (opf == null || opf.isEmpty() || opfPath == null) return null;
        Map<String, String> hrefById = new HashMap<>();
        String coverImageHref = null;
        Matcher items = ITEM_TAG.matcher(opf);
        while (items.find()) {
            Map<String, String> attr = attributes(items.group(1));
            String id = attr.get("id");
            String href = attr.get("href");
            if (id == null || href == null) continue;
            String resolved = resolve(opfPath, href);
            hrefById.put(id, resolved);
            String props = attr.get("properties");
            if (props != null && props.toLowerCase(Locale.ROOT).contains("cover-image")) {
                coverImageHref = resolved;
            }
        }
        if (coverImageHref != null) return coverImageHref;
        Matcher metas = META_TAG.matcher(opf);
        while (metas.find()) {
            Map<String, String> attr = attributes(metas.group(1));
            String name = attr.get("name");
            if (name == null || !"cover".equalsIgnoreCase(name.trim())) continue;
            String content = attr.get("content");
            if (content == null) continue;
            String href = hrefById.get(content.trim());
            if (href != null) return href;
        }
        return null;
    }

    /**
     * Load cover bytes from the package map, enforcing {@link #MAX_COVER_BYTES} and image magic.
     * Returns null when missing, oversized, or not a recognized image.
     */
    static byte[] extractCoverBytes(Map<String, byte[]> files, String opf, String opfPath) {
        if (files == null || files.isEmpty()) return null;
        String href = resolveCoverHref(opf, opfPath);
        if (href == null) return null;
        byte[] data = files.get(normalize(href));
        if (data == null || data.length == 0) return null;
        if (data.length > MAX_COVER_BYTES) return null;
        if (!looksLikeImage(data)) return null;
        return data;
    }

    /** JPEG / PNG / GIF / WebP magic-byte check (package-private for tests). */
    static boolean looksLikeImage(byte[] data) {
        if (data == null || data.length < 4) return false;
        // JPEG
        if ((data[0] & 0xff) == 0xff && (data[1] & 0xff) == 0xd8) return true;
        // PNG
        if (data[0] == (byte) 0x89 && data[1] == 0x50 && data[2] == 0x4e && data[3] == 0x47) return true;
        // GIF
        if (data[0] == 'G' && data[1] == 'I' && data[2] == 'F') return true;
        // WebP: RIFF....WEBP
        if (data.length >= 12
                && data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P') {
            return true;
        }
        return false;
    }

    private static String firstDcField(Pattern pattern, String opf) {
        Matcher m = pattern.matcher(opf);
        while (m.find()) {
            String raw = m.group(1);
            if (raw == null) continue;
            // Inner markup rare in DC fields; strip tags then entities.
            String cleaned = normalizeWhitespace(
                    decodeHtmlEntities(raw.replaceAll("(?s)<[^>]+>", "")));
            if (!cleaned.isEmpty()) return cleaned;
        }
        return null;
    }

    /**
     * Package-private for JVM tests: decode EPUB/XML/HTML bytes.
     * Order: UTF-8 BOM → UTF-32 LE/BE BOM (before UTF-16) → UTF-16 LE/BE BOM →
     * UTF-16 XML signature → XML encoding= → UTF-8.
     * UTF-32 uses guarded {@link Charset#forName} (minSdk 23 / host variance).
     */
    static String decodeText(byte[] data) {
        if (data == null || data.length == 0) return "";

        // UTF-8 BOM
        if (data.length >= 3
                && (data[0] & 0xff) == 0xef
                && (data[1] & 0xff) == 0xbb
                && (data[2] & 0xff) == 0xbf) {
            return new String(data, 3, data.length - 3, StandardCharsets.UTF_8);
        }
        // UTF-32LE BOM: FF FE 00 00 — must precede UTF-16LE (FF FE).
        if (data.length >= 4
                && (data[0] & 0xff) == 0xff
                && (data[1] & 0xff) == 0xfe
                && (data[2] & 0xff) == 0x00
                && (data[3] & 0xff) == 0x00) {
            Charset utf32le = charsetOrNull("UTF-32LE");
            if (utf32le != null) {
                return new String(data, 4, data.length - 4, utf32le);
            }
            // Unsupported: strip BOM; do not mis-decode as UTF-16LE.
            return new String(data, 4, data.length - 4, StandardCharsets.UTF_8);
        }
        // UTF-32BE BOM: 00 00 FE FF
        if (data.length >= 4
                && (data[0] & 0xff) == 0x00
                && (data[1] & 0xff) == 0x00
                && (data[2] & 0xff) == 0xfe
                && (data[3] & 0xff) == 0xff) {
            Charset utf32be = charsetOrNull("UTF-32BE");
            if (utf32be != null) {
                return new String(data, 4, data.length - 4, utf32be);
            }
            return new String(data, 4, data.length - 4, StandardCharsets.UTF_8);
        }
        // UTF-16LE BOM
        if (data.length >= 2 && (data[0] & 0xff) == 0xff && (data[1] & 0xff) == 0xfe) {
            return new String(data, 2, data.length - 2, StandardCharsets.UTF_16LE);
        }
        // UTF-16BE BOM
        if (data.length >= 2 && (data[0] & 0xff) == 0xfe && (data[1] & 0xff) == 0xff) {
            return new String(data, 2, data.length - 2, StandardCharsets.UTF_16BE);
        }
        // UTF-16LE without BOM: '<' 0 '?' 0 (common for <?xml …)
        if (data.length >= 4
                && data[0] == '<' && data[1] == 0
                && data[2] == '?' && data[3] == 0) {
            return new String(data, StandardCharsets.UTF_16LE);
        }
        // UTF-16BE without BOM: 0 '<' 0 '?'
        if (data.length >= 4
                && data[0] == 0 && data[1] == '<'
                && data[2] == 0 && data[3] == '?') {
            return new String(data, StandardCharsets.UTF_16BE);
        }

        String xmlEnc = detectXmlEncoding(data);
        if (xmlEnc != null) {
            try {
                Charset cs = Charset.forName(xmlEnc);
                return new String(data, cs);
            } catch (Exception ignored) {
                // fall through to UTF-8
            }
        }
        return new String(data, StandardCharsets.UTF_8);
    }

    /** Guarded charset lookup for optional encodings (UTF-32, exotic XML labels). */
    private static Charset charsetOrNull(String name) {
        try {
            return Charset.forName(name);
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * Package-private for JVM tests: block-aware plain text. Paragraphs and headings
     * become separate lines joined by blank lines so downstream paragraph/heading
     * detection keeps working. Entities decoded (NBSP → U+0020).
     */
    static String stripHtml(String html) {
        return joinLines(extractDoc(html).lines);
    }

    /** minSdk 23 safe join (String.join is API 26+). */
    private static String joinLines(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append("\n\n");
            sb.append(lines.get(i));
        }
        return sb.toString();
    }

    /**
     * Block-structure extraction: heading tags mark heading lines, block tags become
     * line boundaries, inline tags vanish, table cells become spaces.
     */
    private static DocBlocks extractDoc(String html) {
        DocBlocks doc = new DocBlocks();
        if (html == null || html.isEmpty()) return doc;
        String s = SCRIPT_REMOVE.matcher(html).replaceAll("");
        s = STYLE_REMOVE.matcher(s).replaceAll("");
        s = HEAD_REMOVE.matcher(s).replaceAll("");
        s = H_OPEN.matcher(s).replaceAll("\n" + HEADING_MARK);
        s = H_CLOSE.matcher(s).replaceAll(HEADING_MARK + "\n");
        s = BLOCK_TAG.matcher(s).replaceAll("\n");
        s = CELL_TAG.matcher(s).replaceAll(" ");
        s = ANY_TAG.matcher(s).replaceAll("");
        s = decodeHtmlEntities(s);
        for (String rawLine : s.split("\n")) {
            boolean heading = rawLine.indexOf(HEADING_MARK) >= 0;
            String line = rawLine.replace(HEADING_MARK, ' ')
                    .replaceAll("[ \\t]+", " ")
                    .trim();
            if (line.isEmpty()) continue;
            if (heading) doc.headingLines.add(doc.lines.size());
            doc.lines.add(line);
        }
        return doc;
    }

    /** Native TOC: EPUB3 nav first, EPUB2 NCX fallback. Package-private for tests. */
    static List<TocEntry> parseToc(Map<String, byte[]> files, String opf, String opfPath) {
        List<TocEntry> entries = new ArrayList<>();
        if (opf == null || opfPath == null) return entries;
        String navHref = null;
        String ncxHref = null;
        Matcher items = ITEM_TAG.matcher(opf);
        while (items.find()) {
            Map<String, String> attr = attributes(items.group(1));
            String href = attr.get("href");
            if (href == null) continue;
            String resolved = resolve(opfPath, href);
            String props = attr.get("properties");
            String media = attr.get("media-type");
            if (props != null && props.toLowerCase(Locale.ROOT).contains("nav")) navHref = resolved;
            if (media != null && media.toLowerCase(Locale.ROOT).contains("dtbncx")) ncxHref = resolved;
            if (ncxHref == null && href.toLowerCase(Locale.ROOT).endsWith(".ncx")) ncxHref = resolved;
        }
        if (navHref != null && files.containsKey(navHref)) {
            entries = parseNavToc(decodeText(files.get(navHref)), navHref);
        }
        if (entries.isEmpty() && ncxHref != null && files.containsKey(ncxHref)) {
            entries = parseNcxToc(decodeText(files.get(ncxHref)), ncxHref);
        }
        return entries;
    }

    private static List<TocEntry> parseNavToc(String xml, String navPath) {
        List<TocEntry> entries = new ArrayList<>();
        Matcher section = NAV_SECTION.matcher(xml == null ? "" : xml);
        if (!section.find()) return entries;
        Matcher token = NAV_TOKEN.matcher(section.group(1));
        int depth = 0;
        int liDepth = 0;
        boolean inLi = false;
        while (token.find()) {
            if (token.group(1) != null) {
                depth++;
            } else if (token.group(2) != null) {
                depth = Math.max(0, depth - 1);
            } else if (token.group(3) != null) {
                liDepth = Math.max(0, depth - 1);
                inLi = true;
            } else if (token.group(4) != null) {
                inLi = false;
            } else if (token.group(5) != null && inLi) {
                String href = attributes(token.group(5)).get("href");
                String title = cleanInline(token.group(6));
                if (href != null && !title.isEmpty()) {
                    entries.add(new TocEntry(resolve(navPath, href), title, Math.min(liDepth, 2)));
                }
            }
        }
        return entries;
    }

    private static List<TocEntry> parseNcxToc(String xml, String ncxPath) {
        List<TocEntry> entries = new ArrayList<>();
        Matcher token = NCX_TOKEN.matcher(xml == null ? "" : xml);
        java.util.ArrayDeque<String[]> stack = new java.util.ArrayDeque<>();
        while (token.find()) {
            String whole = token.group();
            if (whole.startsWith("</navPoint")) {
                String[] frame = stack.poll();
                if (frame != null && frame[0] != null && frame[1] != null && !frame[1].isEmpty()) {
                    entries.add(new TocEntry(frame[0], frame[1], Math.min(stack.size(), 2)));
                }
            } else if (whole.startsWith("<navPoint")) {
                stack.push(new String[] { null, null });
            } else if (token.group(1) != null) {
                String src = attributes(token.group(1)).get("src");
                String[] top = stack.peek();
                if (src != null && top != null) top[0] = resolve(ncxPath, src);
            } else if (token.group(2) != null) {
                String[] top = stack.peek();
                if (top != null && top[1] == null) top[1] = cleanInline(token.group(2));
            }
        }
        return entries;
    }

    private static String cleanInline(String raw) {
        return normalizeWhitespace(decodeHtmlEntities(ANY_TAG.matcher(raw == null ? "" : raw).replaceAll("")));
    }

    /** Package-private for JVM tests: named / decimal / hex entities. */
    static String decodeHtmlEntities(String value) {
        if (value == null || value.indexOf('&') < 0) return value == null ? "" : value;
        Matcher matcher = ENTITY_PATTERN.matcher(value);
        StringBuffer out = new StringBuffer();
        while (matcher.find()) {
            String body = matcher.group(1);
            String replacement;
            if (body.regionMatches(true, 0, "#x", 0, 2)) {
                replacement = codePointToString(parseIntSafe(body.substring(2), 16));
            } else if (body.startsWith("#")) {
                replacement = codePointToString(parseIntSafe(body.substring(1), 10));
            } else {
                String named = NAMED_ENTITIES.get(body.toLowerCase(Locale.ROOT));
                replacement = named != null ? named : matcher.group();
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    /** Package-private for JVM tests: spine XHTML/HTML paths in reading order. */
    static List<String> spineFiles(String opf, String opfPath) {
        Map<String, String> manifest = new HashMap<>();
        Map<String, String> mediaTypes = new HashMap<>();
        Matcher items = ITEM_TAG.matcher(opf == null ? "" : opf);
        while (items.find()) {
            Map<String, String> attr = attributes(items.group(1));
            String id = attr.get("id");
            String href = attr.get("href");
            if (id != null && href != null) {
                String resolved = resolve(opfPath, href);
                manifest.put(id, resolved);
                String media = attr.get("media-type");
                if (media != null) mediaTypes.put(id, media);
            }
        }
        List<String> result = new ArrayList<>();
        Matcher refs = ITEMREF_TAG.matcher(opf == null ? "" : opf);
        while (refs.find()) {
            String idref = attributes(refs.group(1)).get("idref");
            String file = idref == null ? null : manifest.get(idref);
            if (file == null) continue;
            String media = mediaTypes.get(idref);
            if (isHtml(file) || isHtmlMediaType(media)) {
                result.add(file);
            }
        }
        return result;
    }

    private static String findRootFile(String container) {
        Matcher roots = ROOTFILE_TAG.matcher(container == null ? "" : container);
        if (!roots.find()) return null;
        String path = attributes(roots.group(1)).get("full-path");
        return path == null ? null : normalize(path);
    }

    private static Map<String, String> attributes(String input) {
        Map<String, String> values = new HashMap<>();
        Matcher matcher = ATTR_PATTERN.matcher(input == null ? "" : input);
        while (matcher.find()) {
            values.put(matcher.group(1).toLowerCase(Locale.ROOT), matcher.group(3));
        }
        return values;
    }

    private static String resolve(String base, String href) {
        int slash = base.lastIndexOf('/');
        return normalize((slash < 0 ? "" : base.substring(0, slash + 1)) + href.replaceFirst("#.*$", ""));
    }

    private static String normalize(String path) {
        StringBuilder output = new StringBuilder();
        for (String part : path.replace('\\', '/').split("/")) {
            if (part.isEmpty() || ".".equals(part)) continue;
            if ("..".equals(part)) {
                int slash = output.lastIndexOf("/");
                output.setLength(Math.max(0, slash));
            } else {
                if (output.length() > 0) output.append('/');
                output.append(part);
            }
        }
        return output.toString();
    }

    private static boolean isHtml(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".xhtml") || lower.endsWith(".html") || lower.endsWith(".htm");
    }

    private static boolean isHtmlMediaType(String mediaType) {
        if (mediaType == null) return false;
        String m = mediaType.toLowerCase(Locale.ROOT);
        return m.contains("html") || m.contains("xhtml");
    }

    private static String detectXmlEncoding(byte[] data) {
        int n = Math.min(data.length, 512);
        // ASCII-compatible view of the prolog (UTF-8 / Latin-1 encodings).
        String head = new String(data, 0, n, StandardCharsets.ISO_8859_1);
        Matcher m = XML_ENCODING.matcher(head);
        if (!m.find()) return null;
        String enc = m.group(1).trim();
        return enc.isEmpty() ? null : enc;
    }

    private static String normalizeWhitespace(String value) {
        return value
                .replaceAll("[ \\t]*\\n[ \\t]*", "\n")
                .replaceAll("\\n{2,}", "\n")
                .trim();
    }

    private static String codePointToString(int code) {
        if (code < 0 || code > 0x10FFFF || (code >= 0xD800 && code <= 0xDFFF)) return "";
        // NBSP and related spaces → U+0020 for plain-text reading.
        if (code == 0xA0 || code == 0x2002 || code == 0x2003 || code == 0x2009
                || code == 0x202F || code == 0xFEFF) {
            return " ";
        }
        if (code <= 0xFFFF) return String.valueOf((char) code);
        return new String(Character.toChars(code));
    }

    private static int parseIntSafe(String s, int radix) {
        try {
            return Integer.parseInt(s, radix);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static Map<String, String> namedEntities() {
        Map<String, String> m = new HashMap<>();
        m.put("nbsp", " ");
        m.put("ensp", " ");
        m.put("emsp", " ");
        m.put("thinsp", " ");
        m.put("amp", "&");
        m.put("lt", "<");
        m.put("gt", ">");
        m.put("quot", "\"");
        m.put("apos", "'");
        m.put("mdash", "—");
        m.put("ndash", "–");
        m.put("hellip", "…");
        m.put("ldquo", "“");
        m.put("rdquo", "”");
        m.put("lsquo", "‘");
        m.put("rsquo", "’");
        return m;
    }

    /**
     * Read a ZIP entry body with a 32 MiB per-entry and running total cap.
     * {@code totalUncompressed[0]} is updated with bytes read. Package-private for JVM tests.
     */
    static byte[] readAllBounded(InputStream input, long[] totalUncompressed) throws Exception {
        return readBounded(input, totalUncompressed, MAX_BYTES, MAX_BYTES);
    }

    /**
     * Read a ZIP entry body with explicit per-entry and running-total caps.
     * {@code total[0]} is updated with bytes read. Package-private for JVM tests.
     */
    static byte[] readBounded(InputStream input, long[] total, long entryCap, long totalCap) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        long entryBytes = 0L;
        while ((n = input.read(buffer)) != -1) {
            entryBytes += n;
            if (entryBytes > entryCap) {
                throw new IllegalArgumentException(TOO_LARGE);
            }
            long newTotal = total[0] + n;
            if (newTotal > totalCap) {
                throw new IllegalArgumentException(totalCap <= MAX_BYTES ? TOO_LARGE : TOO_LARGE_RETAINED);
            }
            total[0] = newTotal;
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    private static boolean isImageName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png")
                || lower.endsWith(".gif") || lower.endsWith(".webp") || lower.endsWith(".bmp")
                || lower.endsWith(".svg");
    }

    private static boolean isXmlName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".xml") || lower.endsWith(".opf") || lower.endsWith(".ncx");
    }
}
