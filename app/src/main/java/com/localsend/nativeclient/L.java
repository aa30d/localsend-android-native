package com.localsend.nativeclient;

import android.annotation.TargetApi;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.Build;
import android.view.View;

import java.util.Locale;

/**
 * App language (system default, or one chosen in Settings) and string lookup usable from
 * anywhere, including code without an Activity. Strings live in res/values{,-fa}/strings.xml.
 */
public final class L {

    /** Languages offered in Settings: code ("" = system default) and native name. */
    public static final String[] CODES = {"", "en", "fa"};
    public static final String[] NATIVE_NAMES = {null, "English", "فارسی"};

    private static Context app;
    private static Resources res;
    private static Locale systemLocale;

    private L() { }

    static void init(Context c) {
        app = c.getApplicationContext();
        systemLocale = currentLocale(Resources.getSystem().getConfiguration());
        refresh();
    }

    /** The system language changed while the app was running. */
    static void onSystemConfigurationChanged(Configuration c) {
        Locale l = currentLocale(Resources.getSystem().getConfiguration());
        if (l != null) systemLocale = l;
        refresh();
    }

    private static SharedPreferences prefs() {
        return app.getSharedPreferences("localsend", Context.MODE_PRIVATE);
    }

    /** "" (system default), "en" or "fa". */
    public static String lang() {
        return app == null ? "" : prefs().getString("lang", "");
    }

    public static void setLang(String code) {
        prefs().edit().putString("lang", code == null ? "" : code).apply();
        refresh();
    }

    /** The locale the UI uses right now. */
    public static Locale locale() {
        String l = lang();
        return l.isEmpty() ? (systemLocale != null ? systemLocale : Locale.getDefault()) : new Locale(l);
    }

    /** Changes whenever the effective language changes (screens recreate themselves). */
    public static String key() {
        return locale().toString();
    }

    /** Language code of the UI ("fa", "en", …). */
    public static String language() {
        return locale().getLanguage();
    }

    @SuppressWarnings("deprecation")
    private static Locale currentLocale(Configuration c) {
        if (Build.VERSION.SDK_INT >= 24) return c.getLocales().get(0);
        return c.locale;
    }

    @SuppressWarnings("deprecation")
    private static void refresh() {
        Locale loc = locale();
        Locale.setDefault(loc);
        if (Build.VERSION.SDK_INT >= 17) {
            res = configured(app, loc).getResources();
        } else {
            Resources r = app.getResources();
            Configuration c = new Configuration(r.getConfiguration());
            c.locale = loc;
            r.updateConfiguration(c, r.getDisplayMetrics());
            res = r;
        }
    }

    @TargetApi(17)
    private static Context configured(Context base, Locale loc) {
        Configuration c = new Configuration(base.getResources().getConfiguration());
        c.setLocale(loc);
        c.setLayoutDirection(loc);
        return base.createConfigurationContext(c);
    }

    /** For Activity.attachBaseContext: the activity's resources use the app language. */
    @SuppressWarnings("deprecation")
    static Context wrap(Context base) {
        if (app == null) return base;
        Locale loc = locale();
        if (Build.VERSION.SDK_INT >= 17) return configured(base, loc);
        Resources r = base.getResources();
        Configuration c = new Configuration(r.getConfiguration());
        c.locale = loc;
        r.updateConfiguration(c, r.getDisplayMetrics());
        return base;
    }

    public static String s(int id) {
        return res.getString(id);
    }

    public static String s(int id, Object... args) {
        return res.getString(id, args);
    }

    /** Plural-aware string; {@code n} is also the first format argument unless args are given. */
    public static String n(int id, int n, Object... args) {
        if (args.length == 0) return res.getQuantityString(id, n, n);
        return res.getQuantityString(id, n, args);
    }

    public static String[] array(int id) {
        return res.getStringArray(id);
    }

    /** True when the UI language is written right-to-left (Persian, Arabic, Hebrew…). */
    public static boolean rtl() {
        String l = language();
        return "fa".equals(l) || "ar".equals(l) || "he".equals(l) || "iw".equals(l) || "ur".equals(l);
    }

    /** Mirrors a window's views for right-to-left languages (Android 4.2+). */
    @TargetApi(17)
    public static void applyDirection(View root) {
        if (Build.VERSION.SDK_INT >= 17 && root != null) {
            root.setLayoutDirection(rtl() ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        }
    }
}
