package com.agy.theme;

import android.content.Context;

import java.util.HashSet;
import java.util.Set;

/** Persists the user's theme mode, active custom theme, and script warning state. */
public final class ThemePrefs {

    private static final String PREFS = "agy_prefs";
    private static final String KEY_MODE = "theme_mode_v3";
    private static final String KEY_CUSTOM_THEME = "custom_theme_v1";
    private static final String KEY_SCRIPT_WARNED_PREFIX = "custom_theme_script_warned_";
    private static final String KEY_SEEDED_THEMES = "custom_theme_seeded_v1";

    private ThemePrefs() {
    }

    public static int load(Context appContext) {
        return appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_MODE, ThemeColors.MODE_SYSTEM);
    }

    public static void save(Context appContext, int mode) {
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(KEY_MODE, mode).apply();
    }

    public static String loadCustomTheme(Context appContext) {
        String value = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_CUSTOM_THEME, "");
        return value != null ? value.trim() : "";
    }

    public static void saveCustomTheme(Context appContext, String themeId) {
        String normalized = themeId != null ? themeId.trim() : "";
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_CUSTOM_THEME, normalized).apply();
    }

    public static boolean hasWarnedScript(Context appContext, String themeId) {
        if (themeId == null || themeId.isEmpty()) {
            return false;
        }
        return appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_SCRIPT_WARNED_PREFIX + themeId, false);
    }

    public static void markWarnedScript(Context appContext, String themeId) {
        if (themeId == null || themeId.isEmpty()) {
            return;
        }
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_SCRIPT_WARNED_PREFIX + themeId, true).apply();
    }

    public static boolean isThemeSeeded(Context appContext, String themeId) {
        if (themeId == null || themeId.isEmpty()) {
            return false;
        }
        Set<String> stored = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getStringSet(KEY_SEEDED_THEMES, null);
        return stored != null && stored.contains(themeId);
    }

    public static void markThemeSeeded(Context appContext, String themeId) {
        if (themeId == null || themeId.isEmpty()) {
            return;
        }
        Set<String> existing = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getStringSet(KEY_SEEDED_THEMES, null);
        Set<String> copy = existing != null ? new HashSet<>(existing) : new HashSet<String>();
        copy.add(themeId);
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putStringSet(KEY_SEEDED_THEMES, copy).apply();
    }
}
