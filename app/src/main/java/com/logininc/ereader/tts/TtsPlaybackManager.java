package com.logininc.ereader.tts;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.logininc.ereader.model.Chapter;
import com.logininc.ereader.model.Title;
import com.logininc.ereader.persistence.ChapterDao;
import com.logininc.ereader.persistence.TitleDao;
import com.logininc.ereader.service.PlaybackSessionManager;
import com.logininc.ereader.service.SleepTimerController;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Coordinates offline neural TTS playback with 3-segment asynchronous pre-buffering,
 * dual-voice narrator/dialogue switching, sentence-level seek/skip, automatic chapter
 * advancement, {@link PlaybackSessionManager} mutual exclusion, and {@link SleepTimerController}
 * integration.
 */
public final class TtsPlaybackManager {

    private static final String TAG = "TtsPlaybackManager";
    private static final int PREBUFFER_CAPACITY = 3;
    private static final int AUDIO_WRITE_CHUNK_SAMPLES = 2048;
    private static final long MAX_SILENCE_MS = 2_500L;

    public enum State {
        IDLE,
        LOADING,
        PLAYING,
        PAUSED
    }

    public static final class TtsConfig {
        @NonNull
        public final String narratorVoiceId;
        public final boolean dialogueVoiceEnabled;
        @NonNull
        public final String dialogueVoiceId;
        public final float speed;

        public TtsConfig(
                @Nullable String narratorVoiceId,
                boolean dialogueVoiceEnabled,
                @Nullable String dialogueVoiceId,
                float speed
        ) {
            this.narratorVoiceId = TtsVoiceCatalog.getVoiceOrDefault(narratorVoiceId).id;
            this.dialogueVoiceEnabled = dialogueVoiceEnabled;
            this.dialogueVoiceId = TtsVoiceCatalog.getVoiceOrDefault(
                    dialogueVoiceId != null ? dialogueVoiceId
                            : TtsVoiceCatalog.getOppositeDefaultVoiceId(this.narratorVoiceId)
            ).id;
            this.speed = TtsVoiceCatalog.clampSpeed(speed);
        }

        @NonNull
        public static TtsConfig defaults() {
            return new TtsConfig(
                    TtsVoiceCatalog.DEFAULT_NARRATOR_VOICE_ID,
                    true,
                    TtsVoiceCatalog.DEFAULT_DIALOGUE_VOICE_ID,
                    TtsVoiceCatalog.DEFAULT_SPEED
            );
        }
    }

    public interface Listener {
        void onStateChanged(@NonNull State state, int titleId, int chapterIndex);

        void onSegmentChanged(@NonNull TtsSegment segment, int segmentIndex, int totalSegments);

        void onChapterChanged(int titleId, int newChapterIndex);

        void onError(@NonNull String message);
    }

    private static final class SynthesizedChunk {
        final long generation;
        final boolean chapterEnd;
        @Nullable
        final TtsSegment segment;
        final int segmentIndex;
        @NonNull
        final short[] pcm16;
        final int sampleRate;
        final long pauseAfterMs;

        SynthesizedChunk(
                long generation,
                @NonNull TtsSegment segment,
                int segmentIndex,
                @NonNull short[] pcm16,
                int sampleRate,
                long pauseAfterMs
        ) {
            this.generation = generation;
            this.chapterEnd = false;
            this.segment = segment;
            this.segmentIndex = segmentIndex;
            this.pcm16 = pcm16;
            this.sampleRate = sampleRate;
            this.pauseAfterMs = Math.max(0L, Math.min(MAX_SILENCE_MS, pauseAfterMs));
        }

        static SynthesizedChunk endOfChapter(long generation) {
            return new SynthesizedChunk(generation);
        }

        private SynthesizedChunk(long generation) {
            this.generation = generation;
            this.chapterEnd = true;
            this.segment = null;
            this.segmentIndex = -1;
            this.pcm16 = new short[0];
            this.sampleRate = 24_000;
            this.pauseAfterMs = 0L;
        }
    }

    private static volatile TtsPlaybackManager instance;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final KokoroTtsEngine engine = new KokoroTtsEngine();
    private final ExecutorService synthExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tts-synth-producer");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService audioExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tts-audio-consumer");
        t.setDaemon(true);
        return t;
    });

    private final Object pauseLock = new Object();
    private final Object trackLock = new Object();
    private final AtomicLong generationCounter = new AtomicLong(0L);
    private final AtomicBoolean paused = new AtomicBoolean(false);

    @Nullable
    private volatile Context appContext;
    @Nullable
    private volatile TtsPlaybackService attachedService;
    @Nullable
    private volatile AudioTrack audioTrack;
    private volatile int audioTrackSampleRate = 0;
    private volatile boolean ducked = false;

    @NonNull
    private volatile State state = State.IDLE;
    @NonNull
    private volatile TtsConfig config = TtsConfig.defaults();
    @NonNull
    private volatile List<TtsSegment> segments = Collections.emptyList();
    private volatile int currentTitleId = -1;
    private volatile int currentChapterIndex = -1;
    private volatile int currentSegmentIndex = -1;
    @NonNull
    private volatile String bookTitle = "";
    @NonNull
    private volatile String chapterTitle = "";

    @Nullable
    private volatile BlockingQueue<SynthesizedChunk> activeQueue;

    private TtsPlaybackManager() {
    }

    @NonNull
    public static TtsPlaybackManager getInstance() {
        if (instance == null) {
            synchronized (TtsPlaybackManager.class) {
                if (instance == null) {
                    instance = new TtsPlaybackManager();
                }
            }
        }
        return instance;
    }

    public void addListener(@NonNull Listener listener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(@NonNull Listener listener) {
        listeners.remove(listener);
    }

    void attachService(@NonNull TtsPlaybackService service) {
        attachedService = service;
        service.updatePlaybackNotification();
    }

    void detachService(@NonNull TtsPlaybackService service) {
        if (attachedService == service) {
            attachedService = null;
        }
    }

    @NonNull
    public State getState() {
        return state;
    }

    public boolean isPlaying() {
        return state == State.PLAYING || state == State.LOADING;
    }

    public boolean isActive() {
        return state != State.IDLE;
    }

    @NonNull
    public TtsConfig getConfig() {
        return config;
    }

    public int getCurrentTitleId() {
        return currentTitleId;
    }

    public int getCurrentChapterIndex() {
        return currentChapterIndex;
    }

    public int getCurrentSegmentIndex() {
        return currentSegmentIndex;
    }

    public int getTotalSegments() {
        return segments.size();
    }

    @Nullable
    public TtsSegment getCurrentSegment() {
        List<TtsSegment> list = segments;
        int idx = currentSegmentIndex;
        if (idx >= 0 && idx < list.size()) {
            return list.get(idx);
        }
        return null;
    }

    @NonNull
    public String getBookTitle() {
        return bookTitle;
    }

    @NonNull
    public String getChapterTitle() {
        return chapterTitle;
    }

    /**
     * Updates TTS voice/dialogue/speed configuration. If currently active, restarts pre-buffering
     * from the current segment so changes apply immediately.
     */
    public void setConfig(@NonNull TtsConfig newConfig) {
        this.config = newConfig;
        if (isActive() && currentSegmentIndex >= 0 && !segments.isEmpty()) {
            boolean wasPaused = (state == State.PAUSED);
            startPipelineFromSegment(currentSegmentIndex, wasPaused);
        } else {
            notifyServiceUpdate();
        }
    }

    public void setSpeed(float speed) {
        TtsConfig current = this.config;
        setConfig(new TtsConfig(
                current.narratorVoiceId,
                current.dialogueVoiceEnabled,
                current.dialogueVoiceId,
                speed
        ));
    }

    /**
     * Starts reading the given chapter from {@code (startBlockIndex, startCharOffset)}.
     */
    public void startReading(
            @NonNull Context context,
            int titleId,
            int chapterIndex,
            @Nullable String chapterTitle,
            @Nullable String contentText,
            int startBlockIndex,
            int startCharOffset,
            @NonNull TtsConfig ttsConfig
    ) {
        Context app = context.getApplicationContext();
        this.appContext = app;
        this.config = ttsConfig;

        if (!TtsModelManager.isModelReady(app)) {
            notifyError("Kokoro TTS model is not installed");
            return;
        }

        List<TtsSegment> parsed = BookTtsPreprocessor.preprocess(chapterTitle, contentText);
        if (parsed.isEmpty()) {
            notifyError("No readable text in this chapter");
            return;
        }

        // Pause any active audiobook playback before starting book TTS
        PlaybackSessionManager audioSession = PlaybackSessionManager.getInstance();
        if (audioSession.isPlaying()) {
            audioSession.pause(app);
        }

        this.currentTitleId = titleId;
        this.currentChapterIndex = chapterIndex;
        this.chapterTitle = chapterTitle != null ? chapterTitle.trim() : "";
        this.segments = parsed;

        int startIdx = 0;
        if (startBlockIndex >= 0 || startCharOffset > 0) {
            int found = BookTtsPreprocessor.findSegmentIndexForOffset(parsed, startBlockIndex, startCharOffset);
            if (found >= 0 && found < parsed.size()) {
                startIdx = found;
            }
        }
        this.currentSegmentIndex = startIdx;

        // Resolve book title for notification metadata
        try {
            Title loadedTitle = new TitleDao(app).getById(titleId);
            this.bookTitle = loadedTitle != null && loadedTitle.getTitle() != null
                    ? loadedTitle.getTitle()
                    : "";
        } catch (Exception e) {
            Log.w(TAG, "Failed to look up book title", e);
        }

        TtsPlaybackService.startService(app);
        SleepTimerController.getInstance().onSessionActive(app);
        startPipelineFromSegment(startIdx, false);
    }

    public void pause() {
        if (state != State.PLAYING && state != State.LOADING) {
            return;
        }
        paused.set(true);
        synchronized (trackLock) {
            if (audioTrack != null) {
                try {
                    audioTrack.pause();
                } catch (IllegalStateException ignored) {
                }
            }
        }
        SleepTimerController.getInstance().onSessionPaused();
        updateState(State.PAUSED);
    }

    public void resume(@NonNull Context context) {
        Context app = context.getApplicationContext();
        this.appContext = app;
        if (state != State.PAUSED) {
            return;
        }
        PlaybackSessionManager audioSession = PlaybackSessionManager.getInstance();
        if (audioSession.isPlaying()) {
            audioSession.pause(app);
        }
        TtsPlaybackService svc = attachedService;
        if (svc != null && !svc.requestAudioFocus()) {
            return;
        }
        paused.set(false);
        synchronized (trackLock) {
            if (audioTrack != null) {
                try {
                    audioTrack.play();
                } catch (IllegalStateException ignored) {
                }
            }
        }
        synchronized (pauseLock) {
            pauseLock.notifyAll();
        }
        SleepTimerController.getInstance().onSessionActive(app);
        updateState(State.PLAYING);
    }

    public void togglePlayPause(@NonNull Context context) {
        if (state == State.PAUSED) {
            resume(context);
        } else if (state == State.PLAYING || state == State.LOADING) {
            pause();
        }
    }

    public void nextSegment() {
        List<TtsSegment> list = segments;
        if (!isActive() || list.isEmpty()) {
            return;
        }
        int next = currentSegmentIndex + 1;
        if (next < list.size()) {
            startPipelineFromSegment(next, state == State.PAUSED);
        } else {
            advanceToNextChapter();
        }
    }

    public void previousSegment() {
        List<TtsSegment> list = segments;
        if (!isActive() || list.isEmpty()) {
            return;
        }
        int prev = Math.max(0, currentSegmentIndex - 1);
        startPipelineFromSegment(prev, state == State.PAUSED);
    }

    public void seekToOffset(int blockIndex, int charOffset) {
        List<TtsSegment> list = segments;
        if (!isActive() || list.isEmpty()) {
            return;
        }
        int target = BookTtsPreprocessor.findSegmentIndexForOffset(list, blockIndex, charOffset);
        if (target >= 0 && target < list.size()) {
            startPipelineFromSegment(target, false);
        }
    }

    public void stop(@Nullable Context context) {
        Context app = context != null ? context.getApplicationContext() : appContext;
        generationCounter.incrementAndGet();
        paused.set(false);
        synchronized (pauseLock) {
            pauseLock.notifyAll();
        }
        BlockingQueue<SynthesizedChunk> q = activeQueue;
        if (q != null) {
            q.clear();
        }
        releaseAudioTrack();
        TtsPlaybackService svc = attachedService;
        if (svc != null) {
            svc.abandonAudioFocus();
        }
        if (app != null) {
            TtsPlaybackService.stopService(app);
        }
        SleepTimerController.getInstance().onSessionStopped();

        segments = Collections.emptyList();
        currentSegmentIndex = -1;
        updateState(State.IDLE);

        // Release native ONNX memory on synth thread once any in-flight synthesis exits
        synthExecutor.execute(() -> {
            if (state == State.IDLE) {
                engine.release();
            }
        });
    }

    void setAudioDucking(boolean duck) {
        this.ducked = duck;
        synchronized (trackLock) {
            if (audioTrack != null) {
                try {
                    audioTrack.setVolume(duck ? 0.25f : 1.0f);
                } catch (IllegalStateException ignored) {
                }
            }
        }
    }

    private void startPipelineFromSegment(int startIndex, boolean startPaused) {
        final long gen = generationCounter.incrementAndGet();
        final List<TtsSegment> chapterSegments = this.segments;
        if (chapterSegments.isEmpty() || startIndex < 0 || startIndex >= chapterSegments.size()) {
            return;
        }

        paused.set(startPaused);
        currentSegmentIndex = startIndex;

        // Flush any currently playing audio immediately
        synchronized (trackLock) {
            if (audioTrack != null) {
                try {
                    audioTrack.pause();
                    audioTrack.flush();
                } catch (IllegalStateException ignored) {
                }
            }
        }
        synchronized (pauseLock) {
            pauseLock.notifyAll();
        }

        final BlockingQueue<SynthesizedChunk> queue = new ArrayBlockingQueue<>(PREBUFFER_CAPACITY);
        BlockingQueue<SynthesizedChunk> oldQueue = activeQueue;
        activeQueue = queue;
        if (oldQueue != null) {
            oldQueue.clear();
        }

        updateState(startPaused ? State.PAUSED : State.LOADING);
        notifySegmentChanged(chapterSegments.get(startIndex), startIndex, chapterSegments.size());

        // Producer: synthesize up to PREBUFFER_CAPACITY segments ahead
        synthExecutor.execute(() -> runSynthesisProducer(gen, chapterSegments, startIndex, queue));

        // Consumer: stream PCM to AudioTrack with low-latency pause/skip response
        audioExecutor.execute(() -> runAudioConsumer(gen, chapterSegments.size(), queue));
    }

    private void runSynthesisProducer(
            long gen,
            @NonNull List<TtsSegment> chapterSegments,
            int startIndex,
            @NonNull BlockingQueue<SynthesizedChunk> queue
    ) {
        Context app = this.appContext;
        if (app == null || generationCounter.get() != gen) {
            return;
        }
        try {
            if (!engine.isInitialized()) {
                engine.initialize(app);
            }
        } catch (IOException e) {
            Log.e(TAG, "Failed to initialize Kokoro engine", e);
            if (generationCounter.get() == gen) {
                notifyError(e.getMessage() != null ? e.getMessage() : "TTS engine initialization failed");
                stop(app);
            }
            return;
        }

        for (int i = startIndex; i < chapterSegments.size(); i++) {
            if (generationCounter.get() != gen) {
                return;
            }
            TtsSegment seg = chapterSegments.get(i);
            TtsConfig cfg = this.config;
            String voiceId = (cfg.dialogueVoiceEnabled && seg.isDialogue)
                    ? cfg.dialogueVoiceId
                    : cfg.narratorVoiceId;

            try {
                KokoroTtsEngine.SynthesisResult res = engine.synthesize(seg.text, voiceId, cfg.speed);
                if (generationCounter.get() != gen) {
                    return;
                }
                SynthesizedChunk chunk = new SynthesizedChunk(
                        gen, seg, i, res.pcm16, res.sampleRate, seg.pauseAfterMs
                );
                while (generationCounter.get() == gen) {
                    if (queue.offer(chunk)) {
                        break;
                    }
                    try {
                        Thread.sleep(25L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "Synthesis error on segment " + i, e);
                if (generationCounter.get() == gen) {
                    notifyError("TTS synthesis error: " + e.getMessage());
                    stop(app);
                }
                return;
            }
        }

        SynthesizedChunk endMarker = SynthesizedChunk.endOfChapter(gen);
        while (generationCounter.get() == gen) {
            if (queue.offer(endMarker)) {
                break;
            }
            try {
                Thread.sleep(25L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void runAudioConsumer(
            long gen,
            int totalSegments,
            @NonNull BlockingQueue<SynthesizedChunk> queue
    ) {
        while (generationCounter.get() == gen) {
            SynthesizedChunk chunk;
            try {
                chunk = queue.poll(50, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (chunk == null) {
                continue;
            }
            if (generationCounter.get() != gen || chunk.generation != gen) {
                return;
            }
            if (chunk.chapterEnd) {
                advanceToNextChapter();
                return;
            }

            waitIfPaused(gen);
            if (generationCounter.get() != gen) {
                return;
            }

            TtsPlaybackService svc = attachedService;
            if (svc != null && !svc.requestAudioFocus()) {
                paused.set(true);
                updateState(State.PAUSED);
                waitIfPaused(gen);
                if (generationCounter.get() != gen) {
                    return;
                }
            }

            currentSegmentIndex = chunk.segmentIndex;
            if (chunk.segment != null) {
                notifySegmentChanged(chunk.segment, chunk.segmentIndex, totalSegments);
            }
            if (state != State.PLAYING) {
                updateState(State.PLAYING);
            }

            AudioTrack track = ensureAudioTrack(chunk.sampleRate);
            if (track == null) {
                notifyError("Unable to initialize audio output");
                stop(appContext);
                return;
            }

            writePcmChunked(track, chunk.pcm16, gen);
            if (generationCounter.get() != gen) {
                return;
            }

            if (chunk.pauseAfterMs > 0) {
                int silenceSamples = (int) ((chunk.sampleRate * chunk.pauseAfterMs) / 1000L);
                if (silenceSamples > 0) {
                    writeSilenceChunked(track, silenceSamples, gen);
                }
            }
        }
    }

    private void waitIfPaused(long gen) {
        synchronized (pauseLock) {
            while (paused.get() && generationCounter.get() == gen) {
                try {
                    pauseLock.wait(200L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private void writePcmChunked(@NonNull AudioTrack track, @NonNull short[] pcm, long gen) {
        int offset = 0;
        while (offset < pcm.length && generationCounter.get() == gen) {
            waitIfPaused(gen);
            if (generationCounter.get() != gen) {
                return;
            }
            int count = Math.min(AUDIO_WRITE_CHUNK_SAMPLES, pcm.length - offset);
            try {
                if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
                    track.play();
                }
                int written = track.write(pcm, offset, count);
                if (written < 0) {
                    Log.w(TAG, "AudioTrack.write returned error: " + written);
                    return;
                }
                offset += written;
            } catch (IllegalStateException e) {
                return;
            }
        }
    }

    private void writeSilenceChunked(@NonNull AudioTrack track, int totalSamples, long gen) {
        short[] zeros = new short[Math.min(AUDIO_WRITE_CHUNK_SAMPLES, totalSamples)];
        int remaining = totalSamples;
        while (remaining > 0 && generationCounter.get() == gen) {
            waitIfPaused(gen);
            if (generationCounter.get() != gen) {
                return;
            }
            int count = Math.min(zeros.length, remaining);
            try {
                if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
                    track.play();
                }
                int written = track.write(zeros, 0, count);
                if (written < 0) {
                    return;
                }
                remaining -= written;
            } catch (IllegalStateException e) {
                return;
            }
        }
    }

    @Nullable
    private AudioTrack ensureAudioTrack(int sampleRate) {
        synchronized (trackLock) {
            if (audioTrack != null && audioTrackSampleRate == sampleRate
                    && audioTrack.getState() == AudioTrack.STATE_INITIALIZED) {
                return audioTrack;
            }
            releaseAudioTrackLocked();
            int minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
            );
            int bufferSize = Math.max(minBuf * 2, sampleRate / 2); // >= 250ms buffer
            AudioTrack created = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setBufferSizeInBytes(bufferSize)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
            if (created.getState() != AudioTrack.STATE_INITIALIZED) {
                created.release();
                return null;
            }
            created.setVolume(ducked ? 0.25f : 1.0f);
            created.play();
            audioTrack = created;
            audioTrackSampleRate = sampleRate;
            return created;
        }
    }

    private void releaseAudioTrack() {
        synchronized (trackLock) {
            releaseAudioTrackLocked();
        }
    }

    private void releaseAudioTrackLocked() {
        if (audioTrack != null) {
            try {
                audioTrack.pause();
                audioTrack.flush();
                audioTrack.stop();
            } catch (IllegalStateException ignored) {
            }
            try {
                audioTrack.release();
            } catch (Throwable ignored) {
            }
            audioTrack = null;
            audioTrackSampleRate = 0;
        }
    }

    private void advanceToNextChapter() {
        Context app = this.appContext;
        int titleId = this.currentTitleId;
        int finishedChapterIndex = this.currentChapterIndex;
        if (app == null || titleId <= 0) {
            stop(app);
            return;
        }

        try {
            ChapterDao chapterDao = new ChapterDao(app);
            TitleDao titleDao = new TitleDao(app);

            chapterDao.updateChapterProgress(titleId, finishedChapterIndex, 100, true);
            List<Chapter> summaries = chapterDao.getChapterSummariesForTitle(titleId);
            Chapter nextSummary = null;
            for (int i = 0; i < summaries.size(); i++) {
                if (summaries.get(i).getChapterIndex() == finishedChapterIndex && i + 1 < summaries.size()) {
                    nextSummary = summaries.get(i + 1);
                    break;
                }
            }

            if (nextSummary == null) {
                // Reached end of book
                Title title = titleDao.getById(titleId);
                if (title != null) {
                    title.setCurrentChapterCompleted(true);
                    title.setProgressPercent(100);
                    title.setLastOpenedAt(System.currentTimeMillis());
                    titleDao.update(title);
                }
                stop(app);
                return;
            }

            int nextIdx = nextSummary.getChapterIndex();
            Chapter fullNext = chapterDao.getChapter(titleId, nextIdx);
            if (fullNext == null) {
                stop(app);
                return;
            }

            Title title = titleDao.getById(titleId);
            if (title != null) {
                title.setCurrentChapter(nextIdx);
                title.setCurrentChapterCompleted(false);
                int totalCh = Math.max(1, summaries.size());
                int posInList = Math.max(0, summaries.indexOf(nextSummary));
                title.setProgressPercent((posInList * 100) / totalCh);
                title.setLastOpenedAt(System.currentTimeMillis());
                titleDao.update(title);
            }

            List<TtsSegment> nextSegments = BookTtsPreprocessor.preprocess(
                    fullNext.getChapterTitle(),
                    fullNext.getContentText()
            );
            this.currentChapterIndex = nextIdx;
            this.chapterTitle = fullNext.getChapterTitle() != null ? fullNext.getChapterTitle().trim() : "";
            this.segments = nextSegments;
            this.currentSegmentIndex = 0;

            notifyChapterChanged(titleId, nextIdx);
            if (nextSegments.isEmpty()) {
                advanceToNextChapter();
            } else {
                startPipelineFromSegment(0, false);
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to auto-advance to next chapter", e);
            notifyError("Failed to load next chapter");
            stop(app);
        }
    }

    private void updateState(@NonNull State newState) {
        this.state = newState;
        final int titleId = this.currentTitleId;
        final int chapterIdx = this.currentChapterIndex;
        mainHandler.post(() -> {
            notifyServiceUpdate();
            for (Listener l : listeners) {
                l.onStateChanged(newState, titleId, chapterIdx);
            }
        });
    }

    private void notifySegmentChanged(@NonNull TtsSegment segment, int segmentIndex, int totalSegments) {
        mainHandler.post(() -> {
            notifyServiceUpdate();
            for (Listener l : listeners) {
                l.onSegmentChanged(segment, segmentIndex, totalSegments);
            }
        });
    }

    private void notifyChapterChanged(int titleId, int newChapterIndex) {
        mainHandler.post(() -> {
            notifyServiceUpdate();
            for (Listener l : listeners) {
                l.onChapterChanged(titleId, newChapterIndex);
            }
        });
    }

    private void notifyError(@NonNull String message) {
        mainHandler.post(() -> {
            for (Listener l : listeners) {
                l.onError(message);
            }
        });
    }

    private void notifyServiceUpdate() {
        TtsPlaybackService svc = attachedService;
        if (svc != null && state != State.IDLE) {
            svc.updatePlaybackNotification();
        }
    }
}
