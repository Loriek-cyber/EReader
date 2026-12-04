package com.logininc.ereader.util;

import android.annotation.SuppressLint;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

import androidx.annotation.NonNull;

/**
 * Adds interactive swipe gestures with spring/slide physics to the floating Mini-Player bar:
 * <ul>
 *   <li>Swipe down: dismiss and stop the active session (replaces the old close button)</li>
 *   <li>Swipe up: open/expand the full player or reader</li>
 *   <li>Swipe left / right (Audiobook): jump to next / previous chapter</li>
 *   <li>Swipe left / right (eBook): dismiss the active reading bar</li>
 * </ul>
 */
public final class MiniPlayerSwipeHelper {

    public enum SwipeAction {
        NONE,
        DISMISS,
        EXPAND,
        NEXT_CHAPTER,
        PREV_CHAPTER
    }

    public interface Callbacks {
        boolean isAudioSession();

        void onExpand();

        void onDismiss();

        void onNextChapter();

        void onPrevChapter();
    }

    private static final int AXIS_NONE = 0;
    private static final int AXIS_HORIZONTAL = 1;
    private static final int AXIS_VERTICAL = 2;

    private MiniPlayerSwipeHelper() {
    }

    @NonNull
    public static SwipeAction classifySwipe(
            boolean isAudio,
            boolean horizontal,
            float deltaPx,
            float velocityPxPerSec,
            float widthPx,
            float density
    ) {
        if (!horizontal) {
            if (deltaPx > 36f * density || (deltaPx > 14f * density && velocityPxPerSec > 750f * density)) {
                return SwipeAction.DISMISS;
            }
            if (deltaPx < -28f * density || (deltaPx < -12f * density && velocityPxPerSec < -750f * density)) {
                return SwipeAction.EXPAND;
            }
            return SwipeAction.NONE;
        }
        if (isAudio) {
            if (deltaPx < -52f * density || (deltaPx < -18f * density && velocityPxPerSec < -750f * density)) {
                return SwipeAction.NEXT_CHAPTER;
            }
            if (deltaPx > 52f * density || (deltaPx > 18f * density && velocityPxPerSec > 750f * density)) {
                return SwipeAction.PREV_CHAPTER;
            }
            return SwipeAction.NONE;
        }
        float dismissDist = Math.max(84f * density, widthPx * 0.32f);
        if (Math.abs(deltaPx) > dismissDist
                || (Math.abs(deltaPx) > 24f * density && Math.abs(velocityPxPerSec) > 750f * density)) {
            return SwipeAction.DISMISS;
        }
        return SwipeAction.NONE;
    }

    @SuppressLint("ClickableViewAccessibility")
    public static void attach(@NonNull View miniBar, @NonNull Callbacks callbacks) {
        final float density = miniBar.getResources().getDisplayMetrics().density;
        final int touchSlop = ViewConfiguration.get(miniBar.getContext()).getScaledTouchSlop();

        miniBar.setOnTouchListener(new View.OnTouchListener() {
            private float downRawX;
            private float downRawY;
            private int axisLock = AXIS_NONE;
            private VelocityTracker velocityTracker;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        v.animate().cancel();
                        downRawX = event.getRawX();
                        downRawY = event.getRawY();
                        axisLock = AXIS_NONE;
                        if (velocityTracker != null) {
                            velocityTracker.recycle();
                        }
                        velocityTracker = VelocityTracker.obtain();
                        trackRawEvent(velocityTracker, event);
                        return true;

                    case MotionEvent.ACTION_MOVE: {
                        if (velocityTracker != null) {
                            trackRawEvent(velocityTracker, event);
                        }
                        float dx = event.getRawX() - downRawX;
                        float dy = event.getRawY() - downRawY;
                        if (axisLock == AXIS_NONE) {
                            if (Math.abs(dx) < touchSlop && Math.abs(dy) < touchSlop) {
                                return true;
                            }
                            axisLock = Math.abs(dx) > Math.abs(dy) ? AXIS_HORIZONTAL : AXIS_VERTICAL;
                            ViewParent parent = v.getParent();
                            if (parent != null) {
                                parent.requestDisallowInterceptTouchEvent(true);
                            }
                        }
                        applyDragVisuals(v, axisLock, dx, dy, callbacks.isAudioSession(), density);
                        return true;
                    }

                    case MotionEvent.ACTION_UP: {
                        float dx = event.getRawX() - downRawX;
                        float dy = event.getRawY() - downRawY;
                        float vx = 0f;
                        float vy = 0f;
                        if (velocityTracker != null) {
                            trackRawEvent(velocityTracker, event);
                            velocityTracker.computeCurrentVelocity(1000);
                            vx = velocityTracker.getXVelocity();
                            vy = velocityTracker.getYVelocity();
                            velocityTracker.recycle();
                            velocityTracker = null;
                        }
                        if (axisLock == AXIS_NONE) {
                            v.performClick();
                            return true;
                        }
                        boolean horizontal = axisLock == AXIS_HORIZONTAL;
                        SwipeAction action = classifySwipe(
                                callbacks.isAudioSession(),
                                horizontal,
                                horizontal ? dx : dy,
                                horizontal ? vx : vy,
                                v.getWidth(),
                                density
                        );
                        axisLock = AXIS_NONE;
                        handleRelease(v, action, horizontal, dx, callbacks, density);
                        return true;
                    }

                    case MotionEvent.ACTION_CANCEL:
                        if (velocityTracker != null) {
                            velocityTracker.recycle();
                            velocityTracker = null;
                        }
                        axisLock = AXIS_NONE;
                        snapBack(v);
                        return true;

                    default:
                        return false;
                }
            }
        });
    }

    private static void trackRawEvent(@NonNull VelocityTracker tracker, @NonNull MotionEvent event) {
        MotionEvent copy = MotionEvent.obtain(event);
        copy.setLocation(event.getRawX(), event.getRawY());
        tracker.addMovement(copy);
        copy.recycle();
    }

    private static void applyDragVisuals(
            @NonNull View v,
            int axisLock,
            float dx,
            float dy,
            boolean isAudio,
            float density
    ) {
        if (axisLock == AXIS_VERTICAL) {
            if (dy >= 0f) {
                v.setTranslationY(dy);
                float fadeDistance = Math.max(1f, v.getHeight() + 24f * density);
                v.setAlpha(Math.max(0.25f, 1f - (dy / fadeDistance) * 0.75f));
            } else {
                v.setTranslationY(Math.max(-36f * density, dy * 0.35f));
                v.setAlpha(1f);
            }
            return;
        }
        if (isAudio) {
            float limit = 72f * density;
            float clamped = Math.max(-limit, Math.min(limit, dx * 0.45f));
            v.setTranslationX(clamped);
            v.setAlpha(1f - 0.15f * (Math.abs(clamped) / limit));
        } else {
            v.setTranslationX(dx);
            float width = Math.max(1f, v.getWidth());
            v.setAlpha(Math.max(0.2f, 1f - (Math.abs(dx) / width) * 0.8f));
        }
    }

    private static void handleRelease(
            @NonNull View v,
            @NonNull SwipeAction action,
            boolean horizontal,
            float dx,
            @NonNull Callbacks callbacks,
            float density
    ) {
        switch (action) {
            case DISMISS:
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                float endX = horizontal
                        ? (dx >= 0f ? Math.max(v.getWidth(), 320f * density) : -Math.max(v.getWidth(), 320f * density))
                        : 0f;
                float endY = horizontal ? 0f : (v.getHeight() + 24f * density);
                v.animate()
                        .translationX(endX)
                        .translationY(endY)
                        .alpha(0f)
                        .setDuration(180L)
                        .setInterpolator(new AccelerateInterpolator())
                        .withEndAction(() -> {
                            v.setTranslationX(0f);
                            v.setTranslationY(0f);
                            v.setAlpha(1f);
                            callbacks.onDismiss();
                        })
                        .start();
                break;

            case EXPAND:
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                v.animate()
                        .translationY(0f)
                        .alpha(1f)
                        .setDuration(140L)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
                callbacks.onExpand();
                break;

            case NEXT_CHAPTER:
            case PREV_CHAPTER:
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                v.animate()
                        .translationX(0f)
                        .translationY(0f)
                        .alpha(1f)
                        .setDuration(180L)
                        .setInterpolator(new OvershootInterpolator(1.2f))
                        .start();
                if (action == SwipeAction.NEXT_CHAPTER) {
                    callbacks.onNextChapter();
                } else {
                    callbacks.onPrevChapter();
                }
                break;

            case NONE:
            default:
                snapBack(v);
                break;
        }
    }

    private static void snapBack(@NonNull View v) {
        v.animate()
                .translationX(0f)
                .translationY(0f)
                .alpha(1f)
                .setDuration(180L)
                .setInterpolator(new DecelerateInterpolator())
                .start();
    }
}
