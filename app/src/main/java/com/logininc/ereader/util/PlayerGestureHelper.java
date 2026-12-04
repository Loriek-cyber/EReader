package com.logininc.ereader.util;

import android.annotation.SuppressLint;
import android.view.GestureDetector;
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
import androidx.annotation.Nullable;
import androidx.core.widget.NestedScrollView;

/**
 * Gesture helpers for {@link com.logininc.ereader.screen.AudioPlayerActivity}:
 * <ul>
 *   <li>Swipe down from header or unscrolled content to minimize/collapse the player</li>
 *   <li>Horizontal swipe on artwork cover to skip next/previous chapter</li>
 *   <li>Double-tap left/right half of artwork cover to rewind 15s / forward 30s</li>
 * </ul>
 */
public final class PlayerGestureHelper {

    public enum ArtworkSwipeAction {
        NONE,
        NEXT_CHAPTER,
        PREV_CHAPTER
    }

    public interface DispatchDelegate {
        boolean dispatch(@NonNull MotionEvent event);
    }

    public interface ArtworkCallbacks {
        void onNextChapter();

        void onPrevChapter();

        void onDoubleTapSeekBack();

        void onDoubleTapSeekForward();
    }

    private PlayerGestureHelper() {
    }

    public static boolean shouldCollapseOnSwipeDown(
            float dyPx,
            float vyPxPerSec,
            float rootHeightPx,
            float density
    ) {
        float distThreshold = Math.max(96f * density, rootHeightPx * 0.22f);
        return dyPx > distThreshold || (dyPx > 28f * density && vyPxPerSec > 900f * density);
    }

    @NonNull
    public static ArtworkSwipeAction classifyArtworkSwipe(
            float dxPx,
            float vxPxPerSec,
            float density
    ) {
        if (dxPx < -56f * density || (dxPx < -20f * density && vxPxPerSec < -750f * density)) {
            return ArtworkSwipeAction.NEXT_CHAPTER;
        }
        if (dxPx > 56f * density || (dxPx > 20f * density && vxPxPerSec > 750f * density)) {
            return ArtworkSwipeAction.PREV_CHAPTER;
        }
        return ArtworkSwipeAction.NONE;
    }

    public static boolean isLeftHalfTap(float xPx, float widthPx) {
        return widthPx > 0f && xPx < widthPx * 0.5f;
    }

    private static void trackRawEvent(@NonNull VelocityTracker tracker, @NonNull MotionEvent event) {
        MotionEvent copy = MotionEvent.obtain(event);
        copy.setLocation(event.getRawX(), event.getRawY());
        tracker.addMovement(copy);
        copy.recycle();
    }

    private static boolean isInsideView(
            @Nullable View view,
            float rawX,
            float rawY,
            int verticalMarginPx
    ) {
        if (view == null || view.getVisibility() != View.VISIBLE || !view.isShown()) {
            return false;
        }
        int[] loc = new int[2];
        view.getLocationOnScreen(loc);
        return rawX >= loc[0]
                && rawX <= loc[0] + view.getWidth()
                && rawY >= loc[1] - verticalMarginPx
                && rawY <= loc[1] + view.getHeight() + verticalMarginPx;
    }

    /**
     * Intercepts downward drags via Activity dispatchTouchEvent so the full audio player sheet
     * slides down cleanly to minimize without interfering with the timeline Slider or scrolling.
     */
    public static final class SwipeDownCollapseController {
        private final View rootView;
        private final View headerView;
        private final NestedScrollView scrollView;
        @Nullable
        private final View excludedView;
        private final Runnable onCollapse;
        private final float density;
        private final int touchSlop;
        private final int excludedVerticalMarginPx;

        private float downRawX;
        private float downRawY;
        private boolean startedInHeader;
        private boolean ignoreGesture;
        private boolean draggingDown;
        private boolean collapsing;
        @Nullable
        private VelocityTracker velocityTracker;

        public SwipeDownCollapseController(
                @NonNull View rootView,
                @NonNull View headerView,
                @NonNull NestedScrollView scrollView,
                @Nullable View excludedView,
                @NonNull Runnable onCollapse
        ) {
            this.rootView = rootView;
            this.headerView = headerView;
            this.scrollView = scrollView;
            this.excludedView = excludedView;
            this.onCollapse = onCollapse;
            this.density = rootView.getResources().getDisplayMetrics().density;
            this.touchSlop = ViewConfiguration.get(rootView.getContext()).getScaledTouchSlop();
            this.excludedVerticalMarginPx = Math.round(16f * density);
        }

        public boolean onDispatchTouchEvent(
                @NonNull MotionEvent event,
                @NonNull DispatchDelegate superDispatch
        ) {
            if (collapsing) {
                return true;
            }
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    draggingDown = false;
                    ignoreGesture = isInsideView(
                            excludedView,
                            event.getRawX(),
                            event.getRawY(),
                            excludedVerticalMarginPx
                    );
                    downRawX = event.getRawX();
                    downRawY = event.getRawY();
                    startedInHeader = isInsideView(headerView, downRawX, downRawY, 0);
                    recycleTracker();
                    if (!ignoreGesture) {
                        velocityTracker = VelocityTracker.obtain();
                        trackRawEvent(velocityTracker, event);
                    }
                    return superDispatch.dispatch(event);

                case MotionEvent.ACTION_POINTER_DOWN:
                    if (!draggingDown) {
                        ignoreGesture = true;
                        recycleTracker();
                    }
                    return superDispatch.dispatch(event);

                case MotionEvent.ACTION_MOVE: {
                    if (ignoreGesture) {
                        return superDispatch.dispatch(event);
                    }
                    if (velocityTracker != null) {
                        trackRawEvent(velocityTracker, event);
                    }
                    float dx = event.getRawX() - downRawX;
                    float dy = event.getRawY() - downRawY;
                    if (!draggingDown) {
                        if (Math.abs(dx) > touchSlop && Math.abs(dx) >= Math.abs(dy)) {
                            ignoreGesture = true;
                            return superDispatch.dispatch(event);
                        }
                        if (dy < -touchSlop) {
                            ignoreGesture = true;
                            return superDispatch.dispatch(event);
                        }
                        boolean atScrollTop = scrollView.getScrollY() <= 0;
                        if (dy > touchSlop && dy > Math.abs(dx) * 1.25f && (startedInHeader || atScrollTop)) {
                            draggingDown = true;
                            downRawY = event.getRawY();
                            dy = 0f;
                            MotionEvent cancelEvent = MotionEvent.obtain(event);
                            cancelEvent.setAction(MotionEvent.ACTION_CANCEL);
                            superDispatch.dispatch(cancelEvent);
                            cancelEvent.recycle();
                        } else {
                            return superDispatch.dispatch(event);
                        }
                    }
                    float clampedY = Math.max(0f, dy);
                    float progress = Math.min(1f, clampedY / Math.max(1f, rootView.getHeight()));
                    rootView.setTranslationY(clampedY);
                    rootView.setAlpha(1f - 0.35f * progress);
                    return true;
                }

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (!draggingDown) {
                        recycleTracker();
                        return superDispatch.dispatch(event);
                    }
                    float dy = event.getRawY() - downRawY;
                    float vy = 0f;
                    if (velocityTracker != null) {
                        trackRawEvent(velocityTracker, event);
                        velocityTracker.computeCurrentVelocity(1000);
                        vy = velocityTracker.getYVelocity();
                        recycleTracker();
                    }
                    draggingDown = false;
                    boolean isUp = event.getActionMasked() == MotionEvent.ACTION_UP;
                    if (isUp && shouldCollapseOnSwipeDown(dy, vy, rootView.getHeight(), density)) {
                        rootView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        animateCollapse();
                    } else {
                        rootView.animate()
                                .translationY(0f)
                                .alpha(1f)
                                .setDuration(180L)
                                .setInterpolator(new DecelerateInterpolator())
                                .start();
                    }
                    return true;
                }

                default:
                    return superDispatch.dispatch(event);
            }
        }

        public void animateCollapse() {
            if (collapsing) {
                return;
            }
            collapsing = true;
            float endY = rootView.getHeight() > 0 ? rootView.getHeight() : 900f * density;
            rootView.animate()
                    .translationY(endY)
                    .alpha(0f)
                    .setDuration(180L)
                    .setInterpolator(new AccelerateInterpolator())
                    .withEndAction(onCollapse)
                    .start();
        }

        private void recycleTracker() {
            if (velocityTracker != null) {
                velocityTracker.recycle();
                velocityTracker = null;
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    public static void attachArtworkGestures(
            @NonNull View artworkCard,
            @NonNull ArtworkCallbacks callbacks
    ) {
        final float density = artworkCard.getResources().getDisplayMetrics().density;
        final int touchSlop = ViewConfiguration.get(artworkCard.getContext()).getScaledTouchSlop();

        GestureDetector doubleTapDetector = new GestureDetector(
                artworkCard.getContext(),
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDown(@NonNull MotionEvent e) {
                        return true;
                    }

                    @Override
                    public boolean onDoubleTap(@NonNull MotionEvent e) {
                        artworkCard.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        if (isLeftHalfTap(e.getX(), artworkCard.getWidth())) {
                            callbacks.onDoubleTapSeekBack();
                        } else {
                            callbacks.onDoubleTapSeekForward();
                        }
                        return true;
                    }
                }
        );

        artworkCard.setOnTouchListener(new View.OnTouchListener() {
            private float downRawX;
            private float downRawY;
            private boolean draggingHorizontal;
            private boolean verticalAborted;
            private VelocityTracker velocityTracker;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                doubleTapDetector.onTouchEvent(event);
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        v.animate().cancel();
                        downRawX = event.getRawX();
                        downRawY = event.getRawY();
                        draggingHorizontal = false;
                        verticalAborted = false;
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
                        if (verticalAborted) {
                            return false;
                        }
                        float dx = event.getRawX() - downRawX;
                        float dy = event.getRawY() - downRawY;
                        if (!draggingHorizontal) {
                            if (Math.abs(dx) < touchSlop && Math.abs(dy) < touchSlop) {
                                return true;
                            }
                            if (Math.abs(dy) >= Math.abs(dx)) {
                                verticalAborted = true;
                                return false;
                            }
                            draggingHorizontal = true;
                            ViewParent parent = v.getParent();
                            if (parent != null) {
                                parent.requestDisallowInterceptTouchEvent(true);
                            }
                        }
                        float limit = 64f * density;
                        float clamped = Math.max(-limit, Math.min(limit, dx * 0.45f));
                        v.setTranslationX(clamped);
                        v.setAlpha(1f - 0.15f * (Math.abs(clamped) / limit));
                        return true;
                    }

                    case MotionEvent.ACTION_UP: {
                        float dx = event.getRawX() - downRawX;
                        float vx = 0f;
                        if (velocityTracker != null) {
                            trackRawEvent(velocityTracker, event);
                            velocityTracker.computeCurrentVelocity(1000);
                            vx = velocityTracker.getXVelocity();
                            velocityTracker.recycle();
                            velocityTracker = null;
                        }
                        if (draggingHorizontal) {
                            draggingHorizontal = false;
                            ArtworkSwipeAction action = classifyArtworkSwipe(dx, vx, density);
                            v.animate()
                                    .translationX(0f)
                                    .alpha(1f)
                                    .setDuration(180L)
                                    .setInterpolator(new OvershootInterpolator(1.2f))
                                    .start();
                            if (action == ArtworkSwipeAction.NEXT_CHAPTER) {
                                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                                callbacks.onNextChapter();
                            } else if (action == ArtworkSwipeAction.PREV_CHAPTER) {
                                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                                callbacks.onPrevChapter();
                            }
                        }
                        return true;
                    }

                    case MotionEvent.ACTION_CANCEL:
                        if (velocityTracker != null) {
                            velocityTracker.recycle();
                            velocityTracker = null;
                        }
                        draggingHorizontal = false;
                        verticalAborted = false;
                        v.animate()
                                .translationX(0f)
                                .alpha(1f)
                                .setDuration(180L)
                                .setInterpolator(new DecelerateInterpolator())
                                .start();
                        return true;

                    default:
                        return false;
                }
            }
        });
    }
}
