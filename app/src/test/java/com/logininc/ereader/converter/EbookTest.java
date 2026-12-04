package com.logininc.ereader.converter;

import com.logininc.ereader.model.Chapter;
import com.logininc.ereader.util.ChapterTreeHelper;
import com.logininc.ereader.util.EbookContentBlockHelper;
import com.logininc.ereader.util.EbookParser;
import com.logininc.ereader.util.EpubImporter;
import com.logininc.ereader.util.FastEpubParser;
import com.logininc.ereader.util.FileScanner;

import org.junit.Assume;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import io.documentnode.epub4j.domain.Book;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class EbookTest {
    InputStream is = Objects.requireNonNull(getClass().getClassLoader()).getResourceAsStream("claude.epub");

    public void assertItLoads() {
        assertNotNull(is);
    }

    @Test
    public void assertItTheParserWorks() {
        Book book = EbookParser.parse(is);
        assertNotNull(book);
        assertNotNull(book.getTitle());
        assertFalse(book.getTitle().trim().isEmpty());
        assertNotNull(book.getSpine());
        assertFalse(book.getSpine().getSpineReferences().isEmpty());
    }

    @Test
    public void parsesClaudeEpubHierarchyWithoutContainerDuplication() {
        Book epubBook = EbookParser.parse(is);
        assertNotNull(epubBook);

        List<Chapter> roots = FileScanner.buildEpubChapters(epubBook);
        assertTrue("Expected at least 10 root TOC entries in claude.epub", roots.size() >= 10);

        Chapter part1 = null;
        Chapter appendices = null;
        for (Chapter root : roots) {
            if (root.getChapterTitle().startsWith("Part I")) {
                part1 = root;
            } else if ("Appendices".equals(root.getChapterTitle())) {
                appendices = root;
            }
        }
        assertNotNull("Part I should exist", part1);
        assertEquals(4, part1.getChildren().size());
        assertEquals("", part1.getContentText());

        Chapter ch1 = part1.getChildren().get(0);
        assertTrue(ch1.getChapterTitle().startsWith("Chapter 1"));
        assertFalse(ch1.getContentText().isEmpty());
        assertTrue("Chapter text should preserve paragraph breaks", ch1.getContentText().contains("\n\n"));

        assertNotNull("Appendices should exist", appendices);
        assertTrue(appendices.getChildren().size() >= 5);
        assertEquals("Container node must not duplicate Appendix A text", "", appendices.getContentText());
        assertFalse(appendices.getChildren().get(0).getContentText().isEmpty());

        List<Chapter> leaves = ChapterTreeHelper.collectLeafChapters(roots);
        assertTrue("Expected > 25 leaf chapters in claude.epub", leaves.size() > 25);
        int estimatedPages = FileScanner.estimateEpubTotalPages(roots);
        assertTrue("Expected realistic page estimate > 50, got " + estimatedPages, estimatedPages > 50);

        // Resolving Part I container jumps directly to Chapter 1 leaf
        assertEquals(ch1.getChapterIndex(), ChapterTreeHelper.resolveNearestLeafIndex(roots, part1.getChapterIndex()));
    }

    @Test
    public void fastEpubParserParsesClaudeEpubHierarchyCleanly() throws IOException {
        try (InputStream claudeStream = Objects.requireNonNull(getClass().getClassLoader()).getResourceAsStream("claude.epub")) {
            FastEpubParser.ParsedEpub parsed = FastEpubParser.parse(claudeStream, null);
            assertFalse(parsed.title.isEmpty());
            assertTrue("Expected at least 10 root TOC entries in claude.epub", parsed.rootChapters.size() >= 10);

            Chapter part1 = null;
            Chapter appendices = null;
            for (Chapter root : parsed.rootChapters) {
                if (root.getChapterTitle().startsWith("Part I")) {
                    part1 = root;
                } else if ("Appendices".equals(root.getChapterTitle())) {
                    appendices = root;
                }
            }
            assertNotNull("Part I should exist", part1);
            assertEquals(4, part1.getChildren().size());
            assertEquals("", part1.getContentText());

            Chapter ch1 = part1.getChildren().get(0);
            assertFalse(ch1.getContentText().isEmpty());
            assertTrue(ch1.getContentText().contains("\n\n"));

            assertNotNull("Appendices should exist", appendices);
            assertTrue(appendices.getChildren().size() >= 5);
            assertEquals("", appendices.getContentText());
            assertFalse(appendices.getChildren().get(0).getContentText().isEmpty());

            List<Chapter> leaves = ChapterTreeHelper.collectLeafChapters(parsed.rootChapters);
            assertTrue("Expected > 25 leaf chapters, got " + leaves.size(), leaves.size() > 25);
            int estimatedPages = EpubImporter.estimateEpubTotalPages(parsed.rootChapters);
            assertTrue("Expected realistic page estimate > 50, got " + estimatedPages, estimatedPages > 50);
        }
    }

    @Test
    public void fastEpubParserHandlesSoleTopAnchorFragmentsInlineImagesSvgAndTocLinks() throws IOException {
        byte[] epubBytes = buildSyntheticIllustratedEpub();
        Map<String, byte[]> savedImages = new HashMap<>();

        FastEpubParser.ParsedEpub parsed = FastEpubParser.parse(
                new ByteArrayInputStream(epubBytes),
                (normZipPath, stream) -> {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    byte[] buf = new byte[1024];
                    int r;
                    while ((r = stream.read(buf)) != -1) {
                        baos.write(buf, 0, r);
                    }
                    String key = "k_" + savedImages.size() + "_" + normZipPath.replace('/', '_');
                    savedImages.put(key, baos.toByteArray());
                    return key;
                }
        );

        assertEquals("Illustrated Test Novel", parsed.title);
        assertEquals("Sample Author", parsed.author);
        assertNotNull("SVG CoverPage cover image key should be resolved", parsed.coverImageKey);
        assertTrue(savedImages.containsKey(parsed.coverImageKey));
        assertEquals(6, parsed.rootChapters.size());

        // 1. HTML TableOfContents with #tableofcontents anchor must preserve clickable links
        Chapter tocChapter = parsed.rootChapters.get(0);
        List<EbookContentBlockHelper.Block> tocBlocks = EbookContentBlockHelper.parseBlocks(tocChapter.getContentText());
        boolean hasLinkToCh1 = false;
        boolean hasLinkToGallery = false;
        for (EbookContentBlockHelper.Block b : tocBlocks) {
            if (b.type == EbookContentBlockHelper.Block.Type.CHAPTER_LINK) {
                if ("OEBPS/Text/ch1.html".equals(b.primary) && "Chapter One".equals(b.secondary)) {
                    hasLinkToCh1 = true;
                } else if ("OEBPS/Text/gallery.html".equals(b.primary) && "Color Gallery".equals(b.secondary)) {
                    hasLinkToGallery = true;
                }
            }
        }
        assertTrue("TOC should contain clickable link to ch1.html", hasLinkToCh1);
        assertTrue("TOC should contain clickable link to gallery.html", hasLinkToGallery);

        // 2. Image-only Color Gallery chapter must extract both inline images and contribute to page estimate
        Chapter galleryChapter = parsed.rootChapters.get(1);
        List<EbookContentBlockHelper.Block> galBlocks = EbookContentBlockHelper.parseBlocks(galleryChapter.getContentText());
        long galImageCount = galBlocks.stream().filter(b -> b.type == EbookContentBlockHelper.Block.Type.IMAGE).count();
        assertEquals(2, galImageCount);
        assertTrue(EbookContentBlockHelper.estimateReadableUnits(galleryChapter.getContentText()) >= 3600);

        // 3. Chapter with sole #auto_bookmark_toc_top anchor must keep FULL prose + inline illustration in order
        Chapter ch1 = parsed.rootChapters.get(2);
        List<EbookContentBlockHelper.Block> ch1Blocks = EbookContentBlockHelper.parseBlocks(ch1.getContentText());
        assertEquals(3, ch1Blocks.size());
        assertEquals(EbookContentBlockHelper.Block.Type.TEXT, ch1Blocks.get(0).type);
        assertTrue(ch1Blocks.get(0).primary.contains("First paragraph of story."));
        assertEquals(EbookContentBlockHelper.Block.Type.IMAGE, ch1Blocks.get(1).type);
        assertTrue(savedImages.containsKey(ch1Blocks.get(1).primary));
        assertEquals(EbookContentBlockHelper.Block.Type.TEXT, ch1Blocks.get(2).type);
        assertTrue(ch1Blocks.get(2).primary.contains("Final paragraph of story."));

        // 4. Multiple TOC entries sharing shared.html MUST remain tightly scoped to their respective fragments
        Chapter shared1 = parsed.rootChapters.get(3);
        Chapter shared2 = parsed.rootChapters.get(4);
        assertTrue(shared1.getContentText().contains("Content A"));
        assertFalse(shared1.getContentText().contains("Content B"));
        assertTrue(shared2.getContentText().contains("Content B"));
        assertFalse(shared2.getContentText().contains("Content A"));
    }

    @Test
    public void localPersonalTestEpubParsesAllChaptersImagesAndTocWhenPresent() throws IOException {
        File testEpub = findFirstLocalTestEpub();
        Assume.assumeTrue("No local test EPUB found in test/ directory", testEpub != null && testEpub.isFile());

        Path tempDir = Files.createTempDirectory("ereader_local_epub_test_");
        Map<String, File> extractedFiles = new HashMap<>();
        AtomicInteger counter = new AtomicInteger(0);

        try (FileInputStream fis = new FileInputStream(testEpub)) {
            FastEpubParser.ParsedEpub parsed = FastEpubParser.parse(fis, (normZipPath, stream) -> {
                String safeName = counter.incrementAndGet() + "_"
                        + normZipPath.replace('/', '_').replaceAll("[^a-zA-Z0-9._-]", "_");
                File out = tempDir.resolve(safeName).toFile();
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    byte[] buf = new byte[32 * 1024];
                    int r;
                    while ((r = stream.read(buf)) != -1) {
                        fos.write(buf, 0, r);
                    }
                }
                extractedFiles.put(safeName, out);
                return safeName;
            });

            assertFalse("Book title must not be empty", parsed.title.trim().isEmpty());
            assertFalse("Book author must not be empty", parsed.author.trim().isEmpty());
            assertNotNull("Cover image key must be resolved", parsed.coverImageKey);
            File coverFile = extractedFiles.get(parsed.coverImageKey);
            assertNotNull("Cover file must exist on disk", coverFile);
            assertTrue("Cover image must be > 10KB", coverFile.length() > 10_000L);

            assertTrue("Expected >= 10 root chapters", parsed.rootChapters.size() >= 10);

            List<Chapter> leaves = ChapterTreeHelper.collectLeafChapters(parsed.rootChapters);
            Set<String> allChapterHrefs = new HashSet<>();
            Set<String> referencedImageKeys = new HashSet<>();
            int longProseChapters = 0;
            int validTocLinks = 0;

            for (Chapter leaf : leaves) {
                String normHref = EbookContentBlockHelper.normalizeZipPath(leaf.getHref()).toLowerCase(Locale.ROOT);
                if (!normHref.isEmpty()) {
                    allChapterHrefs.add(normHref);
                }
            }

            for (Chapter leaf : leaves) {
                List<EbookContentBlockHelper.Block> blocks = EbookContentBlockHelper.parseBlocks(leaf.getContentText());
                assertFalse("Every leaf chapter must be non-empty: " + leaf.getChapterTitle(), blocks.isEmpty());

                int textChars = 0;
                for (EbookContentBlockHelper.Block b : blocks) {
                    if (b.type == EbookContentBlockHelper.Block.Type.TEXT) {
                        textChars += b.primary.length();
                    } else if (b.type == EbookContentBlockHelper.Block.Type.IMAGE) {
                        File imgFile = extractedFiles.get(b.primary);
                        assertNotNull("Image file missing for key " + b.primary, imgFile);
                        assertTrue("Image file must not be tiny", imgFile.length() > 1_000L);
                        referencedImageKeys.add(b.primary);
                    } else if (b.type == EbookContentBlockHelper.Block.Type.CHAPTER_LINK) {
                        String targetNorm = EbookContentBlockHelper.normalizeZipPath(b.primary).toLowerCase(Locale.ROOT);
                        if (allChapterHrefs.contains(targetNorm)) {
                            validTocLinks++;
                        }
                    }
                }
                if (textChars > 10_000) {
                    longProseChapters++;
                }
            }

            assertTrue("Expected at least 10 extracted illustration images, got " + referencedImageKeys.size(),
                    referencedImageKeys.size() >= 10);
            assertTrue("Expected multiple full-length prose chapters (> 10k chars), got " + longProseChapters,
                    longProseChapters >= 8);
            assertTrue("Expected clickable TOC links resolving to real chapters, got " + validTocLinks,
                    validTocLinks >= 10);
        } finally {
            try (Stream<Path> walk = Files.walk(tempDir)) {
                walk.sorted(Comparator.reverseOrder()).map(Path::toFile).forEach(File::delete);
            }
        }
    }

    private static File findFirstLocalTestEpub() {
        File[] candidateDirs = {new File("test"), new File("../test")};
        for (File dir : candidateDirs) {
            if (!dir.isDirectory()) {
                continue;
            }
            File[] files = dir.listFiles((d, name) -> name.toLowerCase(Locale.ROOT).endsWith(".epub"));
            if (files != null && files.length > 0) {
                return files[0];
            }
        }
        return null;
    }

    private static byte[] buildSyntheticIllustratedEpub() throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            writeZipText(zos, "META-INF/container.xml",
                    "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                            + "<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">"
                            + "<rootfiles><rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles>"
                            + "</container>");

            writeZipText(zos, "OEBPS/content.opf",
                    "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                            + "<package version=\"2.0\" unique-identifier=\"BookId\" xmlns=\"http://www.idpf.org/2007/opf\">"
                            + "<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">"
                            + "<dc:title>Illustrated Test Novel</dc:title>"
                            + "<dc:creator>Sample Author</dc:creator>"
                            + "<meta name=\"cover\" content=\"cover_img\"/>"
                            + "</metadata>"
                            + "<manifest>"
                            + "<item id=\"CoverPage\" href=\"Text/CoverPage.html\" media-type=\"application/xhtml+xml\"/>"
                            + "<item id=\"toc\" href=\"Text/TableOfContents.html\" media-type=\"application/xhtml+xml\"/>"
                            + "<item id=\"gallery\" href=\"Text/gallery.html\" media-type=\"application/xhtml+xml\"/>"
                            + "<item id=\"ch1\" href=\"Text/ch1.html\" media-type=\"application/xhtml+xml\"/>"
                            + "<item id=\"shared\" href=\"Text/shared.html\" media-type=\"application/xhtml+xml\"/>"
                            + "<item id=\"ch_empty\" href=\"Text/afterword.html\" media-type=\"application/xhtml+xml\"/>"
                            + "<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>"
                            + "<item id=\"cover_img\" href=\"Images/cover.jpg\" media-type=\"image/jpeg\"/>"
                            + "<item id=\"gal1\" href=\"Images/gal1.jpg\" media-type=\"image/jpeg\"/>"
                            + "<item id=\"gal2\" href=\"Images/gal2.jpg\" media-type=\"image/jpeg\"/>"
                            + "<item id=\"in1\" href=\"Images/in1.jpg\" media-type=\"image/jpeg\"/>"
                            + "</manifest>"
                            + "<spine toc=\"ncx\">"
                            + "<itemref idref=\"CoverPage\"/><itemref idref=\"toc\"/><itemref idref=\"gallery\"/>"
                            + "<itemref idref=\"ch1\"/><itemref idref=\"shared\"/><itemref idref=\"ch_empty\"/>"
                            + "</spine>"
                            + "<guide><reference type=\"cover\" title=\"Cover\" href=\"Text/CoverPage.html\"/></guide>"
                            + "</package>");

            writeZipText(zos, "OEBPS/toc.ncx",
                    "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                            + "<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\">"
                            + "<navMap>"
                            + "<navPoint id=\"n1\"><navLabel><text>Table of Contents</text></navLabel><content src=\"Text/TableOfContents.html#tableofcontents\"/></navPoint>"
                            + "<navPoint id=\"n2\"><navLabel><text>Color Gallery</text></navLabel><content src=\"Text/gallery.html#auto_bookmark_toc_top\"/></navPoint>"
                            + "<navPoint id=\"n3\"><navLabel><text>Chapter One</text></navLabel><content src=\"Text/ch1.html#auto_bookmark_toc_top\"/></navPoint>"
                            + "<navPoint id=\"n4\"><navLabel><text>Part A</text></navLabel><content src=\"Text/shared.html#p1\"/></navPoint>"
                            + "<navPoint id=\"n5\"><navLabel><text>Part B</text></navLabel><content src=\"Text/shared.html#p2\"/></navPoint>"
                            + "<navPoint id=\"n6\"><navLabel><text>Afterword</text></navLabel><content src=\"Text/afterword.html\"/></navPoint>"
                            + "</navMap></ncx>");

            writeZipText(zos, "OEBPS/Text/CoverPage.html",
                    "<html><body><svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\">"
                            + "<image width=\"100\" height=\"200\" xlink:href=\"../Images/cover.jpg\"/>"
                            + "</svg></body></html>");

            writeZipText(zos, "OEBPS/Text/TableOfContents.html",
                    "<html><body>"
                            + "<h3><a id=\"tableofcontents\"></a>Table of Contents</h3>"
                            + "<p><a href=\"../Text/gallery.html\">Color Gallery</a></p>"
                            + "<p><a href=\"../Text/ch1.html\">Chapter One</a></p>"
                            + "</body></html>");

            writeZipText(zos, "OEBPS/Text/gallery.html",
                    "<html><body>"
                            + "<p id=\"auto_bookmark_toc_top\"><span><img src=\"../Images/gal1.jpg\"/></span></p>"
                            + "<p><span><img src=\"../Images/gal2.jpg\"/></span></p>"
                            + "</body></html>");

            writeZipText(zos, "OEBPS/Text/ch1.html",
                    "<html><body>"
                            + "<p id=\"auto_bookmark_toc_top\"><span>Chapter One</span></p>"
                            + "<p>First paragraph of story.</p>"
                            + "<p><span><img src=\"../Images/in1.jpg\"/></span></p>"
                            + "<p>Final paragraph of story.</p>"
                            + "</body></html>");

            writeZipText(zos, "OEBPS/Text/shared.html",
                    "<html><body>"
                            + "<h2 id=\"p1\">Part A</h2><p>Content A</p>"
                            + "<h2 id=\"p2\">Part B</h2><p>Content B</p>"
                            + "</body></html>");

            writeZipText(zos, "OEBPS/Text/afterword.html",
                    "<html><body><p>Closing note.</p></body></html>");

            byte[] dummyImg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9};
            writeZipBytes(zos, "OEBPS/Images/cover.jpg", dummyImg);
            writeZipBytes(zos, "OEBPS/Images/gal1.jpg", dummyImg);
            writeZipBytes(zos, "OEBPS/Images/gal2.jpg", dummyImg);
            writeZipBytes(zos, "OEBPS/Images/in1.jpg", dummyImg);
        }
        return baos.toByteArray();
    }

    private static void writeZipText(ZipOutputStream zos, String name, String text) throws IOException {
        writeZipBytes(zos, name, text.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeZipBytes(ZipOutputStream zos, String name, byte[] bytes) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(bytes);
        zos.closeEntry();
    }
}
