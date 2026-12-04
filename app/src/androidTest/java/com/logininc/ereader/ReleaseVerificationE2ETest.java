package com.logininc.ereader;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.logininc.ereader.model.AudioBook;
import com.logininc.ereader.model.Book;
import com.logininc.ereader.model.BookmarkNote;
import com.logininc.ereader.model.Chapter;
import com.logininc.ereader.model.Title;
import com.logininc.ereader.persistence.BookmarkNoteDao;
import com.logininc.ereader.persistence.ChapterDao;
import com.logininc.ereader.persistence.DatabaseContract.TitleEntry;
import com.logininc.ereader.persistence.SettingsDao;
import com.logininc.ereader.persistence.TitleDao;
import com.logininc.ereader.screen.AudioChaptersActivity;
import com.logininc.ereader.screen.AudioPlayerActivity;
import com.logininc.ereader.screen.AudiobooksActivity;
import com.logininc.ereader.screen.EbookChaptersActivity;
import com.logininc.ereader.screen.EbookReaderActivity;
import com.logininc.ereader.screen.LibraryActivity;
import com.logininc.ereader.screen.ProfileSettingsActivity;
import com.logininc.ereader.service.PlaybackSessionManager;
import com.logininc.ereader.service.SleepTimerController;
import com.logininc.ereader.util.ChapterTreeHelper;
import com.logininc.ereader.util.FileScanner;
import com.logininc.ereader.util.MetadataJsonParser;
import com.logininc.ereader.util.NavigationFlowHelper;

import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.MethodSorters;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * End-to-end instrumentation verification executed against the release-signed APK
 * using dynamically generated random audiobook, ebook, and metadata JSON fixtures.
 */
@RunWith(AndroidJUnit4.class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class ReleaseVerificationE2ETest {

    private static final String ASSET_FIXTURES_DIR = "ci_fixtures";
    private static final long UI_TIMEOUT_MS = 10_000L;

    private Context instrContext;
    private Context targetContext;
    private File cacheFixturesDir;
    private JsonObject manifest;

    private TitleDao titleDao;
    private ChapterDao chapterDao;
    private BookmarkNoteDao bookmarkNoteDao;
    private SettingsDao settingsDao;

    @Before
    public void setUp() throws Exception {
        instrContext = InstrumentationRegistry.getInstrumentation().getContext();
        targetContext = InstrumentationRegistry.getInstrumentation().getTargetContext();

        Bundle args = InstrumentationRegistry.getArguments();
        boolean requireFixtures = "true".equalsIgnoreCase(args.getString("ereader_require_fixtures", "false"));

        if (!assetExists(instrContext.getAssets(), ASSET_FIXTURES_DIR + "/manifest.json")) {
            if (requireFixtures) {
                fail("Missing ci_fixtures/manifest.json in test APK assets while ereader_require_fixtures=true");
            }
            Assume.assumeTrue("Skipping ReleaseVerificationE2ETest without ci_fixtures assets", false);
            return;
        }

        cacheFixturesDir = new File(targetContext.getCacheDir(), "ci_verify");
        deleteDirectory(cacheFixturesDir);
        if (!cacheFixturesDir.mkdirs() && !cacheFixturesDir.isDirectory()) {
            fail("Unable to create cache fixtures directory: " + cacheFixturesDir);
        }

        String rawManifest = readAssetText(instrContext.getAssets(), ASSET_FIXTURES_DIR + "/manifest.json");
        manifest = new Gson().fromJson(rawManifest, JsonObject.class);
        assertNotNull("manifest.json must parse cleanly", manifest);

        copyFixtureAsset(manifest.getAsJsonObject("audiobook").get("filename").getAsString());
        copyFixtureAsset(manifest.getAsJsonObject("ebook").get("filename").getAsString());
        copyFixtureAsset(manifest.getAsJsonObject("audiobookMetadataJson").get("filename").getAsString());
        copyFixtureAsset(manifest.getAsJsonObject("ebookMetadataJson").get("filename").getAsString());

        titleDao = new TitleDao(targetContext);
        chapterDao = new ChapterDao(targetContext);
        bookmarkNoteDao = new BookmarkNoteDao(targetContext);
        settingsDao = new SettingsDao(targetContext);

        resetAppState();
    }

    @After
    public void tearDown() {
        if (targetContext != null) {
            resetAppState();
        }
    }

    private void resetAppState() {
        runOnMainSync(() -> {
            SleepTimerController.getInstance().cancelManualTimer();
            PlaybackSessionManager.getInstance().stopAndClearSession(targetContext);
        });
        if (titleDao != null) {
            titleDao.deleteAll();
        }
        if (settingsDao != null) {
            settingsDao.setAudioMetadataSource(SettingsDao.METADATA_SOURCE_FILE);
            settingsDao.setReaderFontSizeSp(16);
            settingsDao.setReaderFontFamily("serif");
            settingsDao.setDefaultAudioSpeed(1.0f);
            settingsDao.setThemeMode(SettingsDao.THEME_DARK);
            settingsDao.setLanguageTag("");
        }
        deleteDirectory(new File(targetContext.getFilesDir(), "covers"));
    }

    @Test
    public void test01_ebookImportMetadataReadingBookmarksAndCompletion() {
        JsonObject eb = manifest.getAsJsonObject("ebook");
        File epubFile = new File(cacheFixturesDir, eb.get("filename").getAsString());
        Uri epubUri = Uri.fromFile(epubFile);

        Title imported = FileScanner.importSingleUri(targetContext, epubUri);
        assertTrue("Imported EPUB must be a Book", imported instanceof Book);
        Book book = (Book) imported;
        assertEquals(eb.get("title").getAsString(), book.getTitle());
        assertEquals(eb.get("author").getAsString(), book.getAuthor());
        assertEquals(Title.STATUS_TO_START, book.getStatus());
        assertEquals(eb.get("totalNodes").getAsInt(), book.getLenChapters());
        assertTrue(book.getTotalPages() >= eb.get("leafCount").getAsInt());
        assertTrue("Multi-chapter TO_START book should open chapter selector",
                NavigationFlowHelper.shouldOpenChapterSelector(book));

        verifyCoverUriValid(book.getCoverUri());

        Title duplicate = FileScanner.importSingleUri(targetContext, epubUri);
        assertNotNull(duplicate);
        assertEquals("Re-importing same URI must deduplicate", book.getId(), duplicate.getId());

        Book reloaded = titleDao.getBookWithChapters(book.getId());
        assertNotNull(reloaded);
        assertEquals(eb.get("rootCount").getAsInt(), reloaded.getChapters().size());
        List<Chapter> flat = Chapter.flattenTree(reloaded.getChapters());
        JsonArray expectedChapters = eb.getAsJsonArray("chapters");
        assertEquals(expectedChapters.size(), flat.size());

        List<JsonObject> leafManifests = new ArrayList<>();
        for (int i = 0; i < flat.size(); i++) {
            JsonObject exp = expectedChapters.get(i).getAsJsonObject();
            Chapter actual = flat.get(i);
            assertEquals(exp.get("index").getAsInt(), actual.getChapterIndex());
            assertEquals(exp.get("title").getAsString(), actual.getChapterTitle());
            assertEquals(exp.get("level").getAsInt(), actual.getLevel());
            if (exp.get("isLeaf").getAsBoolean()) {
                leafManifests.add(exp);
                assertTrue(actual.getContentText().contains(exp.get("expectedSnippet").getAsString()));
                assertTrue(actual.getContentText().contains("\n\n"));
                assertTrue(actual.getContentText().length() >= exp.get("minContentLength").getAsInt());
            } else {
                assertEquals("", actual.getContentText());
            }
        }
        assertEquals(eb.get("leafCount").getAsInt(), leafManifests.size());

        // 1. Verify LibraryActivity display and search filtering
        try (ActivityScenario<LibraryActivity> scenario = ActivityScenario.launch(LibraryActivity.class)) {
            waitUntil(UI_TIMEOUT_MS, "LibraryActivity shows imported ebook and author", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> {
                    List<String> texts = collectVisibleTexts(a.findViewById(R.id.gridLibraryBooks));
                    String countText = getText(a, R.id.tvLibraryCount);
                    ok.set(containsText(texts, eb.get("title").getAsString())
                            && containsText(texts, eb.get("author").getAsString())
                            && countText.contains("1"));
                });
                return ok.get();
            });

            String titleSubstring = eb.get("title").getAsString()
                    .substring(0, Math.min(8, eb.get("title").getAsString().length()));
            scenario.onActivity(a -> ((EditText) a.findViewById(R.id.etLibrarySearch)).setText(titleSubstring));
            waitUntil(UI_TIMEOUT_MS, "Library search keeps matching ebook", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> {
                    List<String> texts = collectVisibleTexts(a.findViewById(R.id.gridLibraryBooks));
                    ok.set(containsText(texts, eb.get("title").getAsString())
                            && a.findViewById(R.id.tvLibraryNoResults).getVisibility() != View.VISIBLE);
                });
                return ok.get();
            });

            scenario.onActivity(a -> ((EditText) a.findViewById(R.id.etLibrarySearch)).setText("ZZZ_NONEXISTENT_EBOOK_999"));
            waitUntil(UI_TIMEOUT_MS, "Library bogus search shows empty results state", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> ok.set(
                        a.findViewById(R.id.tvLibraryNoResults).getVisibility() == View.VISIBLE
                                && ((ViewGroup) a.findViewById(R.id.gridLibraryBooks)).getChildCount() == 0
                ));
                return ok.get();
            });
        }

        // 2. Insert bookmark & note, verify EbookChaptersActivity tree, search, and tabs
        int firstLeafIdx = leafManifests.get(0).get("index").getAsInt();
        String ebookBookmarkLabel = "Segnalibro E2E Cap. " + firstLeafIdx;
        String ebookNoteBody = "Nota E2E verificata " + eb.get("title").getAsString();
        bookmarkNoteDao.insert(new BookmarkNote(
                0, book.getId(), firstLeafIdx, BookmarkNote.TYPE_BOOKMARK,
                ebookBookmarkLabel, ebookBookmarkLabel, System.currentTimeMillis()
        ));
        bookmarkNoteDao.insert(new BookmarkNote(
                0, book.getId(), firstLeafIdx, BookmarkNote.TYPE_NOTE,
                "Pag. 1", ebookNoteBody, System.currentTimeMillis() + 10L
        ));

        Intent chaptersIntent = new Intent(targetContext, EbookChaptersActivity.class);
        chaptersIntent.putExtra(NavigationFlowHelper.EXTRA_TITLE_ID, book.getId());
        try (ActivityScenario<EbookChaptersActivity> scenario = ActivityScenario.launch(chaptersIntent)) {
            waitUntil(UI_TIMEOUT_MS, "EbookChaptersActivity binds metadata and counts", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> ok.set(
                        eb.get("title").getAsString().equals(getText(a, R.id.tvEbookSummaryTitle))
                                && eb.get("author").getAsString().equals(getText(a, R.id.tvEbookSummaryMeta))
                                && getText(a, R.id.btnIndexTabChapters).contains(String.valueOf(eb.get("totalNodes").getAsInt()))
                                && getText(a, R.id.btnIndexTabBookmarks).contains("1")
                                && getText(a, R.id.btnIndexTabNotes).contains("1")
                ));
                return ok.get();
            });

            // Expand all chapter nodes if collapsed and verify every node title renders
            scenario.onActivity(a -> {
                List<String> initial = collectVisibleTexts(a.findViewById(R.id.containerEbookChapters));
                if (!containsAllTitles(initial, expectedChapters)) {
                    a.findViewById(R.id.btnEbookToggleExpandAll).performClick();
                }
            });
            waitUntil(UI_TIMEOUT_MS, "Expanded ebook tree renders all chapters and subchapters", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> {
                    List<String> visible = collectVisibleTexts(a.findViewById(R.id.containerEbookChapters));
                    ok.set(containsAllTitles(visible, expectedChapters));
                });
                return ok.get();
            });

            // Search for last leaf chapter
            String lastLeafTitle = leafManifests.get(leafManifests.size() - 1).get("title").getAsString();
            scenario.onActivity(a -> ((EditText) a.findViewById(R.id.etIndexSearch)).setText(lastLeafTitle));
            waitUntil(UI_TIMEOUT_MS, "Ebook chapter search finds last leaf", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> {
                    List<String> visible = collectVisibleTexts(a.findViewById(R.id.containerEbookChapters));
                    ok.set(containsText(visible, lastLeafTitle));
                });
                return ok.get();
            });
            scenario.onActivity(a -> ((EditText) a.findViewById(R.id.etIndexSearch)).setText(""));

            // Bookmarks tab & Notes tab
            scenario.onActivity(a -> a.findViewById(R.id.btnIndexTabBookmarks).performClick());
            waitUntil(UI_TIMEOUT_MS, "Ebook bookmarks tab displays saved bookmark", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> ok.set(
                        containsText(collectVisibleTexts(a.findViewById(R.id.containerEbookChapters)), ebookBookmarkLabel)
                ));
                return ok.get();
            });

            scenario.onActivity(a -> a.findViewById(R.id.btnIndexTabNotes).performClick());
            waitUntil(UI_TIMEOUT_MS, "Ebook notes tab displays saved note", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> ok.set(
                        containsText(collectVisibleTexts(a.findViewById(R.id.containerEbookChapters)), ebookNoteBody)
                ));
                return ok.get();
            });
        }

        // 3. EbookReaderActivity: container resolution, typography HUD, navigation, and full completion
        Intent readerIntent = new Intent(targetContext, EbookReaderActivity.class);
        readerIntent.putExtra(NavigationFlowHelper.EXTRA_TITLE_ID, book.getId());
        readerIntent.putExtra(NavigationFlowHelper.EXTRA_CHAPTER_INDEX, 1);
        try (ActivityScenario<EbookReaderActivity> scenario = ActivityScenario.launch(readerIntent)) {
            JsonObject leaf0 = leafManifests.get(0);
            JsonObject leaf1 = leafManifests.get(1);

            waitUntil(UI_TIMEOUT_MS, "Reader opens first leaf chapter with prose", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> ok.set(
                        leaf0.get("title").getAsString().equals(getText(a, R.id.tvReaderChapterTitle))
                                && getText(a, R.id.tvReaderProseBody).contains(leaf0.get("expectedSnippet").getAsString())
                                && getText(a, R.id.tvReaderChapterPill).contains(eb.get("title").getAsString())
                ));
                return ok.get();
            });

            // Typography HUD
            scenario.onActivity(a -> a.findViewById(R.id.btnActionTypography).performClick());
            waitUntil(UI_TIMEOUT_MS, "Typography HUD becomes visible", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> ok.set(a.findViewById(R.id.typographyHud).getVisibility() == View.VISIBLE));
                return ok.get();
            });
            assertEquals(16, settingsDao.getReaderFontSizeSp());
            scenario.onActivity(a -> a.findViewById(R.id.btnFontIncrease).performClick());
            waitUntil(UI_TIMEOUT_MS, "Font size increases to 18sp", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> ok.set(
                        settingsDao.getReaderFontSizeSp() == 18
                                && getText(a, R.id.tvFontSizeLabel).contains("18")
                ));
                return ok.get();
            });
            scenario.onActivity(a -> a.findViewById(R.id.btnFontSans).performClick());
            waitUntil(UI_TIMEOUT_MS, "Font family changes to sans-serif", () ->
                    "sans-serif".equals(settingsDao.getReaderFontFamily()));

            // Advance leaf 0 -> leaf 1
            scenario.onActivity(a -> a.findViewById(R.id.btnCompleteChapterReader).performClick());
            waitUntil(UI_TIMEOUT_MS, "Reader advances to second leaf chapter", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> ok.set(
                        leaf1.get("title").getAsString().equals(getText(a, R.id.tvReaderChapterTitle))
                                && getText(a, R.id.tvReaderProseBody).contains(leaf1.get("expectedSnippet").getAsString())
                ));
                return ok.get();
            });
            Chapter ch0AfterAdvance = chapterDao.getChapter(book.getId(), leaf0.get("index").getAsInt());
            assertNotNull(ch0AfterAdvance);
            assertTrue("First leaf must be marked completed in DB", ch0AfterAdvance.isCompleted());

            // Previous leaf 1 -> leaf 0
            scenario.onActivity(a -> a.findViewById(R.id.btnPrevChapterReader).performClick());
            waitUntil(UI_TIMEOUT_MS, "Reader navigates back to first leaf chapter", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> ok.set(
                        leaf0.get("title").getAsString().equals(getText(a, R.id.tvReaderChapterTitle))
                                && getText(a, R.id.tvReaderProseBody).contains(leaf0.get("expectedSnippet").getAsString())
                ));
                return ok.get();
            });

            // Complete all leaves through the final leaf
            for (int i = 0; i < leafManifests.size() - 1; i++) {
                JsonObject nextLeaf = leafManifests.get(i + 1);
                scenario.onActivity(a -> a.findViewById(R.id.btnCompleteChapterReader).performClick());
                waitUntil(UI_TIMEOUT_MS, "Reader advances to leaf index " + nextLeaf.get("index").getAsInt(), () -> {
                    AtomicBoolean ok = new AtomicBoolean(false);
                    scenario.onActivity(a -> ok.set(
                            nextLeaf.get("title").getAsString().equals(getText(a, R.id.tvReaderChapterTitle))
                                    && getText(a, R.id.tvReaderProseBody).contains(nextLeaf.get("expectedSnippet").getAsString())
                    ));
                    return ok.get();
                });
            }

            // Final leaf click calls finish(); verify persisted completion via DAOs
            scenario.onActivity(a -> a.findViewById(R.id.btnCompleteChapterReader).performClick());
            waitUntil(UI_TIMEOUT_MS, "Book reaches STATUS_COMPLETED and 100% in SQLite", () -> {
                Title done = titleDao.getById(book.getId());
                return done != null
                        && Title.STATUS_COMPLETED.equals(done.getStatus())
                        && done.getProgressPercent() == 100
                        && done.isCurrentChapterCompleted();
            });

            Title completedTitle = titleDao.getById(book.getId());
            assertNotNull(completedTitle);
            assertFalse(NavigationFlowHelper.shouldOpenChapterSelector(completedTitle));

            List<Chapter> allDbChapters = chapterDao.getChaptersForTitle(book.getId());
            assertEquals(eb.get("totalNodes").getAsInt(), allDbChapters.size());
            for (Chapter ch : allDbChapters) {
                assertTrue("Chapter " + ch.getChapterIndex() + " (" + ch.getChapterTitle() + ") must be completed",
                        ch.isCompleted());
                assertEquals("Chapter " + ch.getChapterIndex() + " must have 100% progress",
                        100, ch.getProgressPercent());
            }
        }
    }

    @Test
    public void test02_ebookExternalMetadataJsonUpdatesMetadataAndPreservesProse() {
        JsonObject eb = manifest.getAsJsonObject("ebook");
        JsonObject ebMeta = manifest.getAsJsonObject("ebookMetadataJson");
        File epubFile = new File(cacheFixturesDir, eb.get("filename").getAsString());
        File jsonFile = new File(cacheFixturesDir, ebMeta.get("filename").getAsString());

        Title imported = FileScanner.importSingleUri(targetContext, Uri.fromFile(epubFile));
        assertTrue(imported instanceof Book);
        Book book = (Book) imported;

        MetadataJsonParser.ApplyResult res =
                MetadataJsonParser.applyJsonUriToTitle(targetContext, book, Uri.fromFile(jsonFile));
        assertTrue("Metadata JSON apply must succeed", res.success);
        assertEquals(ebMeta.get("totalNodes").getAsInt(), res.chapterCount);

        Book updated = titleDao.getBookWithChapters(book.getId());
        assertNotNull(updated);
        assertEquals(ebMeta.get("title").getAsString(), updated.getTitle());
        assertEquals(ebMeta.get("author").getAsString(), updated.getAuthor());
        assertEquals(ebMeta.get("totalPages").getAsInt(), updated.getTotalPages());

        List<Chapter> flat = Chapter.flattenTree(updated.getChapters());
        JsonArray origChapters = eb.getAsJsonArray("chapters");
        JsonArray metaChapters = ebMeta.getAsJsonArray("chapters");
        assertEquals(metaChapters.size(), flat.size());

        for (int i = 0; i < flat.size(); i++) {
            JsonObject mCh = metaChapters.get(i).getAsJsonObject();
            JsonObject oCh = origChapters.get(i).getAsJsonObject();
            Chapter actual = flat.get(i);
            assertEquals(mCh.get("title").getAsString(), actual.getChapterTitle());
            int startP = mCh.get("startPage").getAsInt();
            int endP = mCh.get("endPage").getAsInt();
            String expectedLabel = endP > startP ? ("p. " + startP + "\u2013" + endP) : ("p. " + startP);
            assertEquals(expectedLabel, actual.getPageOrDurationLabel());
            if (oCh.get("isLeaf").getAsBoolean()) {
                assertTrue(
                        "Prose snippet must be preserved after JSON metadata import",
                        actual.getContentText().contains(oCh.get("expectedSnippet").getAsString())
                );
            }
        }

        // Verify UI in EbookChaptersActivity reflects custom metadata JSON
        Intent chaptersIntent = new Intent(targetContext, EbookChaptersActivity.class);
        chaptersIntent.putExtra(NavigationFlowHelper.EXTRA_TITLE_ID, book.getId());
        try (ActivityScenario<EbookChaptersActivity> scenario = ActivityScenario.launch(chaptersIntent)) {
            waitUntil(UI_TIMEOUT_MS, "EbookChaptersActivity shows JSON-updated metadata", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> ok.set(
                        ebMeta.get("title").getAsString().equals(getText(a, R.id.tvEbookSummaryTitle))
                                && ebMeta.get("author").getAsString().equals(getText(a, R.id.tvEbookSummaryMeta))
                                && getText(a, R.id.tvEbookSummaryPages).contains(String.valueOf(ebMeta.get("totalPages").getAsInt()))
                ));
                return ok.get();
            });
        }

        // Verify UI in EbookReaderActivity shows renamed chapter title AND original EPUB prose
        int firstLeafIndex = ebMeta.get("firstLeafIndex").getAsInt();
        String expectedFirstLeafTitle = ebMeta.get("firstLeafTitle").getAsString();
        String expectedFirstLeafSnippet = findChapterSnippet(origChapters, firstLeafIndex);
        Intent readerIntent = new Intent(targetContext, EbookReaderActivity.class);
        readerIntent.putExtra(NavigationFlowHelper.EXTRA_TITLE_ID, book.getId());
        readerIntent.putExtra(NavigationFlowHelper.EXTRA_CHAPTER_INDEX, firstLeafIndex);
        try (ActivityScenario<EbookReaderActivity> scenario = ActivityScenario.launch(readerIntent)) {
            waitUntil(UI_TIMEOUT_MS, "Reader shows JSON chapter title with preserved EPUB prose", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> ok.set(
                        expectedFirstLeafTitle.equals(getText(a, R.id.tvReaderChapterTitle))
                                && getText(a, R.id.tvReaderProseBody).contains(expectedFirstLeafSnippet)
                ));
                return ok.get();
            });
        }
    }

    @Test
    public void test03_audiobookImportMetadataPlaybackSeekingChaptersAndReload() {
        JsonObject ab = manifest.getAsJsonObject("audiobook");
        JsonObject abMeta = manifest.getAsJsonObject("audiobookMetadataJson");
        File m4bFile = new File(cacheFixturesDir, ab.get("filename").getAsString());
        File jsonFile = new File(cacheFixturesDir, abMeta.get("filename").getAsString());

        Title imported = FileScanner.importSingleUri(targetContext, Uri.fromFile(m4bFile));
        assertTrue("Imported M4B must be an AudioBook", imported instanceof AudioBook);
        AudioBook audioBook = (AudioBook) imported;
        assertEquals(ab.get("title").getAsString(), audioBook.getTitle());
        assertEquals(ab.get("author").getAsString(), audioBook.getAuthor());
        assertEquals(ab.get("narrator").getAsString(), audioBook.getNarrator());
        long expectedDurMs = ab.get("totalDurationMs").getAsLong();
        assertTrue(
                "Total duration mismatch: expected ~" + expectedDurMs + " got " + audioBook.getTotalDurationMs(),
                Math.abs(expectedDurMs - audioBook.getTotalDurationMs()) <= 1500L
        );
        assertEquals(ab.get("totalNodes").getAsInt(), audioBook.getLenChapters());
        verifyCoverUriValid(audioBook.getCoverUri());

        List<Chapter> audioRoots = chapterDao.getChapterTreeForTitle(audioBook.getId());
        assertEquals(ab.get("rootCount").getAsInt(), audioRoots.size());
        List<Chapter> audioFlat = Chapter.flattenTree(audioRoots);
        JsonArray expectedChapters = ab.getAsJsonArray("chapters");
        assertEquals(expectedChapters.size(), audioFlat.size());

        List<JsonObject> leafManifests = new ArrayList<>();
        for (int i = 0; i < audioFlat.size(); i++) {
            JsonObject exp = expectedChapters.get(i).getAsJsonObject();
            Chapter actual = audioFlat.get(i);
            assertEquals(exp.get("index").getAsInt(), actual.getChapterIndex());
            assertEquals(exp.get("title").getAsString(), actual.getChapterTitle());
            assertEquals(exp.get("level").getAsInt(), actual.getLevel());
            assertTrue(Math.abs(exp.get("startMs").getAsLong() - actual.getAudioStartMs()) <= 100L);
            assertTrue(Math.abs(exp.get("rolledUpDurationMs").getAsLong() - actual.getAudioDurationMs()) <= 200L);
            if (exp.get("isLeaf").getAsBoolean()) {
                leafManifests.add(exp);
            }
        }
        assertEquals(ab.get("leafCount").getAsInt(), leafManifests.size());

        // 1. AudiobooksActivity display and search
        try (ActivityScenario<AudiobooksActivity> scenario = ActivityScenario.launch(AudiobooksActivity.class)) {
            waitUntil(UI_TIMEOUT_MS, "AudiobooksActivity displays title, author, and narrator", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> {
                    List<String> texts = collectVisibleTexts(a.findViewById(R.id.listAudiobooks));
                    ok.set(containsText(texts, ab.get("title").getAsString())
                            && containsText(texts, ab.get("author").getAsString())
                            && containsText(texts, ab.get("narrator").getAsString())
                            && getText(a, R.id.tvAudiobooksCount).contains("1"));
                });
                return ok.get();
            });

            scenario.onActivity(a -> ((EditText) a.findViewById(R.id.etAudioSearch)).setText(ab.get("narrator").getAsString()));
            waitUntil(UI_TIMEOUT_MS, "Audiobook search by narrator matches", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> {
                    List<String> texts = collectVisibleTexts(a.findViewById(R.id.listAudiobooks));
                    ok.set(containsText(texts, ab.get("title").getAsString())
                            && a.findViewById(R.id.tvAudioNoResults).getVisibility() != View.VISIBLE);
                });
                return ok.get();
            });

            scenario.onActivity(a -> ((EditText) a.findViewById(R.id.etAudioSearch)).setText("ZZZ_NONEXISTENT_AUDIO_999"));
            waitUntil(UI_TIMEOUT_MS, "Audiobook bogus search shows empty state", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> ok.set(
                        a.findViewById(R.id.tvAudioNoResults).getVisibility() == View.VISIBLE
                                && ((ViewGroup) a.findViewById(R.id.listAudiobooks)).getChildCount() == 0
                ));
                return ok.get();
            });
        }

        // 2. Bookmarks & notes + AudioChaptersActivity hierarchical tree
        JsonObject leaf0 = leafManifests.get(0);
        JsonObject leaf1 = leafManifests.get(1);
        JsonObject lastLeaf = leafManifests.get(leafManifests.size() - 1);

        String audioBookmarkLabel = "Segnalibro Audio E2E";
        String audioNoteBody = "Nota Audio E2E verificata";
        bookmarkNoteDao.insert(new BookmarkNote(
                0, audioBook.getId(), leaf0.get("index").getAsInt(), BookmarkNote.TYPE_BOOKMARK,
                "0:01", audioBookmarkLabel, System.currentTimeMillis()
        ));
        bookmarkNoteDao.insert(new BookmarkNote(
                0, audioBook.getId(), leaf0.get("index").getAsInt(), BookmarkNote.TYPE_NOTE,
                "0:02", audioNoteBody, System.currentTimeMillis() + 10L
        ));

        Intent audioChaptersIntent = new Intent(targetContext, AudioChaptersActivity.class);
        audioChaptersIntent.putExtra(NavigationFlowHelper.EXTRA_TITLE_ID, audioBook.getId());
        try (ActivityScenario<AudioChaptersActivity> scenario = ActivityScenario.launch(audioChaptersIntent)) {
            waitUntil(UI_TIMEOUT_MS, "AudioChaptersActivity displays metadata summary and chip counts", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> {
                    String meta = getText(a, R.id.tvAudioMetadataSummary);
                    ok.set(ab.get("title").getAsString().equals(getText(a, R.id.tvAudioChaptersTitle))
                            && meta.contains(ab.get("author").getAsString())
                            && meta.contains(ab.get("narrator").getAsString())
                            && getText(a, R.id.btnIndexTabChapters).contains(String.valueOf(ab.get("totalNodes").getAsInt()))
                            && getText(a, R.id.btnIndexTabBookmarks).contains("1")
                            && getText(a, R.id.btnIndexTabNotes).contains("1"));
                });
                return ok.get();
            });

            scenario.onActivity(a -> {
                List<String> initial = collectVisibleTexts(a.findViewById(R.id.containerAudioChapters));
                if (!containsAllTitles(initial, expectedChapters)) {
                    a.findViewById(R.id.btnAudioToggleExpandAll).performClick();
                }
            });
            waitUntil(UI_TIMEOUT_MS, "Expanded audio chapter tree renders all nodes", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> {
                    List<String> visible = collectVisibleTexts(a.findViewById(R.id.containerAudioChapters));
                    ok.set(containsAllTitles(visible, expectedChapters));
                });
                return ok.get();
            });

            scenario.onActivity(a -> a.findViewById(R.id.btnIndexTabBookmarks).performClick());
            waitUntil(UI_TIMEOUT_MS, "Audio bookmarks tab displays saved bookmark", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> ok.set(
                        containsText(collectVisibleTexts(a.findViewById(R.id.containerAudioChapters)), audioBookmarkLabel)
                ));
                return ok.get();
            });

            scenario.onActivity(a -> a.findViewById(R.id.btnIndexTabNotes).performClick());
            waitUntil(UI_TIMEOUT_MS, "Audio notes tab displays saved note", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> ok.set(
                        containsText(collectVisibleTexts(a.findViewById(R.id.containerAudioChapters)), audioNoteBody)
                ));
                return ok.get();
            });
        }

        // 3. AudioPlayerActivity: real ExoPlayer playback, seeking, next/prev chapter, speed, timer, persistence
        Intent playerIntent = new Intent(targetContext, AudioPlayerActivity.class);
        playerIntent.putExtra(NavigationFlowHelper.EXTRA_TITLE_ID, audioBook.getId());
        playerIntent.putExtra(NavigationFlowHelper.EXTRA_CHAPTER_INDEX, leaf0.get("index").getAsInt());
        playerIntent.putExtra(NavigationFlowHelper.EXTRA_AUTO_PLAY, true);
        playerIntent.putExtra(NavigationFlowHelper.EXTRA_SKIP_RESUME_REWIND, true);

        try (ActivityScenario<AudioPlayerActivity> scenario = ActivityScenario.launch(playerIntent)) {
            waitUntil(UI_TIMEOUT_MS, "AudioPlayerActivity binds title, narrator, and starts playback", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> {
                    PlaybackSessionManager sm = PlaybackSessionManager.getInstance();
                    ok.set(ab.get("title").getAsString().equals(getText(a, R.id.tvPlayerTitle))
                            && ab.get("narrator").getAsString().equals(getText(a, R.id.tvPlayerAuthor))
                            && sm.isPlaying()
                            && Math.abs(expectedDurMs - sm.getTotalDurationMs()) <= 1500L);
                });
                return ok.get();
            });

            // Verify real AAC decoding advances playback position
            AtomicReference<Long> pos0Ref = new AtomicReference<>(0L);
            runOnMainSync(() -> pos0Ref.set(PlaybackSessionManager.getInstance().getCurrentPositionMs()));
            waitUntil(6_000L, "ExoPlayer playback position advances by at least 400ms", () -> {
                AtomicReference<Long> cur = new AtomicReference<>(0L);
                runOnMainSync(() -> cur.set(PlaybackSessionManager.getInstance().getCurrentPositionMs()));
                return cur.get() >= pos0Ref.get() + 400L;
            });

            // Pause and seek inside leaf0 so chapter navigation assertions never race a boundary
            long leaf0AnchorMs = leaf0.get("startMs").getAsLong() + 500L;
            runOnMainSync(() -> {
                PlaybackSessionManager sm = PlaybackSessionManager.getInstance();
                sm.pause(targetContext);
                sm.seekToMs(leaf0AnchorMs);
            });
            waitUntil(UI_TIMEOUT_MS, "Player chapter pill shows leaf 0 title", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> ok.set(
                        getText(a, R.id.tvPlayerChapterPill).contains(leaf0.get("title").getAsString())
                ));
                return ok.get();
            });

            // Next chapter button
            scenario.onActivity(a -> a.findViewById(R.id.btnNextChapter).performClick());
            waitUntil(UI_TIMEOUT_MS, "Next chapter skips to leaf 1", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> {
                    PlaybackSessionManager sm = PlaybackSessionManager.getInstance();
                    Title active = sm.getActiveTitle();
                    ok.set(active != null
                            && active.getCurrentChapter() == leaf1.get("index").getAsInt()
                            && Math.abs(sm.getCurrentPositionMs() - leaf1.get("startMs").getAsLong()) <= 800L
                            && getText(a, R.id.tvPlayerChapterPill).contains(leaf1.get("title").getAsString()));
                });
                return ok.get();
            });

            // Previous chapter button
            scenario.onActivity(a -> a.findViewById(R.id.btnPrevChapter).performClick());
            waitUntil(UI_TIMEOUT_MS, "Previous chapter returns to leaf 0", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> {
                    PlaybackSessionManager sm = PlaybackSessionManager.getInstance();
                    Title active = sm.getActiveTitle();
                    ok.set(active != null
                            && active.getCurrentChapter() == leaf0.get("index").getAsInt()
                            && getText(a, R.id.tvPlayerChapterPill).contains(leaf0.get("title").getAsString()));
                });
                return ok.get();
            });

            // Seek into last leaf
            long lastSeekMs = lastLeaf.get("startMs").getAsLong() + 1000L;
            runOnMainSync(() -> PlaybackSessionManager.getInstance().seekToMs(lastSeekMs));
            waitUntil(UI_TIMEOUT_MS, "Seek updates current chapter to last leaf", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                runOnMainSync(() -> {
                    Title active = PlaybackSessionManager.getInstance().getActiveTitle();
                    ok.set(active != null
                            && active.getCurrentChapter() == lastLeaf.get("index").getAsInt()
                            && active.getProgressPercent() > 0);
                });
                return ok.get();
            });

            // Playback speed & sleep timer
            runOnMainSync(() -> PlaybackSessionManager.getInstance().setPlaybackSpeed(1.5f));
            waitUntil(UI_TIMEOUT_MS, "Playback speed updates to 1.5x", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> ok.set(
                        Math.abs(settingsDao.getDefaultAudioSpeed() - 1.5f) < 0.01f
                                && getText(a, R.id.tvPlayerSpeed).contains("1.5x")
                ));
                return ok.get();
            });

            scenario.onActivity(a -> {
                SleepTimerController timer = SleepTimerController.getInstance();
                timer.armManualTimer(a, 15);
                assertEquals(15, timer.getManualTimerMinutes());
                timer.cancelManualTimer();
                assertEquals(0, timer.getManualTimerMinutes());
            });

            // Persist playback state & verify DB
            runOnMainSync(() -> PlaybackSessionManager.getInstance().persistCurrentState());
            Title persistedAudio = titleDao.getById(audioBook.getId());
            assertTrue(persistedAudio instanceof AudioBook);
            assertEquals(Title.STATUS_IN_PROGRESS, persistedAudio.getStatus());
            assertEquals(lastLeaf.get("index").getAsInt(), persistedAudio.getCurrentChapter());
            assertTrue(((AudioBook) persistedAudio).getCurrentPositionMs() >= lastLeaf.get("startMs").getAsLong());
            assertTrue(persistedAudio.getProgressPercent() > 0);

            runOnMainSync(() -> PlaybackSessionManager.getInstance().stopAndClearSession(targetContext));
        }

        // 4. External Metadata JSON override & embedded M4B metadata reload
        Title reloadedForJson = titleDao.getById(audioBook.getId());
        assertTrue(reloadedForJson instanceof AudioBook);
        MetadataJsonParser.ApplyResult jsonRes =
                MetadataJsonParser.applyJsonUriToTitle(targetContext, reloadedForJson, Uri.fromFile(jsonFile));
        assertTrue("Audiobook JSON apply must succeed", jsonRes.success);
        assertEquals(abMeta.get("totalNodes").getAsInt(), jsonRes.chapterCount);

        AudioBook afterJson = (AudioBook) titleDao.getById(audioBook.getId());
        assertNotNull(afterJson);
        assertEquals(abMeta.get("title").getAsString(), afterJson.getTitle());
        assertEquals(abMeta.get("author").getAsString(), afterJson.getAuthor());
        assertEquals(abMeta.get("narrator").getAsString(), afterJson.getNarrator());
        List<Chapter> jsonRoots = chapterDao.getChapterTreeForTitle(audioBook.getId());
        assertEquals(abMeta.get("rootCount").getAsInt(), jsonRoots.size());
        assertEquals(abMeta.get("totalNodes").getAsInt(), Chapter.flattenTree(jsonRoots).size());
        assertEquals(abMeta.get("leafCount").getAsInt(), ChapterTreeHelper.collectLeafChapters(jsonRoots).size());
        assertEquals(abMeta.get("firstRootTitle").getAsString(), jsonRoots.get(0).getChapterTitle());
        assertEquals(abMeta.get("firstLeafTitle").getAsString(),
                ChapterTreeHelper.collectLeafChapters(jsonRoots).get(0).getChapterTitle());

        try (ActivityScenario<AudioChaptersActivity> scenario = ActivityScenario.launch(audioChaptersIntent)) {
            waitUntil(UI_TIMEOUT_MS, "AudioChaptersActivity displays JSON-overridden metadata", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> {
                    String meta = getText(a, R.id.tvAudioMetadataSummary);
                    List<String> visible = collectVisibleTexts(a.findViewById(R.id.containerAudioChapters));
                    ok.set(abMeta.get("title").getAsString().equals(getText(a, R.id.tvAudioChaptersTitle))
                            && meta.contains(abMeta.get("author").getAsString())
                            && meta.contains(abMeta.get("narrator").getAsString())
                            && containsText(visible, abMeta.get("firstRootTitle").getAsString()));
                });
                return ok.get();
            });
        }

        // Reload embedded M4B metadata back from file
        AudioBook toReloadEmbedded = (AudioBook) titleDao.getById(audioBook.getId());
        assertNotNull(toReloadEmbedded);
        MetadataJsonParser.ApplyResult reloadRes =
                FileScanner.reloadAudiobookEmbeddedMetadata(targetContext, toReloadEmbedded);
        assertTrue("Reload embedded M4B metadata must succeed", reloadRes.success);
        assertEquals(ab.get("totalNodes").getAsInt(), reloadRes.chapterCount);

        AudioBook restored = (AudioBook) titleDao.getById(audioBook.getId());
        assertNotNull(restored);
        assertEquals(ab.get("title").getAsString(), restored.getTitle());
        assertEquals(ab.get("author").getAsString(), restored.getAuthor());
        assertEquals(ab.get("narrator").getAsString(), restored.getNarrator());
        assertTrue(Math.abs(expectedDurMs - restored.getTotalDurationMs()) <= 1500L);
        List<Chapter> restoredRoots = chapterDao.getChapterTreeForTitle(audioBook.getId());
        assertEquals(ab.get("rootCount").getAsInt(), restoredRoots.size());
        assertEquals(ab.get("totalNodes").getAsInt(), Chapter.flattenTree(restoredRoots).size());
        assertEquals(ab.get("leafCount").getAsInt(), ChapterTreeHelper.collectLeafChapters(restoredRoots).size());
        assertEquals(expectedChapters.get(0).getAsJsonObject().get("title").getAsString(),
                restoredRoots.get(0).getChapterTitle());
    }

    @Test
    public void test04_profileSettingsDisplaysImportedCountsAndPersistsChanges() {
        File epubFile = new File(cacheFixturesDir, manifest.getAsJsonObject("ebook").get("filename").getAsString());
        File m4bFile = new File(cacheFixturesDir, manifest.getAsJsonObject("audiobook").get("filename").getAsString());

        Title book = FileScanner.importSingleUri(targetContext, Uri.fromFile(epubFile));
        Title audio = FileScanner.importSingleUri(targetContext, Uri.fromFile(m4bFile));
        assertTrue(book instanceof Book);
        assertTrue(audio instanceof AudioBook);

        assertEquals(1, titleDao.countByType(TitleEntry.TYPE_BOOK));
        assertEquals(1, titleDao.countByType(TitleEntry.TYPE_AUDIOBOOK));

        try (ActivityScenario<ProfileSettingsActivity> scenario = ActivityScenario.launch(ProfileSettingsActivity.class)) {
            waitUntil(UI_TIMEOUT_MS, "ProfileSettingsActivity shows 1 ebook and 1 audiobook count", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                scenario.onActivity(a -> ok.set(
                        getText(a, R.id.tvEbookFolderStats).contains("1")
                                && getText(a, R.id.tvAudioFolderStats).contains("1")
                ));
                return ok.get();
            });
        }
    }

    private void copyFixtureAsset(@NonNull String filename) throws IOException {
        File outFile = new File(cacheFixturesDir, filename);
        try (InputStream is = instrContext.getAssets().open(ASSET_FIXTURES_DIR + "/" + filename);
             FileOutputStream fos = new FileOutputStream(outFile)) {
            byte[] buf = new byte[8192];
            int read;
            while ((read = is.read(buf)) != -1) {
                fos.write(buf, 0, read);
            }
        }
        assertTrue("Copied fixture must be non-empty: " + filename, outFile.isFile() && outFile.length() > 0);
    }

    private static boolean assetExists(@NonNull AssetManager assets, @NonNull String path) {
        try (InputStream is = assets.open(path)) {
            return is != null;
        } catch (IOException e) {
            return false;
        }
    }

    @NonNull
    private static String readAssetText(@NonNull AssetManager assets, @NonNull String path) throws IOException {
        try (InputStream is = assets.open(path);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int read;
            while ((read = is.read(buf)) != -1) {
                out.write(buf, 0, read);
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static void verifyCoverUriValid(Uri coverUri) {
        assertNotNull("Cover URI must not be null", coverUri);
        assertEquals("file", coverUri.getScheme());
        String path = coverUri.getPath();
        assertNotNull(path);
        File coverFile = new File(path);
        assertTrue("Cover file must exist: " + path, coverFile.isFile() && coverFile.length() > 0);
        Bitmap bmp = BitmapFactory.decodeFile(path);
        assertNotNull("Cover image must decode as a valid Bitmap", bmp);
        assertTrue("Cover Bitmap dimensions must be positive", bmp.getWidth() > 0 && bmp.getHeight() > 0);
        bmp.recycle();
    }

    @NonNull
    private static String findChapterSnippet(@NonNull JsonArray chapters, int index) {
        for (int i = 0; i < chapters.size(); i++) {
            JsonObject ch = chapters.get(i).getAsJsonObject();
            if (ch.get("index").getAsInt() == index) {
                return ch.get("expectedSnippet").getAsString();
            }
        }
        throw new AssertionError("No chapter in manifest for index " + index);
    }

    @NonNull
    private static String getText(@NonNull Activity activity, int viewId) {
        TextView tv = activity.findViewById(viewId);
        if (tv == null || tv.getText() == null) {
            return "";
        }
        return tv.getText().toString();
    }

    @NonNull
    private static List<String> collectVisibleTexts(View root) {
        List<String> out = new ArrayList<>();
        collectVisibleTextsRecursive(root, out);
        return out;
    }

    private static void collectVisibleTextsRecursive(View view, @NonNull List<String> out) {
        if (view == null || view.getVisibility() != View.VISIBLE) {
            return;
        }
        if (view instanceof TextView) {
            CharSequence txt = ((TextView) view).getText();
            if (txt != null && txt.length() > 0) {
                out.add(txt.toString());
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectVisibleTextsRecursive(vg.getChildAt(i), out);
            }
        }
    }

    private static boolean containsText(@NonNull List<String> texts, @NonNull String needle) {
        for (String t : texts) {
            if (t.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsAllTitles(@NonNull List<String> visibleTexts, @NonNull JsonArray chapters) {
        for (int i = 0; i < chapters.size(); i++) {
            String title = chapters.get(i).getAsJsonObject().get("title").getAsString();
            if (!containsText(visibleTexts, title)) {
                return false;
            }
        }
        return true;
    }

    private interface BooleanSupplier {
        boolean getAsBoolean();
    }

    private static void waitUntil(long timeoutMs, @NonNull String description, @NonNull BooleanSupplier condition) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        Throwable lastError = null;
        while (SystemClock.elapsedRealtime() < deadline) {
            try {
                if (condition.getAsBoolean()) {
                    return;
                }
                lastError = null;
            } catch (Throwable t) {
                lastError = t;
            }
            SystemClock.sleep(100L);
        }
        if (lastError != null) {
            throw new AssertionError("Timed out waiting for: " + description, lastError);
        }
        fail("Timed out waiting for: " + description);
    }

    private static void runOnMainSync(@NonNull Runnable action) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(action);
    }

    private static void deleteDirectory(File dir) {
        if (dir == null || !dir.exists()) {
            return;
        }
        File[] children = dir.listFiles();
        if (children != null) {
            for (File child : children) {
                if (child.isDirectory()) {
                    deleteDirectory(child);
                } else {
                    //noinspection ResultOfMethodCallIgnored
                    child.delete();
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        dir.delete();
    }
}
