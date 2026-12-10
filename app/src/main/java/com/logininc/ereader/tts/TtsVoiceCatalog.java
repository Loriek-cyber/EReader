package com.logininc.ereader.tts;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Catalog of offline neural voices provided by the official Sherpa-ONNX
 * {@code kokoro-int8-multi-lang-v1_0} model (54 speakers across Italian, English,
 * Spanish, French, Japanese, Chinese, Hindi, and Portuguese).
 */
public final class TtsVoiceCatalog {

    public static final String MODEL_VERSION = "kokoro-int8-multi-lang-v1_0";
    public static final String MODEL_ARCHIVE_ROOT = "kokoro-int8-multi-lang-v1_0";
    public static final String MODEL_DOWNLOAD_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_0.tar.bz2";
    public static final long MODEL_APPROX_SIZE_BYTES = 132_353_410L;

    public static final String DEFAULT_NARRATOR_VOICE_ID = "im_nicola";
    public static final String DEFAULT_DIALOGUE_VOICE_ID = "if_sara";

    public static final float DEFAULT_SPEED = 1.0f;
    public static final float MIN_SPEED = 0.6f;
    public static final float MAX_SPEED = 2.0f;

    public static final class Voice {
        @NonNull
        public final String id;
        public final int speakerId;
        @NonNull
        public final String languageCode;
        @NonNull
        public final String espeakLang;
        @NonNull
        public final String displayName;
        public final boolean female;

        public Voice(
                @NonNull String id,
                int speakerId,
                @NonNull String languageCode,
                @NonNull String espeakLang,
                @NonNull String displayName,
                boolean female
        ) {
            this.id = id;
            this.speakerId = speakerId;
            this.languageCode = languageCode;
            this.espeakLang = espeakLang;
            this.displayName = displayName;
            this.female = female;
        }
    }

    private static final List<Voice> VOICES;
    private static final Map<String, Voice> BY_ID;

    static {
        List<Voice> list = new ArrayList<>();
        // Italian voices (Kokoro v1.0 multi-lang speaker IDs 35..36)
        list.add(new Voice("im_nicola", 36, "it", "it", "Nicola (Italiano)", false));
        list.add(new Voice("if_sara", 35, "it", "it", "Sara (Italiano)", true));

        // English US voices
        list.add(new Voice("af_heart", 3, "en", "en-us", "Heart (English US)", true));
        list.add(new Voice("am_michael", 16, "en", "en-us", "Michael (English US)", false));
        list.add(new Voice("af_bella", 2, "en", "en-us", "Bella (English US)", true));
        list.add(new Voice("am_adam", 11, "en", "en-us", "Adam (English US)", false));
        list.add(new Voice("af_nova", 7, "en", "en-us", "Nova (English US)", true));

        // English UK voices
        list.add(new Voice("bf_emma", 21, "en", "en-gb", "Emma (English UK)", true));
        list.add(new Voice("bm_george", 26, "en", "en-gb", "George (English UK)", false));

        // Spanish & French bonus voices included in the same model
        list.add(new Voice("ef_dora", 28, "es", "es", "Dora (Español)", true));
        list.add(new Voice("em_alex", 29, "es", "es", "Alex (Español)", false));
        list.add(new Voice("ff_siwis", 30, "fr", "fr-fr", "Siwis (Français)", true));

        VOICES = Collections.unmodifiableList(list);
        Map<String, Voice> map = new LinkedHashMap<>();
        for (Voice v : list) {
            map.put(v.id, v);
        }
        BY_ID = Collections.unmodifiableMap(map);
    }

    private TtsVoiceCatalog() {
    }

    @NonNull
    public static List<Voice> getVoices() {
        return VOICES;
    }

    @NonNull
    public static Voice getVoiceOrDefault(@Nullable String voiceId) {
        if (voiceId != null) {
            Voice found = BY_ID.get(voiceId.trim().toLowerCase(Locale.ROOT));
            if (found != null) {
                return found;
            }
        }
        Voice def = BY_ID.get(DEFAULT_NARRATOR_VOICE_ID);
        return def != null ? def : VOICES.get(0);
    }

    @Nullable
    public static Voice findVoice(@Nullable String voiceId) {
        if (voiceId == null) {
            return null;
        }
        return BY_ID.get(voiceId.trim().toLowerCase(Locale.ROOT));
    }

    public static int getSpeakerId(@Nullable String voiceId) {
        return getVoiceOrDefault(voiceId).speakerId;
    }

    @NonNull
    public static String getEspeakLang(@Nullable String voiceId) {
        return getVoiceOrDefault(voiceId).espeakLang;
    }

    /**
     * Suggests a contrasting default dialogue voice for the given narrator voice
     * (e.g. {@code im_nicola} <-> {@code if_sara}, {@code am_michael} <-> {@code af_heart}).
     */
    @NonNull
    public static String getOppositeDefaultVoiceId(@Nullable String narratorVoiceId) {
        Voice narrator = getVoiceOrDefault(narratorVoiceId);
        for (Voice candidate : VOICES) {
            if (candidate.languageCode.equals(narrator.languageCode)
                    && candidate.female != narrator.female) {
                return candidate.id;
            }
        }
        return narrator.id.equals(DEFAULT_DIALOGUE_VOICE_ID)
                ? DEFAULT_NARRATOR_VOICE_ID
                : DEFAULT_DIALOGUE_VOICE_ID;
    }

    public static float clampSpeed(float speed) {
        if (Float.isNaN(speed) || Float.isInfinite(speed)) {
            return DEFAULT_SPEED;
        }
        return Math.max(MIN_SPEED, Math.min(MAX_SPEED, speed));
    }
}
