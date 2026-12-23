package com.localsend.nativeclient;

import android.app.Application;
import android.content.SharedPreferences;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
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

    /** Notified on the main thread whenever the engine finished starting (or failed). */
    public interface EngineStateListener {
        void onEngineStateChanged();
    }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final List<EngineStateListener> stateListeners = new ArrayList<>();
    private static volatile boolean starting;
    private static volatile String lastError;

    public static boolean isStarting() {
        return starting;
    }

    public static String getLastError() {
        return lastError;
    }

    public static void addEngineStateListener(EngineStateListener l) {
        if (!stateListeners.contains(l)) stateListeners.add(l);
    }

    public static void removeEngineStateListener(EngineStateListener l) {
        stateListeners.remove(l);
    }

    private static void fireStateChanged() {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (EngineStateListener l : new ArrayList<>(stateListeners)) {
                    l.onEngineStateChanged();
                }
            }
        });
    }

    /**
     * Create + start the engine if it is not already running. Asynchronous: the first
     * start generates an RSA key, which can take seconds on old devices and must not
     * block the UI thread. Listeners are notified when done.
     */
    public static synchronized void ensureEngine() {
        if ((engine != null && engine.isRunning()) || starting) return;
        starting = true;
        lastError = null;
        fireStateChanged();
        new Thread(new Runnable() {
            @Override
            public void run() {
                Engine e = new Engine(app);
                try {
                    e.setAlias(alias);
                    e.setSaveDir(saveDir);
                    e.setAutoAccept(autoAccept);
                    e.start();
                    synchronized (LocalSendApp.class) {
                        engine = e;
                    }
                } catch (Throwable t) {
                    Log.e(TAG, "engine start failed", t);
                    Throwable root = t;
                    while (root.getCause() != null && root.getCause() != root) root = root.getCause();
                    lastError = root.getClass().getSimpleName() + ": " + root.getMessage();
                } finally {
                    starting = false;
                    fireStateChanged();
                }
            }
        }, "localsend-start").start();
    }

    public static synchronized void stopEngine() {
        if (engine != null) {
            engine.stop();
            engine = null;
        }
    }
}
