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

        saveDir = resolveSaveDir(this);
        // The engine is started by MainActivity (and stopped when the app is closed),
        // never just because the process was created.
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

    /** Public Download/LocalSend (what users expect), if we can write there. */
    public static File publicSaveDir() {
        return new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), "LocalSend");
    }

    /** App-private folder used only when the public one isn't writable. */
    public static File privateSaveDir(android.content.Context c) {
        File base = c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (base == null) base = c.getFilesDir();
        return new File(base, "LocalSend");
    }

    /**
     * Picks Download/LocalSend when writable: always on Android 11+ (scoped storage lets
     * apps create files in Download/ by path), on 6-10 once WRITE_EXTERNAL_STORAGE is
     * granted (10 also needs requestLegacyExternalStorage), and on 4.x/5.x by default.
     */
    static File resolveSaveDir(android.content.Context c) {
        File pub = publicSaveDir();
        if (Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState())) {
            try {
                pub.mkdirs();
                File probe = new File(pub, ".localsend-write-test-" + android.os.Process.myPid());
                java.io.FileOutputStream fo = new java.io.FileOutputStream(probe);
                fo.close();
                probe.delete();
                return pub;
            } catch (Exception e) {
                Log.w(TAG, "public Download/LocalSend not writable: " + e.getMessage());
            }
        }
        File priv = privateSaveDir(c);
        priv.mkdirs();
        return priv;
    }

    public static boolean isUsingPublicSaveDir() {
        return saveDir != null && saveDir.equals(publicSaveDir());
    }

    /** Re-evaluates the save folder, e.g. after the storage permission was granted. */
    public static void refreshSaveDir() {
        setSaveDir(resolveSaveDir(app));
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
    /** False once the user closed the app: a start still in flight must shut itself down. */
    private static volatile boolean wanted;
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
        wanted = true;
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
                        if (wanted) {
                            engine = e;
                        } else {
                            e.stop(); // app was closed while we were starting
                        }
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

    /**
     * Fully shuts down: stops the engine (closing the HTTPS + multicast sockets so the
     * ports are free again) and the foreground service. Called when the app is closed.
     */
    public static synchronized void shutdown() {
        wanted = false;
        stopEngine();
        try {
            app.stopService(new android.content.Intent(app, LocalSendService.class));
        } catch (Exception e) {
            Log.w(TAG, "stopService", e);
        }
        fireStateChanged();
    }

    public static synchronized void stopEngine() {
        if (engine != null) {
            engine.stop();
            engine = null;
        }
    }
}
