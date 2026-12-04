package com.logininc.ereader.util;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.logininc.ereader.model.Chapter;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.jsoup.select.Elements;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Streaming, low-memory EPUB 2 (OPF + NCX) and EPUB 3 (Nav) parser backed by JDK {@link ZipInputStream}
 * and {@link org.jsoup.Jsoup}. Extracts chapter hierarchy, prose text, inline illustrations, and
 * clickable internal chapter links without truncating chapters on top-of-file anchor fragments.
 */
public final class FastEpubParser {

    public interface ImageSink {
        @Nullable
        String saveImage(@NonNull String normalizedZipPath, @NonNull InputStream stream) throws IOException;
    }

    public static final class ParsedEpub {
        @NonNull
        public final String title;
        @NonNull
        public final String author;
        @Nullable
        public final byte[] coverBytes;
        @Nullable
        public final String coverImageKey;
        @NonNull
        public final List<Chapter> rootChapters;
        public final int extractedImageCount;

        public ParsedEpub(
                @NonNull String title,
                @NonNull String author,
                @Nullable byte[] coverBytes,
                @Nullable String coverImageKey,
                @NonNull List<Chapter> rootChapters,
                int extractedImageCount
        ) {
            this.title = title;
            this.author = author;
            this.coverBytes = coverBytes;
            this.coverImageKey = coverImageKey;
            this.rootChapters = Collections.unmodifiableList(rootChapters);
            this.extractedImageCount = extractedImageCount;
        }
    }

    private static final int MAX_TEXT_ENTRY_BYTES = 8 * 1024 * 1024;
    private static final int MAX_IMAGE_ENTRY_BYTES = 24 * 1024 * 1024;
    private static final int MAX_COVER_MEMORY_BYTES = 4 * 1024 * 1024;
    private static final String MARK_PARA = "\uE000P\uE001";
    private static final String MARK_BR = "\uE000BR\uE001";
    private static final String MARK_IMG_START = "\uE000IS\uE001";
    private static final String MARK_IMG_END = "\uE000IE\uE001";
    private static final String MARK_LINK_START = "\uE000LS\uE001";
    private static final String MARK_LINK_END = "\uE000LE\uE001";

    private static final class ManifestItem {
        final String id;
        final String zipPath;
        final String mediaType;
        final String properties;

        ManifestItem(String id, String zipPath, String mediaType, String properties) {
            this.id = id;
            this.zipPath = zipPath;
            this.mediaType = mediaType;
            this.properties = properties;
        }
    }

    private static final class TocNode {
        final String title;
        final String zipHref;
        final String fragmentId;
        final List<TocNode> children = new ArrayList<>();

        TocNode(String title, String zipHref, String fragmentId) {
            this.title = title;
            this.zipHref = zipHref;
            this.fragmentId = fragmentId;
        }
    }

    private static final class OpfInfo {
        String opfPath = "";
        String title = "";
        String author = "";
        String coverMetaId = "";
        String navZipPath = "";
        String ncxZipPath = "";
        String coverImageZipPath = "";
        String guideTocZipPath = "";
        final Map<String, ManifestItem> idToItem = new LinkedHashMap<>();
        final List<String> spineHrefs = new ArrayList<>();
    }

    private static final class NonClosingBoundedInputStream extends FilterInputStream {
        private long remaining;

        NonClosingBoundedInputStream(@NonNull InputStream in, long maxBytes) {
            super(in);
            this.remaining = maxBytes;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0L) {
                return -1;
            }
            int b = in.read();
            if (b >= 0) {
                remaining--;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0L) {
                return -1;
            }
            int toRead = (int) Math.min(len, remaining);
            int read = in.read(b, off, toRead);
            if (read > 0) {
                remaining -= read;
            }
            return read;
        }

        @Override
        public void close() {
            // Intentionally keep underlying ZipInputStream open for subsequent ZIP entries.
        }
    }

    private FastEpubParser() {
    }

    @NonNull
    public static ParsedEpub parse(
            @NonNull InputStream epubInputStream,
            @Nullable ImageSink imageSink
    ) throws IOException {
        Map<String, String> textEntries = new LinkedHashMap<>();
        Map<String, String> lowerToPath = new HashMap<>();
        Map<String, String> savedImageKeys = new LinkedHashMap<>();
        Map<String, byte[]> coverCandidatesInRam = new HashMap<>();
        byte[] firstImageFallback = null;
        int extractedImages = 0;

        ZipInputStream zis = new ZipInputStream(new BufferedInputStream(epubInputStream, 64 * 1024));
        ZipEntry entry;
        while ((entry = zis.getNextEntry()) != null) {
            if (entry.isDirectory()) {
                continue;
            }
            String normPath = EbookContentBlockHelper.normalizeZipPath(entry.getName());
            if (normPath.isEmpty()) {
                continue;
            }
            lowerToPath.put(normPath.toLowerCase(Locale.ROOT), normPath);

            if (isTextOrMarkupEntry(normPath)) {
                String text = readTextEntry(new NonClosingBoundedInputStream(zis, MAX_TEXT_ENTRY_BYTES));
                textEntries.put(normPath, text);
            } else if (isImageEntry(normPath)) {
                if (imageSink != null) {
                    String savedKey = imageSink.saveImage(
                            normPath,
                            new NonClosingBoundedInputStream(zis, MAX_IMAGE_ENTRY_BYTES)
                    );
                    if (savedKey != null && !savedKey.isEmpty()) {
                        savedImageKeys.put(normPath, savedKey);
                        extractedImages++;
                    }
                } else {
                    savedImageKeys.put(normPath, normPath);
                    extractedImages++;
                    byte[] imgBytes = readBytesCapped(
                            new NonClosingBoundedInputStream(zis, MAX_COVER_MEMORY_BYTES),
                            MAX_COVER_MEMORY_BYTES
                    );
                    if (imgBytes != null && imgBytes.length > 0) {
                        if (firstImageFallback == null) {
                            firstImageFallback = imgBytes;
                        }
                        if (normPath.toLowerCase(Locale.ROOT).contains("cover")) {
                            coverCandidatesInRam.put(normPath, imgBytes);
                        }
                    }
                }
            }
        }

        OpfInfo opf = parseOpf(textEntries, lowerToPath);
        resolveCoverImage(opf, textEntries, lowerToPath, savedImageKeys);

        List<TocNode> tocTree = buildTocTree(opf, textEntries, lowerToPath);
        Map<String, Integer> leafRefCounts = new HashMap<>();
        Map<String, Set<String>> leafFragmentsByHref = new HashMap<>();
        collectLeafRefs(tocTree, leafRefCounts, leafFragmentsByHref);

        int[] indexCounter = {1};
        List<Chapter> rootChapters = convertTocNodes(
                tocTree,
                0,
                indexCounter,
                textEntries,
                lowerToPath,
                savedImageKeys,
                leafRefCounts,
                leafFragmentsByHref
        );

        String resolvedCoverZip = canonicalPath(lowerToPath, opf.coverImageZipPath);
        String coverImageKey = resolvedCoverZip != null ? savedImageKeys.get(resolvedCoverZip) : null;
        byte[] coverBytes = null;
        if (imageSink == null) {
            if (resolvedCoverZip != null) {
                coverBytes = coverCandidatesInRam.get(resolvedCoverZip);
            }
            if (coverBytes == null && !coverCandidatesInRam.isEmpty()) {
                coverBytes = coverCandidatesInRam.values().iterator().next();
            }
            if (coverBytes == null) {
                coverBytes = firstImageFallback;
            }
        }

        return new ParsedEpub(
                opf.title,
                opf.author,
                coverBytes,
                coverImageKey,
                rootChapters,
                extractedImages
        );
    }

    @NonNull
    public static String extractRichChapterContent(
            @Nullable String rawHtml,
            @Nullable String fragmentId,
            @Nullable Set<String> stopFragments,
            @NonNull String baseZipPath,
            @NonNull Map<String, String> lowerToPath,
            @NonNull Map<String, String> savedImageKeys,
            @NonNull Map<String, String> textEntries
    ) {
        if (rawHtml == null || rawHtml.trim().isEmpty()) {
            return "";
        }
        Document doc = Jsoup.parse(rawHtml);
        doc.select("script, style").remove();
        if (doc.body() == null) {
            return "";
        }

        String scopedHtml = extractScopedFragmentHtml(doc, fragmentId, stopFragments);
        Document workingDoc = scopedHtml != null ? Jsoup.parseBodyFragment(scopedHtml) : doc;
        Element workBody = workingDoc.body();
        if (workBody == null) {
            return "";
        }

        // Replace SVG wrapped images first (e.g., CoverPage SVG cover wrappers)
        for (Element svg : workBody.select("svg")) {
            Element svgImage = svg.selectFirst("image");
            if (svgImage == null) {
                continue;
            }
            String src = svgImage.hasAttr("xlink:href") ? svgImage.attr("xlink:href") : svgImage.attr("href");
            String imageKey = resolveSavedImageKey(baseZipPath, src, lowerToPath, savedImageKeys);
            if (imageKey != null) {
                Element marker = workingDoc.createElement("p");
                marker.text(MARK_IMG_START + imageKey + MARK_IMG_END);
                svg.replaceWith(marker);
            }
        }

        // Replace inline/standalone <img> elements with persistent image tokens
        for (Element img : workBody.select("img")) {
            String src = img.attr("src");
            if (src.trim().isEmpty() && img.hasAttr("xlink:href")) {
                src = img.attr("xlink:href");
            }
            String imageKey = resolveSavedImageKey(baseZipPath, src, lowerToPath, savedImageKeys);
            if (imageKey != null) {
                Element marker = workingDoc.createElement("p");
                marker.text(MARK_IMG_START + imageKey + MARK_IMG_END);
                img.replaceWith(marker);
            }
        }

        // Convert standalone internal navigation links (e.g., HTML TOC entries) into clickable link tokens
        for (Element block : workBody.select("p, li, div")) {
            if (!block.select("p, li, div").isEmpty() && block.select("p, li, div").size() > 1) {
                continue;
            }
            Elements links = block.select("a[href]");
            if (links.size() != 1) {
                continue;
            }
            Element link = links.first();
            String hrefAttr = link != null ? link.attr("href").trim() : "";
            String linkText = link != null ? link.text().trim() : "";
            String blockText = block.text().trim();
            if (linkText.isEmpty() || !blockText.equals(linkText)) {
                continue;
            }
            String resolvedTarget = resolveInternalHtmlHref(baseZipPath, hrefAttr, lowerToPath, textEntries);
            if (resolvedTarget != null) {
                String safeLabel = linkText.replace('|', '/').replace("]]", ")");
                block.text(MARK_LINK_START + resolvedTarget + "|" + safeLabel + MARK_LINK_END);
            }
        }

        workBody.select("br").append(MARK_BR);
        workBody.select("p, h1, h2, h3, h4, h5, h6, li, blockquote, div, tr").prepend(MARK_PARA);

        String extracted = workBody.text()
                .replace(MARK_IMG_START, "\n\n" + EbookContentBlockHelper.IMG_PREFIX)
                .replace(MARK_IMG_END, EbookContentBlockHelper.TOKEN_SUFFIX + "\n\n")
                .replace(MARK_LINK_START, "\n\n" + EbookContentBlockHelper.LINK_PREFIX)
                .replace(MARK_LINK_END, EbookContentBlockHelper.TOKEN_SUFFIX + "\n\n")
                .replace(MARK_PARA, "\n\n")
                .replace(MARK_BR, "\n");
        return collapseWhitespaceLines(extracted);
    }

    @Nullable
    public static String extractScopedFragmentHtml(
            @NonNull Document doc,
            @Nullable String fragmentId,
            @Nullable Set<String> stopFragments
    ) {
        if (fragmentId == null || fragmentId.trim().isEmpty()) {
            return null;
        }
        String targetId = fragmentId.trim();
        Element target = findElementByIdOrName(doc, targetId);
        if (target == null) {
            return null;
        }

        String tag = target.tagName().toLowerCase(Locale.ROOT);
        if (("section".equals(tag) || "article".equals(tag) || "div".equals(tag))
                && target.select("p, h1, h2, h3, h4, h5, h6, div, section, article").size() > 1
                && !containsAnyStopFragment(target, targetId, stopFragments)) {
            return target.outerHtml();
        }

        Element cursor = target;
        if (("a".equals(tag) || "span".equals(tag)) && cursor.parent() != null) {
            String parentTag = cursor.parent().tagName().toLowerCase(Locale.ROOT);
            if (parentTag.matches("h[1-6]|p")) {
                cursor = cursor.parent();
            }
        }

        StringBuilder sb = new StringBuilder(cursor.outerHtml());
        Element sibling = cursor.nextElementSibling();
        String cursorTag = cursor.tagName().toLowerCase(Locale.ROOT);
        boolean startedOnHeading = cursorTag.matches("h[1-6]");

        while (sibling != null) {
            if (containsAnyStopFragment(sibling, targetId, stopFragments)) {
                break;
            }
            String sibTag = sibling.tagName().toLowerCase(Locale.ROOT);
            if ((stopFragments == null || stopFragments.isEmpty())
                    && !sibling.id().isEmpty()
                    && sibTag.matches("h[1-6]|section|div|article")) {
                break;
            }
            if ((stopFragments == null || stopFragments.isEmpty())
                    && startedOnHeading
                    && sibTag.matches("h[1-6]")
                    && sibTag.charAt(1) <= cursorTag.charAt(1)) {
                break;
            }
            sb.append(sibling.outerHtml());
            sibling = sibling.nextElementSibling();
        }
        return sb.toString();
    }

    private static boolean containsAnyStopFragment(
            @NonNull Element el,
            @NonNull String ownId,
            @Nullable Set<String> stopFragments
    ) {
        if (stopFragments == null || stopFragments.isEmpty()) {
            return false;
        }
        String elId = el.id();
        if (!elId.isEmpty() && !elId.equals(ownId) && stopFragments.contains(elId)) {
            return true;
        }
        for (Element desc : el.select("[id]")) {
            String id = desc.id();
            if (!id.isEmpty() && !id.equals(ownId) && stopFragments.contains(id)) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    private static Element findElementByIdOrName(@NonNull Document doc, @NonNull String id) {
        Element byId = doc.getElementById(id);
        if (byId != null) {
            return byId;
        }
        for (Element el : doc.select("[name]")) {
            if (id.equals(el.attr("name"))) {
                return el;
            }
        }
        return null;
    }

    @NonNull
    private static OpfInfo parseOpf(
            @NonNull Map<String, String> textEntries,
            @NonNull Map<String, String> lowerToPath
    ) {
        OpfInfo info = new OpfInfo();
        String opfPath = locateOpfPath(textEntries, lowerToPath);
        info.opfPath = opfPath;
        if (opfPath.isEmpty()) {
            return info;
        }
        String opfXml = textEntries.get(opfPath);
        if (opfXml == null || opfXml.isEmpty()) {
            return info;
        }

        Document opfDoc = Jsoup.parse(opfXml, "", Parser.xmlParser());
        Element metadata = findFirstByLocalName(opfDoc, "metadata");
        if (metadata != null) {
            List<String> authors = new ArrayList<>();
            for (Element child : metadata.children()) {
                String local = localName(child);
                if ("title".equals(local) && info.title.isEmpty()) {
                    info.title = child.text().trim();
                } else if ("creator".equals(local)) {
                    String a = child.text().trim();
                    if (!a.isEmpty()) {
                        authors.add(a);
                    }
                } else if ("meta".equals(local) && "cover".equalsIgnoreCase(child.attr("name").trim())) {
                    info.coverMetaId = child.attr("content").trim();
                }
            }
            info.author = String.join(", ", authors);
        }

        Element manifest = findFirstByLocalName(opfDoc, "manifest");
        if (manifest != null) {
            for (Element item : manifest.children()) {
                if (!"item".equals(localName(item))) {
                    continue;
                }
                String id = item.attr("id").trim();
                String href = item.attr("href").trim();
                String mediaType = item.attr("media-type").trim().toLowerCase(Locale.ROOT);
                String props = item.attr("properties").trim().toLowerCase(Locale.ROOT);
                String normZip = canonicalOrNormalized(
                        lowerToPath,
                        EbookContentBlockHelper.resolveRelativePath(opfPath, href)
                );
                ManifestItem mi = new ManifestItem(id, normZip, mediaType, props);
                if (!id.isEmpty()) {
                    info.idToItem.put(id, mi);
                }
                if (hasToken(props, "nav")) {
                    info.navZipPath = normZip;
                }
                if ("application/x-dtbncx+xml".equals(mediaType) && info.ncxZipPath.isEmpty()) {
                    info.ncxZipPath = normZip;
                }
            }
        }

        Element spine = findFirstByLocalName(opfDoc, "spine");
        if (spine != null) {
            String tocId = spine.attr("toc").trim();
            if (!tocId.isEmpty() && info.idToItem.containsKey(tocId)) {
                info.ncxZipPath = info.idToItem.get(tocId).zipPath;
            }
            for (Element itemref : spine.children()) {
                if (!"itemref".equals(localName(itemref))) {
                    continue;
                }
                String idref = itemref.attr("idref").trim();
                ManifestItem mi = info.idToItem.get(idref);
                if (mi != null && !mi.zipPath.isEmpty()) {
                    info.spineHrefs.add(mi.zipPath);
                }
            }
        }

        Element guide = findFirstByLocalName(opfDoc, "guide");
        if (guide != null) {
            for (Element ref : guide.children()) {
                if (!"reference".equals(localName(ref))) {
                    continue;
                }
                String type = ref.attr("type").trim().toLowerCase(Locale.ROOT);
                String href = stripFragment(ref.attr("href").trim());
                String resolved = canonicalOrNormalized(
                        lowerToPath,
                        EbookContentBlockHelper.resolveRelativePath(opfPath, href)
                );
                if ("toc".equals(type) && info.guideTocZipPath.isEmpty()) {
                    info.guideTocZipPath = resolved;
                } else if ("cover".equals(type) && info.coverImageZipPath.isEmpty()) {
                    info.coverImageZipPath = resolved;
                }
            }
        }
        return info;
    }

    private static void resolveCoverImage(
            @NonNull OpfInfo opf,
            @NonNull Map<String, String> textEntries,
            @NonNull Map<String, String> lowerToPath,
            @NonNull Map<String, String> savedImageKeys
    ) {
        // 1. EPUB 3 cover-image manifest property
        for (ManifestItem mi : opf.idToItem.values()) {
            if (hasToken(mi.properties, "cover-image") && savedImageKeys.containsKey(mi.zipPath)) {
                opf.coverImageZipPath = mi.zipPath;
                return;
            }
        }
        // 2. EPUB 2 <meta name="cover" content="...">
        if (!opf.coverMetaId.isEmpty()) {
            ManifestItem metaItem = opf.idToItem.get(opf.coverMetaId);
            if (metaItem != null) {
                if (savedImageKeys.containsKey(metaItem.zipPath)) {
                    opf.coverImageZipPath = metaItem.zipPath;
                    return;
                }
                String inner = extractFirstImageZipPath(textEntries, lowerToPath, savedImageKeys, metaItem.zipPath);
                if (inner != null) {
                    opf.coverImageZipPath = inner;
                    return;
                }
            }
        }
        // 3. Guide cover reference (could be an image OR CoverPage.html containing <svg><image/></svg> or <img>)
        if (!opf.coverImageZipPath.isEmpty()) {
            if (savedImageKeys.containsKey(opf.coverImageZipPath)) {
                return;
            }
            String inner = extractFirstImageZipPath(textEntries, lowerToPath, savedImageKeys, opf.coverImageZipPath);
            if (inner != null) {
                opf.coverImageZipPath = inner;
                return;
            }
            opf.coverImageZipPath = "";
        }
        // 4. Heuristic image item named cover
        for (ManifestItem mi : opf.idToItem.values()) {
            if (savedImageKeys.containsKey(mi.zipPath)
                    && (mi.id.toLowerCase(Locale.ROOT).contains("cover")
                    || mi.zipPath.toLowerCase(Locale.ROOT).contains("cover"))) {
                opf.coverImageZipPath = mi.zipPath;
                return;
            }
        }
        // 5. Fallback: cover image inside first spine item
        if (!opf.spineHrefs.isEmpty()) {
            String inner = extractFirstImageZipPath(textEntries, lowerToPath, savedImageKeys, opf.spineHrefs.get(0));
            if (inner != null) {
                opf.coverImageZipPath = inner;
            }
        }
    }

    @Nullable
    private static String extractFirstImageZipPath(
            @NonNull Map<String, String> textEntries,
            @NonNull Map<String, String> lowerToPath,
            @NonNull Map<String, String> savedImageKeys,
            @Nullable String htmlZipPath
    ) {
        if (htmlZipPath == null || htmlZipPath.isEmpty()) {
            return null;
        }
        String rawHtml = textEntries.get(htmlZipPath);
        if (rawHtml == null || rawHtml.isEmpty()) {
            return null;
        }
        Document doc = Jsoup.parse(rawHtml);
        for (Element img : doc.select("img[src]")) {
            String resolved = resolveSavedImageZipPath(htmlZipPath, img.attr("src"), lowerToPath, savedImageKeys);
            if (resolved != null) {
                return resolved;
            }
        }
        for (Element svgImg : doc.select("image")) {
            String src = svgImg.hasAttr("xlink:href") ? svgImg.attr("xlink:href") : svgImg.attr("href");
            String resolved = resolveSavedImageZipPath(htmlZipPath, src, lowerToPath, savedImageKeys);
            if (resolved != null) {
                return resolved;
            }
        }
        return null;
    }

    @NonNull
    private static List<TocNode> buildTocTree(
            @NonNull OpfInfo opf,
            @NonNull Map<String, String> textEntries,
            @NonNull Map<String, String> lowerToPath
    ) {
        // Priority 1: EPUB 3 Nav
        String navPath = opf.navZipPath;
        if (navPath.isEmpty()) {
            navPath = findImplicitNavPath(textEntries);
        }
        if (!navPath.isEmpty() && textEntries.containsKey(navPath)) {
            List<TocNode> navNodes = parseNavDocument(textEntries.get(navPath), navPath, lowerToPath);
            if (!navNodes.isEmpty()) {
                return navNodes;
            }
        }

        // Priority 2: EPUB 2 NCX
        String ncxPath = opf.ncxZipPath;
        if (ncxPath.isEmpty()) {
            for (String p : textEntries.keySet()) {
                if (p.toLowerCase(Locale.ROOT).endsWith(".ncx")) {
                    ncxPath = p;
                    break;
                }
            }
        }
        if (!ncxPath.isEmpty() && textEntries.containsKey(ncxPath)) {
            List<TocNode> ncxNodes = parseNcxDocument(textEntries.get(ncxPath), ncxPath, lowerToPath);
            if (!ncxNodes.isEmpty()) {
                return ncxNodes;
            }
        }

        // Priority 3: Guide TOC HTML
        if (!opf.guideTocZipPath.isEmpty() && textEntries.containsKey(opf.guideTocZipPath)) {
            List<TocNode> htmlToc = parseGuideTocHtml(
                    textEntries.get(opf.guideTocZipPath),
                    opf.guideTocZipPath,
                    lowerToPath,
                    textEntries
            );
            if (!htmlToc.isEmpty()) {
                return htmlToc;
            }
        }

        // Priority 4: OPF Spine fallback
        List<TocNode> spineNodes = new ArrayList<>();
        for (int i = 0; i < opf.spineHrefs.size(); i++) {
            String href = opf.spineHrefs.get(i);
            String html = textEntries.get(href);
            String title = extractTitleFromHtml(html, "Chapter " + (i + 1));
            spineNodes.add(new TocNode(title, href, ""));
        }
        return spineNodes;
    }

    @NonNull
    private static List<TocNode> parseNavDocument(
            @NonNull String html,
            @NonNull String navPath,
            @NonNull Map<String, String> lowerToPath
    ) {
        Document doc = Jsoup.parse(html);
        Element targetNav = null;
        for (Element nav : doc.select("nav")) {
            if ("toc".equalsIgnoreCase(nav.attr("epub:type").trim())
                    || "doc-toc".equalsIgnoreCase(nav.attr("role").trim())) {
                targetNav = nav;
                break;
            }
        }
        if (targetNav == null) {
            targetNav = doc.selectFirst("nav");
        }
        Element rootOl = targetNav != null ? targetNav.selectFirst("ol") : null;
        if (rootOl == null) {
            return new ArrayList<>();
        }
        return parseNavOl(rootOl, navPath, lowerToPath);
    }

    @NonNull
    private static List<TocNode> parseNavOl(
            @NonNull Element ol,
            @NonNull String navPath,
            @NonNull Map<String, String> lowerToPath
    ) {
        List<TocNode> nodes = new ArrayList<>();
        for (Element child : ol.children()) {
            if (!"li".equalsIgnoreCase(child.tagName())) {
                continue;
            }
            Element link = child.selectFirst("> a, > span");
            String title = link != null ? link.text().trim() : "";
            String rawHref = (link != null && "a".equalsIgnoreCase(link.tagName())) ? link.attr("href").trim() : "";
            String[] split = splitHrefAndFragment(navPath, rawHref, lowerToPath);
            TocNode node = new TocNode(title, split[0], split[1]);

            Element nestedOl = child.selectFirst("> ol");
            if (nestedOl != null) {
                node.children.addAll(parseNavOl(nestedOl, navPath, lowerToPath));
            }
            nodes.add(node);
        }
        return nodes;
    }

    @NonNull
    private static List<TocNode> parseNcxDocument(
            @NonNull String xml,
            @NonNull String ncxPath,
            @NonNull Map<String, String> lowerToPath
    ) {
        Document doc = Jsoup.parse(xml, "", Parser.xmlParser());
        Element navMap = findFirstByLocalName(doc, "navMap");
        if (navMap == null) {
            return new ArrayList<>();
        }
        return parseNcxNavPoints(navMap, ncxPath, lowerToPath);
    }

    @NonNull
    private static List<TocNode> parseNcxNavPoints(
            @NonNull Element parent,
            @NonNull String ncxPath,
            @NonNull Map<String, String> lowerToPath
    ) {
        List<TocNode> nodes = new ArrayList<>();
        for (Element child : parent.children()) {
            if (!"navPoint".equalsIgnoreCase(localName(child))) {
                continue;
            }
            String title = "";
            String rawSrc = "";
            for (Element sub : child.children()) {
                String local = localName(sub);
                if ("navLabel".equalsIgnoreCase(local)) {
                    Element textEl = findFirstByLocalName(sub, "text");
                    if (textEl != null) {
                        title = textEl.text().trim();
                    }
                } else if ("content".equalsIgnoreCase(local)) {
                    rawSrc = sub.attr("src").trim();
                }
            }
            String[] split = splitHrefAndFragment(ncxPath, rawSrc, lowerToPath);
            TocNode node = new TocNode(title, split[0], split[1]);
            node.children.addAll(parseNcxNavPoints(child, ncxPath, lowerToPath));
            nodes.add(node);
        }
        return nodes;
    }

    @NonNull
    private static List<TocNode> parseGuideTocHtml(
            @NonNull String html,
            @NonNull String tocPath,
            @NonNull Map<String, String> lowerToPath,
            @NonNull Map<String, String> textEntries
    ) {
        List<TocNode> nodes = new ArrayList<>();
        Document doc = Jsoup.parse(html);
        for (Element link : doc.select("a[href]")) {
            String rawHref = link.attr("href").trim();
            String label = link.text().trim();
            if (rawHref.isEmpty() || label.isEmpty() || rawHref.contains("://") || rawHref.startsWith("mailto:")) {
                continue;
            }
            String[] split = splitHrefAndFragment(tocPath, rawHref, lowerToPath);
            if (!split[0].isEmpty() && textEntries.containsKey(split[0])) {
                nodes.add(new TocNode(label, split[0], split[1]));
            }
        }
        return nodes;
    }

    private static void collectLeafRefs(
            @NonNull List<TocNode> nodes,
            @NonNull Map<String, Integer> leafRefCounts,
            @NonNull Map<String, Set<String>> leafFragmentsByHref
    ) {
        for (TocNode node : nodes) {
            if (node.children.isEmpty()) {
                if (!node.zipHref.isEmpty()) {
                    leafRefCounts.put(node.zipHref, leafRefCounts.getOrDefault(node.zipHref, 0) + 1);
                    if (!node.fragmentId.isEmpty()) {
                        leafFragmentsByHref
                                .computeIfAbsent(node.zipHref, k -> new HashSet<>())
                                .add(node.fragmentId);
                    }
                }
            } else {
                collectLeafRefs(node.children, leafRefCounts, leafFragmentsByHref);
            }
        }
    }

    @NonNull
    private static List<Chapter> convertTocNodes(
            @NonNull List<TocNode> nodes,
            int level,
            @NonNull int[] indexCounter,
            @NonNull Map<String, String> textEntries,
            @NonNull Map<String, String> lowerToPath,
            @NonNull Map<String, String> savedImageKeys,
            @NonNull Map<String, Integer> leafRefCounts,
            @NonNull Map<String, Set<String>> leafFragmentsByHref
    ) {
        List<Chapter> result = new ArrayList<>(nodes.size());
        for (int i = 0; i < nodes.size(); i++) {
            TocNode toc = nodes.get(i);
            int chIndex = indexCounter[0]++;
            boolean hasChildren = !toc.children.isEmpty();
            String title = !toc.title.isEmpty() ? toc.title : ("Chapter " + chIndex);

            String rawHtml = "";
            String contentText = "";
            boolean soleRef = leafRefCounts.getOrDefault(toc.zipHref, 0) <= 1;
            String effectiveFragment = (soleRef || toc.fragmentId.isEmpty()) ? "" : toc.fragmentId;

            if (!hasChildren && !toc.zipHref.isEmpty()) {
                rawHtml = textEntries.getOrDefault(toc.zipHref, "");
                Set<String> allFileFragments = leafFragmentsByHref.get(toc.zipHref);
                Set<String> stopFragments = null;
                if (allFileFragments != null && !effectiveFragment.isEmpty()) {
                    stopFragments = new HashSet<>(allFileFragments);
                    stopFragments.remove(effectiveFragment);
                }
                contentText = extractRichChapterContent(
                        rawHtml,
                        effectiveFragment,
                        stopFragments,
                        toc.zipHref,
                        lowerToPath,
                        savedImageKeys,
                        textEntries
                );
            }

            Chapter chapter = new Chapter(
                    0, 0, 0, chIndex, level, i,
                    title, "", toc.zipHref, effectiveFragment, "",
                    contentText, "", 0L, 0L, 0, false
            );

            if (hasChildren) {
                for (Chapter child : convertTocNodes(
                        toc.children,
                        level + 1,
                        indexCounter,
                        textEntries,
                        lowerToPath,
                        savedImageKeys,
                        leafRefCounts,
                        leafFragmentsByHref
                )) {
                    chapter.addChild(child);
                }
            } else if (effectiveFragment.isEmpty() && !rawHtml.isEmpty()) {
                EpubImporter.attachSectionsAndClearContainerText(
                        chapter,
                        rawHtml,
                        toc.zipHref,
                        level,
                        indexCounter,
                        lowerToPath,
                        savedImageKeys,
                        textEntries
                );
            }
            result.add(chapter);
        }
        return result;
    }

    @NonNull
    private static String locateOpfPath(
            @NonNull Map<String, String> textEntries,
            @NonNull Map<String, String> lowerToPath
    ) {
        String containerPath = canonicalPath(lowerToPath, "META-INF/container.xml");
        if (containerPath != null) {
            String xml = textEntries.get(containerPath);
            if (xml != null && !xml.isEmpty()) {
                Document doc = Jsoup.parse(xml, "", Parser.xmlParser());
                Element rootfile = doc.selectFirst("rootfile[full-path]");
                if (rootfile != null) {
                    String resolved = canonicalPath(
                            lowerToPath,
                            EbookContentBlockHelper.normalizeZipPath(rootfile.attr("full-path"))
                    );
                    if (resolved != null) {
                        return resolved;
                    }
                }
            }
        }
        for (String path : textEntries.keySet()) {
            if (path.toLowerCase(Locale.ROOT).endsWith(".opf")) {
                return path;
            }
        }
        return "";
    }

    @NonNull
    private static String findImplicitNavPath(@NonNull Map<String, String> textEntries) {
        for (Map.Entry<String, String> e : textEntries.entrySet()) {
            String lower = e.getKey().toLowerCase(Locale.ROOT);
            if (!lower.endsWith(".xhtml") && !lower.endsWith(".html")) {
                continue;
            }
            String html = e.getValue();
            if (html.contains("epub:type=\"toc\"")
                    || html.contains("epub:type='toc'")
                    || html.contains("role=\"doc-toc\"")) {
                return e.getKey();
            }
        }
        return "";
    }

    @NonNull
    private static String[] splitHrefAndFragment(
            @NonNull String baseFilePath,
            @Nullable String rawHref,
            @NonNull Map<String, String> lowerToPath
    ) {
        if (rawHref == null || rawHref.trim().isEmpty()) {
            return new String[]{"", ""};
        }
        String trimmed = rawHref.trim();
        int hash = trimmed.indexOf('#');
        String relFile = hash >= 0 ? trimmed.substring(0, hash) : trimmed;
        String fragment = hash >= 0 ? trimmed.substring(hash + 1).trim() : "";
        String resolved = relFile.isEmpty()
                ? canonicalOrNormalized(lowerToPath, baseFilePath)
                : canonicalOrNormalized(lowerToPath, EbookContentBlockHelper.resolveRelativePath(baseFilePath, relFile));
        return new String[]{resolved, fragment};
    }

    @Nullable
    private static String resolveSavedImageKey(
            @NonNull String baseZipPath,
            @Nullable String rawSrc,
            @NonNull Map<String, String> lowerToPath,
            @NonNull Map<String, String> savedImageKeys
    ) {
        String zipPath = resolveSavedImageZipPath(baseZipPath, rawSrc, lowerToPath, savedImageKeys);
        return zipPath != null ? savedImageKeys.get(zipPath) : null;
    }

    @Nullable
    private static String resolveSavedImageZipPath(
            @NonNull String baseZipPath,
            @Nullable String rawSrc,
            @NonNull Map<String, String> lowerToPath,
            @NonNull Map<String, String> savedImageKeys
    ) {
        if (rawSrc == null || rawSrc.trim().isEmpty()) {
            return null;
        }
        String src = stripFragment(rawSrc.trim());
        if (src.isEmpty() || src.contains("://") || src.startsWith("data:")) {
            return null;
        }
        String resolved = canonicalOrNormalized(
                lowerToPath,
                EbookContentBlockHelper.resolveRelativePath(baseZipPath, src)
        );
        return savedImageKeys.containsKey(resolved) ? resolved : null;
    }

    @Nullable
    private static String resolveInternalHtmlHref(
            @NonNull String baseZipPath,
            @NonNull String hrefAttr,
            @NonNull Map<String, String> lowerToPath,
            @NonNull Map<String, String> textEntries
    ) {
        if (hrefAttr.isEmpty() || hrefAttr.contains("://") || hrefAttr.startsWith("mailto:") || hrefAttr.startsWith("tel:")) {
            return null;
        }
        String relFile = stripFragment(hrefAttr);
        if (relFile.isEmpty()) {
            return null;
        }
        String resolved = canonicalOrNormalized(
                lowerToPath,
                EbookContentBlockHelper.resolveRelativePath(baseZipPath, relFile)
        );
        if (textEntries.containsKey(resolved)) {
            return resolved;
        }
        return null;
    }

    @NonNull
    private static String extractTitleFromHtml(@Nullable String rawHtml, @NonNull String fallback) {
        if (rawHtml == null || rawHtml.isEmpty()) {
            return fallback;
        }
        Document doc = Jsoup.parse(rawHtml);
        String docTitle = doc.title().trim();
        if (!docTitle.isEmpty()) {
            return docTitle;
        }
        Element heading = doc.selectFirst("h1, h2, h3");
        if (heading != null && !heading.text().trim().isEmpty()) {
            return heading.text().trim();
        }
        return fallback;
    }

    @NonNull
    static String collapseWhitespaceLines(@NonNull String rawText) {
        String[] lines = rawText.split("\n");
        StringBuilder cleaned = new StringBuilder(rawText.length());
        int consecutiveEmpty = 0;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                consecutiveEmpty++;
                if (cleaned.length() > 0 && consecutiveEmpty == 1) {
                    cleaned.append("\n\n");
                }
            } else {
                if (cleaned.length() > 0 && consecutiveEmpty == 0) {
                    cleaned.append('\n');
                }
                cleaned.append(trimmed);
                consecutiveEmpty = 0;
            }
        }
        return cleaned.toString().trim();
    }

    private static boolean isTextOrMarkupEntry(@NonNull String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".xml")
                || lower.endsWith(".opf")
                || lower.endsWith(".ncx")
                || lower.endsWith(".xhtml")
                || lower.endsWith(".html")
                || lower.endsWith(".htm");
    }

    private static boolean isImageEntry(@NonNull String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".jpg")
                || lower.endsWith(".jpeg")
                || lower.endsWith(".png")
                || lower.endsWith(".webp")
                || lower.endsWith(".gif");
    }

    @NonNull
    private static String readTextEntry(@NonNull InputStream is) throws IOException {
        byte[] bytes = readBytesCapped(is, MAX_TEXT_ENTRY_BYTES);
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        Charset charset = detectXmlCharset(bytes);
        String text = new String(bytes, charset);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            return text.substring(1);
        }
        return text;
    }

    @NonNull
    private static Charset detectXmlCharset(@NonNull byte[] bytes) {
        int probeLen = Math.min(bytes.length, 256);
        String head = new String(bytes, 0, probeLen, StandardCharsets.US_ASCII).toLowerCase(Locale.ROOT);
        if (head.contains("encoding=\"iso-8859-1\"") || head.contains("encoding='iso-8859-1'")) {
            return StandardCharsets.ISO_8859_1;
        }
        return StandardCharsets.UTF_8;
    }

    @Nullable
    private static byte[] readBytesCapped(@NonNull InputStream is, int maxBytes) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        int total = 0;
        int read;
        while ((read = is.read(buf)) != -1) {
            int remaining = maxBytes - total;
            if (remaining <= 0) {
                break;
            }
            int write = Math.min(read, remaining);
            baos.write(buf, 0, write);
            total += write;
        }
        return baos.toByteArray();
    }

    @Nullable
    private static Element findFirstByLocalName(@NonNull Element root, @NonNull String targetLocalName) {
        for (Element el : root.getAllElements()) {
            if (el != root && targetLocalName.equalsIgnoreCase(localName(el))) {
                return el;
            }
        }
        return null;
    }

    @NonNull
    private static String localName(@NonNull Element el) {
        String tag = el.tagName();
        int colon = tag.indexOf(':');
        return colon >= 0 && colon + 1 < tag.length() ? tag.substring(colon + 1) : tag;
    }

    private static boolean hasToken(@NonNull String spaceSeparated, @NonNull String token) {
        if (spaceSeparated.isEmpty()) {
            return false;
        }
        for (String part : spaceSeparated.split("\\s+")) {
            if (token.equalsIgnoreCase(part)) {
                return true;
            }
        }
        return false;
    }

    @NonNull
    private static String stripFragment(@NonNull String raw) {
        int hash = raw.indexOf('#');
        return hash >= 0 ? raw.substring(0, hash).trim() : raw.trim();
    }

    @Nullable
    private static String canonicalPath(@NonNull Map<String, String> lowerToPath, @Nullable String path) {
        if (path == null || path.isEmpty()) {
            return null;
        }
        return lowerToPath.get(path.toLowerCase(Locale.ROOT));
    }

    @NonNull
    private static String canonicalOrNormalized(@NonNull Map<String, String> lowerToPath, @NonNull String norm) {
        String exact = canonicalPath(lowerToPath, norm);
        return exact != null ? exact : norm;
    }
}
