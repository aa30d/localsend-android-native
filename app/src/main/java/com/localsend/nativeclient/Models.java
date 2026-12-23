package com.localsend.nativeclient;

import android.graphics.drawable.Drawable;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

/** Plain data holders shared between the engine and the UI. */
public final class Models {

    /** A device discovered on the network. */
    public static class DiscoveredDevice {
        public String fingerprint;
        public String ip;
        public int port;
        public String alias;
        public String deviceType;
        public String deviceModel;
        public String version;
        public String protocol;
        public long lastSeen;
    }

    /** One file we intend to send (either a real file or an installed app's APKs). */
    public static class OutboxItem {
        public static final int TYPE_FILE = 0;
        public static final int TYPE_APP = 1;
        public int type;
        public String path;        // TYPE_FILE
        public String packageName; // TYPE_APP
        public String label;       // display label

        public OutboxItem(int type, String path, String packageName, String label) {
            this.type = type;
            this.path = path;
            this.packageName = packageName;
            this.label = label;
        }

        public String displayName() {
            if (type == TYPE_APP) return "App: " + label;
            File f = new File(path);
            return f.getName();
        }
    }

    /** A concrete file to upload (after expanding an OutboxItem). */
    public static class FileSpec {
        public File file;
        public String name;
        public long size;
        public String mime;

        public FileSpec(File file, String name, long size, String mime) {
            this.file = file;
            this.name = name;
            this.size = size;
            this.mime = mime;
        }
    }

    /** An installed application shown in the Apps tab. */
    public static class AppEntry {
        public String label;
        public String packageName;
        public Drawable icon;
        public long size;
        public boolean split;
        public boolean system;
    }

    /** A single received file. */
    public static class ReceivedFile {
        public String name;
        public long size;
        public File file;
    }

    /** A completed (or in-progress) incoming transfer. */
    public static class ReceivedTransfer {
        public String sessionId;
        public String senderName;
        public String senderIp;
        public long totalSize;
        public int fileCount;
        public java.util.List<ReceivedFile> files = new java.util.ArrayList<>();
        public boolean complete;
        public long time;
    }

    /** An incoming request awaiting the user's decision (when auto-accept is off). */
    public static class PendingRequest {
        public String id;
        public String senderName;
        public String senderIp;
        public org.json.JSONObject files;
        public final CountDownLatch latch = new CountDownLatch(1);
        public final AtomicBoolean decided = new AtomicBoolean(false);
        public volatile boolean accepted;
    }

    private Models() {}
}
