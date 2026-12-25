package com.localsend.nativeclient;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Helpers for sharing installed apps (base + split APKs) and installing them. */
public final class ApkUtils {

    public static final class ApkFile {
        public final String path;
        public final String splitName; // null for the base APK

        public ApkFile(String path, String splitName) {
            this.path = path;
            this.splitName = splitName;
        }
    }

    public interface InstallResult {
        void onResult(boolean success, String message);
    }

    private ApkUtils() { }

    /**
     * Installed apps we can share. User-installed apps are always listed; system apps
     * (including updated ones) only when {@code includeSystem} and only if launchable.
     */
    public static List<Models.AppEntry> getInstalledApps(Context context, boolean includeSystem) {
        List<Models.AppEntry> out = new ArrayList<>();
        PackageManager pm = context.getPackageManager();
        List<ApplicationInfo> apps = pm.getInstalledApplications(0);
        for (ApplicationInfo ai : apps) {
            boolean system = (ai.flags & (ApplicationInfo.FLAG_SYSTEM
                    | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
            if (system) {
                if (!includeSystem) continue;
                // System packages without a launcher entry are services/overlays, not apps.
                if (pm.getLaunchIntentForPackage(ai.packageName) == null) continue;
            }
            if (ai.sourceDir == null || !new File(ai.sourceDir).canRead()) continue;
            Models.AppEntry e = new Models.AppEntry();
            e.packageName = ai.packageName;
            e.label = pm.getApplicationLabel(ai).toString();
            e.icon = pm.getApplicationIcon(ai);
            e.split = Build.VERSION.SDK_INT >= 21
                    && ai.splitSourceDirs != null && ai.splitSourceDirs.length > 0;
            e.size = apkSize(context, ai);
            e.system = system;
            for (File f : obbFiles(ai.packageName)) {
                e.obbCount++;
                e.obbSize += f.length();
            }
            out.add(e);
        }
        Collections.sort(out, new Comparator<Models.AppEntry>() {
            @Override
            public int compare(Models.AppEntry a, Models.AppEntry b) {
                return a.label.compareToIgnoreCase(b.label);
            }
        });
        return out;
    }

    /** Android/obb/&lt;package&gt; on the primary shared storage. */
    public static File obbDir(String packageName) {
        return new File(android.os.Environment.getExternalStorageDirectory(), "Android/obb/" + packageName);
    }

    /**
     * Non-empty expansion files of an app (games keep their data there). Empty when the folder
     * is missing, empty, or not readable (Android 11+ needs all-files access for other apps).
     */
    public static List<File> obbFiles(String packageName) {
        List<File> out = new ArrayList<>();
        File[] list = obbDir(packageName).listFiles();
        if (list == null) return out;
        java.util.Arrays.sort(list);
        for (File f : list) {
            if (f.isFile() && f.length() > 0 && f.canRead()) out.add(f);
        }
        return out;
    }

    private static final java.util.regex.Pattern OBB_NAME =
            java.util.regex.Pattern.compile("^(?:main|patch)\\.\\d+\\.([A-Za-z][\\w]*(?:\\.[A-Za-z_][\\w]*)+)\\.obb$");

    /** Package of a standard expansion file name ("main.12.com.game.obb"), or null. */
    public static String obbPackage(String fileName) {
        if (fileName == null) return null;
        String n = fileName;
        int slash = n.lastIndexOf('/');
        if (slash >= 0) n = n.substring(slash + 1);
        java.util.regex.Matcher m = OBB_NAME.matcher(n);
        return m.matches() ? m.group(1) : null;
    }

    private static long apkSize(Context context, ApplicationInfo ai) {
        long total = new File(ai.sourceDir).length();
        if (Build.VERSION.SDK_INT >= 21 && ai.splitSourceDirs != null) {
            for (String s : ai.splitSourceDirs) total += new File(s).length();
        }
        return total;
    }

    /** Returns base APK + all split APKs for an installed package. */
    public static List<ApkFile> getAppApks(Context context, String packageName) {
        List<ApkFile> list = new ArrayList<>();
        try {
            PackageManager pm = context.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(packageName, 0);
            list.add(new ApkFile(ai.sourceDir, null));
            if (Build.VERSION.SDK_INT >= 21 && ai.splitSourceDirs != null) {
                for (String s : ai.splitSourceDirs) {
                    list.add(new ApkFile(s, new File(s).getName()));
                }
            }
        } catch (PackageManager.NameNotFoundException e) {
            Log.w("ApkUtils", "app not found: " + packageName);
        }
        return list;
    }

    /** True when the user has granted "install unknown apps" for this app (API 26+). */
    public static boolean canInstallPackages(Context context) {
        if (Build.VERSION.SDK_INT >= 26) {
            return context.getPackageManager().canRequestPackageInstalls();
        }
        return true;
    }

    /** Open the system settings page to enable installs for this app (API 26+). */
    public static void openInstallSettings(Context context) {
        if (Build.VERSION.SDK_INT >= 26) {
            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + context.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(i);
        }
    }

    /** One APK to write into an install session. */
    private interface Source {
        long length();

        InputStream open() throws java.io.IOException;
    }

    /** Installs APKs saved through the Storage Access Framework (Android 5.0+ only). */
    public static void installUris(final Context context, final List<Uri> uris, final InstallResult cb) {
        if (Build.VERSION.SDK_INT < 21) {
            if (cb != null) cb.onResult(false, L.s(R.string.needs_android_5));
            return;
        }
        List<Source> sources = new ArrayList<>();
        for (final Uri u : uris) {
            sources.add(new Source() {
                @Override
                public long length() {
                    long n = SafStorage.size(context, u.toString());
                    return n > 0 ? n : -1;
                }

                @Override
                public InputStream open() throws java.io.IOException {
                    InputStream in = context.getContentResolver().openInputStream(u);
                    if (in == null) throw new java.io.IOException("Cannot open " + u);
                    return in;
                }
            });
        }
        installSession(context, sources, cb);
    }

    /**
     * Install one or more APK files. When more than one is supplied (a split set),
     * they are committed together via the PackageInstaller session API so the system
     * can install the split app. On API < 21 only a single (base) APK is supported.
     */
    public static void installSplit(final Context context, final List<File> apks, final InstallResult cb) {
        if (apks == null || apks.isEmpty()) {
            if (cb != null) cb.onResult(false, L.s(R.string.no_apks));
            return;
        }

        if (!canInstallPackages(context)) {
            if (cb != null) cb.onResult(false, L.s(R.string.install_perm_missing));
            return;
        }

        if (Build.VERSION.SDK_INT >= 21) {
            List<Source> sources = new ArrayList<>();
            for (final File f : apks) {
                sources.add(new Source() {
                    @Override
                    public long length() {
                        return f.length();
                    }

                    @Override
                    public InputStream open() throws java.io.IOException {
                        return new FileInputStream(f);
                    }
                });
            }
            installSession(context, sources, cb);
        } else {
            // API < 21: only single (base) APK, via the classic installer intent.
            if (apks.size() > 1) {
                if (cb != null) cb.onResult(false, L.s(R.string.split_needs_5));
                return;
            }
            try {
                Intent i = new Intent(Intent.ACTION_INSTALL_PACKAGE);
                i.setData(Uri.fromFile(apks.get(0)));
                i.putExtra(Intent.EXTRA_RETURN_RESULT, true);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(i);
                if (cb != null) cb.onResult(true, L.s(R.string.install_started));
            } catch (Exception e) {
                if (cb != null) cb.onResult(false, e.getMessage());
            }
        }
    }

    /** PackageInstaller session: all APKs (base + splits) are committed together. */
    @android.annotation.TargetApi(21)
    private static void installSession(final Context context, final List<Source> apks, final InstallResult cb) {
        if (!canInstallPackages(context)) {
            if (cb != null) cb.onResult(false, L.s(R.string.install_perm_missing));
            return;
        }
        {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        PackageManager pm = context.getPackageManager();
                        PackageInstaller installer = pm.getPackageInstaller();
                        int mode = (Build.VERSION.SDK_INT >= 24)
                                ? PackageInstaller.SessionParams.MODE_FULL_INSTALL : 0;
                        PackageInstaller.SessionParams params =
                                new PackageInstaller.SessionParams(mode);
                        int sessionId = installer.createSession(params);
                        PackageInstaller.Session session = installer.openSession(sessionId);

                        int idx = 0;
                        for (Source apk : apks) {
                            String name = (idx == 0) ? "base.apk" : ("split_" + idx + ".apk");
                            OutputStream os = session.openWrite(name, 0, apk.length());
                            InputStream is = apk.open();
                            byte[] buf = new byte[64 * 1024];
                            int n;
                            while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
                            is.close();
                            session.fsync(os);
                            os.close();
                            idx++;
                        }

                        String action = "com.localsend.nativeclient.INSTALL_RESULT_" + System.currentTimeMillis();
                        android.content.BroadcastReceiver rcv = new android.content.BroadcastReceiver() {
                            @Override
                            public void onReceive(Context c, Intent i) {
                                int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS,
                                        PackageInstaller.STATUS_FAILURE);
                                String msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                                    // The system wants the user to confirm: show its dialog,
                                    // the final result arrives as another broadcast.
                                    Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                                    if (confirm != null) {
                                        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                        try {
                                            context.startActivity(confirm);
                                            return;
                                        } catch (Exception e) {
                                            msg = L.s(R.string.cannot_show_install) + ": " + e.getMessage();
                                        }
                                    }
                                }
                                if (cb != null) {
                                    cb.onResult(status == PackageInstaller.STATUS_SUCCESS,
                                            msg == null ? "" : msg);
                                }
                                try { context.unregisterReceiver(this); } catch (Exception ignored) { }
                            }
                        };
                        context.registerReceiver(rcv, new IntentFilter(action));

                        Intent intent = new Intent(action);
                        intent.setPackage(context.getPackageName());
                        int flags = PendingIntentFlag();
                        android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(
                                context, 0, intent, flags);
                        session.commit(pi.getIntentSender());
                        session.close();
                    } catch (SecurityException e) {
                        Log.w("ApkUtils", "install denied", e);
                        if (cb != null) cb.onResult(false, L.s(R.string.permission_denied) + ": " + e.getMessage());
                    } catch (Exception e) {
                        Log.w("ApkUtils", "install failed", e);
                        if (cb != null) cb.onResult(false, e.getMessage());
                    }
                }
            }, "localsend-install").start();
        }
    }

    private static int PendingIntentFlag() {
        // Must be mutable: the installer fills in EXTRA_STATUS / EXTRA_INTENT.
        if (Build.VERSION.SDK_INT >= 31) {
            return android.app.PendingIntent.FLAG_UPDATE_CURRENT
                    | android.app.PendingIntent.FLAG_MUTABLE;
        }
        return android.app.PendingIntent.FLAG_UPDATE_CURRENT;
    }

    /** Collect all .apk files inside a received transfer folder. */
    public static List<File> apkFilesIn(File dir) {
        List<File> out = new ArrayList<>();
        File[] files = dir.listFiles();
        if (files == null) return out;
        for (File f : files) {
            if (f.isFile() && f.getName().toLowerCase(java.util.Locale.US).endsWith(".apk")) out.add(f);
        }
        return out;
    }
}
