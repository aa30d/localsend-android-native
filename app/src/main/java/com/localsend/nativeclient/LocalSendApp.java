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

/** Holds global configuration and owns the singleton {@link Engine}. */
public final class LocalSendApp extends Application {

    private static final String TAG = "LocalSendApp";
    private static final String PREFS = "localsend";

    private static LocalSendApp app;

    private static String alias;
    private static File saveDir;
    private static Engine engine;
    private static boolean autoAccept = true;
    private static boolean encryption = true;
    private static int themeMode;
    private static boolean dynamicColor = true;
    private static boolean groupByType = true;
    private static String saveTreeUri;
    private static String customSavePath;

    @Override
    public void onCreate() {
        super.onCreate();
        app = this;
        L.init(this);

        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        alias = sp.getString("alias", null);
        if (alias == null || alias.trim().isEmpty()) {
            // Same style as the official app ("Clever Mango"); kept until the user changes it.
            alias = AliasGenerator.generate();
            sp.edit().putString("alias", alias).apply();
        }
        autoAccept = sp.getBoolean("autoAccept", true);
        encryption = sp.getBoolean("encryption", true);
        themeMode = sp.getInt("themeMode", Palette.MODE_SYSTEM);
        dynamicColor = sp.getBoolean("dynamicColor", true);
        groupByType = sp.getBoolean("groupByType", true);
        saveTreeUri = sp.getString("saveTreeUri", null);
        customSavePath = sp.getString("customSavePath", null);
        Hub.init(this);

        saveDir = resolveSaveDir(this);
        // The engine is started by MainActivity (and stopped when the app is closed),
        // never just because the process was created.
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        L.onSystemConfigurationChanged(newConfig);
    }

    /** Application context (for helpers without an Activity). */
    static android.content.Context context() {
        return app;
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

    /** HTTPS (default) or plain HTTP, like the official app's "Encryption" setting. */
    public static boolean getEncryption() {
        return encryption;
    }

    /** Changes the setting and restarts the server so other devices see the new protocol. */
    public static void setEncryption(boolean v) {
        if (encryption == v) return;
        encryption = v;
        prefs().edit().putBoolean("encryption", v).apply();
        stopEngine();
        ensureEngine();
    }

    private static SharedPreferences prefs() {
        return app.getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    public static int getThemeMode() {
        return themeMode;
    }

    public static void setThemeMode(int m) {
        themeMode = m;
        prefs().edit().putInt("themeMode", m).apply();
    }

    public static boolean getDynamicColor() {
        return dynamicColor;
    }

    public static void setDynamicColor(boolean v) {
        dynamicColor = v;
        prefs().edit().putBoolean("dynamicColor", v).apply();
    }

    public static boolean getGroupByType() {
        return groupByType;
    }

    public static void setGroupByType(boolean v) {
        groupByType = v;
        prefs().edit().putBoolean("groupByType", v).apply();
        if (engine != null) engine.setGroupByType(v);
    }

    /** SAF folder chosen in Settings (Android 5.0+), or null. */
    public static String getSaveTreeUri() {
        return saveTreeUri;
    }

    public static void setSaveTreeUri(String uri) {
        saveTreeUri = uri;
        customSavePath = null;
        prefs().edit().putString("saveTreeUri", uri).remove("customSavePath").apply();
        if (engine != null) engine.setSaveTreeUri(uri);
        refreshSaveDir();
    }

    public static String getCustomSavePath() {
        return customSavePath;
    }

    /** A folder typed in by path; returns false (and changes nothing) if it isn't writable. */
    public static boolean setCustomSavePath(String path) {
        File dir = new File(path.trim());
        if (!probeWritable(dir)) return false;
        customSavePath = dir.getAbsolutePath();
        saveTreeUri = null;
        prefs().edit().putString("customSavePath", customSavePath).remove("saveTreeUri").apply();
        if (engine != null) engine.setSaveTreeUri(null);
        refreshSaveDir();
        return true;
    }

    /** Back to Download/LocalSend. */
    public static void resetSaveLocation() {
        customSavePath = null;
        saveTreeUri = null;
        prefs().edit().remove("customSavePath").remove("saveTreeUri").apply();
        if (engine != null) engine.setSaveTreeUri(null);
        refreshSaveDir();
    }

    /** Where received files go, for display. */
    public static String describeSaveLocation() {
        if (saveTreeUri != null && android.os.Build.VERSION.SDK_INT >= 21) {
            return SafStorage.describe(app, saveTreeUri);
        }
        return saveDir != null ? saveDir.getAbsolutePath() : "?";
    }

    private static boolean probeWritable(File dir) {
        try {
            dir.mkdirs();
            File probe = new File(dir, ".localsend-write-test-" + android.os.Process.myPid());
            java.io.FileOutputStream fo = new java.io.FileOutputStream(probe);
            fo.close();
            if (!probe.delete()) Log.w(TAG, "cannot delete " + probe);
            return true;
        } catch (Exception e) {
            Log.w(TAG, dir + " not writable: " + e.getMessage());
            return false;
        }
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
        if (customSavePath != null && probeWritable(new File(customSavePath))) return new File(customSavePath);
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
                Hub.get().engineChanged();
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
                    e.setSaveTreeUri(saveTreeUri);
                    e.setGroupByType(groupByType);
                    e.setListener(Hub.get());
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
