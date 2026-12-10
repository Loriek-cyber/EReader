package com.logininc.ereader.screen;

import android.annotation.SuppressLint;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.pdf.PdfRenderer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.text.Layout;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.format.Formatter;
import android.text.style.BackgroundColorSpan;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.ColorUtils;
import androidx.core.widget.NestedScrollView;

import com.bumptech.glide.Glide;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.logininc.ereader.R;
import com.logininc.ereader.model.Book;
import com.logininc.ereader.model.BookmarkNote;
import com.logininc.ereader.model.Chapter;
import com.logininc.ereader.model.Title;
import com.logininc.ereader.persistence.BookmarkNoteDao;
import com.logininc.ereader.persistence.ChapterDao;
import com.logininc.ereader.persistence.SettingsDao;
import com.logininc.ereader.persistence.TitleDao;
import com.logininc.ereader.service.PlaybackSessionManager;
import com.logininc.ereader.tts.TtsModelManager;
import com.logininc.ereader.tts.TtsPlaybackManager;
import com.logininc.ereader.tts.TtsSegment;
import com.logininc.ereader.tts.TtsVoiceCatalog;
import com.logininc.ereader.util.ChapterTreeHelper;
import com.logininc.ereader.util.EbookContentBlockHelper;
import com.logininc.ereader.util.EpubImporter;
import com.logininc.ereader.util.FileScanner;
import com.logininc.ereader.util.NavigationFlowHelper;
import com.logininc.ereader.util.ReaderGestureHelper;
import com.logininc.ereader.util.ReadingGuideHelper;
import com.logininc.ereader.util.ThemeHelper;
import com.logininc.ereader.view.ReadingGuideOverlayView;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class EbookReaderActivity extends AppCompatActivity {

    private static final String STATE_CHAPTER_INDEX = "state_chapter_index";
    private static final String STATE_PDF_PAGE = "state_pdf_page";
    private static final String STATE_SCROLL_Y = "state_scroll_y";
    private static final String STATE_HUD_VISIBLE = "state_hud_visible";
    private static final String STATE_HUD_HIDDEN = "state_hud_hidden";

    private TitleDao titleDao;
    private ChapterDao chapterDao;
    private BookmarkNoteDao bookmarkNoteDao;
    private SettingsDao settingsDao;
    private String appliedThemeMode;

    private Book book;
    private Chapter currentChapter;
    private List<Chapter> chapterTreeRoots = java.util.Collections.emptyList();
    private int currentChapterIndex = 1;
    private int currentPdfPageZeroBased = 0;
    private int pendingRestoreScrollY = -1;
    private int pendingRestorePdfPage = -1;
    private boolean isRestoringPosition = false;
    private final Handler saveHandler = new Handler(Looper.getMainLooper());
    private final Runnable debouncedSaveRunnable = this::saveCurrentReadingPosition;
    private final ExecutorService pdfExecutor = Executors.newSingleThreadExecutor();
    private final AtomicInteger pdfRenderGeneration = new AtomicInteger(0);
    private int pdfTotalPages = 0;

    private boolean guideEnabled = true;
    private boolean guidePinnedMode = false;
    private float guideViewportFraction = ReadingGuideHelper.DEFAULT_VIEWPORT_FRACTION;
    private int guideCharOffset = 0;
    private float guideVerticalFraction = 0f;
    private int lastSnappedLineIndex = -1;
    private boolean immersiveHudHidden = false;
    @Nullable
    private ReaderGestureHelper.Controller readerGestureController;

    @Nullable
    private ParcelFileDescriptor pdfPfd;
    @Nullable
    private PdfRenderer pdfRenderer;

    private View readerCanvasContainer;
    private View readerTopBar;
    private View readerBottomDock;
    private ImageButton btnGuideToggle;
    private ReadingGuideOverlayView readingGuideOverlay;
    private MaterialButton btnJumpToReadingMarker;

    private static final class ProseSegment {
        final TextView textView;
        final int startCharOffset;

        ProseSegment(@NonNull TextView textView, int startCharOffset) {
            this.textView = textView;
            this.startCharOffset = startCharOffset;
        }
    }

    private TextView tvChapterPill;
    private TextView tvChapterTitle;
    private TextView tvProseBody;
    private LinearLayout layoutRichChapterContainer;
    private final List<ProseSegment> activeProseSegments = new ArrayList<>();
    private Runnable toggleHudAction;
    private NestedScrollView scrollContent;
    private LinearLayout layoutPdfContainer;
    private ImageView ivPdfPage;
    private TextView tvPdfPageIndicator;
    private MaterialButton btnPdfPrev;
    private MaterialButton btnPdfNext;
    private MaterialButton btnPrevChapter;
    private MaterialButton btnCompleteChapter;

    private View typographyHud;
    private TextView tvFontSizeLabel;
    private MaterialButton btnFontSerif;
    private MaterialButton btnFontSans;
    private MaterialButton btnGuideOff;
    private MaterialButton btnGuideScroll;
    private MaterialButton btnGuidePinned;

    private TextView tvPageCounter;
    private TextView tvProgressPercent;
    private LinearProgressIndicator progressReader;

    private static final float[] TTS_SPEED_OPTIONS = {0.75f, 0.85f, 1.0f, 1.15f, 1.25f, 1.5f, 1.75f, 2.0f};
    private View ttsPlaybackBar;
    private ImageButton btnTtsPrev;
    private ImageButton btnTtsPlayPause;
    private ProgressBar progressTtsLoading;
    private ImageButton btnTtsNext;
    private TextView btnTtsSpeed;
    private ImageButton btnTtsVoice;
    private ImageButton btnTtsClose;
    private View btnActionTts;
    private ImageView ivActionTts;
    private TextView tvActionTts;
    @Nullable
    private TextView currentHighlightedTextView;
    @Nullable
    private BackgroundColorSpan currentHighlightSpan;
    @Nullable
    private TtsSegment pendingHighlightSegment;
    @Nullable
    private AlertDialog ttsDownloadDialog;
    private boolean isTtsAutoChapterLoading = false;

    private final TtsPlaybackManager.Listener ttsListener = new TtsPlaybackManager.Listener() {
        @Override
        public void onStateChanged(@NonNull TtsPlaybackManager.State state, int titleId, int chapterIndex) {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            updateTtsControlsUi();
            if (state == TtsPlaybackManager.State.IDLE) {
                clearTtsHighlight();
            }
        }

        @Override
        public void onSegmentChanged(@NonNull TtsSegment segment, int segmentIndex, int totalSegments) {
            if (isFinishing() || isDestroyed() || book == null) {
                return;
            }
            TtsPlaybackManager tts = TtsPlaybackManager.getInstance();
            if (tts.getCurrentTitleId() != book.getId() || tts.getCurrentChapterIndex() != currentChapterIndex) {
                pendingHighlightSegment = segment;
                return;
            }
            pendingHighlightSegment = null;
            applyTtsHighlight(segment);
        }

        @Override
        public void onChapterChanged(int titleId, int newChapterIndex) {
            if (isFinishing() || isDestroyed() || book == null || titleId != book.getId()) {
                return;
            }
            if (newChapterIndex != currentChapterIndex) {
                isTtsAutoChapterLoading = true;
                try {
                    loadChapter(newChapterIndex, false);
                } finally {
                    isTtsAutoChapterLoading = false;
                }
            }
        }

        @Override
        public void onError(@NonNull String message) {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            updateTtsControlsUi();
            Toast.makeText(EbookReaderActivity.this, getString(R.string.tts_error_fmt, message), Toast.LENGTH_LONG).show();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.applySavedLocale(this);
        settingsDao = new SettingsDao(this);
        appliedThemeMode = ThemeHelper.getCurrentThemeSignature(this);
        ThemeHelper.applyTheme(this, true);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ebook_reader);

        titleDao = new TitleDao(this);
        chapterDao = new ChapterDao(this);
        bookmarkNoteDao = new BookmarkNoteDao(this);

        int titleId = getIntent().getIntExtra(NavigationFlowHelper.EXTRA_TITLE_ID, -1);
        Title loaded = titleDao.getById(titleId);
        if (!(loaded instanceof Book)) {
            finish();
            return;
        }
        book = (Book) loaded;
        chapterTreeRoots = chapterDao.getChapterSummaryTreeForTitle(book.getId());
        int savedBookChapter = ChapterTreeHelper.resolveNearestLeafIndex(chapterTreeRoots, book.getCurrentChapter());
        currentChapterIndex = ChapterTreeHelper.resolveNearestLeafIndex(
                chapterTreeRoots,
                getIntent().getIntExtra(NavigationFlowHelper.EXTRA_CHAPTER_INDEX, savedBookChapter)
        );
        if (savedInstanceState != null) {
            currentChapterIndex = savedInstanceState.getInt(STATE_CHAPTER_INDEX, currentChapterIndex);
            pendingRestorePdfPage = savedInstanceState.getInt(STATE_PDF_PAGE, -1);
            pendingRestoreScrollY = savedInstanceState.getInt(STATE_SCROLL_Y, -1);
        }
        boolean shouldRestoreSavedPosition = (currentChapterIndex == savedBookChapter)
                || pendingRestoreScrollY >= 0
                || pendingRestorePdfPage >= 0;

        guideEnabled = settingsDao.isReaderGuideEnabled();
        guidePinnedMode = SettingsDao.GUIDE_MODE_PINNED.equals(settingsDao.getReaderGuideMode());
        guideViewportFraction = settingsDao.getReaderGuideViewportFraction();
        ReadingGuideHelper.MarkerPosition savedMarker = ReadingGuideHelper.decodeMarker(
                settingsDao.getReaderGuidePositionRaw(book.getId()));
        if (savedMarker != null && savedMarker.chapterIndex == currentChapterIndex) {
            guideCharOffset = savedMarker.charOffset;
            guideVerticalFraction = savedMarker.verticalFraction;
        } else if (currentChapterIndex == savedBookChapter) {
            guideCharOffset = Math.max(0, book.getCharOffset());
            guideVerticalFraction = ReadingGuideHelper.clamp01(book.getScrollPermille() / 10000f);
        }

        bindViews();
        if (savedInstanceState != null) {
            if (savedInstanceState.getBoolean(STATE_HUD_VISIBLE, false)) {
                typographyHud.setVisibility(View.VISIBLE);
            }
            if (savedInstanceState.getBoolean(STATE_HUD_HIDDEN, false)) {
                readerCanvasContainer.post(() -> setImmersiveHudHidden(true, false));
            }
        }
        applyTypographyFromSettings();
        updateGuideModeUi();
        PlaybackSessionManager.getInstance().startOrSwitchSession(this, book, currentChapterIndex, true);
        loadChapter(currentChapterIndex, shouldRestoreSavedPosition);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!ThemeHelper.getCurrentThemeSignature(this).equals(appliedThemeMode)) {
            recreate();
            return;
        }
        TtsPlaybackManager.getInstance().addListener(ttsListener);
        syncTtsUiWithManager();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        saveCurrentReadingPosition();
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_CHAPTER_INDEX, currentChapterIndex);
        outState.putInt(STATE_PDF_PAGE, currentPdfPageZeroBased);
        outState.putInt(STATE_SCROLL_Y, scrollContent != null ? scrollContent.getScrollY() : 0);
        outState.putBoolean(STATE_HUD_VISIBLE, typographyHud != null && typographyHud.getVisibility() == View.VISIBLE);
        outState.putBoolean(STATE_HUD_HIDDEN, immersiveHudHidden);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (readerGestureController != null) {
            return readerGestureController.onDispatchTouchEvent(ev, super::dispatchTouchEvent);
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    protected void onPause() {
        TtsPlaybackManager.getInstance().removeListener(ttsListener);
        super.onPause();
        saveCurrentReadingPosition();
    }

    @Override
    protected void onStop() {
        super.onStop();
        saveCurrentReadingPosition();
        PlaybackSessionManager.getInstance().pauseEbookReadingSession(this);
    }

    @Override
    protected void onDestroy() {
        TtsPlaybackManager.getInstance().removeListener(ttsListener);
        dismissTtsDownloadDialog();
        clearTtsHighlight();
        saveHandler.removeCallbacks(debouncedSaveRunnable);
        pdfRenderGeneration.incrementAndGet();
        pdfExecutor.execute(this::closePdfRenderer);
        pdfExecutor.shutdown();
        super.onDestroy();
    }

    private void bindViews() {
        findViewById(R.id.btnReaderBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnReaderStop).setOnClickListener(v -> {
            saveCurrentReadingPosition();
            TtsPlaybackManager.getInstance().stop(this);
            PlaybackSessionManager.getInstance().stopAndClearSession(this);
            finish();
        });

        readerCanvasContainer = findViewById(R.id.readerCanvasContainer);
        readerTopBar = findViewById(R.id.readerTopBar);
        readerBottomDock = findViewById(R.id.readerBottomDock);
        btnGuideToggle = findViewById(R.id.btnReaderGuideToggle);
        readingGuideOverlay = findViewById(R.id.readingGuideOverlay);
        btnJumpToReadingMarker = findViewById(R.id.btnJumpToReadingMarker);

        tvChapterPill = findViewById(R.id.tvReaderChapterPill);
        tvChapterTitle = findViewById(R.id.tvReaderChapterTitle);
        tvProseBody = findViewById(R.id.tvReaderProseBody);
        layoutRichChapterContainer = findViewById(R.id.layoutRichChapterContainer);
        scrollContent = findViewById(R.id.scrollReaderContent);
        layoutPdfContainer = findViewById(R.id.layoutPdfContainer);
        ivPdfPage = findViewById(R.id.ivPdfPage);
        tvPdfPageIndicator = findViewById(R.id.tvPdfPageIndicator);
        btnPdfPrev = findViewById(R.id.btnPdfPrevPage);
        btnPdfNext = findViewById(R.id.btnPdfNextPage);
        btnPrevChapter = findViewById(R.id.btnPrevChapterReader);
        btnCompleteChapter = findViewById(R.id.btnCompleteChapterReader);

        typographyHud = findViewById(R.id.typographyHud);
        tvFontSizeLabel = findViewById(R.id.tvFontSizeLabel);
        btnFontSerif = findViewById(R.id.btnFontSerif);
        btnFontSans = findViewById(R.id.btnFontSans);
        btnGuideOff = findViewById(R.id.btnGuideOff);
        btnGuideScroll = findViewById(R.id.btnGuideScroll);
        btnGuidePinned = findViewById(R.id.btnGuidePinned);

        tvPageCounter = findViewById(R.id.tvReaderPageCounter);
        tvProgressPercent = findViewById(R.id.tvReaderProgressPercent);
        progressReader = findViewById(R.id.progressReader);

        ttsPlaybackBar = findViewById(R.id.ttsPlaybackBar);
        btnTtsPrev = findViewById(R.id.btnTtsPrev);
        btnTtsPlayPause = findViewById(R.id.btnTtsPlayPause);
        progressTtsLoading = findViewById(R.id.progressTtsLoading);
        btnTtsNext = findViewById(R.id.btnTtsNext);
        btnTtsSpeed = findViewById(R.id.btnTtsSpeed);
        btnTtsVoice = findViewById(R.id.btnTtsVoice);
        btnTtsClose = findViewById(R.id.btnTtsClose);
        btnActionTts = findViewById(R.id.btnActionTts);
        ivActionTts = findViewById(R.id.ivActionTts);
        tvActionTts = findViewById(R.id.tvActionTts);

        btnGuideToggle.setOnClickListener(v -> {
            guideEnabled = !guideEnabled;
            settingsDao.setReaderGuideEnabled(guideEnabled);
            updateGuideModeUi();
            syncReadingGuideVisual();
            saveReadingGuidePosition();
            Toast.makeText(
                    this,
                    guideEnabled ? R.string.reader_guide_enabled_toast : R.string.reader_guide_disabled_toast,
                    Toast.LENGTH_SHORT
            ).show();
        });
        btnGuideToggle.setOnLongClickListener(v -> {
            if (!guideEnabled) {
                guideEnabled = true;
            } else {
                guidePinnedMode = !guidePinnedMode;
            }
            settingsDao.setReaderGuideEnabled(true);
            settingsDao.setReaderGuideMode(
                    guidePinnedMode ? SettingsDao.GUIDE_MODE_PINNED : SettingsDao.GUIDE_MODE_SCROLL);
            updateGuideModeUi();
            syncReadingGuideVisual();
            saveReadingGuidePosition();
            Toast.makeText(
                    this,
                    guidePinnedMode ? R.string.reader_guide_pinned_toast : R.string.reader_guide_scroll_toast,
                    Toast.LENGTH_SHORT
            ).show();
            return true;
        });

        btnGuideOff.setOnClickListener(v -> {
            guideEnabled = false;
            settingsDao.setReaderGuideEnabled(false);
            updateGuideModeUi();
            syncReadingGuideVisual();
            saveReadingGuidePosition();
        });
        btnGuideScroll.setOnClickListener(v -> {
            guideEnabled = true;
            guidePinnedMode = false;
            settingsDao.setReaderGuideEnabled(true);
            settingsDao.setReaderGuideMode(SettingsDao.GUIDE_MODE_SCROLL);
            updateGuideModeUi();
            syncReadingGuideVisual();
            saveReadingGuidePosition();
        });
        btnGuidePinned.setOnClickListener(v -> {
            guideEnabled = true;
            guidePinnedMode = true;
            settingsDao.setReaderGuideEnabled(true);
            settingsDao.setReaderGuideMode(SettingsDao.GUIDE_MODE_PINNED);
            updateGuideModeUi();
            syncReadingGuideVisual();
            saveReadingGuidePosition();
        });

        readingGuideOverlay.setListener(new ReadingGuideOverlayView.Listener() {
            @Override
            public void onGuideDragged(float centerScreenY) {
                handleReadingGuideDragged(centerScreenY);
            }

            @Override
            public void onAutoScrollRequested(int deltaPx) {
                if (scrollContent != null) {
                    scrollContent.scrollBy(0, deltaPx);
                }
            }

            @Override
            public void onGuideDragEnded() {
                saveReadingGuidePosition();
                saveCurrentReadingPosition();
            }

            @Override
            public void onHandleTapped() {
                guidePinnedMode = !guidePinnedMode;
                settingsDao.setReaderGuideMode(
                        guidePinnedMode ? SettingsDao.GUIDE_MODE_PINNED : SettingsDao.GUIDE_MODE_SCROLL);
                updateGuideModeUi();
                syncReadingGuideVisual();
                saveReadingGuidePosition();
                Toast.makeText(
                        EbookReaderActivity.this,
                        guidePinnedMode ? R.string.reader_guide_pinned_toast : R.string.reader_guide_scroll_toast,
                        Toast.LENGTH_SHORT
                ).show();
            }
        });

        btnJumpToReadingMarker.setOnClickListener(v -> jumpBackToReadingMarker());

        readerGestureController = new ReaderGestureHelper.Controller(
                readerCanvasContainer,
                scrollContent,
                readingGuideOverlay,
                Arrays.asList(
                        readerTopBar,
                        readerBottomDock,
                        btnJumpToReadingMarker,
                        btnPrevChapter,
                        btnCompleteChapter,
                        btnPdfPrev,
                        btnPdfNext
                ),
                new ReaderGestureHelper.Callbacks() {
                    @Override
                    public boolean isProseMode() {
                        return layoutPdfContainer == null || layoutPdfContainer.getVisibility() != View.VISIBLE;
                    }

                    @Override
                    public void onPinchFontDelta(int deltaSp) {
                        adjustReaderFontSizeBy(deltaSp);
                    }

                    @Override
                    public void onSwipeNext() {
                        handleSwipeNext();
                    }

                    @Override
                    public void onSwipePrev() {
                        handleSwipePrev();
                    }
                }
        );

        toggleHudAction = () -> setImmersiveHudHidden(!immersiveHudHidden, true);
        attachProseTapHandler(tvProseBody, 0);
        ReaderGestureHelper.attachSingleTapToToggleHud(ivPdfPage, toggleHudAction);

        btnActionTts.setOnClickListener(v -> onTtsActionTapped());
        btnTtsPlayPause.setOnClickListener(v -> {
            TtsPlaybackManager tts = TtsPlaybackManager.getInstance();
            if (isTtsActiveForCurrentBook()) {
                tts.togglePlayPause(this);
            } else {
                startTtsFromCurrentPosition();
            }
        });
        btnTtsPrev.setOnClickListener(v -> TtsPlaybackManager.getInstance().previousSegment());
        btnTtsNext.setOnClickListener(v -> TtsPlaybackManager.getInstance().nextSegment());
        btnTtsSpeed.setOnClickListener(v -> showTtsSpeedDialog());
        btnTtsVoice.setOnClickListener(v -> showTtsVoiceDialog());
        btnTtsClose.setOnClickListener(v -> {
            TtsPlaybackManager.getInstance().stop(this);
            clearTtsHighlight();
            updateTtsControlsUi();
        });

        View.OnClickListener openChaptersListener = v -> {
            saveCurrentReadingPosition();
            NavigationFlowHelper.openChapterSelector(this, book);
            finish();
        };
        findViewById(R.id.btnChapterPill).setOnClickListener(openChaptersListener);
        findViewById(R.id.btnActionIndex).setOnClickListener(openChaptersListener);

        findViewById(R.id.btnActionTypography).setOnClickListener(v -> {
            typographyHud.setVisibility(typographyHud.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            if (readerBottomDock != null) {
                readerBottomDock.post(this::updateGuideSafeBounds);
            }
        });

        findViewById(R.id.btnFontDecrease).setOnClickListener(v -> adjustReaderFontSizeBy(-2));
        findViewById(R.id.btnFontIncrease).setOnClickListener(v -> adjustReaderFontSizeBy(2));
        btnFontSerif.setOnClickListener(v -> {
            captureScrollStats(scrollContent);
            settingsDao.setReaderFontFamily("serif");
            applyTypographyFromSettings();
            restoreProsePositionAfterLayout(true);
        });
        btnFontSans.setOnClickListener(v -> {
            captureScrollStats(scrollContent);
            settingsDao.setReaderFontFamily("sans-serif");
            applyTypographyFromSettings();
            restoreProsePositionAfterLayout(true);
        });
        findViewById(R.id.btnActionTheme).setOnClickListener(v -> {
            ThemeHelper.cycleNextTheme(this);
            saveCurrentReadingPosition();
            getIntent().putExtra(NavigationFlowHelper.EXTRA_CHAPTER_INDEX, currentChapterIndex);
            recreate();
        });
        findViewById(R.id.btnActionBookmark).setOnClickListener(v -> showSaveBookmarkNoteDialog());

        btnPrevChapter.setOnClickListener(v -> {
            int prevLeaf = ChapterTreeHelper.findPreviousLeafIndex(chapterTreeRoots, currentChapterIndex);
            if (prevLeaf > 0) {
                saveCurrentReadingPosition();
                loadChapter(prevLeaf, false);
            }
        });
        btnCompleteChapter.setOnClickListener(v -> completeCurrentChapterAndAdvance());

        btnPdfPrev.setOnClickListener(v -> showPdfPage(currentPdfPageZeroBased - 1));
        btnPdfNext.setOnClickListener(v -> showPdfPage(currentPdfPageZeroBased + 1));

        scrollContent.setOnScrollChangeListener((NestedScrollView.OnScrollChangeListener)
                (v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
                    updateScrollProgress(v);
                    syncReadingGuideVisual();
                });
    }

    private void loadChapter(int chapterIndex, boolean restoreSavedPosition) {
        clearTtsHighlight();
        saveHandler.removeCallbacks(debouncedSaveRunnable);
        isRestoringPosition = false;
        int resolvedIndex = ChapterTreeHelper.resolveNearestLeafIndex(chapterTreeRoots, chapterIndex);
        currentChapterIndex = Math.max(1, Math.min(book.getLenChapters(), resolvedIndex));
        currentChapter = chapterDao.getChapter(book.getId(), currentChapterIndex);
        if (currentChapter == null) {
            List<Chapter> all = chapterDao.getChaptersForTitle(book.getId());
            if (!all.isEmpty()) {
                currentChapter = all.get(0);
                currentChapterIndex = currentChapter.getChapterIndex();
            }
        }

        getIntent().putExtra(NavigationFlowHelper.EXTRA_CHAPTER_INDEX, currentChapterIndex);
        book.setCurrentChapter(currentChapterIndex);
        book.setCurrentChapterCompleted(false);
        book.setStatus(Title.STATUS_IN_PROGRESS);
        book.setLastOpenedAt(System.currentTimeMillis());
        if (!restoreSavedPosition) {
            book.setScrollY(0);
            book.setScrollMaxHeight(0);
            book.setCharOffset(0);
            book.setScrollPermille(0);
            guideCharOffset = 0;
            guideVerticalFraction = 0f;
            lastSnappedLineIndex = -1;
        } else {
            ReadingGuideHelper.MarkerPosition marker = ReadingGuideHelper.decodeMarker(
                    settingsDao.getReaderGuidePositionRaw(book.getId()));
            if (marker != null && marker.chapterIndex == currentChapterIndex) {
                guideCharOffset = marker.charOffset;
                guideVerticalFraction = marker.verticalFraction;
            } else {
                guideCharOffset = Math.max(0, book.getCharOffset());
                guideVerticalFraction = ReadingGuideHelper.clamp01(book.getScrollPermille() / 10000f);
            }
        }
        titleDao.update(book);
        PlaybackSessionManager.getInstance().syncActiveTitle(book);

        updateChapterHeaderUi();

        String displayName = FileScanner.queryDisplayName(this, book.getContentUri()).toLowerCase(Locale.ROOT);
        boolean hasProseText = currentChapter != null && !currentChapter.getContentText().trim().isEmpty();
        boolean isPdf = !hasProseText && (displayName.endsWith(".pdf")
                || (currentChapter != null && currentChapter.getAudioStartMs() > 0));

        if (isPdf) {
            tvProseBody.setVisibility(View.GONE);
            if (layoutRichChapterContainer != null) {
                layoutRichChapterContainer.removeAllViews();
                layoutRichChapterContainer.setVisibility(View.GONE);
            }
            activeProseSegments.clear();
            layoutPdfContainer.setVisibility(View.VISIBLE);
            int startPageOneBased = currentChapter != null && currentChapter.getAudioStartMs() > 0
                    ? (int) currentChapter.getAudioStartMs()
                    : 1;
            int endPageOneBased = currentChapter != null && currentChapter.getAudioDurationMs() > 0
                    ? (int) currentChapter.getAudioDurationMs()
                    : Integer.MAX_VALUE;
            boolean pageInCurrentChapter = book.getCurrentPage() >= startPageOneBased
                    && book.getCurrentPage() <= endPageOneBased;
            int targetZeroBased;
            if (pendingRestorePdfPage >= 0) {
                targetZeroBased = pendingRestorePdfPage;
                pendingRestorePdfPage = -1;
            } else if (restoreSavedPosition && pageInCurrentChapter && book.getCurrentPage() > 1) {
                targetZeroBased = book.getCurrentPage() - 1;
            } else {
                targetZeroBased = Math.max(0, startPageOneBased - 1);
            }
            openPdfAndShowPage(targetZeroBased);
        } else {
            layoutPdfContainer.setVisibility(View.GONE);
            activeProseSegments.clear();
            String body = currentChapter != null ? currentChapter.getContentText() : "";
            if (layoutRichChapterContainer != null && EbookContentBlockHelper.hasRichBlocks(body)) {
                tvProseBody.setVisibility(View.GONE);
                layoutRichChapterContainer.setVisibility(View.VISIBLE);
                populateRichChapterBlocks(body);
            } else {
                if (layoutRichChapterContainer != null) {
                    layoutRichChapterContainer.removeAllViews();
                    layoutRichChapterContainer.setVisibility(View.GONE);
                }
                tvProseBody.setVisibility(View.VISIBLE);
                tvProseBody.setText(body.isEmpty() ? getString(R.string.reader_no_text) : body);
                activeProseSegments.add(new ProseSegment(tvProseBody, 0));
            }
            if (pendingRestoreScrollY >= 0) {
                final int restoreY = pendingRestoreScrollY;
                pendingRestoreScrollY = -1;
                restoreExplicitScrollYAfterLayout(restoreY);
            } else if (restoreSavedPosition
                    && (book.getScrollY() > 0 || book.getCharOffset() > 0 || book.getScrollPermille() > 0)) {
                restoreProsePositionAfterLayout(true);
            } else {
                isRestoringPosition = true;
                runAfterProseLayout(() -> {
                    scrollContent.scrollTo(0, 0);
                    isRestoringPosition = false;
                    updateScrollProgress(scrollContent);
                    syncReadingGuideVisual();
                    applyPendingOrCurrentTtsHighlight();
                });
            }
        }
        updateProgressFooter();
        if (!isTtsAutoChapterLoading && isTtsActiveForCurrentBook()) {
            if (isPdf || !hasProseText) {
                TtsPlaybackManager.getInstance().stop(this);
                updateTtsControlsUi();
            } else {
                startTtsForCurrentChapter(TtsSegment.BLOCK_INDEX_HEADING, 0);
            }
        }
    }

    private void populateRichChapterBlocks(@NonNull String body) {
        layoutRichChapterContainer.removeAllViews();
        activeProseSegments.clear();

        int sizeSp = settingsDao.getReaderFontSizeSp();
        String family = settingsDao.getReaderFontFamily();
        float density = getResources().getDisplayMetrics().density;
        int verticalImgMargin = Math.round(14f * density);
        int textBottomMargin = Math.round(4f * density);

        List<EbookContentBlockHelper.Block> blocks = EbookContentBlockHelper.parseBlocks(body);
        int textBlockIndex = 0;
        for (int i = 0; i < blocks.size(); i++) {
            EbookContentBlockHelper.Block block = blocks.get(i);
            if (block.type == EbookContentBlockHelper.Block.Type.TEXT) {
                TextView tv = new TextView(this);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                );
                if (i + 1 < blocks.size()) {
                    lp.bottomMargin = textBottomMargin;
                }
                tv.setLayoutParams(lp);
                applyTypographyToTextView(tv, sizeSp, family);
                tv.setText(block.primary);
                attachProseTapHandler(tv, textBlockIndex++);
                layoutRichChapterContainer.addView(tv);
                activeProseSegments.add(new ProseSegment(tv, block.startCharOffset));
            } else if (block.type == EbookContentBlockHelper.Block.Type.IMAGE) {
                File imgFile = EpubImporter.resolveExtractedImageFile(this, block.primary);
                if (imgFile != null) {
                    ImageView iv = new ImageView(this);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                    );
                    lp.topMargin = verticalImgMargin;
                    lp.bottomMargin = verticalImgMargin;
                    iv.setLayoutParams(lp);
                    iv.setAdjustViewBounds(true);
                    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    Glide.with(this)
                            .load(imgFile)
                            .fitCenter()
                            .into(iv);
                    if (toggleHudAction != null) {
                        ReaderGestureHelper.attachSingleTapToToggleHud(iv, toggleHudAction);
                    }
                    layoutRichChapterContainer.addView(iv);
                }
            } else if (block.type == EbookContentBlockHelper.Block.Type.CHAPTER_LINK) {
                TextView linkRow = new TextView(this);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                );
                linkRow.setLayoutParams(lp);
                linkRow.setMinHeight(getResources().getDimensionPixelSize(R.dimen.touch_target_min));
                linkRow.setGravity(Gravity.CENTER_VERTICAL);
                int padH = Math.round(4f * density);
                int padV = Math.round(10f * density);
                linkRow.setPadding(padH, padV, padH, padV);
                linkRow.setText("→ " + block.secondary);
                linkRow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                linkRow.setTextColor(resolveAttrColor(androidx.appcompat.R.attr.colorPrimary));
                linkRow.setTypeface(null, Typeface.BOLD);

                TypedValue ripple = new TypedValue();
                if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
                    linkRow.setBackgroundResource(ripple.resourceId);
                }
                final String targetHref = block.primary;
                linkRow.setOnClickListener(v -> navigateToInternalChapterHref(targetHref));
                layoutRichChapterContainer.addView(linkRow);
            }
        }
    }

    private void navigateToInternalChapterHref(@NonNull String rawTargetHref) {
        String targetNorm = EbookContentBlockHelper.normalizeZipPath(rawTargetHref);
        if (targetNorm.isEmpty() || book == null) {
            return;
        }
        List<Chapter> all = chapterDao.getChapterSummariesForTitle(book.getId());
        Chapter matched = null;
        for (Chapter ch : all) {
            String chHref = EbookContentBlockHelper.normalizeZipPath(ch.getHref());
            if (targetNorm.equalsIgnoreCase(chHref)) {
                matched = ch;
                break;
            }
        }
        if (matched != null) {
            int resolved = ChapterTreeHelper.resolveNearestLeafIndex(chapterTreeRoots, matched.getChapterIndex());
            saveCurrentReadingPosition();
            loadChapter(resolved, false);
        }
    }

    private void applyTypographyToTextView(@NonNull TextView tv, int sizeSp, @NonNull String family) {
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        tv.setTypeface("sans-serif".equals(family) ? Typeface.SANS_SERIF : Typeface.SERIF);
        tv.setLineSpacing(0f, 1.45f);
        tv.setLetterSpacing(0.012f);
        tv.setTextColor(resolveAttrColor(R.attr.ereaderTextPrimary));
    }

    private void updateChapterHeaderUi() {
        String chTitle = currentChapter != null
                ? currentChapter.getChapterTitle()
                : getString(R.string.format_chapter_n, currentChapterIndex);

        tvChapterPill.setText(book.getTitle() + " • " + getString(R.string.chapter_active_badge_fmt, currentChapterIndex));
        tvChapterTitle.setText(chTitle);

        boolean hasPrevLeaf = ChapterTreeHelper.findPreviousLeafIndex(chapterTreeRoots, currentChapterIndex) > 0;
        btnPrevChapter.setEnabled(hasPrevLeaf);
        btnPrevChapter.setAlpha(hasPrevLeaf ? 1f : 0.4f);

        boolean hasNextLeaf = ChapterTreeHelper.findNextLeafIndex(chapterTreeRoots, currentChapterIndex) > 0;
        btnCompleteChapter.setText(hasNextLeaf ? R.string.reader_next_chapter_cta : R.string.reader_complete_book);
    }

    private void openPdfAndShowPage(int pageZeroBased) {
        final int gen = pdfRenderGeneration.incrementAndGet();
        final int maxWidthPx = Math.min(1600, Math.max(800, getResources().getDisplayMetrics().widthPixels));
        pdfExecutor.execute(() -> {
            try {
                if (pdfRenderer == null) {
                    pdfPfd = getContentResolver().openFileDescriptor(book.getContentUri(), "r");
                    if (pdfPfd == null) {
                        runOnUiThread(() -> {
                            if (!isFinishing() && !isDestroyed()) {
                                Toast.makeText(this, R.string.reader_file_error, Toast.LENGTH_LONG).show();
                            }
                        });
                        return;
                    }
                    pdfRenderer = new PdfRenderer(pdfPfd);
                    pdfTotalPages = Math.max(1, pdfRenderer.getPageCount());
                }
                renderPdfPageOnWorker(pageZeroBased, gen, maxWidthPx);
            } catch (IOException | SecurityException | IllegalStateException e) {
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        Toast.makeText(this, R.string.reader_file_error, Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }

    private void showPdfPage(int pageZeroBased) {
        final int gen = pdfRenderGeneration.incrementAndGet();
        final int maxWidthPx = Math.min(1600, Math.max(800, getResources().getDisplayMetrics().widthPixels));
        pdfExecutor.execute(() -> renderPdfPageOnWorker(pageZeroBased, gen, maxWidthPx));
    }

    private void renderPdfPageOnWorker(int pageZeroBased, int generation, int maxWidthPx) {
        if (pdfRenderer == null || generation != pdfRenderGeneration.get()) {
            return;
        }
        int total = pdfRenderer.getPageCount();
        if (total <= 0) {
            return;
        }
        int targetZeroBased = Math.max(0, Math.min(total - 1, pageZeroBased));
        Bitmap bmp;
        try (PdfRenderer.Page page = pdfRenderer.openPage(targetZeroBased)) {
            int height = Math.max(800, Math.round((float) maxWidthPx * page.getHeight() / Math.max(1, page.getWidth())));
            bmp = Bitmap.createBitmap(maxWidthPx, height, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(android.graphics.Color.WHITE);
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
        } catch (IllegalStateException | OutOfMemoryError e) {
            return;
        }
        if (generation != pdfRenderGeneration.get() || isFinishing() || isDestroyed()) {
            bmp.recycle();
            return;
        }
        runOnUiThread(() -> {
            if (generation != pdfRenderGeneration.get() || isFinishing() || isDestroyed()) {
                bmp.recycle();
                return;
            }
            currentPdfPageZeroBased = targetZeroBased;
            ivPdfPage.setImageBitmap(bmp);
            int oneBased = currentPdfPageZeroBased + 1;
            book.setCurrentPage(oneBased);
            book.setTotalPages(total);
            int pct = (oneBased * 100) / Math.max(1, total);
            book.setProgressPercent(pct);
            syncPdfChapterForPage(oneBased);
            book.setLastOpenedAt(System.currentTimeMillis());
            titleDao.update(book);
            PlaybackSessionManager.getInstance().syncActiveTitle(book);
            tvPdfPageIndicator.setText(getString(R.string.format_pages_of, oneBased, total));
            btnPdfPrev.setEnabled(currentPdfPageZeroBased > 0);
            btnPdfNext.setEnabled(currentPdfPageZeroBased < total - 1);
            updateProgressFooter();
            if (scrollContent != null) {
                scrollContent.post(this::syncReadingGuideVisual);
            }
        });
    }

    private void syncPdfChapterForPage(int oneBasedPage) {
        if (book == null || book.getLenChapters() <= 1) {
            return;
        }
        List<Chapter> allChapters = chapterDao.getChapterSummariesForTitle(book.getId());
        Chapter matched = null;
        for (Chapter ch : allChapters) {
            long start = ch.getAudioStartMs();
            long end = ch.getAudioDurationMs();
            if (start > 0 && end >= start && oneBasedPage >= start && oneBasedPage <= end) {
                matched = ch;
                break;
            }
        }
        if (matched != null) {
            if (matched.getChapterIndex() != currentChapterIndex) {
                if (matched.getChapterIndex() > currentChapterIndex) {
                    chapterDao.updateChapterProgress(book.getId(), currentChapterIndex, 100, true);
                }
                currentChapter = matched;
                currentChapterIndex = matched.getChapterIndex();
                book.setCurrentChapter(currentChapterIndex);
                getIntent().putExtra(NavigationFlowHelper.EXTRA_CHAPTER_INDEX, currentChapterIndex);
                updateChapterHeaderUi();
            }
            long start = matched.getAudioStartMs();
            long end = matched.getAudioDurationMs();
            int chPct = end > start
                    ? (int) Math.min(100L, Math.max(0L, ((oneBasedPage - start + 1) * 100L) / (end - start + 1)))
                    : 100;
            currentChapter.setProgressPercent(Math.max(currentChapter.getProgressPercent(), chPct));
            chapterDao.updateChapterProgress(
                    book.getId(),
                    currentChapterIndex,
                    currentChapter.getProgressPercent(),
                    currentChapter.isCompleted()
            );
        }
    }

    private void closePdfRenderer() {
        if (pdfRenderer != null) {
            pdfRenderer.close();
            pdfRenderer = null;
        }
        if (pdfPfd != null) {
            try {
                pdfPfd.close();
            } catch (IOException ignored) {
            }
            pdfPfd = null;
        }
    }

    private void updateScrollProgress(@NonNull NestedScrollView scrollView) {
        if (isRestoringPosition || layoutPdfContainer.getVisibility() == View.VISIBLE || scrollView.getChildCount() == 0) {
            return;
        }
        captureScrollStats(scrollView);

        View child = scrollView.getChildAt(0);
        int viewportH = Math.max(1, scrollView.getHeight());
        int maxPageH = Math.max(viewportH, child.getHeight());
        int maxScroll = Math.max(1, maxPageH - viewportH);
        int chPercent = Math.max(0, Math.min(100, (scrollView.getScrollY() * 100) / maxScroll));

        if (currentChapter != null) {
            currentChapter.setProgressPercent(Math.max(currentChapter.getProgressPercent(), chPercent));
        }

        int totalChapters = Math.max(1, book.getLenChapters());
        int overallPct = ((currentChapterIndex - 1) * 100 + chPercent) / totalChapters;
        book.setProgressPercent(Math.max(0, Math.min(100, overallPct)));

        int virtualPagesInChapter = Math.max(1, (int) Math.ceil((double) maxPageH / viewportH));
        int currentPageInChapter = Math.min(virtualPagesInChapter, 1 + (scrollView.getScrollY() / viewportH));
        if (totalChapters == 1) {
            book.setTotalPages(virtualPagesInChapter);
            book.setCurrentPage(currentPageInChapter);
        } else if (currentChapter != null
                && currentChapter.getAudioStartMs() > 0
                && currentChapter.getAudioDurationMs() >= currentChapter.getAudioStartMs()) {
            long startPage = currentChapter.getAudioStartMs();
            long endPage = currentChapter.getAudioDurationMs();
            book.setCurrentPage((int) (startPage + Math.round(((endPage - startPage) * chPercent) / 100.0)));
        } else {
            book.setCurrentPage(Math.max(1, (int) Math.ceil((overallPct / 100.0) * book.getTotalPages())));
        }
        updateProgressFooter();
        scheduleDebouncedSave();
    }

    private void scheduleDebouncedSave() {
        saveHandler.removeCallbacks(debouncedSaveRunnable);
        saveHandler.postDelayed(debouncedSaveRunnable, 1200L);
    }

    private void captureScrollStats(@Nullable NestedScrollView scrollView) {
        if (isRestoringPosition || book == null || scrollView == null
                || layoutPdfContainer.getVisibility() == View.VISIBLE
                || scrollView.getChildCount() == 0) {
            return;
        }
        View child = scrollView.getChildAt(0);
        int scrollY = Math.max(0, scrollView.getScrollY());
        int viewportH = Math.max(0, scrollView.getHeight());
        int maxPageH = Math.max(0, child.getHeight());
        if (viewportH <= 0 || maxPageH <= 0) {
            return;
        }
        int maxScroll = Math.max(1, maxPageH - viewportH);

        book.setScrollY(scrollY);
        book.setScrollMaxHeight(maxPageH);
        book.setViewportHeight(viewportH);
        book.setTextSizeSp(settingsDao.getReaderFontSizeSp());
        book.setScrollPermille((int) Math.min(10000L, (scrollY * 10000L) / maxScroll));

        if (guideEnabled) {
            book.setCharOffset(Math.max(0, guideCharOffset));
        } else {
            ProseSegment seg = findProseSegmentForDocY(scrollY);
            if (seg != null && seg.textView.getLayout() != null) {
                int localY = Math.max(0, scrollY - getViewTopInScroll(seg.textView));
                int line = seg.textView.getLayout().getLineForVertical(localY);
                book.setCharOffset(seg.startCharOffset + seg.textView.getLayout().getLineStart(line));
            }
        }
    }

    private int getViewTopInScroll(@NonNull View target) {
        if (scrollContent == null || scrollContent.getChildCount() == 0) {
            return 0;
        }
        View scrollChild = scrollContent.getChildAt(0);
        int top = scrollChild.getTop();
        View current = target;
        while (current != null && current != scrollChild) {
            top += current.getTop();
            if (current.getParent() instanceof View) {
                current = (View) current.getParent();
            } else {
                break;
            }
        }
        if (target instanceof TextView) {
            top += ((TextView) target).getCompoundPaddingTop();
        }
        return top;
    }

    @Nullable
    private ProseSegment findProseSegmentForDocY(int docY) {
        if (activeProseSegments.isEmpty()) {
            return null;
        }
        ProseSegment best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (ProseSegment seg : activeProseSegments) {
            if (seg.textView.getLayout() == null) {
                continue;
            }
            int top = getViewTopInScroll(seg.textView);
            int bottom = top + seg.textView.getHeight();
            if (docY >= top && docY < bottom) {
                return seg;
            }
            int dist = docY < top ? (top - docY) : (docY - bottom);
            if (dist < bestDistance) {
                bestDistance = dist;
                best = seg;
            }
        }
        return best;
    }

    @Nullable
    private ProseSegment findProseSegmentForCharOffset(int charOffset) {
        ProseSegment matched = null;
        for (ProseSegment seg : activeProseSegments) {
            if (seg.textView.getLayout() == null) {
                continue;
            }
            if (matched == null || seg.startCharOffset <= charOffset) {
                matched = seg;
            } else {
                break;
            }
        }
        return matched;
    }

    private boolean isRichVisualWithoutProse() {
        return activeProseSegments.isEmpty()
                && layoutRichChapterContainer != null
                && layoutRichChapterContainer.getVisibility() == View.VISIBLE
                && layoutRichChapterContainer.getChildCount() > 0;
    }

    private void runAfterProseLayout(@NonNull Runnable action) {
        if (scrollContent == null) {
            return;
        }
        Runnable executeWhenReady = () -> {
            if (isFinishing() || isDestroyed() || scrollContent.getChildCount() == 0) {
                isRestoringPosition = false;
                return;
            }
            View child = scrollContent.getChildAt(0);
            boolean layoutPending = scrollContent.isLayoutRequested()
                    || (layoutRichChapterContainer != null
                    && layoutRichChapterContainer.getVisibility() == View.VISIBLE
                    && layoutRichChapterContainer.isLayoutRequested());
            if (!layoutPending) {
                for (ProseSegment seg : activeProseSegments) {
                    if (seg.textView.isLayoutRequested()
                            || (seg.textView.getLayout() == null && seg.textView.length() > 0)) {
                        layoutPending = true;
                        break;
                    }
                }
            }
            if (!layoutPending && scrollContent.getHeight() > 0 && child.getHeight() > 0) {
                action.run();
                return;
            }
            ViewTreeObserver vto = scrollContent.getViewTreeObserver();
            if (!vto.isAlive()) {
                action.run();
                return;
            }
            vto.addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
                @Override
                public void onGlobalLayout() {
                    if (scrollContent.getViewTreeObserver().isAlive()) {
                        scrollContent.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                    }
                    if (!isFinishing() && !isDestroyed()) {
                        scrollContent.post(action);
                    } else {
                        isRestoringPosition = false;
                    }
                }
            });
        };
        scrollContent.post(executeWhenReady);
    }

    private void restoreExplicitScrollYAfterLayout(int restoreY) {
        isRestoringPosition = true;
        runAfterProseLayout(() -> {
            if (scrollContent.getChildCount() > 0) {
                View child = scrollContent.getChildAt(0);
                int maxScroll = Math.max(0, child.getHeight() - scrollContent.getHeight());
                scrollContent.scrollTo(0, Math.min(maxScroll, Math.max(0, restoreY)));
            }
            isRestoringPosition = false;
            updateScrollProgress(scrollContent);
            syncReadingGuideVisual();
        });
    }

    private void restoreProsePositionAfterLayout(boolean useSavedBookPosition ) {
        if (scrollContent == null || book == null || !useSavedBookPosition) {
            return;
        }
        isRestoringPosition = true;
        runAfterProseLayout(() -> {
            if (scrollContent.getChildCount() == 0) {
                isRestoringPosition = false;
                return;
            }
            View child = scrollContent.getChildAt(0);
            int viewportH = Math.max(1, scrollContent.getHeight());
            int maxPageH = Math.max(viewportH, child.getHeight());
            int maxScroll = Math.max(0, maxPageH - viewportH);
            int currentSizeSp = settingsDao.getReaderFontSizeSp();

            int targetY;
            int preferredOffset = (guideEnabled && guideCharOffset > 0) ? guideCharOffset : book.getCharOffset();
            ProseSegment targetSeg = preferredOffset > 0 ? findProseSegmentForCharOffset(preferredOffset) : null;
            if (guideEnabled && preferredOffset > 0 && targetSeg != null && targetSeg.textView.getLayout() != null) {
                Layout layout = targetSeg.textView.getLayout();
                int localOffset = Math.max(0, Math.min(preferredOffset - targetSeg.startCharOffset,
                        Math.max(0, targetSeg.textView.length() - 1)));
                int line = layout.getLineForOffset(localOffset);
                int lineTopDocY = getViewTopInScroll(targetSeg.textView) + layout.getLineTop(line);
                int lineH = Math.max(1, layout.getLineBottom(line) - layout.getLineTop(line));
                targetY = ReadingGuideHelper.computeTargetScrollYForLine(
                        lineTopDocY, lineH, viewportH, guideViewportFraction, maxScroll);
            } else if (currentSizeSp == book.getTextSizeSp()
                    && book.getScrollMaxHeight() > 0
                    && Math.abs(maxPageH - book.getScrollMaxHeight()) <= 4) {
                targetY = Math.min(maxScroll, book.getScrollY());
            } else if (targetSeg != null && targetSeg.textView.getLayout() != null) {
                Layout layout = targetSeg.textView.getLayout();
                int localOffset = Math.max(0, Math.min(book.getCharOffset() - targetSeg.startCharOffset,
                        Math.max(0, targetSeg.textView.length() - 1)));
                int line = layout.getLineForOffset(localOffset);
                targetY = Math.min(
                        maxScroll,
                        Math.max(0, getViewTopInScroll(targetSeg.textView) + layout.getLineTop(line))
                );
            } else {
                targetY = Math.min(maxScroll, (int) ((book.getScrollPermille() * (long) maxScroll) / 10000L));
            }
            scrollContent.scrollTo(0, targetY);
            isRestoringPosition = false;
            updateScrollProgress(scrollContent);
            syncReadingGuideVisual();
        });
    }

    private void updateProgressFooter() {
        tvPageCounter.setText(getString(R.string.reader_page_counter, book.getCurrentPage(), book.getTotalPages()));
        tvProgressPercent.setText(getString(R.string.format_percent, book.getProgressPercent()));
        progressReader.setProgress(book.getProgressPercent());
    }

    private void completeCurrentChapterAndAdvance() {
        saveHandler.removeCallbacks(debouncedSaveRunnable);
        chapterDao.updateChapterProgress(book.getId(), currentChapterIndex, 100, true);
        if (currentChapter != null) {
            currentChapter.setProgressPercent(100);
            currentChapter.setCompleted(true);
        }

        int nextLeaf = ChapterTreeHelper.findNextLeafIndex(chapterTreeRoots, currentChapterIndex);
        if (nextLeaf > 0) {
            List<Chapter> leaves = ChapterTreeHelper.collectLeafChapters(chapterTreeRoots);
            int leafPos = 1;
            int totalLeaves = Math.max(1, leaves.size());
            for (int i = 0; i < leaves.size(); i++) {
                if (leaves.get(i).getChapterIndex() == currentChapterIndex) {
                    leafPos = i + 1;
                    break;
                }
            }
            int overallPct = Math.min(100, (leafPos * 100) / totalLeaves);
            book.setProgressPercent(overallPct);
            book.setCurrentChapterCompleted(false);
            book.setStatus(Title.STATUS_IN_PROGRESS);
            loadChapter(nextLeaf, false);
            return;
        }

        // Last leaf chapter finished -> mark book completed without forcing chapter selector
        book.setProgressPercent(100);
        book.setCurrentChapterCompleted(true);
        book.setStatus(Title.STATUS_COMPLETED);
        book.setLastOpenedAt(System.currentTimeMillis());
        titleDao.update(book);
        PlaybackSessionManager.getInstance().syncActiveTitle(book);
        Toast.makeText(this, R.string.reader_book_completed_toast, Toast.LENGTH_LONG).show();
        finish();
    }

    private void saveCurrentReadingPosition() {
        saveHandler.removeCallbacks(debouncedSaveRunnable);
        if (book == null || (Title.STATUS_COMPLETED.equals(book.getStatus()) && book.isCurrentChapterCompleted())) {
            return;
        }
        if (!isRestoringPosition) {
            captureScrollStats(scrollContent);
        }
        if (currentChapter != null) {
            chapterDao.updateChapterProgress(
                    book.getId(),
                    currentChapterIndex,
                    currentChapter.getProgressPercent(),
                    currentChapter.isCompleted()
            );
        }
        book.setLastOpenedAt(System.currentTimeMillis());
        saveReadingGuidePosition();
        titleDao.update(book);
        PlaybackSessionManager.getInstance().syncActiveTitle(book);
    }

    private void saveReadingGuidePosition() {
        if (book != null && settingsDao != null) {
            settingsDao.setReaderGuideViewportFraction(guideViewportFraction);
            settingsDao.setReaderGuidePositionRaw(
                    book.getId(),
                    ReadingGuideHelper.encodeMarker(currentChapterIndex, guideCharOffset, guideVerticalFraction)
            );
        }
    }

    private void updateGuideSafeBounds() {
        if (readingGuideOverlay == null) {
            return;
        }
        float density = getResources().getDisplayMetrics().density;
        float topSafe = immersiveHudHidden
                ? 16f * density
                : getResources().getDimension(R.dimen.top_bar_height) + 8f * density;
        float bottomSafe = (!immersiveHudHidden && readerBottomDock != null && readerBottomDock.getHeight() > 0)
                ? readerBottomDock.getHeight() + 20f * density
                : 24f * density;
        readingGuideOverlay.setSafeVerticalBounds(topSafe, bottomSafe);
    }

    private void syncReadingGuideVisual() {
        if (readingGuideOverlay == null || scrollContent == null || btnJumpToReadingMarker == null) {
            return;
        }
        if (!guideEnabled) {
            readingGuideOverlay.setBandVisible(false);
            readingGuideOverlay.setVisibility(View.GONE);
            btnJumpToReadingMarker.setVisibility(View.GONE);
            return;
        }
        if (readingGuideOverlay.getVisibility() != View.VISIBLE) {
            readingGuideOverlay.setVisibility(View.VISIBLE);
        }
        readingGuideOverlay.setPinnedMode(guidePinnedMode);
        updateGuideSafeBounds();

        int scrollY = Math.max(0, scrollContent.getScrollY());
        int viewportH = scrollContent.getHeight();
        if (viewportH <= 0 || scrollContent.getChildCount() == 0) {
            return;
        }
        int docH = Math.max(1, scrollContent.getChildAt(0).getHeight());

        boolean isPdfMode = layoutPdfContainer != null && layoutPdfContainer.getVisibility() == View.VISIBLE;
        if (!isPdfMode && !isRichVisualWithoutProse()) {
            if (!guidePinnedMode) {
                if (readingGuideOverlay.isDragging()) {
                    return;
                }
                float anchorViewportY = viewportH * guideViewportFraction;
                float docY = scrollY + anchorViewportY;
                ProseSegment seg = findProseSegmentForDocY(Math.round(docY));
                if (seg == null || seg.textView.getLayout() == null || seg.textView.length() == 0) {
                    readingGuideOverlay.setBandVisible(false);
                    btnJumpToReadingMarker.setVisibility(View.GONE);
                    return;
                }
                Layout layout = seg.textView.getLayout();
                int lineCount = Math.max(1, layout.getLineCount());
                int proseTopInScroll = getViewTopInScroll(seg.textView);
                int localY = Math.max(0, Math.round(docY - proseTopInScroll));
                int line = Math.max(0, Math.min(lineCount - 1, layout.getLineForVertical(localY)));
                float screenTop = proseTopInScroll + layout.getLineTop(line) - scrollY;
                float screenBottom = proseTopInScroll + layout.getLineBottom(line) - scrollY;
                readingGuideOverlay.setBandBounds(screenTop, screenBottom);
                readingGuideOverlay.setBandVisible(true);
                btnJumpToReadingMarker.setVisibility(View.GONE);
                guideCharOffset = seg.startCharOffset + layout.getLineStart(line);
                lastSnappedLineIndex = line;
                guideVerticalFraction = ReadingGuideHelper.clamp01(docY / docH);
            } else {
                ProseSegment seg = findProseSegmentForCharOffset(guideCharOffset);
                if (seg == null || seg.textView.getLayout() == null || seg.textView.length() == 0) {
                    readingGuideOverlay.setBandVisible(false);
                    btnJumpToReadingMarker.setVisibility(View.GONE);
                    return;
                }
                Layout layout = seg.textView.getLayout();
                int lineCount = Math.max(1, layout.getLineCount());
                int proseTopInScroll = getViewTopInScroll(seg.textView);
                int localOffset = Math.max(0, Math.min(guideCharOffset - seg.startCharOffset,
                        Math.max(0, seg.textView.length() - 1)));
                int line = Math.max(0, Math.min(lineCount - 1, layout.getLineForOffset(localOffset)));
                float screenTop = proseTopInScroll + layout.getLineTop(line) - scrollY;
                float screenBottom = proseTopInScroll + layout.getLineBottom(line) - scrollY;
                int offscreen = ReadingGuideHelper.resolveOffscreenDirection(screenTop, screenBottom, viewportH);
                if (offscreen == 0) {
                    readingGuideOverlay.setBandBounds(screenTop, screenBottom);
                    readingGuideOverlay.setBandVisible(true);
                    btnJumpToReadingMarker.setVisibility(View.GONE);
                } else {
                    readingGuideOverlay.setBandVisible(false);
                    showJumpBackButton(offscreen);
                }
            }
            return;
        }

        float bandHalf = 14f * getResources().getDisplayMetrics().density;
        if (!guidePinnedMode) {
            if (readingGuideOverlay.isDragging()) {
                return;
            }
            float clampedY = readingGuideOverlay.clampCenterY(viewportH * guideViewportFraction);
            readingGuideOverlay.setBandBounds(clampedY - bandHalf, clampedY + bandHalf);
            readingGuideOverlay.setBandVisible(true);
            btnJumpToReadingMarker.setVisibility(View.GONE);
            guideVerticalFraction = ReadingGuideHelper.clamp01((scrollY + clampedY) / docH);
        } else {
            float screenY = guideVerticalFraction * docH - scrollY;
            int offscreen = ReadingGuideHelper.resolveOffscreenDirection(
                    screenY - bandHalf, screenY + bandHalf, viewportH);
            if (offscreen == 0) {
                readingGuideOverlay.setBandBounds(screenY - bandHalf, screenY + bandHalf);
                readingGuideOverlay.setBandVisible(true);
                btnJumpToReadingMarker.setVisibility(View.GONE);
            } else {
                readingGuideOverlay.setBandVisible(false);
                showJumpBackButton(offscreen);
            }
        }
    }

    private void showJumpBackButton(int offscreenDirection) {
        if (btnJumpToReadingMarker == null) {
            return;
        }
        String prefix = offscreenDirection < 0 ? "↑ " : "↓ ";
        btnJumpToReadingMarker.setText(prefix + getString(R.string.reader_guide_jump_back));
        btnJumpToReadingMarker.setVisibility(View.VISIBLE);
    }

    private void handleReadingGuideDragged(float centerScreenY) {
        if (scrollContent == null || readingGuideOverlay == null) {
            return;
        }
        int viewportH = Math.max(1, scrollContent.getHeight());
        guideViewportFraction = ReadingGuideHelper.clampViewportFraction(centerScreenY / viewportH);
        int scrollY = Math.max(0, scrollContent.getScrollY());
        int docH = scrollContent.getChildCount() > 0 ? Math.max(1, scrollContent.getChildAt(0).getHeight()) : 1;

        boolean isPdfMode = layoutPdfContainer != null && layoutPdfContainer.getVisibility() == View.VISIBLE;
        ProseSegment seg = (!isPdfMode && !isRichVisualWithoutProse())
                ? findProseSegmentForDocY(Math.round(scrollY + centerScreenY))
                : null;
        if (seg != null && seg.textView.getLayout() != null && seg.textView.length() > 0) {
            Layout layout = seg.textView.getLayout();
            int proseTopInScroll = getViewTopInScroll(seg.textView);
            int localY = Math.max(0, Math.round(scrollY + centerScreenY - proseTopInScroll));
            int line = Math.max(0, Math.min(layout.getLineCount() - 1, layout.getLineForVertical(localY)));
            float screenTop = proseTopInScroll + layout.getLineTop(line) - scrollY;
            float screenBottom = proseTopInScroll + layout.getLineBottom(line) - scrollY;
            readingGuideOverlay.setBandBounds(screenTop, screenBottom);
            readingGuideOverlay.setBandVisible(true);
            btnJumpToReadingMarker.setVisibility(View.GONE);
            guideCharOffset = seg.startCharOffset + layout.getLineStart(line);
            guideVerticalFraction = ReadingGuideHelper.clamp01((scrollY + centerScreenY) / docH);
            if (line != lastSnappedLineIndex) {
                lastSnappedLineIndex = line;
                readingGuideOverlay.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
        } else {
            float bandHalf = 14f * getResources().getDisplayMetrics().density;
            readingGuideOverlay.setBandBounds(centerScreenY - bandHalf, centerScreenY + bandHalf);
            readingGuideOverlay.setBandVisible(true);
            btnJumpToReadingMarker.setVisibility(View.GONE);
            guideVerticalFraction = ReadingGuideHelper.clamp01((scrollY + centerScreenY) / docH);
        }
    }

    private void jumpBackToReadingMarker() {
        if (scrollContent == null || scrollContent.getChildCount() == 0) {
            return;
        }
        int viewportH = Math.max(1, scrollContent.getHeight());
        int maxScroll = Math.max(0, scrollContent.getChildAt(0).getHeight() - viewportH);
        int targetY;
        boolean isPdfMode = layoutPdfContainer != null && layoutPdfContainer.getVisibility() == View.VISIBLE;
        ProseSegment seg = (!isPdfMode && !isRichVisualWithoutProse())
                ? findProseSegmentForCharOffset(guideCharOffset)
                : null;
        if (seg != null && seg.textView.getLayout() != null) {
            Layout layout = seg.textView.getLayout();
            int localOffset = Math.max(0, Math.min(guideCharOffset - seg.startCharOffset,
                    Math.max(0, seg.textView.length() - 1)));
            int line = layout.getLineForOffset(localOffset);
            int lineTopDocY = getViewTopInScroll(seg.textView) + layout.getLineTop(line);
            int lineH = Math.max(1, layout.getLineBottom(line) - layout.getLineTop(line));
            targetY = ReadingGuideHelper.computeTargetScrollYForLine(
                    lineTopDocY, lineH, viewportH, guideViewportFraction, maxScroll);
        } else {
            int docH = Math.max(1, scrollContent.getChildAt(0).getHeight());
            int anchorY = Math.round(viewportH * ReadingGuideHelper.clampViewportFraction(guideViewportFraction));
            targetY = Math.max(0, Math.min(maxScroll, Math.round(guideVerticalFraction * docH) - anchorY));
        }
        scrollContent.smoothScrollTo(0, targetY);
    }

    private void updateGuideModeUi() {
        if (btnGuideToggle != null) {
            btnGuideToggle.setAlpha(guideEnabled ? 1f : 0.45f);
            int tintColor = resolveAttrColor(
                    guideEnabled ? androidx.appcompat.R.attr.colorPrimary : R.attr.ereaderTextMuted);
            btnGuideToggle.setImageTintList(ColorStateList.valueOf(tintColor));
        }
        if (btnGuideOff == null || btnGuideScroll == null || btnGuidePinned == null) {
            return;
        }
        int activeBg = resolveAttrColor(com.google.android.material.R.attr.colorPrimaryContainer);
        int inactiveBg = resolveAttrColor(R.attr.ereaderContainerBg);
        int activeText = getColor(R.color.white);
        int inactiveText = resolveAttrColor(R.attr.ereaderTextSecondary);

        styleGuideButton(btnGuideOff, !guideEnabled, activeBg, inactiveBg, activeText, inactiveText);
        styleGuideButton(btnGuideScroll, guideEnabled && !guidePinnedMode, activeBg, inactiveBg, activeText, inactiveText);
        styleGuideButton(btnGuidePinned, guideEnabled && guidePinnedMode, activeBg, inactiveBg, activeText, inactiveText);
    }

    private static void styleGuideButton(
            @NonNull MaterialButton button,
            boolean active,
            int activeBg,
            int inactiveBg,
            int activeText,
            int inactiveText
    ) {
        button.setBackgroundTintList(ColorStateList.valueOf(active ? activeBg : inactiveBg));
        button.setTextColor(active ? activeText : inactiveText);
        button.setAlpha(active ? 1f : 0.72f);
    }

    private int resolveAttrColor(int attrRes) {
        TypedValue tv = new TypedValue();
        if (getTheme().resolveAttribute(attrRes, tv, true)) {
            return tv.data;
        }
        return Color.WHITE;
    }

    private void setImmersiveHudHidden(boolean hidden, boolean animate) {
        immersiveHudHidden = hidden;
        if (hidden && typographyHud != null) {
            typographyHud.setVisibility(View.GONE);
        }
        if (readerTopBar == null || readerBottomDock == null) {
            syncReadingGuideVisual();
            return;
        }
        float density = getResources().getDisplayMetrics().density;
        float topOffset = hidden
                ? -(readerTopBar.getHeight() > 0 ? readerTopBar.getHeight() : getResources().getDimension(R.dimen.top_bar_height))
                : 0f;
        float bottomOffset = hidden
                ? (readerBottomDock.getHeight() > 0 ? readerBottomDock.getHeight() + 32f * density : 220f * density)
                : 0f;

        readerTopBar.animate().cancel();
        readerBottomDock.animate().cancel();

        if (!hidden) {
            readerTopBar.setVisibility(View.VISIBLE);
            readerBottomDock.setVisibility(View.VISIBLE);
        }

        if (!animate) {
            readerTopBar.setTranslationY(topOffset);
            readerTopBar.setAlpha(hidden ? 0f : 1f);
            readerBottomDock.setTranslationY(bottomOffset);
            readerBottomDock.setAlpha(hidden ? 0f : 1f);
            if (hidden) {
                readerTopBar.setVisibility(View.GONE);
                readerBottomDock.setVisibility(View.GONE);
            }
            syncReadingGuideVisual();
            return;
        }

        DecelerateInterpolator interpolator = new DecelerateInterpolator();
        readerTopBar.animate()
                .translationY(topOffset)
                .alpha(hidden ? 0f : 1f)
                .setDuration(200L)
                .setInterpolator(interpolator)
                .withEndAction(() -> {
                    if (hidden && readerTopBar != null) {
                        readerTopBar.setVisibility(View.GONE);
                    }
                })
                .start();

        readerBottomDock.animate()
                .translationY(bottomOffset)
                .alpha(hidden ? 0f : 1f)
                .setDuration(200L)
                .setInterpolator(interpolator)
                .withEndAction(() -> {
                    if (hidden && readerBottomDock != null) {
                        readerBottomDock.setVisibility(View.GONE);
                    }
                })
                .start();

        syncReadingGuideVisual();
    }

    private void adjustReaderFontSizeBy(int deltaSp) {
        if (deltaSp == 0 || (layoutPdfContainer != null && layoutPdfContainer.getVisibility() == View.VISIBLE)) {
            return;
        }
        int currentSize = settingsDao.getReaderFontSizeSp();
        int nextSize = Math.max(12, Math.min(28, currentSize + deltaSp));
        if (nextSize != currentSize) {
            captureScrollStats(scrollContent);
            settingsDao.setReaderFontSizeSp(nextSize);
            applyTypographyFromSettings();
            restoreProsePositionAfterLayout(true);
        }
    }

    private void handleSwipeNext() {
        if (layoutPdfContainer != null && layoutPdfContainer.getVisibility() == View.VISIBLE) {
            if (currentPdfPageZeroBased < pdfTotalPages - 1) {
                showPdfPage(currentPdfPageZeroBased + 1);
            }
            return;
        }
        int nextLeaf = ChapterTreeHelper.findNextLeafIndex(chapterTreeRoots, currentChapterIndex);
        if (nextLeaf > 0) {
            saveCurrentReadingPosition();
            loadChapter(nextLeaf, false);
        }
    }

    private void handleSwipePrev() {
        if (layoutPdfContainer != null && layoutPdfContainer.getVisibility() == View.VISIBLE) {
            if (currentPdfPageZeroBased > 0) {
                showPdfPage(currentPdfPageZeroBased - 1);
            }
            return;
        }
        int prevLeaf = ChapterTreeHelper.findPreviousLeafIndex(chapterTreeRoots, currentChapterIndex);
        if (prevLeaf > 0) {
            saveCurrentReadingPosition();
            loadChapter(prevLeaf, false);
        }
    }

    private void applyTypographyFromSettings() {
        int sizeSp = settingsDao.getReaderFontSizeSp();
        String family = settingsDao.getReaderFontFamily();

        tvFontSizeLabel.setText(getString(R.string.reader_font_size_fmt, sizeSp));
        Typeface tf = "sans-serif".equals(family) ? Typeface.SANS_SERIF : Typeface.SERIF;
        tvProseBody.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        tvProseBody.setTypeface(tf);
        for (ProseSegment seg : activeProseSegments) {
            if (seg.textView != tvProseBody) {
                seg.textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
                seg.textView.setTypeface(tf);
            }
        }

        boolean isSerif = !"sans-serif".equals(family);
        btnFontSerif.setAlpha(isSerif ? 1f : 0.65f);
        btnFontSans.setAlpha(isSerif ? 0.65f : 1f);
    }

    private void showSaveBookmarkNoteDialog() {
        EditText input = new EditText(this);
        input.setHint(R.string.reader_note_hint);
        int pad = getResources().getDimensionPixelSize(R.dimen.space_base);
        input.setPadding(pad, pad, pad, pad);

        String posLabel = getString(R.string.chapter_active_badge_fmt, currentChapterIndex)
                + " • " + getString(R.string.format_pages_of, book.getCurrentPage(), book.getTotalPages());

        new AlertDialog.Builder(this)
                .setTitle(R.string.reader_note_dialog_title)
                .setView(input)
                .setPositiveButton(R.string.reader_save_note, (d, w) -> {
                    String noteText = input.getText() != null ? input.getText().toString().trim() : "";
                    String type = noteText.isEmpty() ? BookmarkNote.TYPE_BOOKMARK : BookmarkNote.TYPE_NOTE;
                    bookmarkNoteDao.insert(new BookmarkNote(
                            0, book.getId(), currentChapterIndex, type, posLabel,
                            noteText.isEmpty() ? posLabel : noteText,
                            System.currentTimeMillis()
                    ));
                    Toast.makeText(this, R.string.reader_bookmark_saved, Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton(R.string.reader_save_bookmark_only, (d, w) -> {
                    bookmarkNoteDao.insert(new BookmarkNote(
                            0, book.getId(), currentChapterIndex, BookmarkNote.TYPE_BOOKMARK, posLabel,
                            posLabel, System.currentTimeMillis()
                    ));
                    Toast.makeText(this, R.string.reader_bookmark_saved, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    @SuppressLint("ClickableViewAccessibility")
    private void attachProseTapHandler(@NonNull TextView tv, int blockIndex) {
        GestureDetector detector = new GestureDetector(
                this,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDown(@NonNull MotionEvent e) {
                        return true;
                    }

                    @Override
                    public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
                        if (isTtsActiveForCurrentChapter()) {
                            Layout layout = tv.getLayout();
                            if (layout != null) {
                                int x = Math.max(0, (int) e.getX() - tv.getTotalPaddingLeft() + tv.getScrollX());
                                int y = Math.max(0, (int) e.getY() - tv.getTotalPaddingTop() + tv.getScrollY());
                                int line = Math.max(0, Math.min(layout.getLineCount() - 1, layout.getLineForVertical(y)));
                                int offset = layout.getOffsetForHorizontal(line, x);
                                TtsPlaybackManager.getInstance().seekToOffset(blockIndex, offset);
                                return true;
                            }
                        }
                        if (toggleHudAction != null) {
                            toggleHudAction.run();
                        }
                        return true;
                    }
                }
        );
        tv.setOnTouchListener((v, event) -> detector.onTouchEvent(event));
    }

    private boolean isTtsActiveForCurrentBook() {
        TtsPlaybackManager tts = TtsPlaybackManager.getInstance();
        return book != null && tts.isActive() && tts.getCurrentTitleId() == book.getId();
    }

    private boolean isTtsActiveForCurrentChapter() {
        TtsPlaybackManager tts = TtsPlaybackManager.getInstance();
        return book != null
                && tts.isActive()
                && tts.getCurrentTitleId() == book.getId()
                && tts.getCurrentChapterIndex() == currentChapterIndex;
    }

    private void onTtsActionTapped() {
        if (layoutPdfContainer != null && layoutPdfContainer.getVisibility() == View.VISIBLE) {
            Toast.makeText(this, R.string.tts_no_text, Toast.LENGTH_SHORT).show();
            return;
        }
        String contentText = currentChapter != null ? currentChapter.getContentText() : "";
        if (contentText.trim().isEmpty()) {
            Toast.makeText(this, R.string.tts_no_text, Toast.LENGTH_SHORT).show();
            return;
        }
        if (isTtsActiveForCurrentChapter()) {
            TtsPlaybackManager.getInstance().togglePlayPause(this);
            updateTtsControlsUi();
            return;
        }
        if (!TtsModelManager.isModelReady(this)) {
            showTtsModelDownloadDialog();
            return;
        }
        startTtsFromCurrentPosition();
    }

    private void startTtsFromCurrentPosition() {
        int startBlockIndex = TtsSegment.BLOCK_INDEX_HEADING;
        int startCharOffset = 0;
        if (scrollContent != null && scrollContent.getScrollY() > 24 && !activeProseSegments.isEmpty()) {
            int docY = scrollContent.getScrollY() + Math.round(24f * getResources().getDisplayMetrics().density);
            ProseSegment seg = findProseSegmentForDocY(docY);
            if (seg != null) {
                int idx = activeProseSegments.indexOf(seg);
                if (idx >= 0) {
                    startBlockIndex = idx;
                    Layout layout = seg.textView.getLayout();
                    if (layout != null) {
                        int localY = Math.max(0, docY - getViewTopInScroll(seg.textView));
                        int line = Math.max(0, Math.min(layout.getLineCount() - 1, layout.getLineForVertical(localY)));
                        startCharOffset = layout.getLineStart(line);
                    }
                }
            }
        }
        startTtsForCurrentChapter(startBlockIndex, startCharOffset);
    }

    private void startTtsForCurrentChapter(int startBlockIndex, int startCharOffset) {
        if (book == null || currentChapter == null) {
            return;
        }
        String contentText = currentChapter.getContentText();
        if (contentText.trim().isEmpty()) {
            Toast.makeText(this, R.string.tts_no_text, Toast.LENGTH_SHORT).show();
            return;
        }
        String chapterTitle = currentChapter.getChapterTitle();
        TtsPlaybackManager.getInstance().startReading(
                this,
                book.getId(),
                currentChapterIndex,
                chapterTitle,
                contentText,
                startBlockIndex,
                startCharOffset,
                buildTtsConfig()
        );
        updateTtsControlsUi();
    }

    @NonNull
    private TtsPlaybackManager.TtsConfig buildTtsConfig() {
        return new TtsPlaybackManager.TtsConfig(
                settingsDao.getTtsNarratorVoice(),
                settingsDao.isTtsDialogueEnabled(),
                settingsDao.getTtsDialogueVoice(),
                settingsDao.getTtsSpeed()
        );
    }

    private void syncTtsUiWithManager() {
        TtsPlaybackManager tts = TtsPlaybackManager.getInstance();
        if (book != null && tts.isActive() && tts.getCurrentTitleId() == book.getId()) {
            int activeChapter = tts.getCurrentChapterIndex();
            if (activeChapter > 0 && activeChapter != currentChapterIndex) {
                isTtsAutoChapterLoading = true;
                try {
                    loadChapter(activeChapter, false);
                } finally {
                    isTtsAutoChapterLoading = false;
                }
            } else {
                TtsSegment seg = tts.getCurrentSegment();
                if (seg != null) {
                    applyTtsHighlight(seg);
                }
            }
        } else {
            clearTtsHighlight();
        }
        updateTtsControlsUi();
    }

    private void applyPendingOrCurrentTtsHighlight() {
        if (!isTtsActiveForCurrentChapter()) {
            return;
        }
        TtsSegment target = pendingHighlightSegment != null
                ? pendingHighlightSegment
                : TtsPlaybackManager.getInstance().getCurrentSegment();
        pendingHighlightSegment = null;
        if (target != null) {
            applyTtsHighlight(target);
        }
    }

    private void updateTtsControlsUi() {
        if (ttsPlaybackBar == null) {
            return;
        }
        TtsPlaybackManager tts = TtsPlaybackManager.getInstance();
        boolean activeHere = isTtsActiveForCurrentBook();
        ttsPlaybackBar.setVisibility(activeHere ? View.VISIBLE : View.GONE);

        if (ivActionTts != null && tvActionTts != null) {
            int tint = resolveAttrColor(activeHere ? androidx.appcompat.R.attr.colorPrimary : R.attr.ereaderTextPrimary);
            ivActionTts.setImageTintList(ColorStateList.valueOf(tint));
            tvActionTts.setTextColor(tint);
        }

        if (activeHere) {
            TtsPlaybackManager.State state = tts.getState();
            boolean loading = state == TtsPlaybackManager.State.LOADING;
            boolean playing = state == TtsPlaybackManager.State.PLAYING;
            progressTtsLoading.setVisibility(loading ? View.VISIBLE : View.GONE);
            btnTtsPlayPause.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
            btnTtsPlayPause.setAlpha(loading ? 0.55f : 1f);
            btnTtsSpeed.setText(formatTtsSpeed(settingsDao.getTtsSpeed()));
        }

        if (readerBottomDock != null) {
            readerBottomDock.post(this::updateGuideSafeBounds);
        }
    }

    private void applyTtsHighlight(@NonNull TtsSegment segment) {
        clearTtsHighlight();
        if (isFinishing() || isDestroyed()) {
            return;
        }
        TextView target;
        if (segment.blockIndex == TtsSegment.BLOCK_INDEX_HEADING) {
            target = tvChapterTitle;
        } else if (segment.blockIndex >= 0 && segment.blockIndex < activeProseSegments.size()) {
            target = activeProseSegments.get(segment.blockIndex).textView;
        } else {
            return;
        }
        if (target == null) {
            return;
        }
        CharSequence raw = target.getText();
        if (raw == null || raw.length() == 0) {
            return;
        }
        int len = raw.length();
        int start = Math.max(0, Math.min(segment.startCharOffset, len - 1));
        int end = Math.max(start + 1, Math.min(segment.endCharOffset, len));
        if (start >= end) {
            return;
        }

        SpannableString spannable = new SpannableString(raw.toString());
        int accentColor = resolveAttrColor(androidx.appcompat.R.attr.colorPrimary);
        int highlightColor = ColorUtils.setAlphaComponent(accentColor, 64);
        BackgroundColorSpan span = new BackgroundColorSpan(highlightColor);
        spannable.setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        target.setText(spannable, TextView.BufferType.SPANNABLE);
        currentHighlightedTextView = target;
        currentHighlightSpan = span;

        scrollToKeepHighlightVisible(target, start, end);
    }

    private void clearTtsHighlight() {
        if (currentHighlightedTextView != null && currentHighlightSpan != null) {
            CharSequence text = currentHighlightedTextView.getText();
            if (text instanceof Spannable) {
                ((Spannable) text).removeSpan(currentHighlightSpan);
            } else if (text != null) {
                currentHighlightedTextView.setText(text.toString());
            }
        }
        currentHighlightedTextView = null;
        currentHighlightSpan = null;
    }

    private void scrollToKeepHighlightVisible(@NonNull TextView target, int start, int end) {
        if (scrollContent == null || scrollContent.getChildCount() == 0) {
            return;
        }
        Layout layout = target.getLayout();
        if (layout == null) {
            target.post(() -> {
                if (!isFinishing() && !isDestroyed() && target.getLayout() != null) {
                    scrollToKeepHighlightVisible(target, start, end);
                }
            });
            return;
        }
        int len = Math.max(1, target.length());
        int lineStart = layout.getLineForOffset(Math.max(0, Math.min(start, len - 1)));
        int lineEnd = layout.getLineForOffset(Math.max(0, Math.min(Math.max(0, end - 1), len - 1)));
        int viewTop = getViewTopInScroll(target);
        int topDocY = viewTop + layout.getLineTop(lineStart);
        int bottomDocY = viewTop + layout.getLineBottom(lineEnd);

        int viewportH = scrollContent.getHeight();
        if (viewportH <= 0) {
            return;
        }
        int scrollY = scrollContent.getScrollY();
        float density = getResources().getDisplayMetrics().density;
        int topSafe = immersiveHudHidden
                ? Math.round(16f * density)
                : Math.round(getResources().getDimension(R.dimen.top_bar_height) + 16f * density);
        int bottomSafe = (!immersiveHudHidden && readerBottomDock != null && readerBottomDock.getHeight() > 0)
                ? readerBottomDock.getHeight() + Math.round(24f * density)
                : Math.round(32f * density);

        if (topDocY < scrollY + topSafe || bottomDocY > scrollY + viewportH - bottomSafe) {
            int maxScroll = Math.max(0, scrollContent.getChildAt(0).getHeight() - viewportH);
            int targetY = Math.max(0, Math.min(maxScroll, topDocY - Math.round(viewportH * 0.28f)));
            scrollContent.smoothScrollTo(0, targetY);
        }
    }

    private void showTtsSpeedDialog() {
        float current = settingsDao.getTtsSpeed();
        String[] labels = new String[TTS_SPEED_OPTIONS.length];
        int checked = 2;
        for (int i = 0; i < TTS_SPEED_OPTIONS.length; i++) {
            labels[i] = formatTtsSpeed(TTS_SPEED_OPTIONS[i]);
            if (Math.abs(TTS_SPEED_OPTIONS[i] - current) < 0.03f) {
                checked = i;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.tts_speed_title)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    float chosen = TTS_SPEED_OPTIONS[which];
                    settingsDao.setTtsSpeed(chosen);
                    TtsPlaybackManager.getInstance().setSpeed(chosen);
                    if (btnTtsSpeed != null) {
                        btnTtsSpeed.setText(formatTtsSpeed(chosen));
                    }
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void showTtsVoiceDialog() {
        float density = getResources().getDisplayMetrics().density;
        int pad = Math.round(20f * density);
        int rowPadV = Math.round(10f * density);

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad / 2, pad, pad / 2);

        TextView tvNarratorVal = new TextView(this);
        tvNarratorVal.setText(TtsVoiceCatalog.getVoiceOrDefault(settingsDao.getTtsNarratorVoice()).displayName);
        tvNarratorVal.setTextColor(resolveAttrColor(R.attr.ereaderTextAccent));

        TextView tvDialogueVal = new TextView(this);
        tvDialogueVal.setText(TtsVoiceCatalog.getVoiceOrDefault(settingsDao.getTtsDialogueVoice()).displayName);
        tvDialogueVal.setTextColor(resolveAttrColor(R.attr.ereaderTextAccent));

        LinearLayout narratorRow = buildQuickDialogRow(getString(R.string.tts_narrator_voice), tvNarratorVal, rowPadV);
        LinearLayout dialogueRow = buildQuickDialogRow(getString(R.string.tts_dialogue_voice), tvDialogueVal, rowPadV);

        LinearLayout switchRow = new LinearLayout(this);
        switchRow.setOrientation(LinearLayout.HORIZONTAL);
        switchRow.setGravity(Gravity.CENTER_VERTICAL);
        switchRow.setPadding(0, rowPadV, 0, rowPadV);

        TextView tvSwitchLabel = new TextView(this);
        tvSwitchLabel.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tvSwitchLabel.setText(R.string.tts_dialogue_switch);
        tvSwitchLabel.setTextColor(resolveAttrColor(R.attr.ereaderTextPrimary));

        MaterialSwitch switchDialogue = new MaterialSwitch(this);
        boolean dialogueEnabled = settingsDao.isTtsDialogueEnabled();
        switchDialogue.setChecked(dialogueEnabled);
        dialogueRow.setEnabled(dialogueEnabled);
        dialogueRow.setAlpha(dialogueEnabled ? 1f : 0.45f);

        switchDialogue.setOnCheckedChangeListener((buttonView, isChecked) -> {
            settingsDao.setTtsDialogueEnabled(isChecked);
            dialogueRow.setEnabled(isChecked);
            dialogueRow.setAlpha(isChecked ? 1f : 0.45f);
            TtsPlaybackManager.getInstance().setConfig(buildTtsConfig());
        });

        switchRow.addView(tvSwitchLabel);
        switchRow.addView(switchDialogue);

        narratorRow.setOnClickListener(v -> showSingleVoicePicker(true, () -> {
            tvNarratorVal.setText(TtsVoiceCatalog.getVoiceOrDefault(settingsDao.getTtsNarratorVoice()).displayName);
            tvDialogueVal.setText(TtsVoiceCatalog.getVoiceOrDefault(settingsDao.getTtsDialogueVoice()).displayName);
        }));
        dialogueRow.setOnClickListener(v -> {
            if (!settingsDao.isTtsDialogueEnabled()) {
                return;
            }
            showSingleVoicePicker(false, () ->
                    tvDialogueVal.setText(TtsVoiceCatalog.getVoiceOrDefault(settingsDao.getTtsDialogueVoice()).displayName));
        });

        container.addView(narratorRow);
        container.addView(switchRow);
        container.addView(dialogueRow);

        new AlertDialog.Builder(this)
                .setTitle(R.string.tts_voice_dialog_title)
                .setView(container)
                .setPositiveButton(R.string.action_close, null)
                .show();
    }

    @NonNull
    private LinearLayout buildQuickDialogRow(@NonNull String label, @NonNull TextView valueView, int padV) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, padV, 0, padV);
        row.setClickable(true);
        row.setFocusable(true);
        TypedValue ripple = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
            row.setBackgroundResource(ripple.resourceId);
        }

        TextView tvLabel = new TextView(this);
        tvLabel.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tvLabel.setText(label);
        tvLabel.setTextColor(resolveAttrColor(R.attr.ereaderTextPrimary));

        row.addView(tvLabel);
        row.addView(valueView);
        return row;
    }

    private void showSingleVoicePicker(boolean isNarrator, @NonNull Runnable onUpdated) {
        List<TtsVoiceCatalog.Voice> voices = TtsVoiceCatalog.getVoices();
        String[] labels = new String[voices.size()];
        String currentId = isNarrator ? settingsDao.getTtsNarratorVoice() : settingsDao.getTtsDialogueVoice();
        int checked = 0;
        for (int i = 0; i < voices.size(); i++) {
            labels[i] = voices.get(i).displayName;
            if (voices.get(i).id.equals(currentId)) {
                checked = i;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle(isNarrator ? R.string.tts_narrator_voice : R.string.tts_dialogue_voice)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    String chosenId = voices.get(which).id;
                    if (isNarrator) {
                        settingsDao.setTtsNarratorVoice(chosenId);
                        if (chosenId.equals(settingsDao.getTtsDialogueVoice())) {
                            settingsDao.setTtsDialogueVoice(TtsVoiceCatalog.getOppositeDefaultVoiceId(chosenId));
                        }
                    } else {
                        settingsDao.setTtsDialogueVoice(chosenId);
                    }
                    TtsPlaybackManager.getInstance().setConfig(buildTtsConfig());
                    onUpdated.run();
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void showTtsModelDownloadDialog() {
        if (ttsDownloadDialog != null && ttsDownloadDialog.isShowing()) {
            return;
        }
        float density = getResources().getDisplayMetrics().density;
        int pad = Math.round(20f * density);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad / 2, pad, pad / 2);

        TextView tvStatus = new TextView(this);
        tvStatus.setText(R.string.tts_download_message);
        tvStatus.setTextColor(resolveAttrColor(R.attr.ereaderTextSecondary));
        container.addView(tvStatus);

        ProgressBar progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        pbLp.topMargin = Math.round(14f * density);
        progressBar.setLayoutParams(pbLp);
        progressBar.setMax(100);
        progressBar.setProgress(0);
        progressBar.setVisibility(View.GONE);
        container.addView(progressBar);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.tts_download_title)
                .setView(container)
                .setCancelable(false)
                .setPositiveButton(R.string.tts_download_btn, null)
                .setNegativeButton(R.string.action_cancel, (d, w) -> TtsModelManager.cancelDownload())
                .create();

        Runnable startDownloadAction = () -> {
            Button positiveBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (positiveBtn != null) {
                positiveBtn.setEnabled(false);
                positiveBtn.setVisibility(View.GONE);
            }
            progressBar.setVisibility(View.VISIBLE);
            progressBar.setIndeterminate(true);
            TtsModelManager.downloadModel(this, new TtsModelManager.DownloadListener() {
                @Override
                public void onProgress(long processedBytes, long totalBytes, @NonNull TtsModelManager.Phase phase) {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    if (phase == TtsModelManager.Phase.EXTRACTING) {
                        progressBar.setIndeterminate(true);
                        tvStatus.setText(R.string.tts_extracting);
                    } else {
                        long effectiveTotal = totalBytes > 0 ? totalBytes : TtsVoiceCatalog.MODEL_APPROX_SIZE_BYTES;
                        int pct = (int) Math.min(100L, Math.max(0L, (processedBytes * 100L) / Math.max(1L, effectiveTotal)));
                        progressBar.setIndeterminate(false);
                        progressBar.setProgress(pct);
                        tvStatus.setText(getString(
                                R.string.tts_downloading_fmt,
                                Formatter.formatShortFileSize(EbookReaderActivity.this, processedBytes),
                                Formatter.formatShortFileSize(EbookReaderActivity.this, effectiveTotal)
                        ));
                    }
                }

                @Override
                public void onCompleted(@NonNull File modelDir) {
                    dismissTtsDownloadDialog();
                    if (!isFinishing() && !isDestroyed()) {
                        Toast.makeText(EbookReaderActivity.this, R.string.tts_download_ready, Toast.LENGTH_SHORT).show();
                        startTtsFromCurrentPosition();
                    }
                }

                @Override
                public void onCancelled() {
                    dismissTtsDownloadDialog();
                    if (!isFinishing() && !isDestroyed()) {
                        Toast.makeText(EbookReaderActivity.this, R.string.tts_download_cancelled, Toast.LENGTH_SHORT).show();
                    }
                }

                @Override
                public void onError(@NonNull String message) {
                    dismissTtsDownloadDialog();
                    if (!isFinishing() && !isDestroyed()) {
                        Toast.makeText(
                                EbookReaderActivity.this,
                                getString(R.string.tts_download_error, message),
                                Toast.LENGTH_LONG
                        ).show();
                    }
                }
            });
        };

        dialog.setOnShowListener(d -> {
            Button positiveBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (positiveBtn != null) {
                positiveBtn.setOnClickListener(v -> startDownloadAction.run());
            }
            if (TtsModelManager.isDownloading()) {
                startDownloadAction.run();
            }
        });

        ttsDownloadDialog = dialog;
        dialog.show();
    }

    private void dismissTtsDownloadDialog() {
        if (ttsDownloadDialog != null) {
            if (ttsDownloadDialog.isShowing()) {
                ttsDownloadDialog.dismiss();
            }
            ttsDownloadDialog = null;
        }
    }

    @NonNull
    private static String formatTtsSpeed(float speed) {
        if (Math.abs(speed - Math.round(speed)) < 0.01f) {
            return String.format(Locale.ROOT, "%.1fx", speed);
        }
        return String.format(Locale.ROOT, "%.2fx", speed).replaceAll("0x$", "x");
    }
}
