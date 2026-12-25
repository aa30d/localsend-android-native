package com.localsend.nativeclient;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

/** Keeps the LocalSend engine alive with a persistent foreground notification. */
public final class LocalSendService extends Service implements LocalSendApp.EngineStateListener {

    private static final String CHANNEL_ID = "localsend";
    private static final int NOTIF_ID = 1;

    @Override
    public void onCreate() {
        super.onCreate();
        LocalSendApp.addEngineStateListener(this);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "LocalSend", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription(L.s(R.string.service_description));
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        LocalSendApp.ensureEngine();
        updateNotification();
        // Don't resurrect the server after the app was closed / the process killed.
        return START_NOT_STICKY;
    }

    private void updateNotification() {
        try {
            Intent launch = new Intent(this, MainActivity.class);
            launch.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int flags = (Build.VERSION.SDK_INT >= 23)
                    ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                    : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent pi = PendingIntent.getActivity(this, 0, launch, flags);

            Engine engine = LocalSendApp.getEngine();
            String text = (engine != null && engine.isRunning())
                    ? L.s(R.string.listening_on_port, String.valueOf(engine.getListenPort()))
                : LocalSendApp.isStarting() ? L.s(R.string.starting) : L.s(R.string.not_running);

            Notification.Builder b = new Notification.Builder(this)
                    .setContentTitle("LocalSend Native")
                    .setContentText(text)
                    .setSmallIcon(R.drawable.ic_stat_notify)
                    .setContentIntent(pi);
            if (Build.VERSION.SDK_INT >= 26) {
                b.setChannelId(CHANNEL_ID);
            }
            startForeground(NOTIF_ID, buildCompat(b));
        } catch (Exception e) {
            Log.w("LocalSendService", "notification error", e);
        }
    }

    /** Notification.Builder#build() is API 16+; getNotification() works on API 11-15. */
    @SuppressWarnings("deprecation")
    private static Notification buildCompat(Notification.Builder b) {
        if (Build.VERSION.SDK_INT >= 16) {
            return b.build();
        }
        return b.getNotification();
    }

    @Override
    public void onEngineStateChanged() {
        updateNotification();
    }

    /** App swiped away from Recents: stop serving and free the ports. */
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        LocalSendApp.shutdown();
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        LocalSendApp.removeEngineStateListener(this);
        LocalSendApp.stopEngine();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
