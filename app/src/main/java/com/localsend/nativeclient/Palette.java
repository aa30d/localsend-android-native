package com.localsend.nativeclient;

import android.annotation.TargetApi;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Build;

/**
 * Material 3 colour roles. Default: the official LocalSend scheme (seed Colors.teal);
 * on Android 12+ optionally the device's dynamic ("Material You") colours. Light or dark.
 */
public final class Palette {

    public static final int MODE_SYSTEM = 0;
    public static final int MODE_LIGHT = 1;
    public static final int MODE_DARK = 2;

    public final boolean dark;
    public final boolean dynamic;
    public int primary, onPrimary, primaryContainer, onPrimaryContainer;
    public int secondaryContainer, onSecondaryContainer;
    public int tertiaryContainer, onTertiaryContainer;
    public int bg, surfaceContainer, surfaceContainerHigh;
    public int onSurface, onSurfaceVariant, outline, outlineVariant;
    public int error, success;

    private static Palette cached;
    private static String cachedKey;

    public static boolean dynamicSupported() {
        return Build.VERSION.SDK_INT >= 31;
    }

    public static boolean isDark(Context c) {
        int mode = LocalSendApp.getThemeMode();
        if (mode == MODE_DARK) return true;
        if (mode == MODE_LIGHT) return false;
        int night = c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return night == Configuration.UI_MODE_NIGHT_YES;
    }

    public static synchronized Palette get(Context c) {
        boolean dark = isDark(c);
        boolean dyn = dynamicSupported() && LocalSendApp.getDynamicColor();
        String key = dark + "/" + dyn;
        if (cached == null || !key.equals(cachedKey)) {
            cached = new Palette(c.getApplicationContext(), dark, dyn);
            cachedKey = key;
        }
        return cached;
    }

    /** Dynamic colours change with the wallpaper: drop the cache when the activity restarts. */
    public static synchronized void invalidate() {
        cached = null;
    }

    private Palette(Context c, boolean dark, boolean dynamic) {
        this.dark = dark;
        this.dynamic = dynamic;
        if (dark) {
            primary = 0xFF82D5C8; onPrimary = 0xFF003731;
            primaryContainer = 0xFF005048; onPrimaryContainer = 0xFF9EF2E4;
            secondaryContainer = 0xFF324B47; onSecondaryContainer = 0xFFCCE8E2;
            tertiaryContainer = 0xFF2B4B66; onTertiaryContainer = 0xFFCDE5FF;
            bg = 0xFF0E1513; surfaceContainer = 0xFF1A2120; surfaceContainerHigh = 0xFF252B2A;
            onSurface = 0xFFDDE4E1; onSurfaceVariant = 0xFFBEC9C6;
            outline = 0xFF899390; outlineVariant = 0xFF3F4947;
            error = 0xFFFFB4AB; success = 0xFF8BD88F;
        } else {
            primary = 0xFF006A60; onPrimary = 0xFFFFFFFF;
            primaryContainer = 0xFF9EF2E4; onPrimaryContainer = 0xFF00201C;
            secondaryContainer = 0xFFCCE8E2; onSecondaryContainer = 0xFF051F1C;
            tertiaryContainer = 0xFFD1E4FF; onTertiaryContainer = 0xFF001D36;
            bg = 0xFFF4FBF8; surfaceContainer = 0xFFE9EFEC; surfaceContainerHigh = 0xFFE3EAE7;
            onSurface = 0xFF161D1B; onSurfaceVariant = 0xFF3F4947;
            outline = 0xFF6F7977; outlineVariant = 0xFFBEC9C6;
            error = 0xFFBA1A1A; success = 0xFF2E7D32;
        }
        if (dynamic && Build.VERSION.SDK_INT >= 31) applyDynamic(c);
    }

    @TargetApi(31)
    private void applyDynamic(Context c) {
        try {
            if (dark) {
                primary = col(c, android.R.color.system_accent1_200);
                onPrimary = col(c, android.R.color.system_accent1_800);
                primaryContainer = col(c, android.R.color.system_accent1_700);
                onPrimaryContainer = col(c, android.R.color.system_accent1_100);
                secondaryContainer = col(c, android.R.color.system_accent2_700);
                onSecondaryContainer = col(c, android.R.color.system_accent2_100);
                tertiaryContainer = col(c, android.R.color.system_accent3_700);
                onTertiaryContainer = col(c, android.R.color.system_accent3_100);
                bg = col(c, android.R.color.system_neutral1_900);
                surfaceContainer = col(c, android.R.color.system_neutral1_800);
                surfaceContainerHigh = col(c, android.R.color.system_neutral2_800);
                onSurface = col(c, android.R.color.system_neutral1_100);
                onSurfaceVariant = col(c, android.R.color.system_neutral2_200);
                outline = col(c, android.R.color.system_neutral2_400);
                outlineVariant = col(c, android.R.color.system_neutral2_700);
            } else {
                primary = col(c, android.R.color.system_accent1_600);
                onPrimary = col(c, android.R.color.system_accent1_0);
                primaryContainer = col(c, android.R.color.system_accent1_100);
                onPrimaryContainer = col(c, android.R.color.system_accent1_900);
                secondaryContainer = col(c, android.R.color.system_accent2_100);
                onSecondaryContainer = col(c, android.R.color.system_accent2_900);
                tertiaryContainer = col(c, android.R.color.system_accent3_100);
                onTertiaryContainer = col(c, android.R.color.system_accent3_900);
                bg = col(c, android.R.color.system_neutral1_10);
                surfaceContainer = col(c, android.R.color.system_neutral1_50);
                surfaceContainerHigh = col(c, android.R.color.system_neutral2_100);
                onSurface = col(c, android.R.color.system_neutral1_900);
                onSurfaceVariant = col(c, android.R.color.system_neutral2_700);
                outline = col(c, android.R.color.system_neutral2_500);
                outlineVariant = col(c, android.R.color.system_neutral2_200);
            }
        } catch (Exception ignored) {
            // keep the LocalSend scheme
        }
    }

    @TargetApi(23)
    private static int col(Context c, int id) {
        return c.getColor(id);
    }

    /** {@code color} with the given alpha (0-255). */
    public static int alpha(int color, int a) {
        return (color & 0x00FFFFFF) | (a << 24);
    }

    /** Mixes {@code fg} over {@code bg} with ratio 0..1 (for pressed states without ripples). */
    public static int blend(int bg, int fg, float ratio) {
        float inv = 1f - ratio;
        int r = (int) (((bg >> 16) & 0xFF) * inv + ((fg >> 16) & 0xFF) * ratio);
        int g = (int) (((bg >> 8) & 0xFF) * inv + ((fg >> 8) & 0xFF) * ratio);
        int b = (int) ((bg & 0xFF) * inv + (fg & 0xFF) * ratio);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }
}
