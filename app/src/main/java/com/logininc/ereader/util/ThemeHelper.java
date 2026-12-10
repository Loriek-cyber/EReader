package com.logininc.ereader.util;

import android.app.Activity;
import android.content.Context;

import androidx.annotation.ColorRes;
import androidx.annotation.NonNull;
import androidx.annotation.StyleRes;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;

import com.logininc.ereader.R;
import com.logininc.ereader.persistence.SettingsDao;

/**
 * Applies user-selected themes, secondary/button accent colors, and locales persisted in SQLite.
 */
public final class ThemeHelper {

    private ThemeHelper() {
    }

    public static void applySavedLocale(@NonNull Context context) {
        String tag = new SettingsDao(context).getLanguageTag();
        LocaleListCompat desired = tag.isEmpty()
                ? LocaleListCompat.getEmptyLocaleList()
                : LocaleListCompat.forLanguageTags(tag);
        LocaleListCompat current = AppCompatDelegate.getApplicationLocales();
        if (!desired.toLanguageTags().equals(current.toLanguageTags())) {
            AppCompatDelegate.setApplicationLocales(desired);
        }
    }

    @NonNull
    public static String getCurrentThemeSignature(@NonNull Context context) {
        SettingsDao dao = new SettingsDao(context);
        return dao.getThemeMode() + ":" + dao.getAccentColor();
    }

    public static void applyTheme(@NonNull Activity activity, boolean isCanvasScreen) {
        SettingsDao dao = new SettingsDao(activity);
        String mode = dao.getThemeMode();
        boolean isLightSurface;
        int themeRes;
        switch (mode) {
            case SettingsDao.THEME_LIGHT:
                themeRes = R.style.Theme_EReader_Light;
                isLightSurface = true;
                break;
            case SettingsDao.THEME_SEPIA:
                themeRes = R.style.Theme_EReader_Sepia;
                isLightSurface = true;
                break;
            case SettingsDao.THEME_DARK:
            default:
                themeRes = isCanvasScreen ? R.style.Theme_EReader_Canvas : R.style.Theme_EReader;
                isLightSurface = false;
                break;
        }
        activity.setTheme(themeRes);
        activity.getTheme().applyStyle(resolveAccentOverlay(dao.getAccentColor(), isLightSurface), true);
    }

    @StyleRes
    private static int resolveAccentOverlay(@NonNull String accentCode, boolean isLightSurface) {
        switch (accentCode) {
            case SettingsDao.ACCENT_BLUE:
                return isLightSurface
                        ? R.style.ThemeOverlay_EReader_Accent_Blue_Light
                        : R.style.ThemeOverlay_EReader_Accent_Blue;
            case SettingsDao.ACCENT_EMERALD:
                return isLightSurface
                        ? R.style.ThemeOverlay_EReader_Accent_Emerald_Light
                        : R.style.ThemeOverlay_EReader_Accent_Emerald;
            case SettingsDao.ACCENT_AMBER:
                return isLightSurface
                        ? R.style.ThemeOverlay_EReader_Accent_Amber_Light
                        : R.style.ThemeOverlay_EReader_Accent_Amber;
            case SettingsDao.ACCENT_CORAL:
                return isLightSurface
                        ? R.style.ThemeOverlay_EReader_Accent_Coral_Light
                        : R.style.ThemeOverlay_EReader_Accent_Coral;
            case SettingsDao.ACCENT_TEAL:
                return isLightSurface
                        ? R.style.ThemeOverlay_EReader_Accent_Teal_Light
                        : R.style.ThemeOverlay_EReader_Accent_Teal;
            case SettingsDao.ACCENT_PURPLE:
            default:
                return isLightSurface
                        ? R.style.ThemeOverlay_EReader_Accent_Purple_Light
                        : R.style.ThemeOverlay_EReader_Accent_Purple;
        }
    }

    @ColorRes
    public static int getAccentSwatchColorRes(@NonNull String accentCode) {
        switch (accentCode) {
            case SettingsDao.ACCENT_BLUE:
                return R.color.accent_blue_container;
            case SettingsDao.ACCENT_EMERALD:
                return R.color.accent_emerald_container;
            case SettingsDao.ACCENT_AMBER:
                return R.color.accent_amber_container;
            case SettingsDao.ACCENT_CORAL:
                return R.color.accent_coral_container;
            case SettingsDao.ACCENT_TEAL:
                return R.color.accent_teal_container;
            case SettingsDao.ACCENT_PURPLE:
            default:
                return R.color.accent_purple_container;
        }
    }

    @NonNull
    public static String cycleNextTheme(@NonNull Context context) {
        SettingsDao settingsDao = new SettingsDao(context);
        String current = settingsDao.getThemeMode();
        String next;
        switch (current) {
            case SettingsDao.THEME_DARK:
                next = SettingsDao.THEME_SEPIA;
                break;
            case SettingsDao.THEME_SEPIA:
                next = SettingsDao.THEME_LIGHT;
                break;
            case SettingsDao.THEME_LIGHT:
            default:
                next = SettingsDao.THEME_DARK;
                break;
        }
        settingsDao.setThemeMode(next);
        return next;
    }
}
