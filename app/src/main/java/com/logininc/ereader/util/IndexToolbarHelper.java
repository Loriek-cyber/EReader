package com.logininc.ereader.util;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.transition.ChangeBounds;
import android.transition.Fade;
import android.transition.TransitionManager;
import android.transition.TransitionSet;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;

import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.google.android.material.button.MaterialButton;
import com.logininc.ereader.R;

import java.util.Locale;

/**
 * Shared grouped toolbar controller for {@link com.logininc.ereader.screen.EbookChaptersActivity}
 * and {@link com.logininc.ereader.screen.AudioChaptersActivity}:
 * <ul>
 *   <li>Groups Chapters / Bookmarks / Notes tabs alongside an inline Search button</li>
 *   <li>Expands &amp; widens the search bar smoothly on tap, and collapses cleanly on Back/Close</li>
 *   <li>Supports horizontal swipe gestures across the index content to switch between tabs</li>
 * </ul>
 */
public final class IndexToolbarHelper {

    public static final int TAB_CHAPTERS = 0;
    public static final int TAB_BOOKMARKS = 1;
    public static final int TAB_NOTES = 2;
    public static final int TAB_COUNT = 3;

    public interface Callbacks {
        void onTabSelected(int tab);

        void onSearchQueryChanged(@NonNull String normalizedQuery);
    }

    public interface DispatchDelegate {
        boolean dispatch(@NonNull MotionEvent ev);
    }

    private IndexToolbarHelper() {
    }

    public static int resolveTabAfterHorizontalSwipe(
            int currentTab,
            int tabCount,
            float dxPx,
            float dyPx,
            float vxPxPerSec,
            float density
    ) {
        if (tabCount <= 1 || Math.abs(dxPx) <= Math.abs(dyPx) * 1.6f) {
            return currentTab;
        }
        if (dxPx < -56f * density || (dxPx < -22f * density && vxPxPerSec < -750f * density)) {
            return Math.min(tabCount - 1, currentTab + 1);
        }
        if (dxPx > 56f * density || (dxPx > 22f * density && vxPxPerSec > 750f * density)) {
            return Math.max(0, currentTab - 1);
        }
        return currentTab;
    }

    public static final class Controller {
        private final ComponentActivity activity;
        private final ViewGroup wrapper;
        private final LinearLayout controlBar;
        private final View layoutTabs;
        private final MaterialButton btnChapters;
        private final MaterialButton btnBookmarks;
        private final MaterialButton btnNotes;
        private final View dividerSearch;
        private final View btnSearchOpen;
        private final View layoutSearchExpanded;
        private final View btnSearchClose;
        private final EditText etSearch;
        private final View btnSearchClear;
        private final int chaptersSearchHintRes;
        private final Callbacks callbacks;
        private final float density;

        private final Handler searchHandler = new Handler(Looper.getMainLooper());
        private final Runnable debouncedSearchRunnable;

        private int selectedTab = TAB_CHAPTERS;
        private boolean searchExpanded = false;
        private boolean suppressNextWatcherNotify = false;

        private final OnBackPressedCallback backCallback = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                if (searchExpanded) {
                    collapseSearch(true);
                }
            }
        };

        public Controller(
                @NonNull ComponentActivity activity,
                @NonNull View root,
                @StringRes int chaptersSearchHintRes,
                @NonNull Callbacks callbacks
        ) {
            this.activity = activity;
            this.wrapper = root.findViewById(R.id.indexControlBarWrapper);
            this.controlBar = root.findViewById(R.id.indexControlBar);
            this.layoutTabs = root.findViewById(R.id.layoutIndexTabs);
            this.btnChapters = root.findViewById(R.id.btnIndexTabChapters);
            this.btnBookmarks = root.findViewById(R.id.btnIndexTabBookmarks);
            this.btnNotes = root.findViewById(R.id.btnIndexTabNotes);
            this.dividerSearch = root.findViewById(R.id.dividerIndexSearch);
            this.btnSearchOpen = root.findViewById(R.id.btnIndexSearchOpen);
            this.layoutSearchExpanded = root.findViewById(R.id.layoutIndexSearchExpanded);
            this.btnSearchClose = root.findViewById(R.id.btnIndexSearchClose);
            this.etSearch = root.findViewById(R.id.etIndexSearch);
            this.btnSearchClear = root.findViewById(R.id.btnIndexSearchClear);
            this.chaptersSearchHintRes = chaptersSearchHintRes;
            this.callbacks = callbacks;
            this.density = activity.getResources().getDisplayMetrics().density;
            this.debouncedSearchRunnable = () -> callbacks.onSearchQueryChanged(getCurrentQuery());

            activity.getOnBackPressedDispatcher().addCallback(activity, backCallback);
            bindInteractions();
            updateTabAppearance();
            updateSearchHint();
        }

        private void bindInteractions() {
            btnChapters.setOnClickListener(v -> selectTab(TAB_CHAPTERS));
            btnBookmarks.setOnClickListener(v -> selectTab(TAB_BOOKMARKS));
            btnNotes.setOnClickListener(v -> selectTab(TAB_NOTES));

            btnSearchOpen.setOnClickListener(v -> expandSearch());
            btnSearchClose.setOnClickListener(v -> collapseSearch(true));
            btnSearchClear.setOnClickListener(v -> {
                if (etSearch.getText() != null && etSearch.getText().length() > 0) {
                    suppressNextWatcherNotify = true;
                    etSearch.setText("");
                    suppressNextWatcherNotify = false;
                    searchHandler.removeCallbacks(debouncedSearchRunnable);
                    callbacks.onSearchQueryChanged("");
                }
                updateSearchClearVisibility();
                etSearch.requestFocus();
            });

            etSearch.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                    searchHandler.removeCallbacks(debouncedSearchRunnable);
                    callbacks.onSearchQueryChanged(getCurrentQuery());
                    v.clearFocus();
                    UiSessionHelper.hideKeyboard(v);
                    return true;
                }
                return false;
            });

            etSearch.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                }

                @Override
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                    updateSearchClearVisibility();
                    if (suppressNextWatcherNotify) {
                        return;
                    }
                    searchHandler.removeCallbacks(debouncedSearchRunnable);
                    searchHandler.postDelayed(debouncedSearchRunnable, 200L);
                }

                @Override
                public void afterTextChanged(Editable s) {
                }
            });
        }

        public void selectTab(int tab) {
            selectedTab = Math.max(TAB_CHAPTERS, Math.min(TAB_COUNT - 1, tab));
            updateTabAppearance();
            updateSearchHint();
            callbacks.onTabSelected(selectedTab);
        }

        public void updateCounts(int chaptersCount, int bookmarksCount, int notesCount) {
            btnChapters.setText(activity.getString(R.string.tab_chapters_fmt, chaptersCount));
            btnBookmarks.setText(activity.getString(R.string.tab_bookmarks_fmt, bookmarksCount));
            btnNotes.setText(activity.getString(R.string.tab_notes_fmt, notesCount));
            updateTabAppearance();
        }

        public void expandSearch() {
            if (searchExpanded) {
                return;
            }
            searchExpanded = true;
            backCallback.setEnabled(true);

            TransitionSet transition = new TransitionSet()
                    .setOrdering(TransitionSet.ORDERING_TOGETHER)
                    .addTransition(new ChangeBounds())
                    .addTransition(new Fade(Fade.IN | Fade.OUT))
                    .setDuration(220L)
                    .setInterpolator(new DecelerateInterpolator());
            TransitionManager.beginDelayedTransition(wrapper, transition);

            layoutTabs.setVisibility(View.GONE);
            dividerSearch.setVisibility(View.GONE);
            btnSearchOpen.setVisibility(View.GONE);
            layoutSearchExpanded.setVisibility(View.VISIBLE);

            setHorizontalMargins(controlBar, 0);
            controlBar.setMinimumHeight(Math.round(54f * density));
            controlBar.setBackgroundResource(R.drawable.bg_index_toolbar_active);
            controlBar.setElevation(4f * density);
            updateSearchClearVisibility();

            etSearch.requestFocus();
            etSearch.post(() -> {
                InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.showSoftInput(etSearch, InputMethodManager.SHOW_IMPLICIT);
                }
            });
        }

        public void collapseSearch(boolean clearQuery) {
            if (!searchExpanded) {
                return;
            }
            searchExpanded = false;
            backCallback.setEnabled(false);

            UiSessionHelper.hideKeyboard(etSearch);
            etSearch.clearFocus();

            TransitionSet transition = new TransitionSet()
                    .setOrdering(TransitionSet.ORDERING_TOGETHER)
                    .addTransition(new ChangeBounds())
                    .addTransition(new Fade(Fade.IN | Fade.OUT))
                    .setDuration(200L)
                    .setInterpolator(new DecelerateInterpolator());
            TransitionManager.beginDelayedTransition(wrapper, transition);

            layoutSearchExpanded.setVisibility(View.GONE);
            layoutTabs.setVisibility(View.VISIBLE);
            dividerSearch.setVisibility(View.VISIBLE);
            btnSearchOpen.setVisibility(View.VISIBLE);

            setHorizontalMargins(controlBar, Math.round(6f * density));
            controlBar.setMinimumHeight(Math.round(48f * density));
            controlBar.setBackgroundResource(R.drawable.bg_index_toolbar);
            controlBar.setElevation(0f);

            if (clearQuery && etSearch.getText() != null && etSearch.getText().length() > 0) {
                suppressNextWatcherNotify = true;
                etSearch.setText("");
                suppressNextWatcherNotify = false;
                searchHandler.removeCallbacks(debouncedSearchRunnable);
                callbacks.onSearchQueryChanged("");
            }
            updateSearchClearVisibility();
        }

        @NonNull
        public String getCurrentQuery() {
            if (etSearch.getText() == null) {
                return "";
            }
            return etSearch.getText().toString().trim().toLowerCase(Locale.ROOT);
        }

        public int getSelectedTab() {
            return selectedTab;
        }

        public boolean isSearchExpanded() {
            return searchExpanded;
        }

        public void release() {
            searchHandler.removeCallbacks(debouncedSearchRunnable);
        }

        private void updateTabAppearance() {
            int activeBg = resolveAttrColor(com.google.android.material.R.attr.colorPrimaryContainer);
            int white = activity.getColor(R.color.white);
            int inactiveText = resolveAttrColor(R.attr.ereaderTextSecondary);

            styleTab(btnChapters, selectedTab == TAB_CHAPTERS, activeBg, white, inactiveText);
            styleTab(btnBookmarks, selectedTab == TAB_BOOKMARKS, activeBg, white, inactiveText);
            styleTab(btnNotes, selectedTab == TAB_NOTES, activeBg, white, inactiveText);
        }

        private static void styleTab(
                @NonNull MaterialButton button,
                boolean active,
                int activeBg,
                int activeText,
                int inactiveText
        ) {
            button.setBackgroundTintList(ColorStateList.valueOf(active ? activeBg : Color.TRANSPARENT));
            button.setTextColor(active ? activeText : inactiveText);
        }

        private void updateSearchHint() {
            if (selectedTab == TAB_BOOKMARKS) {
                etSearch.setHint(R.string.index_search_bookmarks_hint);
            } else if (selectedTab == TAB_NOTES) {
                etSearch.setHint(R.string.index_search_notes_hint);
            } else {
                etSearch.setHint(chaptersSearchHintRes);
            }
        }

        private void updateSearchClearVisibility() {
            boolean hasText = etSearch.getText() != null && etSearch.getText().length() > 0;
            btnSearchClear.setVisibility(hasText ? View.VISIBLE : View.GONE);
        }

        private int resolveAttrColor(int attrRes) {
            TypedValue tv = new TypedValue();
            activity.getTheme().resolveAttribute(attrRes, tv, true);
            return tv.data;
        }

        private static void setHorizontalMargins(@NonNull View view, int marginPx) {
            ViewGroup.LayoutParams raw = view.getLayoutParams();
            if (raw instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) raw;
                if (lp.leftMargin != marginPx || lp.rightMargin != marginPx) {
                    lp.setMarginStart(marginPx);
                    lp.setMarginEnd(marginPx);
                    lp.leftMargin = marginPx;
                    lp.rightMargin = marginPx;
                    view.setLayoutParams(lp);
                }
            }
        }
    }

    /**
     * Intercepts horizontal swipes across the index content scroll region to switch between
     * Chapters / Bookmarks / Notes tabs while preserving normal vertical scrolling and row taps.
     */
    public static final class TabSwipeController {
        private final View swipeRegionView;
        @Nullable
        private final View visualNudgeView;
        private final Controller toolbarController;
        private final float density;
        private final int touchSlop;

        private float downRawX;
        private float downRawY;
        private boolean draggingHorizontal;
        private boolean ignored;
        @Nullable
        private VelocityTracker tracker;

        public TabSwipeController(
                @NonNull View swipeRegionView,
                @Nullable View visualNudgeView,
                @NonNull Controller toolbarController
        ) {
            this.swipeRegionView = swipeRegionView;
            this.visualNudgeView = visualNudgeView;
            this.toolbarController = toolbarController;
            this.density = swipeRegionView.getResources().getDisplayMetrics().density;
            this.touchSlop = ViewConfiguration.get(swipeRegionView.getContext()).getScaledTouchSlop();
        }

        public boolean onDispatchTouchEvent(
                @NonNull MotionEvent ev,
                @NonNull DispatchDelegate superDispatch
        ) {
            if (toolbarController.isSearchExpanded()) {
                if (draggingHorizontal) {
                    draggingHorizontal = false;
                    snapNudgeBack();
                }
                recycleTracker();
                return superDispatch.dispatch(ev);
            }
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    draggingHorizontal = false;
                    downRawX = ev.getRawX();
                    downRawY = ev.getRawY();
                    ignored = !isInsideView(swipeRegionView, downRawX, downRawY);
                    recycleTracker();
                    if (!ignored) {
                        tracker = VelocityTracker.obtain();
                        trackRawEvent(tracker, ev);
                    }
                    return superDispatch.dispatch(ev);

                case MotionEvent.ACTION_POINTER_DOWN:
                    if (!draggingHorizontal) {
                        ignored = true;
                        recycleTracker();
                    }
                    return superDispatch.dispatch(ev);

                case MotionEvent.ACTION_MOVE: {
                    if (ignored) {
                        return superDispatch.dispatch(ev);
                    }
                    if (tracker != null) {
                        trackRawEvent(tracker, ev);
                    }
                    float dx = ev.getRawX() - downRawX;
                    float dy = ev.getRawY() - downRawY;
                    if (!draggingHorizontal) {
                        if (Math.abs(dy) > touchSlop && Math.abs(dy) >= Math.abs(dx)) {
                            ignored = true;
                            return superDispatch.dispatch(ev);
                        }
                        if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.6f) {
                            draggingHorizontal = true;
                            MotionEvent cancel = MotionEvent.obtain(ev);
                            cancel.setAction(MotionEvent.ACTION_CANCEL);
                            superDispatch.dispatch(cancel);
                            cancel.recycle();
                        } else {
                            return superDispatch.dispatch(ev);
                        }
                    }
                    if (visualNudgeView != null) {
                        float maxNudge = 36f * density;
                        visualNudgeView.setTranslationX(Math.max(-maxNudge, Math.min(maxNudge, dx * 0.2f)));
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
                    if (tracker != null) {
                        trackRawEvent(tracker, ev);
                        tracker.computeCurrentVelocity(1000);
                        vx = tracker.getXVelocity();
                        recycleTracker();
                    }
                    draggingHorizontal = false;
                    snapNudgeBack();
                    if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                        int current = toolbarController.getSelectedTab();
                        int next = resolveTabAfterHorizontalSwipe(current, TAB_COUNT, dx, dy, vx, density);
                        if (next != current) {
                            swipeRegionView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                            toolbarController.selectTab(next);
                        }
                    }
                    return true;
                }

                default:
                    return superDispatch.dispatch(ev);
            }
        }

        private void snapNudgeBack() {
            if (visualNudgeView != null && visualNudgeView.getTranslationX() != 0f) {
                visualNudgeView.animate()
                        .translationX(0f)
                        .setDuration(160L)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
            }
        }

        private void recycleTracker() {
            if (tracker != null) {
                tracker.recycle();
                tracker = null;
            }
        }

        private static void trackRawEvent(@NonNull VelocityTracker tracker, @NonNull MotionEvent ev) {
            MotionEvent copy = MotionEvent.obtain(ev);
            copy.setLocation(ev.getRawX(), ev.getRawY());
            tracker.addMovement(copy);
            copy.recycle();
        }

        private static boolean isInsideView(@NonNull View view, float rawX, float rawY) {
            if (!view.isShown()) {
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
