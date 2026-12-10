package com.logininc.ereader.tts;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.k2fsa.sherpa.onnx.GeneratedAudio;
import com.k2fsa.sherpa.onnx.GenerationConfig;
import com.k2fsa.sherpa.onnx.OfflineTts;
import com.k2fsa.sherpa.onnx.OfflineTtsConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig;

import java.io.File;
import java.io.IOException;
import java.util.Collections;

/**
 * Thread-safe wrapper around Sherpa-ONNX {@link OfflineTts} configured for the offline
 * Kokoro multi-language int8 neural model ({@code kokoro-int8-multi-lang-v1_0}).
 */
public final class KokoroTtsEngine {

    private static final String TAG = "KokoroTtsEngine";
    private static final int DEFAULT_SAMPLE_RATE = 24_000;

    public static final class SynthesisResult {
        @NonNull
        public final short[] pcm16;
        public final int sampleRate;

        public SynthesisResult(@NonNull short[] pcm16, int sampleRate) {
            this.pcm16 = pcm16;
            this.sampleRate = sampleRate;
        }
    }

    private final Object lock = new Object();
    @Nullable
    private OfflineTts offlineTts;
    private int sampleRate = DEFAULT_SAMPLE_RATE;

    public boolean isInitialized() {
        synchronized (lock) {
            return offlineTts != null;
        }
    }

    public int getSampleRate() {
        synchronized (lock) {
            return sampleRate;
        }
    }

    /**
     * Lazily loads the Kokoro ONNX model from {@link TtsModelManager#getModelDir(Context)}.
     * Safe to call multiple times; subsequent calls are a no-op if already initialized.
     */
    public void initialize(@NonNull Context context) throws IOException {
        synchronized (lock) {
            if (offlineTts != null) {
                return;
            }
            if (!TtsModelManager.isModelReady(context)) {
                throw new IOException("Kokoro TTS model is not installed");
            }
            File modelDir = TtsModelManager.getModelDir(context);
            File modelFile = new File(modelDir, TtsModelManager.FILE_MODEL_ONNX);
            File voicesFile = new File(modelDir, TtsModelManager.FILE_VOICES_BIN);
            File tokensFile = new File(modelDir, TtsModelManager.FILE_TOKENS_TXT);
            File espeakDir = new File(modelDir, TtsModelManager.DIR_ESPEAK_DATA);

            OfflineTtsKokoroModelConfig kokoroConfig = new OfflineTtsKokoroModelConfig();
            kokoroConfig.setModel(modelFile.getAbsolutePath());
            kokoroConfig.setVoices(voicesFile.getAbsolutePath());
            kokoroConfig.setTokens(tokensFile.getAbsolutePath());
            kokoroConfig.setDataDir(espeakDir.getAbsolutePath());
            kokoroConfig.setLang("it");
            kokoroConfig.setLengthScale(1.0f);

            int cores = Runtime.getRuntime().availableProcessors();
            int threads = Math.max(2, Math.min(4, cores / 2));

            OfflineTtsModelConfig modelConfig = new OfflineTtsModelConfig();
            modelConfig.setKokoro(kokoroConfig);
            modelConfig.setNumThreads(threads);
            modelConfig.setDebug(false);
            modelConfig.setProvider("cpu");

            OfflineTtsConfig ttsConfig = new OfflineTtsConfig();
            ttsConfig.setModel(modelConfig);
            ttsConfig.setMaxNumSentences(1);
            ttsConfig.setSilenceScale(0.2f);

            try {
                OfflineTts created = new OfflineTts(null, ttsConfig);
                int rate = created.sampleRate();
                offlineTts = created;
                sampleRate = rate > 0 ? rate : DEFAULT_SAMPLE_RATE;
                Log.i(TAG, "Kokoro OfflineTts initialized (sampleRate=" + sampleRate
                        + ", speakers=" + created.numSpeakers() + ", threads=" + threads + ")");
            } catch (Throwable t) {
                throw new IOException("Failed to initialize Kokoro OfflineTts: " + t.getMessage(), t);
            }
        }
    }

    /**
     * Synthesizes {@code text} using the specified {@link TtsVoiceCatalog} voice ID and speed.
     */
    @NonNull
    public SynthesisResult synthesize(
            @NonNull String text,
            @Nullable String voiceId,
            float speed
    ) throws IOException {
        TtsVoiceCatalog.Voice voice = TtsVoiceCatalog.getVoiceOrDefault(voiceId);
        return synthesize(text, voice.speakerId, speed, voice.espeakLang);
    }

    /**
     * Synthesizes {@code text} using an explicit Kokoro speaker ID, speed multiplier, and espeak-ng language.
     */
    @NonNull
    public SynthesisResult synthesize(
            @NonNull String text,
            int speakerId,
            float speed,
            @NonNull String espeakLang
    ) throws IOException {
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return new SynthesisResult(new short[0], getSampleRate());
        }
        float safeSpeed = TtsVoiceCatalog.clampSpeed(speed);
        String safeLang = espeakLang.trim().isEmpty() ? "it" : espeakLang.trim();

        synchronized (lock) {
            if (offlineTts == null) {
                throw new IOException("KokoroTtsEngine is not initialized");
            }
            GenerationConfig genConfig = new GenerationConfig();
            genConfig.setSid(speakerId);
            genConfig.setSpeed(safeSpeed);
            genConfig.setSilenceScale(0.2f);
            genConfig.setExtra(Collections.singletonMap("lang", safeLang));

            GeneratedAudio audio = offlineTts.generateWithConfig(trimmed, genConfig);
            float[] floatSamples = audio.getSamples();
            int rate = audio.getSampleRate() > 0 ? audio.getSampleRate() : sampleRate;
            short[] pcm16 = floatToPcm16(floatSamples);
            return new SynthesisResult(pcm16, rate);
        }
    }

    /**
     * Releases the underlying native ONNX runtime session and frees memory.
     */
    public void release() {
        synchronized (lock) {
            if (offlineTts != null) {
                try {
                    offlineTts.release();
                } catch (Throwable t) {
                    Log.w(TAG, "Error releasing OfflineTts", t);
                } finally {
                    offlineTts = null;
                }
            }
        }
    }

    @NonNull
    static short[] floatToPcm16(@Nullable float[] samples) {
        if (samples == null || samples.length == 0) {
            return new short[0];
        }
        short[] out = new short[samples.length];
        for (int i = 0; i < samples.length; i++) {
            float v = samples[i];
            if (v > 1.0f) {
                v = 1.0f;
            } else if (v < -1.0f) {
                v = -1.0f;
            }
            out[i] = (short) (v * 32767.0f);
        }
        return out;
    }
}
