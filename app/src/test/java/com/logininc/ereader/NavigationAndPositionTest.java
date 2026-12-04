package com.logininc.ereader;

import android.annotation.SuppressLint;
import android.media.AudioDeviceInfo;
import android.net.Uri;

import com.logininc.ereader.model.AudioBook;
import com.logininc.ereader.model.Book;
import com.logininc.ereader.model.Chapter;
import com.logininc.ereader.model.Title;
import com.logininc.ereader.service.AudioChapterTracker;
import com.logininc.ereader.service.BluetoothReconnectWatcher;
import com.logininc.ereader.service.PlaybackSessionManager;
import com.logininc.ereader.service.SleepTimerController;
import com.logininc.ereader.util.ChapterTreeHelper;
import com.logininc.ereader.util.ExternalFileImportHelper;
import com.logininc.ereader.util.FileScanner;
import com.logininc.ereader.util.IndexToolbarHelper;
import com.logininc.ereader.util.M4BParser;
import com.logininc.ereader.util.MiniPlayerSwipeHelper;
import com.logininc.ereader.util.Mp4ChapterParser;
import com.logininc.ereader.util.NavigationFlowHelper;
import com.logininc.ereader.util.PlayerGestureHelper;
import com.logininc.ereader.util.ReaderGestureHelper;
import com.logininc.ereader.util.ReadingGuideHelper;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class NavigationAndPositionTest {

    @Test
    public void multiChapterToStartRequiresChapterSelector() {
        Book book = new Book(1, "Test Book", 5, Uri.EMPTY);
        book.setStatus(Title.STATUS_TO_START);
        assertTrue(book.requiresChapterSelector());
        assertTrue(NavigationFlowHelper.shouldOpenChapterSelector(book));

        AudioBook audioBook = new AudioBook(2, "Test Audio", 10, Uri.EMPTY);
        audioBook.setStatus(Title.STATUS_TO_START);
        assertTrue(audioBook.requiresChapterSelector());
        assertTrue(NavigationFlowHelper.shouldOpenChapterSelector(audioBook));
    }

    @Test
    public void singleChapterToStartDoesNotRequireChapterSelector() {
        Book book = new Book(1, "Short Story", 1, Uri.EMPTY);
        book.setStatus(Title.STATUS_TO_START);
        assertFalse(book.requiresChapterSelector());
        assertFalse(NavigationFlowHelper.shouldOpenChapterSelector(book));
    }

    @Test
    public void inProgressTitleResumesDirectlyWithoutChapterSelector() {
        Book book = new Book(1, "Test Book", 12, Uri.EMPTY);
        book.setStatus(Title.STATUS_IN_PROGRESS);
        book.setCurrentChapter(3);
        book.setScrollY(1450);
        assertFalse(book.requiresChapterSelector());
        assertFalse(NavigationFlowHelper.shouldOpenChapterSelector(book));

        AudioBook audioBook = new AudioBook(2, "Test Audio", 8, Uri.EMPTY);
        audioBook.setStatus(Title.STATUS_IN_PROGRESS);
        audioBook.setCurrentChapter(4);
        audioBook.setCurrentPositionMs(95_000L);
        assertFalse(audioBook.requiresChapterSelector());
        assertFalse(NavigationFlowHelper.shouldOpenChapterSelector(audioBook));
    }

    @Test
    public void completedTitleDoesNotForceChapterSelector() {
        Book book = new Book(1, "Done Book", 6, Uri.EMPTY);
        book.setStatus(Title.STATUS_COMPLETED);
        assertFalse(book.requiresChapterSelector());
    }

    @Test
    public void bookAndAudioBookPositionBoundsArePreserved() {
        Book book = new Book(1, "Test Book", 5, Uri.EMPTY);
        book.setScrollY(1200);
        book.setScrollMaxHeight(4800);
        book.setViewportHeight(800);
        book.setCharOffset(345);
        book.setScrollPermille(3000);
        assertEquals(1200, book.getScrollY());
        assertEquals(4800, book.getScrollMaxHeight());
        assertEquals(800, book.getViewportHeight());
        assertEquals(345, book.getCharOffset());
        assertEquals(3000, book.getScrollPermille());

        AudioBook audioBook = new AudioBook(2, "Test Audio", 5, Uri.EMPTY);
        audioBook.setCurrentPositionMs(123_456L);
        audioBook.setTotalDurationMs(600_000L);
        assertEquals(123_456L, audioBook.getCurrentPositionMs());
        assertEquals(600_000L, audioBook.getTotalDurationMs());
    }

    @Test
    public void extractReadableTextPreservesParagraphBreaks() {
        String html = "<html><body><h1>Capitolo 1</h1><p>Primo paragrafo.</p><p>Secondo paragrafo.</p></body></html>";
        String extracted = FileScanner.extractReadableText(html, null);
        assertTrue(extracted.contains("Capitolo 1"));
        assertTrue(extracted.contains("Primo paragrafo."));
        assertTrue(extracted.contains("Secondo paragrafo."));
        assertTrue("Expected paragraph breaks in extracted text", extracted.contains("\n\n"));
    }

    @Test
    public void extractReadableTextScopesToFragmentId() {
        String html = "<html><body>"
                + "<h2 id=\"s1\">Sezione 1</h2><p>Testo uno.</p>"
                + "<h2 id=\"s2\">Sezione 2</h2><p>Testo due.</p>"
                + "</body></html>";
        String sec1 = FileScanner.extractReadableText(html, "s1");
        String sec2 = FileScanner.extractReadableText(html, "s2");
        assertTrue(sec1.contains("Sezione 1"));
        assertTrue(sec1.contains("Testo uno."));
        assertFalse(sec1.contains("Testo due."));
        assertTrue(sec2.contains("Sezione 2"));
        assertTrue(sec2.contains("Testo due."));
        assertFalse(sec2.contains("Testo uno."));
    }

    @Test
    public void sleepTimerOvernightWindowWorks() {
        // 22:30 (1350) -> 07:00 (420)
        assertTrue(SleepTimerController.isWithinNightWindow(1400, 1350, 420));
        assertTrue(SleepTimerController.isWithinNightWindow(120, 1350, 420));
        assertFalse(SleepTimerController.isWithinNightWindow(600, 1350, 420));
        assertTrue(SleepTimerController.shouldScheduleTimer(false, 600, 1350, 420, true));
        assertFalse(SleepTimerController.shouldScheduleTimer(false, 1400, 1350, 420, false));
    }

    @Test
    public void audioProgressPercentNeverSticksAtZeroOnceStarted() {
        assertEquals(0, PlaybackSessionManager.computeProgressPercent(0L, 36_000_000L));
        assertEquals(1, PlaybackSessionManager.computeProgressPercent(15_000L, 36_000_000L));
        assertEquals(50, PlaybackSessionManager.computeProgressPercent(18_000_000L, 36_000_000L));
        assertEquals(99, PlaybackSessionManager.computeProgressPercent(35_999_000L, 36_000_000L));
        assertEquals(100, PlaybackSessionManager.computeProgressPercent(36_000_000L, 36_000_000L));
    }

    @Test
    public void chapterTreeLeafNavigationSkipsSectionContainers() {
        Chapter part1 = new Chapter(1, 1, 0, 1, 0, 0, "Parte 1", "", "", "", "", "", "", 0, 0, 0, false);
        Chapter sec11 = new Chapter(2, 1, 1, 2, 1, 0, "Sezione 1.1", "", "", "", "", "", "", 0, 0, 0, false);
        Chapter leaf111 = new Chapter(3, 1, 2, 3, 2, 0, "Foglia 1.1.1", "", "", "", "", "Testo A", "", 0, 0, 0, false);
        Chapter leaf112 = new Chapter(4, 1, 2, 4, 2, 1, "Foglia 1.1.2", "", "", "", "", "Testo B", "", 0, 0, 0, false);
        sec11.addChild(leaf111);
        sec11.addChild(leaf112);
        part1.addChild(sec11);

        Chapter part2 = new Chapter(5, 1, 0, 5, 0, 1, "Parte 2", "", "", "", "", "", "", 0, 0, 0, false);
        Chapter leaf21 = new Chapter(6, 1, 5, 6, 1, 0, "Foglia 2.1", "", "", "", "", "Testo C", "", 0, 0, 0, false);
        part2.addChild(leaf21);

        List<Chapter> roots = Arrays.asList(part1, part2);

        List<Chapter> leaves = ChapterTreeHelper.collectLeafChapters(roots);
        assertEquals(3, leaves.size());
        assertEquals(3, leaves.get(0).getChapterIndex());
        assertEquals(4, leaves.get(1).getChapterIndex());
        assertEquals(6, leaves.get(2).getChapterIndex());

        // Clicking/resolving a container descends to its first leaf
        assertEquals(3, ChapterTreeHelper.resolveNearestLeafIndex(roots, 1));
        assertEquals(3, ChapterTreeHelper.resolveNearestLeafIndex(roots, 2));
        assertEquals(6, ChapterTreeHelper.resolveNearestLeafIndex(roots, 5));

        // Next/Previous leaf skips container index 5 (Parte 2)
        assertEquals(4, ChapterTreeHelper.findNextLeafIndex(roots, 3));
        assertEquals(6, ChapterTreeHelper.findNextLeafIndex(roots, 4));
        assertEquals(-1, ChapterTreeHelper.findNextLeafIndex(roots, 6));

        assertEquals(4, ChapterTreeHelper.findPreviousLeafIndex(roots, 6));
        assertEquals(3, ChapterTreeHelper.findPreviousLeafIndex(roots, 4));
        assertEquals(-1, ChapterTreeHelper.findPreviousLeafIndex(roots, 3));
    }

    @Test
    public void attachHtmlSectionsExtractsNestedSectionsRecursively() {
        String html = "<html><body>"
                + "<section id=\"s1\"><h2>Sezione 1</h2>"
                + "  <section id=\"s1a\"><h3>Sottosezione 1A</h3><p>Contenuto 1A</p></section>"
                + "  <section id=\"s1b\"><h3>Sottosezione 1B</h3><p>Contenuto 1B</p></section>"
                + "</section>"
                + "<section id=\"s2\"><h2>Sezione 2</h2><p>Contenuto 2</p></section>"
                + "</body></html>";

        Chapter root = new Chapter(0, 0, 0, 1, 0, 0, "Capitolo 1", "", "ch1.xhtml", "", "", "", "", 0, 0, 0, false);
        int[] counter = {2};
        FileScanner.attachHtmlSectionsIfPresent(root, html, "ch1.xhtml", 0, counter);

        assertEquals(2, root.getChildren().size());
        Chapter s1 = root.getChildren().get(0);
        Chapter s2 = root.getChildren().get(1);
        assertEquals("Sezione 1", s1.getChapterTitle());
        assertEquals(2, s1.getChildren().size());
        assertEquals("Sottosezione 1A", s1.getChildren().get(0).getChapterTitle());
        assertTrue(s1.getChildren().get(0).getContentText().contains("Contenuto 1A"));
        assertEquals("Sottosezione 1B", s1.getChildren().get(1).getChapterTitle());
        assertEquals("Sezione 2", s2.getChapterTitle());
        assertTrue(s2.getContentText().contains("Contenuto 2"));
    }

    @Test
    public void mp4QuickTimeTextSampleDecodesUtf8AndUtf16() {
        byte[] utf8Title = "Prologo: L'inizio".getBytes(StandardCharsets.UTF_8);
        byte[] qtSample = new byte[2 + utf8Title.length + 12]; // with trailing encd atom bytes
        qtSample[0] = (byte) ((utf8Title.length >> 8) & 0xFF);
        qtSample[1] = (byte) (utf8Title.length & 0xFF);
        System.arraycopy(utf8Title, 0, qtSample, 2, utf8Title.length);
        assertEquals("Prologo: L'inizio", Mp4ChapterParser.decodeQuickTimeTextSample(qtSample));

        byte[] utf16Title = "Capitolo II".getBytes(StandardCharsets.UTF_16BE);
        byte[] qtUtf16 = new byte[4 + utf16Title.length];
        int len = 2 + utf16Title.length;
        qtUtf16[0] = (byte) ((len >> 8) & 0xFF);
        qtUtf16[1] = (byte) (len & 0xFF);
        qtUtf16[2] = (byte) 0xFE;
        qtUtf16[3] = (byte) 0xFF;
        System.arraycopy(utf16Title, 0, qtUtf16, 4, utf16Title.length);
        assertEquals("Capitolo II", Mp4ChapterParser.decodeQuickTimeTextSample(qtUtf16));
    }

    @Test
    public void mp4ChapterMergePrefersRealTitlesOverGenericOnes() {
        List<Mp4ChapterParser.ParsedChapter> qt = Arrays.asList(
                new Mp4ChapterParser.ParsedChapter(0L, 60_000L, "Chapter 1"),
                new Mp4ChapterParser.ParsedChapter(60_000L, 90_000L, "Il Viaggio")
        );
        List<Mp4ChapterParser.ParsedChapter> nero = Arrays.asList(
                new Mp4ChapterParser.ParsedChapter(0L, 0L, "Introduzione"),
                new Mp4ChapterParser.ParsedChapter(60_000L, 0L, "Chapter 2")
        );
        List<Mp4ChapterParser.ParsedChapter> merged = Mp4ChapterParser.mergeBestChapters(qt, nero);
        assertEquals(2, merged.size());
        assertEquals("Introduzione", merged.get(0).title);
        assertEquals("Il Viaggio", merged.get(1).title);
    }

    @Test
    public void vorbisCommentChaptersAreParsedInOrder() {
        Map<String, String> comments = new HashMap<>();
        comments.put("CHAPTER001", "00:00:00.000");
        comments.put("CHAPTER001NAME", "Prologo");
        comments.put("CHAPTER002", "00:05:30.500");
        comments.put("CHAPTER002NAME", "Capitolo Uno");

        List<Mp4ChapterParser.ParsedChapter> chapters = M4BParser.parseVorbisChapters(comments);
        assertEquals(2, chapters.size());
        assertEquals(0L, chapters.get(0).startMs);
        assertEquals("Prologo", chapters.get(0).title);
        assertEquals(330_500L, chapters.get(1).startMs);
        assertEquals("Capitolo Uno", chapters.get(1).title);
    }

    @Test
    public void resumeRewindClampsToZeroAndChapterStartAndSupportsOff() {
        assertEquals(25_000L, PlaybackSessionManager.applyResumeRewindMs(30_000L, 5));
        assertEquals(0L, PlaybackSessionManager.applyResumeRewindMs(3_000L, 10));
        assertEquals(30_000L, PlaybackSessionManager.applyResumeRewindMs(30_000L, 0));
        // Never jumps back before the current chapter's start timestamp
        assertEquals(120_000L, PlaybackSessionManager.applyResumeRewindMs(120_000L, 5, 120_000L));
        assertEquals(120_000L, PlaybackSessionManager.applyResumeRewindMs(122_000L, 5, 120_000L));
        assertEquals(125_000L, PlaybackSessionManager.applyResumeRewindMs(130_000L, 5, 120_000L));
    }

    @Test
    @SuppressLint("InlinedApi")
    public void bluetoothOutputTypeDetectionDistinguishesHeadsetsFromBuiltInSpeakers() {
        assertTrue(BluetoothReconnectWatcher.isBluetoothOutputType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP));
        assertTrue(BluetoothReconnectWatcher.isBluetoothOutputType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO));
        assertTrue(BluetoothReconnectWatcher.isBluetoothOutputType(AudioDeviceInfo.TYPE_HEARING_AID));
        assertTrue(BluetoothReconnectWatcher.isBluetoothOutputType(AudioDeviceInfo.TYPE_BLE_HEADSET));
        assertTrue(BluetoothReconnectWatcher.isBluetoothOutputType(AudioDeviceInfo.TYPE_BLE_SPEAKER));

        assertFalse(BluetoothReconnectWatcher.isBluetoothOutputType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER));
        assertFalse(BluetoothReconnectWatcher.isBluetoothOutputType(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE));
        assertFalse(BluetoothReconnectWatcher.isBluetoothOutputType(AudioDeviceInfo.TYPE_WIRED_HEADPHONES));
    }

    @Test
    public void audioChapterTrackerFindsTimedAndZeroDurationChaptersByPosition() {
        List<Chapter> timed = Arrays.asList(
                new Chapter(1, 1, 0, 1, 0, 0, "Ch 1", "", "", "", "", "", "", 0L, 60_000L, 0, false),
                new Chapter(2, 1, 0, 2, 0, 1, "Ch 2", "", "", "", "", "", "", 60_000L, 60_000L, 0, false),
                new Chapter(3, 1, 0, 3, 0, 2, "Ch 3", "", "", "", "", "", "", 120_000L, 60_000L, 0, false)
        );
        Chapter c1 = AudioChapterTracker.findChapterAtPosition(timed, 15_000L);
        Chapter c2 = AudioChapterTracker.findChapterAtPosition(timed, 60_000L);
        Chapter c3 = AudioChapterTracker.findChapterAtPosition(timed, 175_000L);
        assertNotNull(c1);
        assertNotNull(c2);
        assertNotNull(c3);
        assertEquals(1, c1.getChapterIndex());
        assertEquals(2, c2.getChapterIndex());
        assertEquals(3, c3.getChapterIndex());

        List<Chapter> zeroDur = Arrays.asList(
                new Chapter(1, 1, 0, 1, 0, 0, "Ch 1", "", "", "", "", "", "", 0L, 0L, 0, false),
                new Chapter(2, 1, 0, 2, 0, 1, "Ch 2", "", "", "", "", "", "", 45_000L, 0L, 0, false),
                new Chapter(3, 1, 0, 3, 0, 2, "Ch 3", "", "", "", "", "", "", 90_000L, 0L, 0, false)
        );
        assertEquals(1, AudioChapterTracker.findChapterAtPosition(zeroDur, 20_000L).getChapterIndex());
        assertEquals(2, AudioChapterTracker.findChapterAtPosition(zeroDur, 50_000L).getChapterIndex());
        assertEquals(3, AudioChapterTracker.findChapterAtPosition(zeroDur, 95_000L).getChapterIndex());
    }

    @Test
    public void chapterSeekTargetClampsOutOfBoundsToStartAndPreservesInBounds() {
        assertEquals(75_000L, PlaybackSessionManager.resolveChapterSeekTargetMs(75_000L, 60_000L, 60_000L));
        assertEquals(60_000L, PlaybackSessionManager.resolveChapterSeekTargetMs(10_000L, 60_000L, 60_000L));
        assertEquals(60_000L, PlaybackSessionManager.resolveChapterSeekTargetMs(120_000L, 60_000L, 60_000L));
        assertEquals(125_000L, PlaybackSessionManager.resolveChapterSeekTargetMs(125_000L, 120_000L, 0L));
    }

    @Test
    public void miniPlayerSwipeClassifierSupportsAudioAndEbookGestures() {
        assertEquals(
                MiniPlayerSwipeHelper.SwipeAction.DISMISS,
                MiniPlayerSwipeHelper.classifySwipe(true, false, 120f, 100f, 900f, 2f)
        );
        assertEquals(
                MiniPlayerSwipeHelper.SwipeAction.EXPAND,
                MiniPlayerSwipeHelper.classifySwipe(true, false, -80f, -200f, 900f, 2f)
        );
        assertEquals(
                MiniPlayerSwipeHelper.SwipeAction.NEXT_CHAPTER,
                MiniPlayerSwipeHelper.classifySwipe(true, true, -140f, -300f, 900f, 2f)
        );
        assertEquals(
                MiniPlayerSwipeHelper.SwipeAction.PREV_CHAPTER,
                MiniPlayerSwipeHelper.classifySwipe(true, true, 140f, 300f, 900f, 2f)
        );
        assertEquals(
                MiniPlayerSwipeHelper.SwipeAction.DISMISS,
                MiniPlayerSwipeHelper.classifySwipe(false, true, -350f, -400f, 900f, 2f)
        );
        assertEquals(
                MiniPlayerSwipeHelper.SwipeAction.NONE,
                MiniPlayerSwipeHelper.classifySwipe(true, true, 20f, 100f, 900f, 2f)
        );
    }

    @Test
    public void playerSwipeDownAndArtworkGesturesClassifyCorrectly() {
        float density = 2f;
        // Distance threshold = max(96*2=192, 1600*0.22=352) -> 352px; velocity threshold = dy > 56 && vy > 1800
        assertTrue(PlayerGestureHelper.shouldCollapseOnSwipeDown(400f, 100f, 1600f, density));
        assertTrue(PlayerGestureHelper.shouldCollapseOnSwipeDown(70f, 2100f, 1600f, density));
        assertFalse(PlayerGestureHelper.shouldCollapseOnSwipeDown(120f, 400f, 1600f, density));
        assertFalse(PlayerGestureHelper.shouldCollapseOnSwipeDown(-200f, -1500f, 1600f, density));

        assertEquals(
                PlayerGestureHelper.ArtworkSwipeAction.NEXT_CHAPTER,
                PlayerGestureHelper.classifyArtworkSwipe(-130f, -200f, density)
        );
        assertEquals(
                PlayerGestureHelper.ArtworkSwipeAction.NEXT_CHAPTER,
                PlayerGestureHelper.classifyArtworkSwipe(-50f, -1700f, density)
        );
        assertEquals(
                PlayerGestureHelper.ArtworkSwipeAction.PREV_CHAPTER,
                PlayerGestureHelper.classifyArtworkSwipe(130f, 200f, density)
        );
        assertEquals(
                PlayerGestureHelper.ArtworkSwipeAction.NONE,
                PlayerGestureHelper.classifyArtworkSwipe(30f, 200f, density)
        );

        assertTrue(PlayerGestureHelper.isLeftHalfTap(100f, 460f));
        assertFalse(PlayerGestureHelper.isLeftHalfTap(350f, 460f));
        assertFalse(PlayerGestureHelper.isLeftHalfTap(0f, 0f));
    }

    @Test
    public void indexToolbarHorizontalSwipeSwitchesTabsWithinBounds() {
        float density = 2f;
        // Swipe left advances tab up to TAB_COUNT - 1
        assertEquals(1, IndexToolbarHelper.resolveTabAfterHorizontalSwipe(0, 3, -140f, 10f, -200f, density));
        assertEquals(2, IndexToolbarHelper.resolveTabAfterHorizontalSwipe(1, 3, -60f, 5f, -1700f, density));
        assertEquals(2, IndexToolbarHelper.resolveTabAfterHorizontalSwipe(2, 3, -160f, 5f, -1800f, density));

        // Swipe right retreats tab down to 0
        assertEquals(1, IndexToolbarHelper.resolveTabAfterHorizontalSwipe(2, 3, 140f, 10f, 200f, density));
        assertEquals(0, IndexToolbarHelper.resolveTabAfterHorizontalSwipe(0, 3, 140f, 10f, 200f, density));

        // Vertical-dominant drags must never switch tabs
        assertEquals(1, IndexToolbarHelper.resolveTabAfterHorizontalSwipe(1, 3, -140f, 120f, -1900f, density));
        assertEquals(1, IndexToolbarHelper.resolveTabAfterHorizontalSwipe(1, 3, 30f, 5f, 200f, density));
    }

    @Test
    public void readingGuideMathEncodesDecodesScrollsAndAutoScrolls() {
        String encoded = ReadingGuideHelper.encodeMarker(4, 1234, 0.5678f);
        ReadingGuideHelper.MarkerPosition decoded = ReadingGuideHelper.decodeMarker(encoded);
        assertNotNull(decoded);
        assertEquals(4, decoded.chapterIndex);
        assertEquals(1234, decoded.charOffset);
        assertEquals(0.5678f, decoded.verticalFraction, 0.001f);

        assertNull(ReadingGuideHelper.decodeMarker(null));
        assertNull(ReadingGuideHelper.decodeMarker(""));
        assertNull(ReadingGuideHelper.decodeMarker("bad"));
        assertNull(ReadingGuideHelper.decodeMarker("0:10:0.5"));
        assertNull(ReadingGuideHelper.decodeMarker("1:-5:0.5"));

        assertEquals(ReadingGuideHelper.MIN_VIEWPORT_FRACTION,
                ReadingGuideHelper.clampViewportFraction(0.01f), 0.0001f);
        assertEquals(ReadingGuideHelper.MAX_VIEWPORT_FRACTION,
                ReadingGuideHelper.clampViewportFraction(0.99f), 0.0001f);
        assertEquals(0.50f, ReadingGuideHelper.clampViewportFraction(0.50f), 0.0001f);

        // Place line center (1000 + 20 = 1020) at 34% of 1000px viewport (340px) -> scrollY = 680
        assertEquals(680, ReadingGuideHelper.computeTargetScrollYForLine(1000, 40, 1000, 0.34f, 3000));
        // Clamps to [0, maxScrollY]
        assertEquals(0, ReadingGuideHelper.computeTargetScrollYForLine(50, 40, 1000, 0.50f, 3000));
        assertEquals(900, ReadingGuideHelper.computeTargetScrollYForLine(2000, 40, 1000, 0.34f, 900));

        float density = 2f;
        assertTrue(ReadingGuideHelper.computeAutoScrollDeltaPx(40f, 1600, 100f, 120f, density) < 0);
        assertEquals(0, ReadingGuideHelper.computeAutoScrollDeltaPx(800f, 1600, 100f, 120f, density));
        assertTrue(ReadingGuideHelper.computeAutoScrollDeltaPx(1480f, 1600, 100f, 120f, density) > 0);

        assertEquals(-1, ReadingGuideHelper.resolveOffscreenDirection(-80f, -10f, 1600));
        assertEquals(1, ReadingGuideHelper.resolveOffscreenDirection(1650f, 1700f, 1600));
        assertEquals(0, ReadingGuideHelper.resolveOffscreenDirection(200f, 240f, 1600));
    }

    @Test
    public void readerGestureClassifierHandlesHorizontalSwipeAndPinchSteps() {
        float density = 2f;
        assertEquals(
                ReaderGestureHelper.HorizontalAction.NEXT,
                ReaderGestureHelper.classifyHorizontalSwipe(-260f, 20f, -300f, 1000f, density)
        );
        assertEquals(
                ReaderGestureHelper.HorizontalAction.PREV,
                ReaderGestureHelper.classifyHorizontalSwipe(260f, 15f, 300f, 1000f, density)
        );
        // Fast horizontal fling (> 950*2 = 1900 px/s) with > 40*2 = 80px distance
        assertEquals(
                ReaderGestureHelper.HorizontalAction.NEXT,
                ReaderGestureHelper.classifyHorizontalSwipe(-100f, 10f, -2100f, 1000f, density)
        );
        // Diagonal/vertical scroll rejected when |dx| <= |dy| * 2
        assertEquals(
                ReaderGestureHelper.HorizontalAction.NONE,
                ReaderGestureHelper.classifyHorizontalSwipe(-250f, 150f, -2500f, 1000f, density)
        );

        assertEquals(2, ReaderGestureHelper.resolvePinchFontStep(1.15f));
        assertEquals(-2, ReaderGestureHelper.resolvePinchFontStep(0.86f));
        assertEquals(0, ReaderGestureHelper.resolvePinchFontStep(1.04f));
    }

    @Test
    public void externalFileImportHelperDetectsFormatsInfersExtensionsAndBuildsStableNames() {
        assertTrue(ExternalFileImportHelper.isSupportedExternalFile("romanzo.epub", null));
        assertTrue(ExternalFileImportHelper.isSupportedExternalFile("manuale.pdf", null));
        assertTrue(ExternalFileImportHelper.isSupportedExternalFile("audiolibro.m4b", null));
        assertTrue(ExternalFileImportHelper.isSupportedExternalFile("file", "application/epub+zip"));
        assertTrue(ExternalFileImportHelper.isSupportedExternalFile("file", "application/epub"));
        assertTrue(ExternalFileImportHelper.isSupportedExternalFile("file", "application/pdf"));
        assertTrue(ExternalFileImportHelper.isSupportedExternalFile("file", "audio/x-m4b"));
        assertTrue(ExternalFileImportHelper.isSupportedExternalFile("file", "audio/m4b"));
        assertTrue(ExternalFileImportHelper.isSupportedExternalFile("file", "audio/mp4"));
        assertTrue(ExternalFileImportHelper.isSupportedExternalFile("file", "application/x-m4b"));

        assertFalse(ExternalFileImportHelper.isSupportedExternalFile("photo.jpg", "image/png"));
        assertFalse(ExternalFileImportHelper.isSupportedExternalFile("archive.zip", "application/zip"));

        assertEquals(".m4b", ExternalFileImportHelper.inferExtension("Book.Vol.1.M4B", "application/octet-stream"));
        assertEquals(".epub", ExternalFileImportHelper.inferExtension("download_42", "application/epub+zip"));
        assertEquals(".m4b", ExternalFileImportHelper.inferExtension("download_43", "audio/x-m4b"));
        assertEquals(".pdf", ExternalFileImportHelper.inferExtension("download_44", "application/pdf"));

        assertEquals(".pdf", ExternalFileImportHelper.sniffExtensionFromHeader("%PDF-1.7\n".getBytes(StandardCharsets.US_ASCII), 9));
        assertEquals(".epub", ExternalFileImportHelper.sniffExtensionFromHeader(new byte[]{0x50, 0x4B, 0x03, 0x04, 0x14, 0x00}, 6));
        byte[] m4bHeader = new byte[]{0x00, 0x00, 0x00, 0x18, 'f', 't', 'y', 'p', 'M', '4', 'B', ' '};
        assertEquals(".m4b", ExternalFileImportHelper.sniffExtensionFromHeader(m4bHeader, m4bHeader.length));
        assertEquals("", ExternalFileImportHelper.sniffExtensionFromHeader("plain text".getBytes(StandardCharsets.US_ASCII), 10));

        assertEquals("my_book.epub", ExternalFileImportHelper.sanitizeFileName("../dir/my:book", ".epub"));
        assertEquals("document.m4b", ExternalFileImportHelper.sanitizeFileName("...", ".m4b"));

        String first = ExternalFileImportHelper.buildManagedFileName("Dune.m4b", 123_456L, "content://provider.a/1");
        String second = ExternalFileImportHelper.buildManagedFileName("Dune.m4b", 123_456L, "content://provider.b/99");
        assertEquals(first, second);
        assertTrue(first.endsWith("_Dune.m4b"));
    }
}
