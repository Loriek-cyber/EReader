package com.logininc.ereader.util;

import android.annotation.SuppressLint;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.logininc.ereader.view.ReadingGuideOverlayView;

import java.util.List;

/**
 * Gesture helpers for {@link com.logininc.ereader.screen.EbookReaderActivity}:
 * <ul>
 *   <li>Horizontal swipe across the reading canvas for previous/next page or chapter</li>
 *   <li>Pinch-to-zoom font scaling for prose text</li>
 *   <li>Single-tap on prose/PDF content to toggle distraction-free HUD</li>
 * </ul>
 * Intentionally does NOT include swipe-down-to-close (reserved for the audio player only).
 */
public final class ReaderGestureHelper {

    public enum HorizontalAction {
        NONE,
        NEXT,
        PREV
    }

    public interface DispatchDelegate {
        boolean dispatch(@NonNull MotionEvent ev);
    }

    public interface Callbacks {
        boolean isProseMode();

        void onPinchFontDelta(int deltaSp);

        void onSwipeNext();

        void onSwipePrev();
    }

    private ReaderGestureHelper() {
    }

    @NonNull
    public static HorizontalAction classifyHorizontalSwipe(
            float dxPx,
            float dyPx,
            float vxPxPerSec,
            float widthPx,
            float density
    ) {
        if (Math.abs(dxPx) <= Math.abs(dyPx) * 2.0f) {
            return HorizontalAction.NONE;
        }
        float distThreshold = Math.max(80f * density, widthPx * 0.22f);
        if (dxPx < -distThreshold || (dxPx < -40f * density && vxPxPerSec < -950f * density)) {
            return HorizontalAction.NEXT;
        }
        if (dxPx > distThreshold || (dxPx > 40f * density && vxPxPerSec > 950f * density)) {
            return HorizontalAction.PREV;
        }
        return HorizontalAction.NONE;
    }

    public static int resolvePinchFontStep(float cumulativeScale) {
        if (cumulativeScale >= 1.12f) {
            return 2;
        }
        if (cumulativeScale <= 0.89f) {
            return -2;
        }
        return 0;
    }

    @SuppressLint("ClickableViewAccessibility")
    public static void attachSingleTapToToggleHud(
            @NonNull View targetView,
            @NonNull Runnable onToggleHud
    ) {
        GestureDetector detector = new GestureDetector(
                targetView.getContext(),
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDown(@NonNull MotionEvent e) {
                        return true;
                    }

                    @Override
                    public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
                        onToggleHud.run();
                        return true;
                    }
                }
        );
        targetView.setOnTouchListener((v, event) -> detector.onTouchEvent(event));
    }

    public static final class Controller {
        private final View swipeAreaView;
        @Nullable
        private final View nudgeView;
        @Nullable
        private final ReadingGuideOverlayView guideOverlay;
        private final List<View> excludedViews;
        private final Callbacks callbacks;
        private final float density;
        private final int touchSlop;
        private final ScaleGestureDetector scaleDetector;

        private float downRawX;
        private float downRawY;
        private boolean draggingHorizontal;
        private boolean ignoredHorizontal;
        private boolean scaling;
        private float cumulativeScale = 1f;
        @Nullable
        private VelocityTracker velocityTracker;

        public Controller(
                @NonNull View swipeAreaView,
                @Nullable View nudgeView,
                @Nullable ReadingGuideOverlayView guideOverlay,
                @NonNull List<View> excludedViews,
                @NonNull Callbacks callbacks
        ) {
            this.swipeAreaView = swipeAreaView;
            this.nudgeView = nudgeView;
            this.guideOverlay = guideOverlay;
            this.excludedViews = excludedViews;
            this.callbacks = callbacks;
            this.density = swipeAreaView.getResources().getDisplayMetrics().density;
            this.touchSlop = ViewConfiguration.get(swipeAreaView.getContext()).getScaledTouchSlop();

            this.scaleDetector = new ScaleGestureDetector(
                    swipeAreaView.getContext(),
                    new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        @Override
                        public boolean onScaleBegin(@NonNull ScaleGestureDetector detector) {
                            if (!callbacks.isProseMode()) {
                                return false;
                            }
                            scaling = true;
                            cumulativeScale = 1f;
                            draggingHorizontal = false;
                            snapNudgeBack();
                            return true;
                        }

                        @Override
                        public boolean onScale(@NonNull ScaleGestureDetector detector) {
                            if (!callbacks.isProseMode()) {
                                return false;
                            }
                            cumulativeScale *= detector.getScaleFactor();
                            int step = resolvePinchFontStep(cumulativeScale);
                            if (step != 0) {
                                swipeAreaView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                                callbacks.onPinchFontDelta(step);
                                cumulativeScale = 1f;
                            }
                            return true;
                        }

                        @Override
                        public void onScaleEnd(@NonNull ScaleGestureDetector detector) {
                            scaling = false;
                            cumulativeScale = 1f;
                        }
                    }
            );
        }

        public boolean onDispatchTouchEvent(
                @NonNull MotionEvent ev,
                @NonNull DispatchDelegate superDispatch
        ) {
            boolean prose = callbacks.isProseMode();
            if (prose) {
                boolean wasScaling = scaling;
                scaleDetector.onTouchEvent(ev);
                if (!wasScaling && scaling) {
                    draggingHorizontal = false;
                    ignoredHorizontal = true;
                    recycleTracker();
                    snapNudgeBack();
                    sendCancel(ev, superDispatch);
                }
                if (scaling) {
                    int action = ev.getActionMasked();
                    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                        scaling = false;
                        cumulativeScale = 1f;
                    }
                    return true;
                }
            } else if (scaling) {
                scaling = false;
                cumulativeScale = 1f;
            }

            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    draggingHorizontal = false;
                    downRawX = ev.getRawX();
                    downRawY = ev.getRawY();
                    ignoredHorizontal = shouldIgnoreTouch(downRawX, downRawY);
                    recycleTracker();
                    if (!ignoredHorizontal) {
                        velocityTracker = VelocityTracker.obtain();
                        trackRawEvent(velocityTracker, ev);
                    }
                    return superDispatch.dispatch(ev);

                case MotionEvent.ACTION_POINTER_DOWN:
                    if (!draggingHorizontal) {
                        ignoredHorizontal = true;
                        recycleTracker();
                    }
                    return superDispatch.dispatch(ev);

                case MotionEvent.ACTION_MOVE: {
                    if (ignoredHorizontal) {
                        return superDispatch.dispatch(ev);
                    }
                    if (velocityTracker != null) {
                        trackRawEvent(velocityTracker, ev);
                    }
                    float dx = ev.getRawX() - downRawX;
                    float dy = ev.getRawY() - downRawY;
                    if (!draggingHorizontal) {
                        if (Math.abs(dy) > touchSlop && Math.abs(dy) >= Math.abs(dx)) {
                            ignoredHorizontal = true;
                            return superDispatch.dispatch(ev);
                        }
                        if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 2.0f) {
                            draggingHorizontal = true;
                            sendCancel(ev, superDispatch);
                        } else {
                            return superDispatch.dispatch(ev);
                        }
                    }
                    if (nudgeView != null) {
                        float maxNudge = 32f * density;
                        nudgeView.setTranslationX(Math.max(-maxNudge, Math.min(maxNudge, dx * 0.16f)));
                    }
                    return true;
                }

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (!draggingHorizontal) {
                        recycleTracker();
                        return superDispatch.dispatch(ev);
                    }
                    float dx = ev.getRawX() - downRawX;
                    float dy = ev.getRawY() - downRawY;
                    float vx = 0f;
                    if (velocityTracker != null) {
                        trackRawEvent(velocityTracker, ev);
                        velocityTracker.computeCurrentVelocity(1000);
                        vx = velocityTracker.getXVelocity();
                        recycleTracker();
                    }
                    draggingHorizontal = false;
                    snapNudgeBack();
                    if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                        HorizontalAction action = classifyHorizontalSwipe(
                                dx,
                                dy,
                                vx,
                                swipeAreaView.getWidth(),
                                density
                        );
                        if (action == HorizontalAction.NEXT) {
                            swipeAreaView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                            callbacks.onSwipeNext();
                        } else if (action == HorizontalAction.PREV) {
                            swipeAreaView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                            callbacks.onSwipePrev();
                        }
                    }
                    return true;
                }

                default:
                    return superDispatch.dispatch(ev);
            }
        }

        private boolean shouldIgnoreTouch(float rawX, float rawY) {
            if (!isInsideView(swipeAreaView, rawX, rawY)) {
                return true;
            }
            if (guideOverlay != null && guideOverlay.isPointOnHandle(rawX, rawY)) {
                return true;
            }
            for (View excluded : excludedViews) {
                if (isInsideView(excluded, rawX, rawY)) {
                    return true;
                }
            }
            return false;
        }

        private void snapNudgeBack() {
            if (nudgeView != null && nudgeView.getTranslationX() != 0f) {
                nudgeView.animate()
                        .translationX(0f)
                        .setDuration(160L)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
            }
        }

        private void recycleTracker() {
            if (velocityTracker != null) {
                velocityTracker.recycle();
                velocityTracker = null;
            }
        }

        private static void sendCancel(@NonNull MotionEvent source, @NonNull DispatchDelegate superDispatch) {
            MotionEvent cancel = MotionEvent.obtain(source);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            superDispatch.dispatch(cancel);
            cancel.recycle();
        }

        private static void trackRawEvent(@NonNull VelocityTracker tracker, @NonNull MotionEvent ev) {
            MotionEvent copy = MotionEvent.obtain(ev);
            copy.setLocation(ev.getRawX(), ev.getRawY());
            tracker.addMovement(copy);
            copy.recycle();
        }

        private static boolean isInsideView(@Nullable View view, float rawX, float rawY) {
            if (view == null || view.getVisibility() != View.VISIBLE || !view.isShown()) {
                return false;
            }
            int[] loc = new int[2];
            view.getLocationOnScreen(loc);
            return rawX >= loc[0]
                    && rawX <= loc[0] + view.getWidth()
                    && rawY >= loc[1]
                    && rawY <= loc[1] + view.getHeight();
        }
    }
}
