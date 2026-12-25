package com.localsend.nativeclient;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Chat history: one conversation per peer (by fingerprint), saved as JSON in the app folder. */
public final class MessageStore {

    public static final int ST_ACTIVE = 0;
    public static final int ST_DONE = 1;
    public static final int ST_FAILED = 2;
    public static final int ST_DECLINED = 3;
    public static final int ST_CANCELLED = 4;
    public static final int ST_WAITING = 5; // waiting for the receiver to accept

    private static final String TAG = "MessageStore";
    private static final int MAX_MESSAGES = 400;

    public static final class FileRef {
        public String name;
        public long size;
        public String mime;
        public String path; // saved file, or null
        public String uri;  // SAF document, or null
        public int kind;

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("name", name);
            o.put("size", size);
            if (mime != null) o.put("mime", mime);
            if (path != null) o.put("path", path);
            if (uri != null) o.put("uri", uri);
            o.put("kind", kind);
            return o;
        }

        static FileRef fromJson(JSONObject o) {
            FileRef f = new FileRef();
            f.name = o.optString("name", "file");
            f.size = o.optLong("size", 0);
            f.mime = o.has("mime") ? o.optString("mime") : null;
            f.path = o.has("path") ? o.optString("path") : null;
            f.uri = o.has("uri") ? o.optString("uri") : null;
            f.kind = o.optInt("kind", FileKinds.of(f.name, f.mime));
            return f;
        }

        public boolean isSaved() {
            return path != null || uri != null;
        }
    }

    public static final class Message {
        public String id;
        public boolean outgoing;
        public long time;
        public String text;                  // text message, or null
        public List<FileRef> files = new ArrayList<>();
        public int fileCount;                // announced number of files (incoming)
        public long totalSize;
        public int status = ST_DONE;
        public String error;
        // live progress (not persisted)
        public long bytesDone;
        public long bytesPerSecond;
        public String currentFile;
        public transient volatile boolean cancelRequested;

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("out", outgoing);
            o.put("time", time);
            if (text != null) o.put("text", text);
            JSONArray a = new JSONArray();
            for (FileRef f : files) a.put(f.toJson());
            o.put("files", a);
            o.put("count", fileCount);
            o.put("total", totalSize);
            // Anything still running when the app died did not finish.
            o.put("status", status == ST_ACTIVE || status == ST_WAITING ? ST_FAILED : status);
            if (error != null) o.put("error", error);
            else if (status == ST_ACTIVE || status == ST_WAITING) o.put("error", "Interrupted");
            return o;
        }

        static Message fromJson(JSONObject o) {
            Message m = new Message();
            m.id = o.optString("id");
            m.outgoing = o.optBoolean("out");
            m.time = o.optLong("time");
            m.text = o.has("text") ? o.optString("text") : null;
            JSONArray a = o.optJSONArray("files");
            if (a != null) {
                for (int i = 0; i < a.length(); i++) {
                    JSONObject f = a.optJSONObject(i);
                    if (f != null) m.files.add(FileRef.fromJson(f));
                }
            }
            m.fileCount = o.optInt("count", m.files.size());
            m.totalSize = o.optLong("total");
            m.status = o.optInt("status", ST_DONE);
            m.error = o.has("error") ? o.optString("error") : null;
            return m;
        }
    }

    public static final class Conversation {
        public String key;       // peer fingerprint (or "ip:<address>")
        public String alias;
        public String deviceType;
        public String deviceModel;
        public String ip;
        public int port;
        public String protocol;
        public int unread;
        public final List<Message> messages = new ArrayList<>();

        public long lastTime() {
            return messages.isEmpty() ? 0 : messages.get(messages.size() - 1).time;
        }

        public Message last() {
            return messages.isEmpty() ? null : messages.get(messages.size() - 1);
        }

        /** Best known address of the peer, for sending when discovery hasn't seen it yet. */
        public Models.DiscoveredDevice asDevice() {
            Models.DiscoveredDevice d = new Models.DiscoveredDevice();
            d.fingerprint = key;
            d.alias = alias;
            d.ip = ip;
            d.port = port > 0 ? port : Constants.PORT;
            d.protocol = protocol != null ? protocol : "https";
            d.deviceType = deviceType;
            d.deviceModel = deviceModel;
            return d;
        }
    }

    private final File file;
    private final Map<String, Conversation> conversations = new LinkedHashMap<>();
    private final Object saveLock = new Object();
    private boolean saveScheduled;

    MessageStore(Context c) {
        file = new File(c.getFilesDir(), "conversations.json");
        load();
    }

    public synchronized List<Conversation> list() {
        List<Conversation> l = new ArrayList<>(conversations.values());
        Collections.sort(l, new Comparator<Conversation>() {
            @Override
            public int compare(Conversation a, Conversation b) {
                return cmp(b.lastTime(), a.lastTime());
            }
        });
        return l;
    }

    private static int cmp(long a, long b) {
        return a < b ? -1 : (a > b ? 1 : 0);
    }

    public synchronized Conversation get(String key) {
        return key == null ? null : conversations.get(key);
    }

    public static String keyFor(String fingerprint, String ip) {
        return fingerprint != null && !fingerprint.isEmpty() ? fingerprint : "ip:" + ip;
    }

    /** Finds or creates the conversation and refreshes the peer's details. */
    public synchronized Conversation forPeer(String key, String alias, String deviceType, String deviceModel,
                                             String ip, int port, String protocol) {
        Conversation c = conversations.get(key);
        if (c == null) {
            c = new Conversation();
            c.key = key;
            conversations.put(key, c);
        }
        if (alias != null && !alias.isEmpty()) c.alias = alias;
        if (deviceType != null && !deviceType.isEmpty()) c.deviceType = deviceType;
        if (deviceModel != null && !deviceModel.isEmpty()) c.deviceModel = deviceModel;
        if (ip != null && !ip.isEmpty()) c.ip = ip;
        if (port > 0) c.port = port;
        if (protocol != null && !protocol.isEmpty()) c.protocol = protocol;
        if (c.alias == null) c.alias = ip != null ? ip : "Unknown";
        return c;
    }

    public Conversation forDevice(Models.DiscoveredDevice d) {
        return forPeer(keyFor(d.fingerprint, d.ip), d.alias, d.deviceType, d.deviceModel, d.ip, d.port, d.protocol);
    }

    public synchronized void add(Conversation c, Message m) {
        c.messages.add(m);
        while (c.messages.size() > MAX_MESSAGES) c.messages.remove(0);
    }

    public synchronized Message find(Conversation c, String id) {
        for (int i = c.messages.size() - 1; i >= 0; i--) {
            if (c.messages.get(i).id.equals(id)) return c.messages.get(i);
        }
        return null;
    }

    public synchronized void delete(String key) {
        conversations.remove(key);
    }

    public synchronized int totalUnread() {
        int n = 0;
        for (Conversation c : conversations.values()) n += c.unread;
        return n;
    }

    /** One received file with where it came from, for the grouped "Received files" page. */
    public static final class ReceivedEntry {
        public FileRef file;
        public String from;
        public String conversationKey;
        public long time;
        public Message message;
    }

    public synchronized List<ReceivedEntry> receivedFiles() {
        List<ReceivedEntry> out = new ArrayList<>();
        for (Conversation c : conversations.values()) {
            for (Message m : c.messages) {
                if (m.outgoing) continue;
                for (FileRef f : m.files) {
                    if (!f.isSaved()) continue;
                    ReceivedEntry e = new ReceivedEntry();
                    e.file = f;
                    e.from = c.alias;
                    e.conversationKey = c.key;
                    e.time = m.time;
                    e.message = m;
                    out.add(e);
                }
            }
        }
        Collections.sort(out, new Comparator<ReceivedEntry>() {
            @Override
            public int compare(ReceivedEntry a, ReceivedEntry b) {
                return cmp(b.time, a.time);
            }
        });
        return out;
    }

    /** Removes a file from history (the caller deletes the data). */
    public synchronized void forget(FileRef f) {
        for (Conversation c : conversations.values()) {
            for (Message m : c.messages) m.files.remove(f);
        }
    }

    // ---- persistence ----

    private synchronized void load() {
        if (!file.exists()) return;
        try {
            InputStream in = new FileInputStream(file);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            JSONArray arr = new JSONObject(bos.toString("UTF-8")).optJSONArray("conversations");
            if (arr == null) return;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Conversation c = new Conversation();
                c.key = o.getString("key");
                c.alias = o.optString("alias", "Unknown");
                c.deviceType = o.optString("deviceType", null);
                c.deviceModel = o.optString("deviceModel", null);
                c.ip = o.optString("ip", null);
                c.port = o.optInt("port", Constants.PORT);
                c.protocol = o.optString("protocol", "https");
                c.unread = o.optInt("unread", 0);
                JSONArray ms = o.optJSONArray("messages");
                if (ms != null) {
                    for (int j = 0; j < ms.length(); j++) c.messages.add(Message.fromJson(ms.getJSONObject(j)));
                }
                conversations.put(c.key, c);
            }
        } catch (Exception e) {
            Log.w(TAG, "cannot load history: " + e);
        }
    }

    private synchronized String serialize() throws Exception {
        JSONArray arr = new JSONArray();
        for (Conversation c : conversations.values()) {
            JSONObject o = new JSONObject();
            o.put("key", c.key);
            o.put("alias", c.alias);
            if (c.deviceType != null) o.put("deviceType", c.deviceType);
            if (c.deviceModel != null) o.put("deviceModel", c.deviceModel);
            if (c.ip != null) o.put("ip", c.ip);
            o.put("port", c.port);
            if (c.protocol != null) o.put("protocol", c.protocol);
            o.put("unread", c.unread);
            JSONArray ms = new JSONArray();
            for (Message m : c.messages) ms.put(m.toJson());
            o.put("messages", ms);
            arr.put(o);
        }
        JSONObject root = new JSONObject();
        root.put("version", 1);
        root.put("conversations", arr);
        return root.toString();
    }

    /** Saves on a background thread, coalescing bursts of changes. */
    public void save() {
        synchronized (saveLock) {
            if (saveScheduled) return;
            saveScheduled = true;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try { Thread.sleep(400); } catch (InterruptedException ignored) { }
                synchronized (saveLock) {
                    saveScheduled = false;
                }
                try {
                    String json = serialize();
                    File tmp = new File(file.getPath() + ".tmp");
                    FileOutputStream fo = new FileOutputStream(tmp);
                    fo.write(json.getBytes("UTF-8"));
                    fo.getFD().sync();
                    fo.close();
                    if (!tmp.renameTo(file)) Log.w(TAG, "rename failed");
                } catch (Exception e) {
                    Log.w(TAG, "cannot save history: " + e);
                }
            }
        }, "history-save").start();
    }
}
