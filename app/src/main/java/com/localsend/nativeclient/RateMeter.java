package com.localsend.nativeclient;

import android.os.SystemClock;

/**
 * Thread-safe byte counter with a smoothed transfer speed and a built-in throttle so the
 * UI is updated at most a few times per second. Used for both sending and receiving
 * (receives may run several uploads in parallel, hence the synchronization).
 */
final class RateMeter {
    private static final long EMIT_INTERVAL_MS = 300;
    private static final long SAMPLE_MS = 500;

    private final boolean sending;
    private final String peer;
    private final long bytesTotal;
    private final int filesTotal;

    private long bytesDone;
    private int filesDone;
    private String currentFile;

    private long sampleStart;
    private long sampleBytes;
    private double speed; // bytes/s, exponentially smoothed
    private long lastEmit;
    private final long started;

    RateMeter(boolean sending, String peer, long bytesTotal, int filesTotal) {
        this.sending = sending;
        this.peer = peer;
        this.bytesTotal = bytesTotal;
        this.filesTotal = filesTotal;
        long now = SystemClock.elapsedRealtime();
        this.started = now;
        this.sampleStart = now;
    }

    synchronized void setCurrentFile(String name) {
        currentFile = name;
    }

    synchronized void fileDone() {
        filesDone++;
    }

    /** Adds bytes; returns true when the caller should publish a UI update. */
    synchronized boolean add(long n) {
        bytesDone += n;
        sampleBytes += n;
        long now = SystemClock.elapsedRealtime();
        long dt = now - sampleStart;
        if (dt >= SAMPLE_MS) {
            double inst = sampleBytes * 1000.0 / dt;
            speed = speed <= 0 ? inst : speed * 0.6 + inst * 0.4;
            sampleStart = now;
            sampleBytes = 0;
        }
        if (now - lastEmit >= EMIT_INTERVAL_MS) {
            lastEmit = now;
            return true;
        }
        return false;
    }

    synchronized Models.Progress snapshot() {
        Models.Progress p = new Models.Progress();
        p.sending = sending;
        p.peer = peer;
        p.currentFile = currentFile;
        p.bytesDone = bytesDone;
        p.bytesTotal = bytesTotal;
        p.filesDone = filesDone;
        p.filesTotal = filesTotal;
        long s = (long) speed;
        if (s <= 0) {
            long el = SystemClock.elapsedRealtime() - started;
            if (el > 0) s = bytesDone * 1000L / el;
        }
        p.bytesPerSecond = s;
        return p;
    }

    /** Average speed over the whole transfer, bytes/s. */
    synchronized long averageSpeed() {
        long el = SystemClock.elapsedRealtime() - started;
        return el > 0 ? bytesDone * 1000L / el : 0;
    }

    /** "12.3 MB" style formatting shared by the UI. */
    static String formatBytes(long b) {
        if (b < 0) return "?";
        if (b < 1024) return b + " B";
        double v = b / 1024.0;
        if (v < 1024) return String.format(java.util.Locale.US, "%.1f KB", v);
        v /= 1024.0;
        if (v < 1024) return String.format(java.util.Locale.US, "%.1f MB", v);
        v /= 1024.0;
        return String.format(java.util.Locale.US, "%.2f GB", v);
    }

    static String describe(Models.Progress p) {
        StringBuilder sb = new StringBuilder();
        sb.append(formatBytes(p.bytesDone)).append(" / ").append(formatBytes(p.bytesTotal));
        sb.append("  •  ").append(formatBytes(p.bytesPerSecond)).append("/s");
        if (p.filesTotal > 1) {
            sb.append("  •  ").append(Math.min(p.filesDone + 1, p.filesTotal)).append('/').append(p.filesTotal);
        }
        if (p.bytesPerSecond > 0 && p.bytesTotal > p.bytesDone) {
            long secs = (p.bytesTotal - p.bytesDone) / p.bytesPerSecond;
            sb.append("  •  ");
            if (secs >= 3600) sb.append(secs / 3600).append("h ");
            if (secs >= 60) sb.append((secs / 60) % 60).append("m ");
            sb.append(secs % 60).append("s left");
        }
        return sb.toString();
    }

    static int percent(Models.Progress p) {
        if (p.bytesTotal <= 0) return 0;
        return (int) Math.min(1000, p.bytesDone * 1000L / p.bytesTotal);
    }
}
