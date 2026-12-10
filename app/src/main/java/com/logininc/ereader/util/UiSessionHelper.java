package com.logininc.ereader.util;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.bumptech.glide.Glide;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.logininc.ereader.R;
import com.logininc.ereader.model.AudioBook;
import com.logininc.ereader.model.Chapter;
import com.logininc.ereader.model.Title;
import com.logininc.ereader.persistence.TitleDao;
import com.logininc.ereader.screen.AudioChaptersActivity;
import com.logininc.ereader.screen.AudiobooksActivity;
import com.logininc.ereader.screen.EbookChaptersActivity;
import com.logininc.ereader.screen.LibraryActivity;
import com.logininc.ereader.screen.ProfileSettingsActivity;
import com.logininc.ereader.service.PlaybackSessionManager;

import java.io.File;
import java.util.List;
import java.util.Set;

/**
 * Shared UI binding helpers for the floating Mini-Player bar, bottom navigation, and cover images.
 */
public final class UiSessionHelper {

    private UiSessionHelper() {
    }

    public static void bindBottomNavigation(
            @NonNull Activity activity,
            @NonNull BottomNavigationView bottomNav,
            int selectedItemId
    ) {
        applyBottomNavigationAccentColors(activity, bottomNav);
        bottomNav.setSaveEnabled(false);
        bottomNav.setOnItemSelectedListener(null);
        bottomNav.setOnItemReselectedListener(null);
        bottomNav.setSelectedItemId(selectedItemId);
        bottomNav.setOnItemReselectedListener(item -> {
            // No-op when reselecting the current tab
        });
        bottomNav.setOnItemSelectedListener(item -> {
            int itemId = item.getItemId();
            if (itemId == selectedItemId) {
                return true;
            }
            Class<?> target = resolveBottomNavTarget(itemId);
            if (target != null) {
                navigateToBottomNavTarget(activity, target);
            }
            return false;
        });
    }

    public static void syncBottomNavigation(@NonNull Activity activity, int selectedItemId) {
        BottomNavigationView bottomNav = activity.findViewById(R.id.bottomNavigation);
        if (bottomNav == null) {
            return;
        }
        applyBottomNavigationAccentColors(activity, bottomNav);
        if (bottomNav.getSelectedItemId() != selectedItemId) {
            bindBottomNavigation(activity, bottomNav, selectedItemId);
        }
    }

    /**
     * Resolves the active theme &amp; accent overlay attributes from the activity theme and applies
     * them to the bottom navigation bar's active icon, active label, indicator pill, and ripple.
     */
    public static void applyBottomNavigationAccentColors(
            @NonNull Context context,
            @NonNull BottomNavigationView bottomNav
    ) {
        @ColorInt int fallbackAccent = ContextCompat.getColor(context, R.color.accent_purple_primary);
        @ColorInt int fallbackMuted = ContextCompat.getColor(context, R.color.text_muted);
        @ColorInt int fallbackIndicator = ContextCompat.getColor(context, R.color.accent_purple_secondary_container);

        @ColorInt int activeIconColor = MaterialColors.getColor(
                context, androidx.appcompat.R.attr.colorPrimary, fallbackAccent);
        @ColorInt int activeTextColor = MaterialColors.getColor(
                context, R.attr.ereaderTextAccent, activeIconColor);
        @ColorInt int inactiveColor = MaterialColors.getColor(
                context, R.attr.ereaderTextMuted, fallbackMuted);
        @ColorInt int indicatorColor = MaterialColors.getColor(
                context, com.google.android.material.R.attr.colorSecondaryContainer, fallbackIndicator);

        int[][] states = new int[][]{
                new int[]{android.R.attr.state_checked},
                new int[]{}
        };

        bottomNav.setItemIconTintList(new ColorStateList(states, new int[]{activeIconColor, inactiveColor}));
        bottomNav.setItemTextColor(new ColorStateList(states, new int[]{activeTextColor, inactiveColor}));
        bottomNav.setItemActiveIndicatorColor(ColorStateList.valueOf(indicatorColor));

        int[][] rippleStates = new int[][]{
                new int[]{android.R.attr.state_pressed},
                new int[]{android.R.attr.state_focused},
                new int[]{android.R.attr.state_hovered},
                new int[]{}
        };
        int[] rippleColors = new int[]{
                ColorUtils.setAlphaComponent(activeIconColor, 36),
                ColorUtils.setAlphaComponent(activeIconColor, 31),
                ColorUtils.setAlphaComponent(activeIconColor, 20),
                ColorUtils.setAlphaComponent(activeIconColor, 0)
        };
        bottomNav.setItemRippleColor(new ColorStateList(rippleStates, rippleColors));
    }

    @Nullable
    private static Class<?> resolveBottomNavTarget(int itemId) {
        if (itemId == R.id.nav_libreria) {
            return LibraryActivity.class;
        } else if (itemId == R.id.nav_audiolibri) {
            return AudiobooksActivity.class;
        } else if (itemId == R.id.nav_profilo) {
            return ProfileSettingsActivity.class;
        }
        return null;
    }

    public static void navigateToBottomNavTarget(@NonNull Activity activity, @NonNull Class<?> target) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        Intent intent = new Intent(activity, target);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        activity.startActivity(intent);
        activity.overridePendingTransition(0, 0);
        if (!activity.getClass().equals(target)) {
            activity.finish();
            activity.overridePendingTransition(0, 0);
        }
    }

    @NonNull
    public static PlaybackSessionManager.SessionListener attachMiniPlayer(@NonNull Activity activity) {
        View miniBar = activity.findViewById(R.id.miniPlayerBar);
        ImageView ivCover = activity.findViewById(R.id.ivMiniCover);
        ImageView ivTypeIcon = activity.findViewById(R.id.ivMiniTypeIcon);
        TextView tvTitle = activity.findViewById(R.id.tvMiniTitle);
        TextView tvSubtitle = activity.findViewById(R.id.tvMiniSubtitle);
        ImageButton btnRewind = activity.findViewById(R.id.btnMiniRewind);
        ImageButton btnPlayPause = activity.findViewById(R.id.btnMiniPlayPause);

        PlaybackSessionManager sessionManager = PlaybackSessionManager.getInstance();
        sessionManager.restoreIfNeeded(activity);

        Runnable openPlayerAction = () -> {
            Title active = sessionManager.getActiveTitle();
            if (active != null) {
                Title fresh = new TitleDao(activity).getById(active.getId());
                Title targetTitle = fresh != null ? fresh : active;
                NavigationFlowHelper.openReaderOrPlayer(activity, targetTitle, targetTitle.getCurrentChapter());
                if (activity instanceof EbookChaptersActivity || activity instanceof AudioChaptersActivity) {
                    activity.finish();
                }
            }
        };

        if (miniBar != null) {
            miniBar.setOnClickListener(v -> openPlayerAction.run());
            MiniPlayerSwipeHelper.attach(miniBar, new MiniPlayerSwipeHelper.Callbacks() {
                @Override
                public boolean isAudioSession() {
                    return sessionManager.getActiveTitle() instanceof AudioBook;
                }

                @Override
                public void onExpand() {
                    openPlayerAction.run();
                }

                @Override
                public void onDismiss() {
                    sessionManager.stopAndClearSession(activity);
                }

                @Override
                public void onNextChapter() {
                    sessionManager.shiftChapter(activity, 1);
                }

                @Override
                public void onPrevChapter() {
                    sessionManager.shiftChapter(activity, -1);
                }
            });
        }
        if (btnRewind != null) {
            btnRewind.setOnClickListener(v -> sessionManager.seekByMs(-15_000L));
        }
        if (btnPlayPause != null) {
            btnPlayPause.setOnClickListener(v -> sessionManager.togglePlayPause(activity));
        }

        PlaybackSessionManager.SessionListener listener = (activeTitle, isPlaying, positionMs, durationMs) ->
                activity.runOnUiThread(() -> updateMiniPlayerViews(
                        activity, miniBar, ivCover, ivTypeIcon, tvTitle, tvSubtitle,
                        btnRewind, btnPlayPause, activeTitle, isPlaying
                ));

        sessionManager.addListener(listener);
        updateMiniPlayerViews(
                activity, miniBar, ivCover, ivTypeIcon, tvTitle, tvSubtitle,
                btnRewind, btnPlayPause,
                sessionManager.getActiveTitle(),
                sessionManager.isPlaying()
        );
        return listener;
    }

    private static void updateMiniPlayerViews(
            @NonNull Activity activity,
            @Nullable View miniBar,
            @Nullable ImageView ivCover,
            @Nullable ImageView ivTypeIcon,
            @Nullable TextView tvTitle,
            @Nullable TextView tvSubtitle,
            @Nullable ImageButton btnRewind,
            @Nullable ImageButton btnPlayPause,
            @Nullable Title activeTitle,
            boolean isPlaying
    ) {
        if (miniBar == null) {
            return;
        }
        if (activeTitle == null) {
            miniBar.setVisibility(View.GONE);
            return;
        }
        if (miniBar.getVisibility() != View.VISIBLE) {
            miniBar.animate().cancel();
            miniBar.setTranslationX(0f);
            miniBar.setTranslationY(0f);
            miniBar.setAlpha(1f);
        }
        miniBar.setVisibility(View.VISIBLE);
        boolean isAudio = activeTitle instanceof AudioBook;

        if (tvTitle != null) {
            tvTitle.setText(activeTitle.getTitle());
        }
        if (tvSubtitle != null) {
            int ch = activeTitle.getCurrentChapter();
            if (!isPlaying) {
                tvSubtitle.setText(activity.getString(R.string.mini_player_paused, ch));
            } else if (isAudio) {
                tvSubtitle.setText(activity.getString(R.string.mini_player_listening, ch));
            } else {
                tvSubtitle.setText(activity.getString(R.string.mini_player_reading, ch));
            }
        }
        if (ivTypeIcon != null) {
            ivTypeIcon.setImageResource(isAudio ? R.drawable.ic_equalizer : R.drawable.ic_book_open);
        }
        if (btnRewind != null) {
            btnRewind.setVisibility(isAudio ? View.VISIBLE : View.GONE);
        }
        if (btnPlayPause != null) {
            btnPlayPause.setVisibility(isAudio ? View.VISIBLE : View.GONE);
            btnPlayPause.setImageResource(isPlaying ? R.drawable.ic_pause : R.drawable.ic_play);
        }
        if (ivCover != null) {
            loadCover(ivCover, activeTitle.getCoverUri());
        }
    }

    public static void loadCover(@NonNull ImageView imageView, @Nullable Uri coverUri) {
        Context ctx = imageView.getContext();
        if (ctx instanceof Activity && (((Activity) ctx).isFinishing() || ((Activity) ctx).isDestroyed())) {
            return;
        }
        boolean isFileUri = coverUri != null && "file".equals(coverUri.getScheme());
        String path = isFileUri ? coverUri.getPath() : null;
        if (coverUri == null || (isFileUri && (path == null || path.isEmpty() || !new File(path).exists()))) {
            Glide.with(imageView).clear(imageView);
            imageView.setImageDrawable(null);
            return;
        }
        Glide.with(imageView)
                .load(coverUri)
                .override(512)
                .into(imageView);
    }

    public interface SubtreeInflater {
        void inflateChildren(
                @NonNull List<ChapterTreeHelper.TreeNode> children,
                @NonNull LinearLayout container,
                int nextDepth
        );
    }

    /**
     * Binds the hierarchical index summary and Expand/Collapse All toggle button.
     */
    public static void bindChapterTreeControls(
            @NonNull Activity activity,
            @NonNull List<Chapter> roots,
            boolean showControls,
            @NonNull View layoutControls,
            @NonNull TextView tvSummary,
            @NonNull MaterialButton btnToggleExpandAll,
            @NonNull Set<Integer> expandedIndices,
            @NonNull Runnable onToggled
    ) {
        if (!showControls || !ChapterTreeHelper.hasNestedChapters(roots)) {
            layoutControls.setVisibility(View.GONE);
            return;
        }
        layoutControls.setVisibility(View.VISIBLE);
        int nestedCount = ChapterTreeHelper.countNestedNodes(roots);
        tvSummary.setText(activity.getString(R.string.chapters_tree_summary_fmt, roots.size(), nestedCount));

        Set<Integer> expandable = ChapterTreeHelper.collectExpandableIndices(roots);
        updateExpandAllButtonLabel(btnToggleExpandAll, expandable, expandedIndices);
        btnToggleExpandAll.setOnClickListener(v -> {
            boolean allExpanded = !expandable.isEmpty() && expandedIndices.containsAll(expandable);
            if (allExpanded) {
                expandedIndices.clear();
            } else {
                expandedIndices.addAll(expandable);
            }
            updateExpandAllButtonLabel(btnToggleExpandAll, expandable, expandedIndices);
            onToggled.run();
        });
    }

    public static void updateExpandAllButtonLabel(
            @NonNull MaterialButton btnToggleExpandAll,
            @NonNull Set<Integer> expandableIndices,
            @NonNull Set<Integer> expandedIndices
    ) {
        boolean allExpanded = !expandableIndices.isEmpty() && expandedIndices.containsAll(expandableIndices);
        btnToggleExpandAll.setText(allExpanded ? R.string.chapters_collapse_all : R.string.chapters_expand_all);
    }

    /**
     * Binds expand/collapse controls and recursive subtree inflation for a chapter/section row.
     *
     * @return a {@link Runnable} that toggles expansion for this section, or {@code null} if this
     *         node is a leaf without children.
     */
    @Nullable
    public static Runnable bindRecursiveChapterChildren(
            @NonNull ChapterTreeHelper.TreeNode node,
            int depth,
            boolean filtering,
            @NonNull Set<Integer> expandedIndices,
            @NonNull ImageButton btnExpand,
            @Nullable View trailingLeafView,
            @NonNull View layoutChildrenWrapper,
            @NonNull View viewTreeGuide,
            @NonNull LinearLayout containerChildren,
            @Nullable Runnable onExpansionChanged,
            @NonNull SubtreeInflater subtreeInflater
    ) {
        if (node.children.isEmpty()) {
            btnExpand.setVisibility(View.GONE);
            if (trailingLeafView != null) {
                trailingLeafView.setVisibility(View.VISIBLE);
            }
            layoutChildrenWrapper.setVisibility(View.GONE);
            return null;
        }

        if (trailingLeafView != null) {
            trailingLeafView.setVisibility(View.GONE);
        }
        btnExpand.setVisibility(View.VISIBLE);

        if (depth >= 4) {
            int compactMargin = Math.round(4f * viewTreeGuide.getResources().getDisplayMetrics().density);
            setMarginStart(viewTreeGuide, compactMargin);
            setMarginStart(containerChildren, compactMargin);
        }

        int key = node.chapter.getChapterIndex();
        boolean expanded = filtering ? node.forceExpand : expandedIndices.contains(key);
        btnExpand.setRotation(expanded ? 0f : -90f);

        if (expanded) {
            layoutChildrenWrapper.setVisibility(View.VISIBLE);
            subtreeInflater.inflateChildren(node.children, containerChildren, depth + 1);
        } else {
            layoutChildrenWrapper.setVisibility(View.GONE);
        }

        Runnable toggleAction = () -> {
            boolean nowExpanded = layoutChildrenWrapper.getVisibility() != View.VISIBLE;
            if (!filtering) {
                if (nowExpanded) {
                    expandedIndices.add(key);
                } else {
                    expandedIndices.remove(key);
                }
                if (onExpansionChanged != null) {
                    onExpansionChanged.run();
                }
            }
            if (nowExpanded && containerChildren.getChildCount() == 0) {
                subtreeInflater.inflateChildren(node.children, containerChildren, depth + 1);
            }
            layoutChildrenWrapper.setVisibility(nowExpanded ? View.VISIBLE : View.GONE);
            btnExpand.animate().rotation(nowExpanded ? 0f : -90f).setDuration(150).start();
        };

        btnExpand.setOnClickListener(v -> toggleAction.run());
        return toggleAction;
    }

    private static void setMarginStart(@NonNull View view, int marginPx) {
        ViewGroup.LayoutParams raw = view.getLayoutParams();
        if (raw instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) raw;
            lp.setMarginStart(marginPx);
            view.setLayoutParams(lp);
        }
    }

    /**
     * Hides the bottom navigation / mini-player dock while the soft keyboard (IME) is open so it
     * never jumps up over search results, and restores it cleanly when the keyboard closes.
     */
    public static void attachImeSafeBottomDock(
            @NonNull View rootView,
            @Nullable View bottomDock,
            @Nullable View scrollView
    ) {
        final int initialPadBottom = scrollView != null ? scrollView.getPaddingBottom() : 0;
        final int compactPadBottom = Math.round(24f * rootView.getResources().getDisplayMetrics().density);

        ViewCompat.setOnApplyWindowInsetsListener(rootView, (v, insets) -> {
            boolean imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime());
            if (bottomDock != null) {
                bottomDock.setVisibility(imeVisible ? View.GONE : View.VISIBLE);
            }
            if (scrollView != null) {
                int targetBottom = imeVisible ? compactPadBottom : initialPadBottom;
                if (scrollView.getPaddingBottom() != targetBottom) {
                    scrollView.setPadding(
                            scrollView.getPaddingLeft(),
                            scrollView.getPaddingTop(),
                            scrollView.getPaddingRight(),
                            targetBottom
                    );
                }
            }
            return insets;
        });
    }

    /**
     * Wires a clear ("X") button and IME search action (dismiss keyboard) for a search {@link EditText}.
     */
    public static void bindSearchClearAndImeAction(
            @NonNull EditText editText,
            @Nullable View clearButton
    ) {
        if (clearButton != null) {
            CharSequence initial = editText.getText();
            clearButton.setVisibility(initial != null && initial.length() > 0 ? View.VISIBLE : View.GONE);
            clearButton.setOnClickListener(v -> {
                editText.setText("");
                editText.clearFocus();
                hideKeyboard(editText);
            });
        }
        editText.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                v.clearFocus();
                hideKeyboard(v);
                return true;
            }
            return false;
        });
    }

    public static void hideKeyboard(@NonNull View view) {
        InputMethodManager imm = (InputMethodManager) view.getContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
        }
    }
}
