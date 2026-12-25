package com.localsend.nativeclient;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

/**
 * App-wide glue between the {@link Engine} and the screens: always registered as the engine
 * listener, it records every transfer in the chat history ({@link MessageStore}), runs sends
 * and fans events out to whatever screen is visible.
 */
public final class Hub implements Engine.EngineListener {

    public static final int EV_DEVICES = 1;
    public static final int EV_STATUS = 2;
    public static final int EV_MESSAGES = 4;
    public static final int EV_PROGRESS = 8;
    public static final int EV_INCOMING = 16;

    public interface Observer {
        /** Always called on the main thread; {@code events} is a mask of EV_* flags. */
        void onHub(int events);
    }

    private static Hub hub;

    public final MessageStore store;
    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Observer> observers = new ArrayList<>();
    /** Incoming requests waiting for Accept / Decline (auto-accept off). */
    public final List<Models.PendingRequest> pending = new ArrayList<>();
    /** Progress of the incoming transfer, null when idle. */
    public Models.Progress receiveProgress;
    /** Conversation of the most recent incoming transfer or message. */
    public String lastIncomingKey;
    /** Conversation currently on screen (its messages are not counted as unread). */
    public String openConversation;

    static void init(Context c) {
        if (hub == null) hub = new Hub(c.getApplicationContext());
    }

    public static Hub get() {
        return hub;
    }

    private Hub(Context c) {
        app = c;
        store = new MessageStore(c);
    }

    public void addObserver(Observer o) {
        if (!observers.contains(o)) observers.add(o);
    }

    public void removeObserver(Observer o) {
        observers.remove(o);
    }

    private void fire(final int events) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> fire(events));
            return;
        }
        for (Observer o : new ArrayList<>(observers)) o.onHub(events);
    }

    /** Lets the screens refresh after the engine was (re)started. */
    void engineChanged() {
        fire(EV_DEVICES | EV_STATUS);
    }

    // ------------------------------------------------------------------ devices

    public List<Models.DiscoveredDevice> devices() {
        Engine e = LocalSendApp.getEngine();
        return e != null ? e.getDevices() : new ArrayList<Models.DiscoveredDevice>();
    }

    /** A discovered device for a conversation (fresh address), else the stored one. */
    public Models.DiscoveredDevice deviceFor(MessageStore.Conversation c) {
        for (Models.DiscoveredDevice d : devices()) {
            if (MessageStore.keyFor(d.fingerprint, d.ip).equals(c.key)) return d;
        }
        return c.ip != null ? c.asDevice() : null;
    }

    public boolean isOnline(MessageStore.Conversation c) {
        for (Models.DiscoveredDevice d : devices()) {
            if (MessageStore.keyFor(d.fingerprint, d.ip).equals(c.key)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ engine events

    @Override
    public void onDevicesChanged() {
        // Keep conversations' names / addresses current.
        for (Models.DiscoveredDevice d : devices()) {
            MessageStore.Conversation c = store.get(MessageStore.keyFor(d.fingerprint, d.ip));
            if (c != null) store.forDevice(d);
        }
        fire(EV_DEVICES);
    }

    @Override
    public void onStatusChanged() {
        fire(EV_STATUS);
    }

    @Override
    public void onIncomingRequest(final Models.PendingRequest req) {
        pending.add(req);
        fire(EV_INCOMING);
        // The engine gives up after 60 s.
        main.postDelayed(() -> {
            if (pending.remove(req)) fire(EV_INCOMING);
        }, 61000);
    }

    public void accept(Models.PendingRequest r) {
        Engine e = LocalSendApp.getEngine();
        if (e != null) e.acceptRequest(r.id);
        pending.remove(r);
        fire(EV_INCOMING);
    }

    public void decline(Models.PendingRequest r) {
        Engine e = LocalSendApp.getEngine();
        if (e != null) e.declineRequest(r.id);
        pending.remove(r);
        fire(EV_INCOMING);
    }

    private MessageStore.Conversation conversationFor(Models.ReceivedTransfer t) {
        return store.forPeer(MessageStore.keyFor(t.senderFingerprint, t.senderIp), t.senderName,
                t.senderDeviceType, t.senderDeviceModel, t.senderIp, t.senderPort, t.senderProtocol);
    }

    private MessageStore.Message incomingMessage(Models.ReceivedTransfer t) {
        MessageStore.Conversation c = conversationFor(t);
        MessageStore.Message m = store.find(c, t.sessionId);
        if (m == null) {
            m = new MessageStore.Message();
            m.id = t.sessionId;
            m.outgoing = false;
            m.time = t.time > 0 ? t.time : System.currentTimeMillis();
            m.fileCount = t.fileCount;
            m.totalSize = t.totalSize;
            m.status = MessageStore.ST_ACTIVE;
            store.add(c, m);
            if (!c.key.equals(openConversation)) c.unread++;
            lastIncomingKey = c.key;
        }
        return m;
    }

    @Override
    public void onTransferComplete(Models.ReceivedTransfer t) {
        synchronized (store) {
            if (t.text != null) {
                MessageStore.Conversation c = conversationFor(t);
                MessageStore.Message m = new MessageStore.Message();
                m.id = t.sessionId;
                m.outgoing = false;
                m.time = t.time;
                m.text = t.text;
                m.status = MessageStore.ST_DONE;
                store.add(c, m);
                if (!c.key.equals(openConversation)) c.unread++;
                lastIncomingKey = c.key;
            } else {
                MessageStore.Message m = incomingMessage(t);
                syncFiles(m, t);
                m.status = MessageStore.ST_DONE;
                if (m.fileCount > 0 && m.files.size() < m.fileCount) {
                    m.error = L.s(R.string.received_x_of_y, m.files.size(), m.fileCount);
                }
            }
        }
        store.save();
        fire(EV_MESSAGES | EV_PROGRESS);
    }

    @Override
    public void onFileReceived(Models.ReceivedTransfer t, Models.ReceivedFile f) {
        synchronized (store) {
            MessageStore.Message m = incomingMessage(t);
            syncFiles(m, t);
        }
        store.save();
        fire(EV_MESSAGES);
    }

    private static void syncFiles(MessageStore.Message m, Models.ReceivedTransfer t) {
        for (int i = m.files.size(); i < t.files.size(); i++) {
            Models.ReceivedFile rf = t.files.get(i);
            MessageStore.FileRef ref = new MessageStore.FileRef();
            ref.name = rf.name;
            ref.size = rf.size;
            ref.mime = rf.mime;
            ref.path = rf.file != null ? rf.file.getAbsolutePath() : null;
            ref.uri = rf.uri;
            ref.kind = FileKinds.of(rf.name, rf.mime);
            m.files.add(ref);
        }
    }

    @Override
    public void onReceiveProgress(Models.Progress p) {
        receiveProgress = p;
        if (p != null) {
            Engine e = LocalSendApp.getEngine();
            Models.ReceivedTransfer t = e != null ? e.getCurrentTransfer() : null;
            if (t != null) {
                synchronized (store) {
                    MessageStore.Message m = incomingMessage(t);
                    m.status = MessageStore.ST_ACTIVE;
                    m.bytesDone = p.bytesDone;
                    m.totalSize = p.bytesTotal;
                    m.bytesPerSecond = p.bytesPerSecond;
                    m.currentFile = p.currentFile;
                }
            }
        }
        fire(EV_PROGRESS);
    }

    // ------------------------------------------------------------------ sending

    private static final class Cancelled extends RuntimeException {
        Cancelled() {
            super("Cancelled");
        }
    }

    /** Sends the items to {@code d}; the transfer appears in (and returns) its conversation. */
    public MessageStore.Conversation send(final Models.DiscoveredDevice d, List<Models.OutboxItem> items) {
        final MessageStore.Conversation c = store.forDevice(d);
        final MessageStore.Message m = new MessageStore.Message();
        m.id = UUID.randomUUID().toString();
        m.outgoing = true;
        m.time = System.currentTimeMillis();
        m.status = MessageStore.ST_WAITING;
        if (items.size() == 1 && items.get(0).type == Models.OutboxItem.TYPE_TEXT) {
            m.text = items.get(0).text;
        } else {
            for (Models.OutboxItem it : items) {
                MessageStore.FileRef f = new MessageStore.FileRef();
                f.name = it.type == Models.OutboxItem.TYPE_APP ? it.label + ".apk" : it.displayName();
                f.size = it.size;
                f.mime = it.mime;
                f.kind = it.type == Models.OutboxItem.TYPE_FOLDER ? FileKinds.FOLDER
                        : it.type == Models.OutboxItem.TYPE_APP ? FileKinds.APK
                        : it.type == Models.OutboxItem.TYPE_TEXT ? FileKinds.DOCUMENT
                        : FileKinds.of(f.name, it.mime);
                if (it.type == Models.OutboxItem.TYPE_FILE) f.path = it.path;
                if (it.size > 0) m.totalSize += it.size;
                m.files.add(f);
            }
            m.fileCount = m.files.size();
        }
        synchronized (store) {
            store.add(c, m);
        }
        store.save();
        fire(EV_MESSAGES);

        Engine e = LocalSendApp.getEngine();
        if (e == null || !e.isRunning()) {
            m.status = MessageStore.ST_FAILED;
            m.error = L.s(R.string.not_running_try_again);
            store.save();
            fire(EV_MESSAGES);
            return c;
        }
        e.sendFiles(d, new ArrayList<>(items), new Engine.SendCallback() {
            @Override
            public void onStart() { }

            @Override
            public void onError(final String msg) {
                main.post(() -> {
                    if (m.cancelRequested) {
                        m.status = MessageStore.ST_CANCELLED;
                    } else if (msg != null && msg.equals(L.s(R.string.err_declined))) {
                        m.status = MessageStore.ST_DECLINED;
                    } else {
                        m.status = MessageStore.ST_FAILED;
                        m.error = msg;
                    }
                    store.save();
                    fire(EV_MESSAGES);
                });
            }

            @Override
            public void onProgress(int done, int total) { }

            @Override
            public void onBytes(final Models.Progress p) {
                // Throwing here aborts the upload; the engine then cancels the session.
                if (m.cancelRequested) throw new Cancelled();
                main.post(() -> {
                    if (m.status == MessageStore.ST_CANCELLED) return;
                    m.status = MessageStore.ST_ACTIVE;
                    m.bytesDone = p.bytesDone;
                    if (p.bytesTotal > 0) m.totalSize = p.bytesTotal;
                    m.bytesPerSecond = p.bytesPerSecond;
                    m.currentFile = p.currentFile;
                    fire(EV_PROGRESS);
                });
            }

            @Override
            public void onDone(final int sent, final int total) {
                main.post(() -> {
                    if (m.cancelRequested) {
                        m.status = MessageStore.ST_CANCELLED;
                    } else {
                        m.status = MessageStore.ST_DONE;
                        m.bytesDone = m.totalSize;
                        if (sent < total) m.error = L.s(R.string.sent_x_of_y, sent, total);
                    }
                    store.save();
                    fire(EV_MESSAGES);
                });
            }
        });
        return c;
    }

    public MessageStore.Conversation sendText(Models.DiscoveredDevice d, String text) {
        List<Models.OutboxItem> items = new ArrayList<>();
        items.add(Models.OutboxItem.forText(text));
        return send(d, items);
    }

    public void cancel(MessageStore.Message m) {
        m.cancelRequested = true;
        if (m.status == MessageStore.ST_ACTIVE || m.status == MessageStore.ST_WAITING) {
            m.status = MessageStore.ST_CANCELLED;
            store.save();
            fire(EV_MESSAGES);
        }
    }

    public void markRead(MessageStore.Conversation c) {
        if (c != null && c.unread > 0) {
            c.unread = 0;
            store.save();
            fire(EV_MESSAGES);
        }
    }

    public void deleteConversation(String key) {
        store.delete(key);
        store.save();
        fire(EV_MESSAGES);
    }

    // ------------------------------------------------------------------ files

    /** Opens a received (or sent) file with another app; APKs go to the installer. */
    public void open(Activity a, MessageStore.FileRef f) {
        if (f.kind == FileKinds.APK && f.name.toLowerCase(java.util.Locale.US).endsWith(".apk")) {
            List<MessageStore.FileRef> one = new ArrayList<>();
            one.add(f);
            install(a, one);
            return;
        }
        Uri uri;
        if (f.uri != null) {
            uri = Uri.parse(f.uri);
        } else if (f.path != null) {
            File file = new File(f.path);
            if (!file.exists()) {
                Ui.toast(a, L.s(R.string.file_gone));
                return;
            }
            uri = FilesProvider.uriFor(a, file);
        } else {
            return;
        }
        String mime = f.mime != null && !f.mime.isEmpty() && !f.mime.equals("application/octet-stream")
                ? f.mime : Engine.guessMime(f.name);
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, mime);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            a.startActivity(Intent.createChooser(i, f.name));
        } catch (ActivityNotFoundException e) {
            Ui.toast(a, L.s(R.string.no_app_to_open));
        }
    }

    /** Installs the APKs of one transfer together (base + splits). */
    public void install(final Activity a, List<MessageStore.FileRef> files) {
        List<File> paths = new ArrayList<>();
        List<Uri> uris = new ArrayList<>();
        for (MessageStore.FileRef f : files) {
            if (!f.name.toLowerCase(java.util.Locale.US).endsWith(".apk")) continue;
            if (f.path != null) paths.add(new File(f.path));
            else if (f.uri != null) uris.add(Uri.parse(f.uri));
        }
        if (paths.isEmpty() && uris.isEmpty()) {
            Ui.toast(a, L.s(R.string.no_apks));
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !ApkUtils.canInstallPackages(a)) {
            Ui.toast(a, L.s(R.string.allow_installs_then));
            ApkUtils.openInstallSettings(a);
            return;
        }
        // Expansion files (main.N.pkg.obb) received with the app go back to Android/obb/<pkg>/ first.
        final List<MessageStore.FileRef> obbs = new ArrayList<>();
        for (MessageStore.FileRef f : files) {
            if (ApkUtils.obbPackage(f.name) != null && (f.path != null || f.uri != null)) obbs.add(f);
        }
        if (obbs.isEmpty()) {
            installApks(a, paths, uris);
            return;
        }
        Ui.toast(a, L.s(R.string.copying_obb));
        new Thread(() -> {
            StringBuilder errors = new StringBuilder();
            for (MessageStore.FileRef f : obbs) {
                File dest = new File(ApkUtils.obbDir(ApkUtils.obbPackage(f.name)), new File(f.name).getName());
                try {
                    copyObb(f, dest);
                } catch (Exception e) {
                    errors.append(dest.getAbsolutePath()).append(": ").append(Engine.describeError(e)).append('\n');
                }
            }
            final String err = errors.toString().trim();
            a.runOnUiThread(() -> {
                if (!err.isEmpty() && !a.isFinishing()) Ui.message(a, L.s(R.string.obb_copy_failed), err);
                installApks(a, paths, uris);
            });
        }, "obb-copy").start();
    }

    private void copyObb(MessageStore.FileRef f, File dest) throws java.io.IOException {
        File dir = dest.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
            throw new java.io.IOException("cannot create " + dir.getAbsolutePath());
        }
        java.io.InputStream in = f.path != null ? new java.io.FileInputStream(f.path)
                : app.getContentResolver().openInputStream(Uri.parse(f.uri));
        if (in == null) throw new java.io.IOException("no data");
        File tmp = new File(dest.getAbsolutePath() + ".part");
        try {
            java.io.OutputStream out = new java.io.FileOutputStream(tmp);
            try {
                byte[] buf = new byte[256 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } finally {
                out.close();
            }
        } finally {
            in.close();
        }
        if (dest.exists() && !dest.delete()) throw new java.io.IOException("cannot replace " + dest.getName());
        if (!tmp.renameTo(dest)) throw new java.io.IOException("cannot rename " + tmp.getName());
    }

    private void installApks(final Activity a, List<File> paths, List<Uri> uris) {
        Ui.toast(a, L.s(R.string.installing));
        ApkUtils.InstallResult cb = (success, message) -> a.runOnUiThread(() -> {
            if (success) {
                Ui.toast(a, message != null && !message.isEmpty() && !"Success".equalsIgnoreCase(message)
                        ? message : L.s(R.string.app_installed));
            } else if (!a.isFinishing()) {
                Ui.message(a, L.s(R.string.install_failed), message != null ? message : L.s(R.string.unknown_error));
            }
        });
        if (!uris.isEmpty()) {
            ApkUtils.installUris(app, uris, cb);
        } else {
            ApkUtils.installSplit(app, paths, cb);
        }
    }

    /** Selected items to send, shared by the Send page and the chat's attach button. */
    public static final class Selection {
        private static final LinkedHashMap<String, Models.OutboxItem> items = new LinkedHashMap<>();

        private Selection() { }

        public static boolean has(String key) {
            return items.containsKey(key);
        }

        public static void add(Models.OutboxItem it) {
            items.put(it.key(), it);
        }

        public static void remove(String key) {
            items.remove(key);
        }

        /** Returns true if the item is now selected. */
        public static boolean toggle(Models.OutboxItem it) {
            String k = it.key();
            if (items.containsKey(k)) {
                items.remove(k);
                return false;
            }
            items.put(k, it);
            return true;
        }

        public static List<Models.OutboxItem> list() {
            return new ArrayList<>(items.values());
        }

        public static int count() {
            return items.size();
        }

        public static long knownSize() {
            long t = 0;
            for (Models.OutboxItem it : items.values()) if (it.size > 0) t += it.size;
            return t;
        }

        public static void clear() {
            items.clear();
        }
    }
}
