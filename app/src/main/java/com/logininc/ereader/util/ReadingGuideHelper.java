package com.logininc.ereader.util;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Locale;

/**
 * Pure math and persistence encoding helpers for the Reader's draggable reading guide ("segna-lettura").
 */
public final class ReadingGuideHelper {

    public static final float DEFAULT_VIEWPORT_FRACTION = 0.34f;
    public static final float MIN_VIEWPORT_FRACTION = 0.12f;
    public static final float MAX_VIEWPORT_FRACTION = 0.80f;

    public static final class MarkerPosition {
        public final int chapterIndex;
        public final int charOffset;
        public final float verticalFraction;

        public MarkerPosition(int chapterIndex, int charOffset, float verticalFraction) {
            this.chapterIndex = chapterIndex;
            this.charOffset = charOffset;
            this.verticalFraction = verticalFraction;
        }
    }

    private ReadingGuideHelper() {
    }

    public static float clampViewportFraction(float fraction) {
        if (Float.isNaN(fraction)) {
            return DEFAULT_VIEWPORT_FRACTION;
        }
        return Math.max(MIN_VIEWPORT_FRACTION, Math.min(MAX_VIEWPORT_FRACTION, fraction));
    }

    public static float clamp01(float value) {
        if (Float.isNaN(value)) {
            return 0f;
        }
        return Math.max(0f, Math.min(1f, value));
    }

    @NonNull
    public static String encodeMarker(int chapterIndex, int charOffset, float verticalFraction) {
        return Math.max(1, chapterIndex)
                + ":"
                + Math.max(0, charOffset)
                + ":"
                + String.format(Locale.ROOT, "%.4f", clamp01(verticalFraction));
    }

    @Nullable
    public static MarkerPosition decodeMarker(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String[] parts = trimmed.split(":", -1);
        if (parts.length != 3) {
            return null;
        }
        try {
            int ch = Integer.parseInt(parts[0]);
            int charOffset = Integer.parseInt(parts[1]);
            float vFrac = Float.parseFloat(parts[2]);
            if (ch < 1 || charOffset < 0 || Float.isNaN(vFrac) || Float.isInfinite(vFrac)) {
                return null;
            }
            return new MarkerPosition(ch, charOffset, clamp01(vFrac));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static int computeTargetScrollYForLine(
            int lineTopDocY,
            int lineHeightPx,
            int viewportHeightPx,
            float viewportFraction,
            int maxScrollY
    ) {
        int safeViewport = Math.max(1, viewportHeightPx);
        int anchorY = Math.round(safeViewport * clampViewportFraction(viewportFraction));
        int lineCenterDocY = Math.max(0, lineTopDocY) + Math.max(0, lineHeightPx) / 2;
        int rawTarget = lineCenterDocY - anchorY;
        return Math.max(0, Math.min(Math.max(0, maxScrollY), rawTarget));
    }

    public static int computeAutoScrollDeltaPx(
            float touchY,
            int viewportHeightPx,
            float topSafePx,
            float bottomSafePx,
            float density
    ) {
        if (viewportHeightPx <= 0 || density <= 0f) {
            return 0;
        }
        float topZone = 44f * density;
        float bottomZone = 52f * density;
        float topEdge = topSafePx + topZone;
        float bottomEdge = viewportHeightPx - bottomSafePx - bottomZone;
        float maxStep = 10f * density;

        if (touchY < topEdge) {
            float strength = Math.min(1f, (topEdge - touchY) / Math.max(1f, topZone));
            return -Math.max(1, Math.round(strength * maxStep));
        }
        if (touchY > bottomEdge) {
            float strength = Math.min(1f, (touchY - bottomEdge) / Math.max(1f, bottomZone));
            return Math.max(1, Math.round(strength * maxStep));
        }
        return 0;
    }

    public static int resolveOffscreenDirection(
            float screenTop,
            float screenBottom,
            int viewportHeight
    ) {
        if (screenBottom < 0f) {
            return -1;
        }
        if (screenTop > viewportHeight) {
            return 1;
        }
        return 0;
    }
}
