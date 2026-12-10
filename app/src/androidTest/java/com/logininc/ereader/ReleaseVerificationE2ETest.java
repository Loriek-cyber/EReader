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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Streamlined, layout-resilient E2E verification executed against the release-signed APK
 * using dynamically generated random ebook, audiobook, and external metadata JSON fixtures.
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
        assertTrue("Unable to create cache fixtures dir", cacheFixturesDir.mkdirs() || cacheFixturesDir.isDirectory());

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
    public void test01_ebookImportMetadataJsonAndScreens() {
        JsonObject eb = manifest.getAsJsonObject("ebook");
        JsonObject ebMeta = manifest.getAsJsonObject("ebookMetadataJson");
        File epubFile = new File(cacheFixturesDir, eb.get("filename").getAsString());
        File jsonFile = new File(cacheFixturesDir, ebMeta.get("filename").getAsString());
        Uri epubUri = Uri.fromFile(epubFile);

        // 1. Import EPUB & verify metadata, cover, deduplication, and chapter tree
        Title imported = FileScanner.importSingleUri(targetContext, epubUri);
        assertTrue("Imported EPUB must be a Book", imported instanceof Book);
        Book book = (Book) imported;
        assertEquals(eb.get("title").getAsString(), book.getTitle());
        assertEquals(eb.get("author").getAsString(), book.getAuthor());
        assertEquals(Title.STATUS_TO_START, book.getStatus());
        assertEquals(eb.get("totalNodes").getAsInt(), book.getLenChapters());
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
            }
        }
        assertEquals(eb.get("leafCount").getAsInt(), leafManifests.size());

        // 2. Bookmark & note persistence
        int firstLeafIdx = leafManifests.get(0).get("index").getAsInt();
        bookmarkNoteDao.insert(new BookmarkNote(
                0, book.getId(), firstLeafIdx, BookmarkNote.TYPE_BOOKMARK,
                "Segnalibro E2E", "Segnalibro E2E", System.currentTimeMillis()));
        bookmarkNoteDao.insert(new BookmarkNote(
                0, book.getId(), firstLeafIdx, BookmarkNote.TYPE_NOTE,
                "Pag. 1", "Nota E2E", System.currentTimeMillis() + 10L));
        assertEquals(1, bookmarkNoteDao.countByTitleAndType(book.getId(), BookmarkNote.TYPE_BOOKMARK));
        assertEquals(1, bookmarkNoteDao.countByTitleAndType(book.getId(), BookmarkNote.TYPE_NOTE));

        // 3. Verify Library, Chapters, and Reader screens launch & render real content
        try (ActivityScenario<LibraryActivity> s = ActivityScenario.launch(LibraryActivity.class)) {
            waitForWindowText(s, eb.get("title").getAsString(), "LibraryActivity displays ebook title");
        }

        Intent chaptersIntent = new Intent(targetContext, EbookChaptersActivity.class)
                .putExtra(NavigationFlowHelper.EXTRA_TITLE_ID, book.getId());
        try (ActivityScenario<EbookChaptersActivity> s = ActivityScenario.launch(chaptersIntent)) {
            waitForWindowText(s, eb.get("title").getAsString(), "EbookChaptersActivity displays ebook title");
        }

        Intent readerIntent = new Intent(targetContext, EbookReaderActivity.class)
                .putExtra(NavigationFlowHelper.EXTRA_TITLE_ID, book.getId())
                .putExtra(NavigationFlowHelper.EXTRA_CHAPTER_INDEX, firstLeafIdx);
        try (ActivityScenario<EbookReaderActivity> s = ActivityScenario.launch(readerIntent)) {
            waitForWindowText(s, leafManifests.get(0).get("expectedSnippet").getAsString(),
                    "EbookReaderActivity renders chapter prose");
        }

        // 4. External metadata JSON updates metadata while preserving chapter prose
        MetadataJsonParser.ApplyResult res =
                MetadataJsonParser.applyJsonUriToTitle(targetContext, book, Uri.fromFile(jsonFile));
        assertTrue("Ebook metadata JSON apply must succeed", res.success);
        assertEquals(ebMeta.get("totalNodes").getAsInt(), res.chapterCount);

        Book updated = titleDao.getBookWithChapters(book.getId());
        assertNotNull(updated);
        assertEquals(ebMeta.get("title").getAsString(), updated.getTitle());
        assertEquals(ebMeta.get("author").getAsString(), updated.getAuthor());
        assertEquals(ebMeta.get("totalPages").getAsInt(), updated.getTotalPages());

        List<Chapter> updatedFlat = Chapter.flattenTree(updated.getChapters());
        JsonArray metaChapters = ebMeta.getAsJsonArray("chapters");
        assertEquals(metaChapters.size(), updatedFlat.size());
        for (int i = 0; i < updatedFlat.size(); i++) {
            assertEquals(metaChapters.get(i).getAsJsonObject().get("title").getAsString(),
                    updatedFlat.get(i).getChapterTitle());
            JsonObject origCh = expectedChapters.get(i).getAsJsonObject();
            if (origCh.get("isLeaf").getAsBoolean()) {
                assertTrue("Prose preserved after JSON metadata import",
                        updatedFlat.get(i).getContentText().contains(origCh.get("expectedSnippet").getAsString()));
            }
        }
    }

    @Test
    public void test02_audiobookImportMetadataPlaybackAndScreens() {
        JsonObject ab = manifest.getAsJsonObject("audiobook");
        JsonObject abMeta = manifest.getAsJsonObject("audiobookMetadataJson");
        File m4bFile = new File(cacheFixturesDir, ab.get("filename").getAsString());
        File jsonFile = new File(cacheFixturesDir, abMeta.get("filename").getAsString());

        // 1. Import M4B & verify metadata, duration, cover, and chapter timestamps
        Title imported = FileScanner.importSingleUri(targetContext, Uri.fromFile(m4bFile));
        assertTrue("Imported M4B must be an AudioBook", imported instanceof AudioBook);
        AudioBook audioBook = (AudioBook) imported;
        assertEquals(ab.get("title").getAsString(), audioBook.getTitle());
        assertEquals(ab.get("author").getAsString(), audioBook.getAuthor());
        assertEquals(ab.get("narrator").getAsString(), audioBook.getNarrator());
        long expectedDurMs = ab.get("totalDurationMs").getAsLong();
        assertTrue("Duration mismatch", Math.abs(expectedDurMs - audioBook.getTotalDurationMs()) <= 1500L);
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
            if (exp.get("isLeaf").getAsBoolean()) {
                leafManifests.add(exp);
            }
        }
        assertEquals(ab.get("leafCount").getAsInt(), leafManifests.size());

        // 2. Verify Audiobooks & AudioChapters screens launch & render title
        try (ActivityScenario<AudiobooksActivity> s = ActivityScenario.launch(AudiobooksActivity.class)) {
            waitForWindowText(s, ab.get("title").getAsString(), "AudiobooksActivity displays audiobook title");
        }

        Intent chaptersIntent = new Intent(targetContext, AudioChaptersActivity.class)
                .putExtra(NavigationFlowHelper.EXTRA_TITLE_ID, audioBook.getId());
        try (ActivityScenario<AudioChaptersActivity> s = ActivityScenario.launch(chaptersIntent)) {
            waitForWindowText(s, ab.get("title").getAsString(), "AudioChaptersActivity displays audiobook title");
        }

        // 3. AudioPlayerActivity: real Media3 playback, seeking, speed, and DB persistence
        JsonObject leaf0 = leafManifests.get(0);
        JsonObject lastLeaf = leafManifests.get(leafManifests.size() - 1);
        Intent playerIntent = new Intent(targetContext, AudioPlayerActivity.class)
                .putExtra(NavigationFlowHelper.EXTRA_TITLE_ID, audioBook.getId())
                .putExtra(NavigationFlowHelper.EXTRA_CHAPTER_INDEX, leaf0.get("index").getAsInt())
                .putExtra(NavigationFlowHelper.EXTRA_AUTO_PLAY, true)
                .putExtra(NavigationFlowHelper.EXTRA_SKIP_RESUME_REWIND, true);

        try (ActivityScenario<AudioPlayerActivity> s = ActivityScenario.launch(playerIntent)) {
            waitForWindowText(s, ab.get("title").getAsString(), "AudioPlayerActivity displays audiobook title");

            waitUntil(UI_TIMEOUT_MS, "PlaybackSessionManager starts playing", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                runOnMainSync(() -> {
                    PlaybackSessionManager sm = PlaybackSessionManager.getInstance();
                    ok.set(sm.isPlaying() && Math.abs(expectedDurMs - sm.getTotalDurationMs()) <= 1500L);
                });
                return ok.get();
            });

            AtomicReference<Long> pos0 = new AtomicReference<>(0L);
            runOnMainSync(() -> pos0.set(PlaybackSessionManager.getInstance().getCurrentPositionMs()));
            waitUntil(6_000L, "ExoPlayer advances playback position", () -> {
                AtomicReference<Long> cur = new AtomicReference<>(0L);
                runOnMainSync(() -> cur.set(PlaybackSessionManager.getInstance().getCurrentPositionMs()));
                return cur.get() >= pos0.get() + 400L;
            });

            long lastSeekMs = lastLeaf.get("startMs").getAsLong() + 1000L;
            runOnMainSync(() -> {
                PlaybackSessionManager sm = PlaybackSessionManager.getInstance();
                sm.pause(targetContext);
                sm.seekToMs(lastSeekMs);
                sm.setPlaybackSpeed(1.5f);
            });

            waitUntil(UI_TIMEOUT_MS, "Seek updates active chapter to last leaf", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                runOnMainSync(() -> {
                    Title active = PlaybackSessionManager.getInstance().getActiveTitle();
                    ok.set(active != null && active.getCurrentChapter() == lastLeaf.get("index").getAsInt());
                });
                return ok.get();
            });

            runOnMainSync(() -> PlaybackSessionManager.getInstance().persistCurrentState());
            Title persisted = titleDao.getById(audioBook.getId());
            assertTrue(persisted instanceof AudioBook);
            assertEquals(Title.STATUS_IN_PROGRESS, persisted.getStatus());
            assertEquals(lastLeaf.get("index").getAsInt(), persisted.getCurrentChapter());
            assertTrue(Math.abs(settingsDao.getDefaultAudioSpeed() - 1.5f) < 0.01f);

            runOnMainSync(() -> PlaybackSessionManager.getInstance().stopAndClearSession(targetContext));
        }

        // 4. External metadata JSON override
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
        assertEquals(abMeta.get("leafCount").getAsInt(), ChapterTreeHelper.collectLeafChapters(jsonRoots).size());
    }

    @Test
    public void test03_profileSettingsLaunchesAndPersists() {
        File epubFile = new File(cacheFixturesDir, manifest.getAsJsonObject("ebook").get("filename").getAsString());
        File m4bFile = new File(cacheFixturesDir, manifest.getAsJsonObject("audiobook").get("filename").getAsString());

        assertTrue(FileScanner.importSingleUri(targetContext, Uri.fromFile(epubFile)) instanceof Book);
        assertTrue(FileScanner.importSingleUri(targetContext, Uri.fromFile(m4bFile)) instanceof AudioBook);
        assertEquals(1, titleDao.countByType(TitleEntry.TYPE_BOOK));
        assertEquals(1, titleDao.countByType(TitleEntry.TYPE_AUDIOBOOK));

        settingsDao.setReaderFontSizeSp(20);
        settingsDao.setThemeMode(SettingsDao.THEME_SEPIA);
        assertEquals(20, settingsDao.getReaderFontSizeSp());
        assertEquals(SettingsDao.THEME_SEPIA, settingsDao.getThemeMode());

        try (ActivityScenario<ProfileSettingsActivity> s = ActivityScenario.launch(ProfileSettingsActivity.class)) {
            waitUntil(UI_TIMEOUT_MS, "ProfileSettingsActivity renders content", () -> {
                AtomicBoolean ok = new AtomicBoolean(false);
                s.onActivity(a -> ok.set(!collectVisibleTexts(a.getWindow().getDecorView()).isEmpty()));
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
        File coverFile = new File(coverUri.getPath());
        assertTrue("Cover file must exist", coverFile.isFile() && coverFile.length() > 0);
        Bitmap bmp = BitmapFactory.decodeFile(coverFile.getAbsolutePath());
        assertNotNull("Cover bitmap must decode", bmp);
        assertTrue(bmp.getWidth() > 0 && bmp.getHeight() > 0);
        bmp.recycle();
    }

    private static <T extends Activity> void waitForWindowText(
            @NonNull ActivityScenario<T> scenario,
            @NonNull String expectedSubstring,
            @NonNull String description
    ) {
        waitUntil(UI_TIMEOUT_MS, description, () -> {
            AtomicBoolean ok = new AtomicBoolean(false);
            scenario.onActivity(a -> {
                for (String text : collectVisibleTexts(a.getWindow().getDecorView())) {
                    if (text.contains(expectedSubstring)) {
                        ok.set(true);
                        return;
                    }
                }
            });
            return ok.get();
        });
    }

    @NonNull
    private static List<String> collectVisibleTexts(View root) {
        List<String> out = new ArrayList<>();
        collectVisibleTextsRec(root, out);
        return out;
    }

    private static void collectVisibleTextsRec(View view, List<String> out) {
        if (view == null || view.getVisibility() != View.VISIBLE) {
            return;
        }
        if (view instanceof TextView) {
            CharSequence cs = ((TextView) view).getText();
            if (cs != null && cs.length() > 0) {
                out.add(cs.toString());
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectVisibleTextsRec(vg.getChildAt(i), out);
            }
        }
    }

    private interface Condition {
        boolean check();
    }

    private static void waitUntil(long timeoutMs, @NonNull String description, @NonNull Condition condition) {
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        AssertionError lastErr = null;
        while (SystemClock.uptimeMillis() < deadline) {
            try {
                if (condition.check()) {
                    return;
                }
            } catch (AssertionError err) {
                lastErr = err;
            }
            SystemClock.sleep(100L);
        }
        if (lastErr != null) {
            throw lastErr;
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
