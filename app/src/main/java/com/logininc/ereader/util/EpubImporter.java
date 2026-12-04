package com.logininc.ereader.util;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.logininc.ereader.model.Book;
import com.logininc.ereader.model.Chapter;
import com.logininc.ereader.persistence.TitleDao;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import io.documentnode.epub4j.domain.Author;
import io.documentnode.epub4j.domain.Resource;
import io.documentnode.epub4j.domain.SpineReference;
import io.documentnode.epub4j.domain.TOCReference;

/**
 * Parses and imports EPUB books via {@link FastEpubParser} (supporting EPUB 2 NCX, EPUB 3 Nav,
 * SVG/inline illustrations, clickable TOC links, and nested HTML sections) into SQLite.
 */
public final class EpubImporter {

    public static final String EPUB_MEDIA_DIR = "epub_media";

    private static final String TAG = "EpubImporter";
    private static final int MAX_INLINE_IMAGE_DIM_PX = 1600;
    private static final int MAX_COVER_READ_BYTES = 8 * 1024 * 1024;
    private static final int STREAM_BUFFER_BYTES = 32 * 1024;

    private EpubImporter() {
    }

    @NonNull
    public static String computeMediaDirKey(@NonNull Uri uri) {
        byte[] bytes = uri.toString().getBytes(StandardCharsets.UTF_8);
        long hash = 0xcbf29ce484222325L;
        for (byte b : bytes) {
            hash ^= (b & 0xffL);
            hash *= 0x100000001b3L;
        }
        return String.format(Locale.ROOT, "%016x", hash);
    }

    @Nullable
    public static File resolveExtractedImageFile(@NonNull Context context, @Nullable String imageKey) {
        if (imageKey == null || imageKey.trim().isEmpty()) {
            return null;
        }
        try {
            File mediaRoot = new File(context.getFilesDir(), EPUB_MEDIA_DIR);
            File target = new File(mediaRoot, imageKey.trim());
            String rootCanonical = mediaRoot.getCanonicalPath();
            String targetCanonical = target.getCanonicalPath();
            if (targetCanonical.startsWith(rootCanonical + File.separator) && target.isFile()) {
                return target;
            }
        } catch (IOException | SecurityException ignored) {
        }
        return null;
    }

    public static void deleteExtractedMedia(@NonNull Context context, @Nullable Uri bookUri) {
        if (bookUri == null || Uri.EMPTY.equals(bookUri)) {
            return;
        }
        try {
            File mediaRoot = new File(context.getFilesDir(), EPUB_MEDIA_DIR);
            File targetDir = new File(mediaRoot, computeMediaDirKey(bookUri));
            if (targetDir.exists()) {
                deleteRecursively(targetDir);
            }
        } catch (SecurityException ignored) {
        }
    }

    @Nullable
    public static Book importEpub(
            @NonNull Context context,
            @NonNull Uri uri,
            @NonNull String displayName,
            @NonNull TitleDao titleDao
    ) {
        String mediaDirKey = computeMediaDirKey(uri);
        File mediaRoot = new File(context.getFilesDir(), EPUB_MEDIA_DIR);
        File bookMediaDir = new File(mediaRoot, mediaDirKey);
        AtomicInteger imageCounter = new AtomicInteger(0);

        try (InputStream is = context.getContentResolver().openInputStream(uri)) {
            if (is == null) {
                return null;
            }

            FastEpubParser.ParsedEpub parsed = FastEpubParser.parse(is, (normZipPath, imgStream) -> {
                if (!bookMediaDir.exists() && !bookMediaDir.mkdirs()) {
                    return null;
                }
                return saveInlineEpubImage(bookMediaDir, mediaDirKey, normZipPath, imgStream, imageCounter.incrementAndGet());
            });

            String titleText = parsed.title.trim().isEmpty()
                    ? FileScanner.stripExtension(displayName)
                    : parsed.title.trim();

            Uri coverUri = null;
            if (parsed.coverImageKey != null) {
                File coverFile = resolveExtractedImageFile(context, parsed.coverImageKey);
                if (coverFile != null) {
                    byte[] coverData = readFileCapped(coverFile, MAX_COVER_READ_BYTES);
                    if (coverData != null && coverData.length > 0) {
                        coverUri = FileScanner.saveCoverBytes(
                                context,
                                "epub_" + Math.abs(uri.toString().hashCode()),
                                coverData
                        );
                    }
                }
            }
            if (coverUri == null && parsed.coverBytes != null && parsed.coverBytes.length > 0) {
                coverUri = FileScanner.saveCoverBytes(
                        context,
                        "epub_" + Math.abs(uri.toString().hashCode()),
                        parsed.coverBytes
                );
            }

            List<Chapter> chapters = new ArrayList<>(parsed.rootChapters);
            if (chapters.isEmpty()) {
                chapters.add(new Chapter(
                        0, 0, 0, 1, 0, 0,
                        titleText, "", "", "", "",
                        "", "", 0L, 0L, 0, false
                ));
            }

            List<Chapter> flattened = Chapter.flattenTree(chapters);
            Book book = new Book(0, titleText, flattened.size(), uri);
            book.setAuthor(parsed.author);
            book.setCoverUri(coverUri);
            book.setTotalPages(estimateEpubTotalPages(chapters));
            book.setChapters(chapters);

            long savedId = titleDao.saveBookWithChapters(book);
            if (savedId == -1) {
                deleteExtractedMedia(context, uri);
                return null;
            }
            return book;
        } catch (Exception e) {
            Log.e(TAG, "Failed to import EPUB via FastEpubParser: " + uri, e);
            return fallbackImportViaEpub4j(context, uri, displayName, titleDao);
        }
    }

    @Nullable
    private static Book fallbackImportViaEpub4j(
            @NonNull Context context,
            @NonNull Uri uri,
            @NonNull String displayName,
            @NonNull TitleDao titleDao
    ) {
        try (InputStream is = context.getContentResolver().openInputStream(uri)) {
            if (is == null) {
                return null;
            }
            io.documentnode.epub4j.domain.Book epubBook = EbookParser.parse(is);
            String titleText = epubBook.getTitle();
            titleText = (titleText == null || titleText.trim().isEmpty())
                    ? FileScanner.stripExtension(displayName)
                    : titleText.trim();

            Uri coverUri = null;
            if (epubBook.getCoverImage() != null && epubBook.getCoverImage().getData() != null) {
                coverUri = FileScanner.saveCoverBytes(
                        context,
                        "epub_" + Math.abs(uri.toString().hashCode()),
                        epubBook.getCoverImage().getData()
                );
            }

            List<Chapter> chapters = buildEpubChapters(epubBook);
            if (chapters.isEmpty()) {
                chapters.add(new Chapter(
                        0, 0, 0, 1, 0, 0,
                        titleText, "", "", "", "",
                        "", "", 0L, 0L, 0, false
                ));
            }

            List<Chapter> flattened = Chapter.flattenTree(chapters);
            Book book = new Book(0, titleText, flattened.size(), uri);
            book.setAuthor(extractEpubAuthor(epubBook));
            book.setCoverUri(coverUri);
            book.setTotalPages(estimateEpubTotalPages(chapters));
            book.setChapters(chapters);

            return titleDao.saveBookWithChapters(book) != -1 ? book : null;
        } catch (Exception e) {
            Log.e(TAG, "Fallback EPUB import failed: " + uri, e);
            return null;
        }
    }

    @Nullable
    private static String saveInlineEpubImage(
            @NonNull File bookMediaDir,
            @NonNull String mediaDirKey,
            @NonNull String normalizedZipPath,
            @NonNull InputStream imgStream,
            int sequence
    ) throws IOException {
        String baseSanitized = normalizedZipPath.replace('/', '_').replaceAll("[^a-zA-Z0-9._-]", "_");
        if (baseSanitized.isEmpty()) {
            baseSanitized = "img_" + sequence + ".jpg";
        }
        String fileName = String.format(Locale.ROOT, "%03d_%s", sequence, baseSanitized);
        if (fileName.length() > 96) {
            int dot = fileName.lastIndexOf('.');
            String ext = dot > 0 ? fileName.substring(dot) : "";
            fileName = fileName.substring(0, Math.min(dot > 0 ? dot : fileName.length(), 96 - ext.length())) + ext;
        }

        File destFile = new File(bookMediaDir, fileName);
        if (destFile.exists() && destFile.length() > 0L) {
            return mediaDirKey + "/" + destFile.getName();
        }

        File tmpFile = new File(bookMediaDir, fileName + ".tmp");
        try {
            try (FileOutputStream fos = new FileOutputStream(tmpFile)) {
                byte[] buffer = new byte[STREAM_BUFFER_BYTES];
                int read;
                while ((read = imgStream.read(buffer)) != -1) {
                    fos.write(buffer, 0, read);
                }
                fos.flush();
            }

            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(tmpFile.getAbsolutePath(), bounds);
            int maxDim = Math.max(bounds.outWidth, bounds.outHeight);

            if (maxDim > MAX_INLINE_IMAGE_DIM_PX) {
                int inSampleSize = 1;
                while ((maxDim / inSampleSize) > MAX_INLINE_IMAGE_DIM_PX) {
                    inSampleSize *= 2;
                }
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = inSampleSize;
                Bitmap bmp = BitmapFactory.decodeFile(tmpFile.getAbsolutePath(), opts);
                if (bmp != null) {
                    try (FileOutputStream fos = new FileOutputStream(destFile)) {
                        bmp.compress(Bitmap.CompressFormat.JPEG, 86, fos);
                        fos.flush();
                    } finally {
                        bmp.recycle();
                    }
                    tmpFile.delete();
                    return mediaDirKey + "/" + destFile.getName();
                }
            }

            if (destFile.exists() && !destFile.delete()) {
                return null;
            }
            if (!tmpFile.renameTo(destFile)) {
                return null;
            }
            return mediaDirKey + "/" + destFile.getName();
        } catch (OutOfMemoryError oom) {
            if (tmpFile.exists() && !destFile.exists() && tmpFile.renameTo(destFile)) {
                return mediaDirKey + "/" + destFile.getName();
            }
            return null;
        } finally {
            if (tmpFile.exists()) {
                tmpFile.delete();
            }
        }
    }

    @Nullable
    private static byte[] readFileCapped(@NonNull File file, int maxBytes) {
        if (file.length() <= 0L || file.length() > maxBytes) {
            return null;
        }
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream baos = new ByteArrayOutputStream((int) file.length())) {
            byte[] buf = new byte[STREAM_BUFFER_BYTES];
            int read;
            while ((read = fis.read(buf)) != -1) {
                baos.write(buf, 0, read);
            }
            return baos.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }

    private static void deleteRecursively(@NonNull File target) {
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        target.delete();
    }

    @NonNull
    public static List<Chapter> buildEpubChapters(@NonNull io.documentnode.epub4j.domain.Book epubBook) {
        List<Chapter> roots = new ArrayList<>();
        int[] indexCounter = {1};

        List<TOCReference> tocRefs = epubBook.getTableOfContents() != null
                ? epubBook.getTableOfContents().getTocReferences()
                : null;
        if (tocRefs != null && !tocRefs.isEmpty()) {
            Map<String, Integer> refCountByHref = new HashMap<>();
            Map<String, Set<String>> fragmentsByHref = new HashMap<>();
            collectTocRefStats(tocRefs, refCountByHref, fragmentsByHref);
            for (int i = 0; i < tocRefs.size(); i++) {
                roots.add(convertTocReference(tocRefs.get(i), 0, i, indexCounter, refCountByHref, fragmentsByHref));
            }
            return roots;
        }

        List<Chapter> navChapters = buildChaptersFromEpub3Nav(epubBook, indexCounter);
        if (!navChapters.isEmpty()) {
            return navChapters;
        }

        List<SpineReference> spineRefs = epubBook.getSpine() != null
                ? epubBook.getSpine().getSpineReferences()
                : null;
        if (spineRefs == null) {
            return roots;
        }
        for (int i = 0; i < spineRefs.size(); i++) {
            Resource res = spineRefs.get(i).getResource();
            String rawHtml = readResourceHtml(res);
            String plainText = extractReadableText(rawHtml, null);
            String chTitle = (res != null && res.getTitle() != null && !res.getTitle().trim().isEmpty())
                    ? res.getTitle().trim()
                    : "Chapter " + (i + 1);
            String href = res != null && res.getHref() != null ? res.getHref() : "";
            Chapter chapter = new Chapter(
                    0, 0, 0, indexCounter[0]++, 0, i,
                    chTitle, "", href, "", "",
                    plainText, "", 0L, 0L, 0, false
            );
            attachSectionsAndClearContainerText(chapter, rawHtml, href, 0, indexCounter);
            roots.add(chapter);
        }
        return roots;
    }

    private static void collectTocRefStats(
            @NonNull List<TOCReference> refs,
            @NonNull Map<String, Integer> refCountByHref,
            @NonNull Map<String, Set<String>> fragmentsByHref
    ) {
        for (TOCReference ref : refs) {
            List<TOCReference> children = ref.getChildren();
            if (children == null || children.isEmpty()) {
                Resource res = ref.getResource();
                String href = res != null && res.getHref() != null ? res.getHref() : "";
                if (!href.isEmpty()) {
                    refCountByHref.put(href, refCountByHref.getOrDefault(href, 0) + 1);
                    String frag = ref.getFragmentId() != null ? ref.getFragmentId().trim() : "";
                    if (!frag.isEmpty()) {
                        fragmentsByHref.computeIfAbsent(href, k -> new HashSet<>()).add(frag);
                    }
                }
            } else {
                collectTocRefStats(children, refCountByHref, fragmentsByHref);
            }
        }
    }

    public static int estimateEpubTotalPages(@NonNull List<Chapter> rootChapters) {
        List<Chapter> leaves = ChapterTreeHelper.collectLeafChapters(rootChapters);
        long totalUnits = 0L;
        for (Chapter leaf : leaves) {
            totalUnits += EbookContentBlockHelper.estimateReadableUnits(leaf.getContentText());
        }
        int byUnits = (int) Math.ceil(totalUnits / 1800.0);
        return Math.max(Math.max(1, leaves.size()), byUnits);
    }

    public static void attachHtmlSectionsIfPresent(
            @NonNull Chapter parent,
            @Nullable String rawHtml,
            @NonNull String href,
            int parentLevel,
            @NonNull int[] indexCounter
    ) {
        attachHtmlSectionsIfPresent(
                parent,
                rawHtml,
                href,
                parentLevel,
                indexCounter,
                Collections.emptyMap(),
                Collections.emptyMap(),
                Collections.emptyMap()
        );
    }

    static void attachHtmlSectionsIfPresent(
            @NonNull Chapter parent,
            @Nullable String rawHtml,
            @NonNull String href,
            int parentLevel,
            @NonNull int[] indexCounter,
            @NonNull Map<String, String> lowerToPath,
            @NonNull Map<String, String> savedImageKeys,
            @NonNull Map<String, String> textEntries
    ) {
        if (rawHtml == null || rawHtml.trim().isEmpty()) {
            return;
        }
        Document doc = Jsoup.parse(rawHtml);
        doc.select("script, style").remove();
        Element body = doc.body();
        if (body == null) {
            return;
        }
        List<Element> topSections = directSectionElements(body);
        if (topSections.size() == 1) {
            List<Element> inner = directSectionElements(topSections.get(0));
            if (inner.size() < 2) {
                return;
            }
            topSections = inner;
        }
        if (topSections.size() < 2) {
            return;
        }
        for (int i = 0; i < topSections.size(); i++) {
            parent.addChild(convertHtmlSectionElement(
                    topSections.get(i),
                    href,
                    parentLevel + 1,
                    i,
                    indexCounter,
                    lowerToPath,
                    savedImageKeys,
                    textEntries
            ));
        }
    }

    @NonNull
    public static String extractReadableText(@Nullable String rawHtml, @Nullable String fragmentId) {
        return extractReadableText(rawHtml, fragmentId, null);
    }

    @NonNull
    private static String extractReadableText(
            @Nullable String rawHtml,
            @Nullable String fragmentId,
            @Nullable Set<String> stopFragments
    ) {
        if (rawHtml == null || rawHtml.trim().isEmpty()) {
            return "";
        }
        Document doc = Jsoup.parse(rawHtml);
        doc.select("script, style").remove();
        if (doc.body() == null) {
            return "";
        }

        String scopedHtml = FastEpubParser.extractScopedFragmentHtml(doc, fragmentId, stopFragments);
        Element workBody = (scopedHtml != null ? Jsoup.parseBodyFragment(scopedHtml) : doc).body();
        if (workBody == null) {
            return "";
        }
        workBody.select("br").append("%%BR%%");
        workBody.select("p, h1, h2, h3, h4, h5, h6, li, blockquote, div, tr").prepend("%%PARA%%");

        String rawText = workBody.text()
                .replace("%%PARA%%", "\n\n")
                .replace("%%BR%%", "\n");
        return FastEpubParser.collapseWhitespaceLines(rawText);
    }

    @NonNull
    private static String extractEpubAuthor(@NonNull io.documentnode.epub4j.domain.Book epubBook) {
        if (epubBook.getMetadata() == null || epubBook.getMetadata().getAuthors() == null) {
            return "";
        }
        List<String> names = new ArrayList<>();
        for (Author author : epubBook.getMetadata().getAuthors()) {
            String first = author.getFirstname() != null ? author.getFirstname().trim() : "";
            String last = author.getLastname() != null ? author.getLastname().trim() : "";
            String combined = (first + " " + last).trim();
            if (!combined.isEmpty()) {
                names.add(combined);
            }
        }
        return String.join(", ", names);
    }

    @NonNull
    private static List<Chapter> buildChaptersFromEpub3Nav(
            @NonNull io.documentnode.epub4j.domain.Book epubBook,
            @NonNull int[] indexCounter
    ) {
        if (epubBook.getResources() == null) {
            return new ArrayList<>();
        }
        for (Resource res : epubBook.getResources().getAll()) {
            String href = res.getHref() != null ? res.getHref().toLowerCase(Locale.ROOT) : "";
            if (!href.endsWith(".xhtml") && !href.endsWith(".html")) {
                continue;
            }
            String html = readResourceHtml(res);
            if (!html.contains("epub:type=\"toc\"") && !html.contains("epub:type='toc'")) {
                continue;
            }
            Element nav = Jsoup.parse(html).selectFirst("nav[epub|type=toc], nav[epub\\:type=toc], nav");
            Element rootOl = nav != null ? nav.selectFirst("ol") : null;
            if (rootOl == null) {
                continue;
            }
            String origHref = res.getHref() != null ? res.getHref() : "";
            int slash = origHref.lastIndexOf('/');
            String baseDir = slash >= 0 ? origHref.substring(0, slash + 1) : "";
            return parseNavList(epubBook, rootOl, baseDir, 0, indexCounter);
        }
        return new ArrayList<>();
    }

    @NonNull
    private static List<Chapter> parseNavList(
            @NonNull io.documentnode.epub4j.domain.Book epubBook,
            @NonNull Element ol,
            @NonNull String baseDir,
            int level,
            @NonNull int[] indexCounter
    ) {
        List<Chapter> nodes = new ArrayList<>();
        int sortOrder = 0;
        for (Element child : ol.children()) {
            if (!"li".equalsIgnoreCase(child.tagName())) {
                continue;
            }
            Element link = child.selectFirst("> a, > span");
            String title = link != null ? link.text().trim() : "";
            String rawHref = (link != null && "a".equalsIgnoreCase(link.tagName())) ? link.attr("href").trim() : "";
            Element nestedOl = child.selectFirst("> ol");
            boolean hasChildren = nestedOl != null && !nestedOl.select("> li").isEmpty();

            int hash = rawHref.indexOf('#');
            String fileHref = hash >= 0 ? rawHref.substring(0, hash) : rawHref;
            String fragmentId = hash >= 0 ? rawHref.substring(hash + 1) : "";
            String resolvedHref = (!fileHref.isEmpty() && !baseDir.isEmpty() && !fileHref.contains("/"))
                    ? baseDir + fileHref
                    : fileHref;

            int chIndex = indexCounter[0]++;
            if (title.isEmpty()) {
                title = "Chapter " + chIndex;
            }
            String rawHtml = "";
            String plainText = "";
            if (!hasChildren && !resolvedHref.isEmpty() && epubBook.getResources() != null) {
                Resource targetRes = epubBook.getResources().getByHref(resolvedHref);
                if (targetRes == null && !fileHref.isEmpty()) {
                    targetRes = epubBook.getResources().getByHref(fileHref);
                }
                rawHtml = readResourceHtml(targetRes);
                plainText = extractReadableText(rawHtml, fragmentId);
            }

            Chapter node = new Chapter(
                    0, 0, 0, chIndex, level, sortOrder++,
                    title, "", resolvedHref, fragmentId, "",
                    plainText, "", 0L, 0L, 0, false
            );
            if (hasChildren) {
                for (Chapter sub : parseNavList(epubBook, nestedOl, baseDir, level + 1, indexCounter)) {
                    node.addChild(sub);
                }
            } else if (fragmentId.isEmpty() && !rawHtml.isEmpty()) {
                attachSectionsAndClearContainerText(node, rawHtml, resolvedHref, level, indexCounter);
            }
            nodes.add(node);
        }
        return nodes;
    }

    @NonNull
    private static Chapter convertTocReference(
            @NonNull TOCReference ref,
            int level,
            int sortOrder,
            @NonNull int[] indexCounter,
            @NonNull Map<String, Integer> refCountByHref,
            @NonNull Map<String, Set<String>> fragmentsByHref
    ) {
        int chIndex = indexCounter[0]++;
        Resource res = ref.getResource();
        String href = res != null && res.getHref() != null ? res.getHref() : "";
        String rawFrag = ref.getFragmentId() != null ? ref.getFragmentId().trim() : "";
        boolean soleRef = refCountByHref.getOrDefault(href, 0) <= 1;
        String fragmentId = (soleRef || rawFrag.isEmpty()) ? "" : rawFrag;

        List<TOCReference> children = ref.getChildren();
        boolean hasTocChildren = children != null && !children.isEmpty();

        Set<String> stopFragments = null;
        if (!fragmentId.isEmpty() && fragmentsByHref.containsKey(href)) {
            stopFragments = new HashSet<>(fragmentsByHref.get(href));
            stopFragments.remove(fragmentId);
        }

        String rawHtml = hasTocChildren ? "" : readResourceHtml(res);
        String plainText = hasTocChildren ? "" : extractReadableText(rawHtml, fragmentId, stopFragments);
        String chTitle = ref.getTitle() != null && !ref.getTitle().trim().isEmpty()
                ? ref.getTitle().trim()
                : "Chapter " + chIndex;

        Chapter chapter = new Chapter(
                0, 0, 0, chIndex, level, sortOrder,
                chTitle, "", href, fragmentId, "",
                plainText, "", 0L, 0L, 0, false
        );
        if (hasTocChildren) {
            for (int i = 0; i < children.size(); i++) {
                chapter.addChild(convertTocReference(
                        children.get(i),
                        level + 1,
                        i,
                        indexCounter,
                        refCountByHref,
                        fragmentsByHref
                ));
            }
        } else if (fragmentId.isEmpty() && !rawHtml.isEmpty()) {
            attachSectionsAndClearContainerText(chapter, rawHtml, href, level, indexCounter);
        }
        return chapter;
    }

    static void attachSectionsAndClearContainerText(
            @NonNull Chapter chapter,
            @NonNull String rawHtml,
            @NonNull String href,
            int level,
            @NonNull int[] indexCounter
    ) {
        attachSectionsAndClearContainerText(
                chapter,
                rawHtml,
                href,
                level,
                indexCounter,
                Collections.emptyMap(),
                Collections.emptyMap(),
                Collections.emptyMap()
        );
    }

    static void attachSectionsAndClearContainerText(
            @NonNull Chapter chapter,
            @NonNull String rawHtml,
            @NonNull String href,
            int level,
            @NonNull int[] indexCounter,
            @NonNull Map<String, String> lowerToPath,
            @NonNull Map<String, String> savedImageKeys,
            @NonNull Map<String, String> textEntries
    ) {
        attachHtmlSectionsIfPresent(
                chapter,
                rawHtml,
                href,
                level,
                indexCounter,
                lowerToPath,
                savedImageKeys,
                textEntries
        );
        if (!chapter.getChildren().isEmpty()) {
            chapter.setContentText("");
        }
    }

    @NonNull
    private static Chapter convertHtmlSectionElement(
            @NonNull Element sectionEl,
            @NonNull String href,
            int level,
            int sortOrder,
            @NonNull int[] indexCounter,
            @NonNull Map<String, String> lowerToPath,
            @NonNull Map<String, String> savedImageKeys,
            @NonNull Map<String, String> textEntries
    ) {
        int chIndex = indexCounter[0]++;
        String title = resolveSectionTitle(sectionEl, chIndex);
        String fragmentId = sectionEl.id();
        List<Element> nestedSections = directSectionElements(sectionEl);
        String text = "";
        if (nestedSections.isEmpty()) {
            text = (!savedImageKeys.isEmpty() || !textEntries.isEmpty())
                    ? FastEpubParser.extractRichChapterContent(
                            sectionEl.outerHtml(),
                            null,
                            null,
                            href,
                            lowerToPath,
                            savedImageKeys,
                            textEntries
                    )
                    : extractReadableText(sectionEl.outerHtml(), null);
        }
        Chapter node = new Chapter(
                0, 0, 0, chIndex, level, sortOrder,
                title, "", href, fragmentId, "",
                text, "", 0L, 0L, 0, false
        );
        for (int i = 0; i < nestedSections.size(); i++) {
            node.addChild(convertHtmlSectionElement(
                    nestedSections.get(i),
                    href,
                    level + 1,
                    i,
                    indexCounter,
                    lowerToPath,
                    savedImageKeys,
                    textEntries
            ));
        }
        return node;
    }

    @NonNull
    private static List<Element> directSectionElements(@NonNull Element container) {
        List<Element> result = new ArrayList<>();
        collectTopLevelSections(container, result);
        return result;
    }

    private static void collectTopLevelSections(@NonNull Element element, @NonNull List<Element> out) {
        for (Element child : element.children()) {
            if ("section".equalsIgnoreCase(child.tagName())) {
                out.add(child);
            } else {
                collectTopLevelSections(child, out);
            }
        }
    }

    @NonNull
    private static String resolveSectionTitle(@NonNull Element sectionEl, int fallbackIndex) {
        Element heading = sectionEl.selectFirst("h1, h2, h3, h4, h5, h6");
        if (heading != null && !heading.text().trim().isEmpty()) {
            return heading.text().trim();
        }
        String aria = sectionEl.attr("aria-label").trim();
        if (!aria.isEmpty()) {
            return aria;
        }
        String titleAttr = sectionEl.attr("title").trim();
        return !titleAttr.isEmpty() ? titleAttr : ("Section " + fallbackIndex);
    }

    @NonNull
    private static String readResourceHtml(@Nullable Resource res) {
        if (res == null) {
            return "";
        }
        try {
            byte[] data = res.getData();
            return data != null ? new String(data, StandardCharsets.UTF_8) : "";
        } catch (IOException e) {
            return "";
        }
    }
}
