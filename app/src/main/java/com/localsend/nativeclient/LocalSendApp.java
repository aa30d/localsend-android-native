package com.localsend.nativeclient;

import android.app.Application;
import android.content.SharedPreferences;
import android.os.Environment;
import android.util.Log;

import java.io.File;
import java.util.Random;

/** Holds global configuration and owns the singleton {@link Engine}. */
public final class LocalSendApp extends Application {

    private static final String TAG = "LocalSendApp";
    private static final String PREFS = "localsend";

    private static LocalSendApp app;

    private static String alias;
    private static File saveDir;
    private static Engine engine;
    private static boolean autoAccept = true;

    @Override
    public void onCreate() {
        super.onCreate();
        app = this;

        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        alias = sp.getString("alias", null);
        if (alias == null || alias.trim().isEmpty()) {
            alias = "Android-" + (1000 + new Random().nextInt(9000));
        }
        autoAccept = sp.getBoolean("autoAccept", true);

        File base = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (base == null) base = getFilesDir();
        saveDir = new File(base, "LocalSend");
        saveDir.mkdirs();

        ensureEngine();
    }

    public static String getAlias() {
        return alias;
    }

    public static void setAlias(String a) {
        alias = (a == null || a.trim().isEmpty()) ? "Android" : a.trim();
        app.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("alias", alias).apply();
        if (engine != null) engine.setAlias(alias);
    }

    public static boolean getAutoAccept() {
        return autoAccept;
    }

    public static void setAutoAccept(boolean v) {
        autoAccept = v;
        app.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("autoAccept", v).apply();
        if (engine != null) engine.setAutoAccept(v);
    }

    public static File getSaveDir() {
        return saveDir;
    }

    public static void setSaveDir(File f) {
        saveDir = f;
        if (f != null) f.mkdirs();
        if (engine != null) engine.setSaveDir(f);
    }

    public static Engine getEngine() {
        return engine;
    }

    /** Create + start the engine if it is not already running. */
    public static synchronized void ensureEngine() {
        if (engine != null && engine.isRunning()) return;
        try {
            engine = new Engine(app);
            engine.setAlias(alias);
            engine.setSaveDir(saveDir);
            engine.setAutoAccept(autoAccept);
            engine.start();
        } catch (Exception e) {
            Log.e(TAG, "engine start failed", e);
            engine = null;
        }
    }

    public static synchronized void stopEngine() {
        if (engine != null) {
            engine.stop();
            engine = null;
        }
    }
}
