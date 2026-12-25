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

    /** One file we intend to send (a real file, a content URI, or an installed app's APKs). */
    public static class OutboxItem {
        public static final int TYPE_FILE = 0;
        public static final int TYPE_APP = 1;
        /** A content:// (or file://) URI from the picker / share sheet; streamed, never copied. */
        public static final int TYPE_URI = 2;
        /** A text message: sent like the official app (one text/plain file with preview). */
        public static final int TYPE_TEXT = 3;
        /** A whole folder: {@code path} (java.io.File) or {@code uri} (SAF tree, API 21+). */
        public static final int TYPE_FOLDER = 4;
        public int type;
        public String text;        // TYPE_TEXT
        public String path;        // TYPE_FILE
        public String packageName; // TYPE_APP
        public String label;       // display label (TYPE_URI: file name)
        public String uri;         // TYPE_URI
        public long size = -1;     // TYPE_URI: OpenableColumns.SIZE, -1 if unknown
        public String mime;        // TYPE_URI: from ContentResolver, may be null

        public OutboxItem(int type, String path, String packageName, String label) {
            this.type = type;
            this.path = path;
            this.packageName = packageName;
            this.label = label;
        }

        public static OutboxItem forUri(String uri, String name, long size, String mime) {
            OutboxItem o = new OutboxItem(TYPE_URI, null, null, name);
            o.uri = uri;
            o.size = size;
            o.mime = mime;
            return o;
        }

        public static OutboxItem forText(String text) {
            OutboxItem o = new OutboxItem(TYPE_TEXT, null, null, "Text");
            o.text = text;
            o.mime = "text/plain";
            return o;
        }

        public static OutboxItem forFolder(File dir) {
            return new OutboxItem(TYPE_FOLDER, dir.getAbsolutePath(), null, dir.getName());
        }

        public static OutboxItem forFolderTree(String treeUri, String name) {
            OutboxItem o = new OutboxItem(TYPE_FOLDER, null, null, name);
            o.uri = treeUri;
            return o;
        }

        /** Identity used to de-duplicate the selection. */
        public String key() {
            switch (type) {
                case TYPE_APP: return "app:" + packageName;
                case TYPE_URI: return "uri:" + uri;
                case TYPE_TEXT: return "text:" + System.identityHashCode(this);
                case TYPE_FOLDER: return "dir:" + (uri != null ? uri : path);
                default: return "file:" + path;
            }
        }

        public String displayName() {
            if (type == TYPE_APP) return label;
            if (type == TYPE_URI || type == TYPE_FOLDER) return label;
            if (type == TYPE_TEXT) return text;
            File f = new File(path);
            return f.getName();
        }
    }

    /** A concrete file to upload (after expanding an OutboxItem). */
    public static class FileSpec {
        public File file;      // local file / APK, or null
        public String uri;     // content:// source when file == null
        public String name;
        public long size;
        public String mime;
        public long modified;  // epoch ms, 0 if unknown
        public byte[] data;    // in-memory content (text messages)
        public String preview; // spec "preview": the text of a text message

        public FileSpec(File file, String name, long size, String mime) {
            this.file = file;
            this.name = name;
            this.size = size;
            this.mime = mime;
            this.modified = file != null ? file.lastModified() : 0;
        }
    }

    /** Snapshot of a running send or receive, for progress bars. */
    public static class Progress {
        public boolean sending;
        public String peer;
        public String currentFile;
        public long bytesDone;
        public long bytesTotal;
        public long bytesPerSecond;
        public int filesDone;
        public int filesTotal;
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
        public File file;      // when saved by path
        public String uri;     // when saved through the Storage Access Framework
        public String mime;
    }

    /** A completed (or in-progress) incoming transfer. */
    public static class ReceivedTransfer {
        public String sessionId;
        public String senderName;
        public String senderIp;
        public String senderFingerprint;
        public String senderDeviceType;
        public String senderDeviceModel;
        public int senderPort;
        public String senderProtocol;
        /** Non-null for a text message (official "preview" of a single text/plain file). */
        public String text;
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
        public String senderFingerprint;
        public long totalSize;
        public org.json.JSONObject files;
        public final CountDownLatch latch = new CountDownLatch(1);
        public final AtomicBoolean decided = new AtomicBoolean(false);
        public volatile boolean accepted;
    }

    private Models() {}
}
