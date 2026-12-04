package com.logininc.ereader.view;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.logininc.ereader.R;
import com.logininc.ereader.util.ReadingGuideHelper;

/**
 * Translucent full-width reading guide band ("segna-lettura") with a compact right-edge pill handle.
 * Only touches inside the handle hit-box are consumed; all other touches fall through to the Reader.
 */
public class ReadingGuideOverlayView extends View {

    public interface Listener {
        void onGuideDragged(float centerScreenY);

        void onAutoScrollRequested(int deltaPx);

        void onGuideDragEnded();

        void onHandleTapped();
    }

    @Nullable
    private Listener listener;

    private final Paint bandPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint accentPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glyphPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF bandRect = new RectF();
    private final RectF accentRect = new RectF();
    private final RectF pillRect = new RectF();
    private final RectF gripBarRect = new RectF();
    private final Path diamondPath = new Path();

    private final float density;
    private final int touchSlop;

    @ColorInt
    private int primaryContainerColor;
    @ColorInt
    private int primaryColor;
    @ColorInt
    private int glyphColor;

    private float topSafePx;
    private float bottomSafePx;
    private float bandTopY;
    private float bandBottomY;
    private boolean bandVisible = false;
    private boolean pinnedMode = false;

    private boolean dragging = false;
    private float downY;
    private float lastTouchY;
    private boolean autoScrollScheduled = false;

    private final Runnable autoScrollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!dragging || listener == null) {
                autoScrollScheduled = false;
                return;
            }
            int deltaPx = ReadingGuideHelper.computeAutoScrollDeltaPx(
                    lastTouchY,
                    getHeight(),
                    topSafePx,
                    bottomSafePx,
                    density
            );
            if (deltaPx == 0) {
                autoScrollScheduled = false;
                return;
            }
            listener.onAutoScrollRequested(deltaPx);
            listener.onGuideDragged(clampCenterY(lastTouchY));
            postOnAnimation(this);
        }
    };

    public ReadingGuideOverlayView(@NonNull Context context) {
        this(context, null);
    }

    public ReadingGuideOverlayView(@NonNull Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public ReadingGuideOverlayView(
            @NonNull Context context,
            @Nullable AttributeSet attrs,
            int defStyleAttr
    ) {
        super(context, attrs, defStyleAttr);
        density = context.getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        initColorsAndPaints(context);
    }

    private void initColorsAndPaints(@NonNull Context context) {
        primaryContainerColor = resolveAttrColor(
                context,
                com.google.android.material.R.attr.colorPrimaryContainer,
                0xFF6C5CE7
        );
        primaryColor = resolveAttrColor(
                context,
                androidx.appcompat.R.attr.colorPrimary,
                0xFFC6BFFF
        );
        glyphColor = context.getColor(R.color.white);

        bandPaint.setStyle(Paint.Style.FILL);
        accentPaint.setStyle(Paint.Style.FILL);
        accentPaint.setColor(ColorUtils.setAlphaComponent(primaryContainerColor, 230));

        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(1.5f * density);
        linePaint.setColor(ColorUtils.setAlphaComponent(primaryColor, 140));

        pillPaint.setStyle(Paint.Style.FILL);

        pillRingPaint.setStyle(Paint.Style.STROKE);
        pillRingPaint.setStrokeWidth(1.5f * density);
        pillRingPaint.setColor(ColorUtils.setAlphaComponent(glyphColor, 185));

        glyphPaint.setStyle(Paint.Style.FILL);
        glyphPaint.setColor(glyphColor);
    }

    @ColorInt
    private static int resolveAttrColor(@NonNull Context context, int attrRes, @ColorInt int fallback) {
        TypedValue tv = new TypedValue();
        if (context.getTheme().resolveAttribute(attrRes, tv, true)) {
            return tv.data;
        }
        return fallback;
    }

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    public void setSafeVerticalBounds(float topSafePx, float bottomSafePx) {
        this.topSafePx = Math.max(0f, topSafePx);
        this.bottomSafePx = Math.max(0f, bottomSafePx);
    }

    public void setBandBounds(float topY, float bottomY) {
        this.bandTopY = topY;
        this.bandBottomY = bottomY;
        if (bandVisible) {
            invalidate();
        }
    }

    public void setBandVisible(boolean visible) {
        if (bandVisible != visible) {
            bandVisible = visible;
            if (!visible) {
                stopAutoScroll();
                dragging = false;
            }
            invalidate();
        }
    }

    public void setPinnedMode(boolean pinned) {
        if (pinnedMode != pinned) {
            pinnedMode = pinned;
            invalidate();
        }
    }

    public boolean isDragging() {
        return dragging;
    }

    public float clampCenterY(float centerY) {
        float minY = topSafePx + 14f * density;
        float maxY = Math.max(minY, getHeight() - bottomSafePx - 14f * density);
        return Math.max(minY, Math.min(maxY, centerY));
    }

    public boolean isPointOnHandle(float rawX, float rawY) {
        if (!bandVisible || getVisibility() != VISIBLE || !isShown() || bandBottomY <= bandTopY) {
            return false;
        }
        int[] loc = new int[2];
        getLocationOnScreen(loc);
        float localX = rawX - loc[0];
        float localY = rawY - loc[1];
        return isPointInLocalHandleHitBox(localX, localY);
    }

    private boolean isPointInLocalHandleHitBox(float localX, float localY) {
        if (!bandVisible || bandBottomY <= bandTopY || getWidth() <= 0) {
            return false;
        }
        float centerY = (bandTopY + bandBottomY) * 0.5f;
        float handleCenterX = getWidth() - 4f * density - 16f * density;
        float halfSize = 28f * density;
        return localX >= handleCenterX - halfSize
                && localX <= getWidth()
                && localY >= centerY - halfSize
                && localY <= centerY + halfSize;
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        if (!bandVisible || getWidth() <= 0 || getHeight() <= 0 || bandBottomY <= bandTopY) {
            return;
        }

        float bandLeft = 12f * density;
        float bandRight = Math.max(bandLeft + 16f * density, getWidth() - 40f * density);
        bandRect.set(bandLeft, bandTopY, bandRight, bandBottomY);
        bandPaint.setColor(ColorUtils.setAlphaComponent(primaryContainerColor, dragging ? 61 : 38));
        float bandCorner = 6f * density;
        canvas.drawRoundRect(bandRect, bandCorner, bandCorner, bandPaint);

        // Crisp 3dp left vertical accent bar in the gutter margin
        float accentCorner = 1.5f * density;
        accentRect.set(bandLeft, bandTopY + density, bandLeft + 3f * density, bandBottomY - density);
        canvas.drawRoundRect(accentRect, accentCorner, accentCorner, accentPaint);

        // Subtle horizontal bottom guide rule stopping before the pill handle
        float lineY = bandBottomY - 0.75f * density;
        canvas.drawLine(bandLeft, lineY, bandRight, lineY, linePaint);

        // Compact right-edge draggable pill handle (32dp x 28dp)
        float centerY = (bandTopY + bandBottomY) * 0.5f;
        float pillRight = getWidth() - 4f * density;
        float pillLeft = pillRight - 32f * density;
        float pillTop = centerY - 14f * density;
        float pillBottom = centerY + 14f * density;
        pillRect.set(pillLeft, pillTop, pillRight, pillBottom);

        pillPaint.setColor(ColorUtils.setAlphaComponent(primaryContainerColor, dragging ? 255 : 209));
        float pillRadius = 14f * density;
        canvas.drawRoundRect(pillRect, pillRadius, pillRadius, pillPaint);

        float pillCx = (pillLeft + pillRight) * 0.5f;
        if (pinnedMode) {
            canvas.drawRoundRect(pillRect, pillRadius, pillRadius, pillRingPaint);
            float r = 4.5f * density;
            diamondPath.reset();
            diamondPath.moveTo(pillCx, centerY - r);
            diamondPath.lineTo(pillCx + r, centerY);
            diamondPath.lineTo(pillCx, centerY + r);
            diamondPath.lineTo(pillCx - r, centerY);
            diamondPath.close();
            canvas.drawPath(diamondPath, glyphPaint);
        } else {
            float barHalfW = 7f * density;
            float barHalfH = 0.9f * density;
            float offset = 2.6f * density;
            float r = barHalfH;
            gripBarRect.set(pillCx - barHalfW, centerY - offset - barHalfH, pillCx + barHalfW, centerY - offset + barHalfH);
            canvas.drawRoundRect(gripBarRect, r, r, glyphPaint);
            gripBarRect.set(pillCx - barHalfW, centerY + offset - barHalfH, pillCx + barHalfW, centerY + offset + barHalfH);
            canvas.drawRoundRect(gripBarRect, r, r, glyphPaint);
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(@NonNull MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (!bandVisible || !isPointInLocalHandleHitBox(event.getX(), event.getY())) {
                    return false;
                }
                ViewParent parent = getParent();
                if (parent != null) {
                    parent.requestDisallowInterceptTouchEvent(true);
                }
                downY = event.getY();
                lastTouchY = downY;
                dragging = false;
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                invalidate();
                return true;

            case MotionEvent.ACTION_MOVE: {
                float y = event.getY();
                if (!dragging && Math.abs(y - downY) > touchSlop) {
                    dragging = true;
                    invalidate();
                }
                if (dragging) {
                    lastTouchY = y;
                    if (listener != null) {
                        listener.onGuideDragged(clampCenterY(y));
                    }
                    updateAutoScrollLoop();
                }
                return true;
            }

            case MotionEvent.ACTION_UP: {
                stopAutoScroll();
                boolean wasDragging = dragging;
                dragging = false;
                invalidate();
                if (listener != null) {
                    if (wasDragging) {
                        listener.onGuideDragEnded();
                    } else {
                        performClick();
                        listener.onHandleTapped();
                    }
                }
                return true;
            }

            case MotionEvent.ACTION_CANCEL:
                stopAutoScroll();
                dragging = false;
                invalidate();
                return true;

            default:
                return super.onTouchEvent(event);
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopAutoScroll();
        super.onDetachedFromWindow();
    }

    private void updateAutoScrollLoop() {
        int deltaPx = ReadingGuideHelper.computeAutoScrollDeltaPx(
                lastTouchY,
                getHeight(),
                topSafePx,
                bottomSafePx,
                density
        );
        if (deltaPx != 0 && !autoScrollScheduled) {
            autoScrollScheduled = true;
            postOnAnimation(autoScrollRunnable);
        } else if (deltaPx == 0) {
            stopAutoScroll();
        }
    }

    private void stopAutoScroll() {
        if (autoScrollScheduled) {
            autoScrollScheduled = false;
            removeCallbacks(autoScrollRunnable);
        }
    }
}
