package com.logininc.ereader;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.logininc.ereader.model.Chapter;
import com.logininc.ereader.util.ChapterTreeHelper;
import com.logininc.ereader.util.EbookParser;
import com.logininc.ereader.util.FileScanner;
import com.logininc.ereader.util.M4BParser;
import com.logininc.ereader.util.MetadataJsonParser;
import com.logininc.ereader.util.Mp4ChapterParser;

import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import io.documentnode.epub4j.domain.Author;
import io.documentnode.epub4j.domain.Book;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Validates the dynamically generated random audiobook, ebook, and metadata JSONs
 * whenever {@code -PciFixturesDir=...} is supplied (mandatory in release CI).
 */
public class RandomMediaParserTest {

    private File fixturesDir;
    private JsonObject manifest;

    @Before
    public void setUp() throws Exception {
        String dirProp = System.getProperty("ci.fixtures.dir", "");
        boolean required = "true".equalsIgnoreCase(System.getProperty("ci.fixtures.required", "false"));

        if (dirProp == null || dirProp.trim().isEmpty()) {
            if (required) {
                fail("ci.fixtures.dir system property is required when ci.fixtures.required=true");
            }
            Assume.assumeTrue("Skipping RandomMediaParserTest without -PciFixturesDir", false);
            return;
        }

        fixturesDir = new File(dirProp.trim());
        assertTrue("Fixtures directory must exist: " + fixturesDir.getAbsolutePath(), fixturesDir.isDirectory());
        File manifestFile = new File(fixturesDir, "manifest.json");
        assertTrue("manifest.json must exist in " + fixturesDir.getAbsolutePath(), manifestFile.isFile());

        String rawManifest = new String(Files.readAllBytes(manifestFile.toPath()), StandardCharsets.UTF_8);
        manifest = new Gson().fromJson(rawManifest, JsonObject.class);
        assertNotNull("manifest.json must parse to a JSON object", manifest);
    }

    @Test
    public void validatesGeneratedAudiobookChaptersAndTree() throws Exception {
        JsonObject ab = manifest.getAsJsonObject("audiobook");
        File m4bFile = new File(fixturesDir, ab.get("filename").getAsString());
        assertTrue("Generated M4B must exist", m4bFile.isFile());

        List<Mp4ChapterParser.ParsedChapter> parsed;
        try (FileInputStream fis = new FileInputStream(m4bFile);
             FileChannel channel = fis.getChannel()) {
            parsed = Mp4ChapterParser.parseChapters(channel);
        }

        JsonArray expectedChapters = ab.getAsJsonArray("chapters");
        assertEquals(ab.get("totalNodes").getAsInt(), parsed.size());
        assertEquals(expectedChapters.size(), parsed.size());

        List<M4BParser.M4bChapter> flat = new ArrayList<>(parsed.size());
        for (int i = 0; i < parsed.size(); i++) {
            JsonObject exp = expectedChapters.get(i).getAsJsonObject();
            Mp4ChapterParser.ParsedChapter actual = parsed.get(i);
            assertEquals("Chapter title mismatch at index " + i, exp.get("title").getAsString(), actual.title);
            assertEquals("Chapter level mismatch at index " + i, exp.get("level").getAsInt(), actual.level);
            long expectedStartMs = exp.get("startMs").getAsLong();
            assertTrue(
                    "Start time mismatch at index " + i + ": expected " + expectedStartMs + " got " + actual.startMs,
                    Math.abs(expectedStartMs - actual.startMs) <= 100L
            );

            long dur = actual.durationMs > 0L
                    ? actual.durationMs
                    : (i + 1 < parsed.size() ? parsed.get(i + 1).startMs - actual.startMs : exp.get("ownDurationMs").getAsLong());
            flat.add(new M4BParser.M4bChapter(i + 1, actual.title, actual.startMs, dur, actual.level));
        }

        List<Chapter> roots = FileScanner.buildAudiobookChapterTree(1, flat, 0L);
        assertEquals(ab.get("rootCount").getAsInt(), roots.size());

        List<Chapter> flattenedTree = Chapter.flattenTree(roots);
        assertEquals(ab.get("totalNodes").getAsInt(), flattenedTree.size());
        for (int i = 0; i < flattenedTree.size(); i++) {
            JsonObject exp = expectedChapters.get(i).getAsJsonObject();
            Chapter node = flattenedTree.get(i);
            assertEquals(exp.get("index").getAsInt(), node.getChapterIndex());
            long expRolledUp = exp.get("rolledUpDurationMs").getAsLong();
            assertTrue(
                    "Rolled-up duration mismatch for " + node.getChapterTitle()
                            + ": expected " + expRolledUp + " got " + node.getAudioDurationMs(),
                    Math.abs(expRolledUp - node.getAudioDurationMs()) <= 200L
            );
        }

        List<Chapter> leaves = ChapterTreeHelper.collectLeafChapters(roots);
        JsonArray expectedLeafIndices = ab.getAsJsonArray("leafIndices");
        assertEquals(ab.get("leafCount").getAsInt(), leaves.size());
        assertEquals(expectedLeafIndices.size(), leaves.size());
        for (int i = 0; i < leaves.size(); i++) {
            assertEquals(expectedLeafIndices.get(i).getAsInt(), leaves.get(i).getChapterIndex());
        }

        int firstLeaf = leaves.get(0).getChapterIndex();
        int secondLeaf = leaves.get(1).getChapterIndex();
        int lastLeaf = leaves.get(leaves.size() - 1).getChapterIndex();
        assertEquals(firstLeaf, ChapterTreeHelper.resolveNearestLeafIndex(roots, 1));
        assertEquals(secondLeaf, ChapterTreeHelper.findNextLeafIndex(roots, firstLeaf));
        assertEquals(firstLeaf, ChapterTreeHelper.findPreviousLeafIndex(roots, secondLeaf));
        assertEquals(-1, ChapterTreeHelper.findNextLeafIndex(roots, lastLeaf));
        assertEquals(-1, ChapterTreeHelper.findPreviousLeafIndex(roots, firstLeaf));
    }

    @Test
    public void validatesGeneratedEbookChaptersMetadataAndContent() throws Exception {
        JsonObject eb = manifest.getAsJsonObject("ebook");
        File epubFile = new File(fixturesDir, eb.get("filename").getAsString());
        assertTrue("Generated EPUB must exist", epubFile.isFile());

        Book epubBook;
        try (InputStream is = new FileInputStream(epubFile)) {
            epubBook = EbookParser.parse(is);
        }
        assertNotNull(epubBook);
        assertEquals(eb.get("title").getAsString(), epubBook.getTitle());

        List<Author> authors = epubBook.getMetadata() != null ? epubBook.getMetadata().getAuthors() : null;
        assertNotNull(authors);
        assertFalse(authors.isEmpty());
        String actualAuthor = ((authors.get(0).getFirstname() != null ? authors.get(0).getFirstname().trim() : "")
                + " " + (authors.get(0).getLastname() != null ? authors.get(0).getLastname().trim() : "")).trim();
        assertEquals(eb.get("author").getAsString(), actualAuthor);

        assertNotNull("EPUB cover image must exist", epubBook.getCoverImage());
        assertNotNull("EPUB cover bytes must exist", epubBook.getCoverImage().getData());
        assertTrue("EPUB cover image must be non-empty", epubBook.getCoverImage().getData().length > 0);

        List<Chapter> roots = FileScanner.buildEpubChapters(epubBook);
        assertEquals(eb.get("rootCount").getAsInt(), roots.size());

        List<Chapter> flat = Chapter.flattenTree(roots);
        JsonArray expectedChapters = eb.getAsJsonArray("chapters");
        assertEquals(eb.get("totalNodes").getAsInt(), flat.size());
        assertEquals(expectedChapters.size(), flat.size());

        for (int i = 0; i < flat.size(); i++) {
            JsonObject exp = expectedChapters.get(i).getAsJsonObject();
            Chapter actual = flat.get(i);
            assertEquals(exp.get("index").getAsInt(), actual.getChapterIndex());
            assertEquals(exp.get("title").getAsString(), actual.getChapterTitle());
            assertEquals(exp.get("level").getAsInt(), actual.getLevel());
            boolean isLeaf = exp.get("isLeaf").getAsBoolean();
            if (isLeaf) {
                assertTrue("Leaf must have no children", actual.getChildren().isEmpty());
                String snippet = exp.get("expectedSnippet").getAsString();
                assertTrue(
                        "Missing snippet in chapter " + actual.getChapterTitle(),
                        actual.getContentText().contains(snippet)
                );
                assertTrue(
                        "Expected paragraph breaks in chapter " + actual.getChapterTitle(),
                        actual.getContentText().contains("\n\n")
                );
                assertTrue(
                        "Content shorter than minContentLength in " + actual.getChapterTitle(),
                        actual.getContentText().length() >= exp.get("minContentLength").getAsInt()
                );
            } else {
                assertFalse("Container must have children", actual.getChildren().isEmpty());
                assertEquals("Container must not duplicate child text", "", actual.getContentText());
            }
        }

        List<Chapter> leaves = ChapterTreeHelper.collectLeafChapters(roots);
        JsonArray expectedLeafIndices = eb.getAsJsonArray("leafIndices");
        assertEquals(eb.get("leafCount").getAsInt(), leaves.size());
        for (int i = 0; i < leaves.size(); i++) {
            assertEquals(expectedLeafIndices.get(i).getAsInt(), leaves.get(i).getChapterIndex());
        }

        int estimatedPages = FileScanner.estimateEpubTotalPages(roots);
        assertTrue("Estimated pages must be >= leafCount", estimatedPages >= leaves.size());
    }

    @Test
    public void validatesGeneratedMetadataJsonFiles() throws Exception {
        JsonObject abMetaManifest = manifest.getAsJsonObject("audiobookMetadataJson");
        File abMetaFile = new File(fixturesDir, abMetaManifest.get("filename").getAsString());
        assertTrue("Generated audiobook metadata JSON must exist", abMetaFile.isFile());

        String abJsonRaw = new String(Files.readAllBytes(abMetaFile.toPath()), StandardCharsets.UTF_8);
        MetadataJsonParser.ParsedMetadata abMeta = MetadataJsonParser.parseJson(abJsonRaw);
        assertEquals(abMetaManifest.get("title").getAsString(), abMeta.title);
        assertEquals(abMetaManifest.get("author").getAsString(), abMeta.author);
        assertEquals(abMetaManifest.get("narrator").getAsString(), abMeta.narrator);

        long totalDurationMs = manifest.getAsJsonObject("audiobook").get("totalDurationMs").getAsLong();
        List<Chapter> abRoots = MetadataJsonParser.buildAudioChapterTree(1, abMeta.chapters, totalDurationMs, 0L);
        assertEquals(abMetaManifest.get("rootCount").getAsInt(), abRoots.size());
        assertEquals(abMetaManifest.get("totalNodes").getAsInt(), Chapter.flattenTree(abRoots).size());
        List<Chapter> abLeaves = ChapterTreeHelper.collectLeafChapters(abRoots);
        assertEquals(abMetaManifest.get("leafCount").getAsInt(), abLeaves.size());
        assertEquals(abMetaManifest.get("firstRootTitle").getAsString(), abRoots.get(0).getChapterTitle());
        assertEquals(abMetaManifest.get("firstLeafTitle").getAsString(), abLeaves.get(0).getChapterTitle());

        JsonObject ebMetaManifest = manifest.getAsJsonObject("ebookMetadataJson");
        File ebMetaFile = new File(fixturesDir, ebMetaManifest.get("filename").getAsString());
        assertTrue("Generated ebook metadata JSON must exist", ebMetaFile.isFile());

        String ebJsonRaw = new String(Files.readAllBytes(ebMetaFile.toPath()), StandardCharsets.UTF_8);
        MetadataJsonParser.ParsedMetadata ebMeta = MetadataJsonParser.parseJson(ebJsonRaw);
        assertEquals(ebMetaManifest.get("title").getAsString(), ebMeta.title);
        assertEquals(ebMetaManifest.get("author").getAsString(), ebMeta.author);
        assertEquals(ebMetaManifest.get("totalPages").getAsInt(), ebMeta.totalPages);
        assertEquals(ebMetaManifest.get("rootCount").getAsInt(), ebMeta.chapters.size());
        assertEquals(ebMetaManifest.get("firstRootTitle").getAsString(), ebMeta.chapters.get(0).title);
        assertEquals(ebMetaManifest.get("totalNodes").getAsInt(), countParsedNodes(ebMeta.chapters));
    }

    private static int countParsedNodes(List<MetadataJsonParser.ParsedChapterNode> nodes) {
        int count = 0;
        for (MetadataJsonParser.ParsedChapterNode node : nodes) {
            count += 1 + countParsedNodes(node.children);
        }
        return count;
    }
}
