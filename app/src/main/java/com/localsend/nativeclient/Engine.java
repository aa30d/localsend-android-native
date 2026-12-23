package com.localsend.nativeclient;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.MulticastSocket;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLServerSocketFactory;

/**
 * The LocalSend v2 engine: multicast discovery, an HTTPS receive server, and the
 * HTTPS send client. Runs in the process of the app (started by {@link LocalSendService}).
 */
public final class Engine {

    public interface EngineListener {
        void onDevicesChanged();

        void onStatusChanged();

        void onIncomingRequest(Models.PendingRequest req);

        void onTransferComplete(Models.ReceivedTransfer t);

        void onFileReceived(Models.ReceivedTransfer t, Models.ReceivedFile f);
    }

    public interface SendCallback {
        void onStart();

        void onError(String msg);

        void onProgress(int done, int total);

        void onDone(int sent, int total);
    }

    private static final String TAG = "LocalSendEngine";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private EngineListener listener;

    private TlsManager tls;
    private String fingerprint;

    private String alias;
    private File saveDir;
    private boolean autoAccept = true;

    private final Map<String, Models.DiscoveredDevice> devices = new ConcurrentHashMap<>();
    private final Map<String, Long> lastRegistered = new ConcurrentHashMap<>();

    private volatile boolean running = false;
    private MulticastSocket mcSocket;
    private Thread mcThread;
    private Thread announceThread;
    private WifiManager.MulticastLock multicastLock;

    private SSLServerSocket serverSocket;
    private int listenPort = -1;
    private Thread serverThread;

    // Receive session state.
    private final Object sessionLock = new Object();
    private String sessionId;
    private String senderIp;
    private Map<String, String> fileTokens;
    private Map<String, JSONObject> fileMeta;
    private int receivedCount;
    private int expectedCount;
    private Models.ReceivedTransfer currentTransfer;
    private final List<Models.ReceivedTransfer> transfers = new ArrayList<>();

    // Manual-accept queue.
    private final Map<String, Models.PendingRequest> pending = new ConcurrentHashMap<>();

    public Engine(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public void setListener(EngineListener l) {
        this.listener = l;
    }

    public boolean isRunning() {
        return running;
    }

    public int getListenPort() {
        return listenPort;
    }

    public String getFingerprint() {
        return fingerprint;
    }

    public String getAlias() {
        return alias;
    }

    public void setAlias(String a) {
        this.alias = (a == null || a.trim().isEmpty()) ? "Android" : a.trim();
    }

    public void setSaveDir(File f) {
        this.saveDir = f;
        if (f != null) f.mkdirs();
    }

    public boolean isAutoAccept() {
        return autoAccept;
    }

    public void setAutoAccept(boolean v) {
        this.autoAccept = v;
    }

    public List<Models.DiscoveredDevice> getDevices() {
        return new ArrayList<>(devices.values());
    }

    public List<Models.ReceivedTransfer> getTransfers() {
        return new ArrayList<>(transfers);
    }

    public String getLocalIp() {
        try {
            DatagramSocket s = new DatagramSocket();
            s.connect(InetAddress.getByName(Constants.MULTICAST_ADDR), 1);
            String ip = s.getLocalAddress().getHostAddress();
            s.close();
            if (ip != null && !ip.isEmpty() && !ip.startsWith("0.")) return ip;
        } catch (Exception ignored) { }
        // Fallback: first non-loopback IPv4.
        try {
            for (java.net.NetworkInterface nif : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                for (java.net.InetAddress addr : java.util.Collections.list(nif.getInetAddresses())) {
                    if (!addr.isLoopbackAddress() && addr instanceof java.net.Inet4Address) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) { }
        return "127.0.0.1";
    }

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    public synchronized void start() {
        if (running) return;
        try {
            tls = new TlsManager(appContext);
            fingerprint = tls.getFingerprint();
            alias = LocalSendApp.getAlias();
            saveDir = LocalSendApp.getSaveDir();
            if (saveDir != null) saveDir.mkdirs();

            // Must be set before the worker threads start: they all loop on it.
            running = true;
            acquireMulticastLock();
            startServer();
            // Multicast discovery is best-effort: if the UDP socket cannot bind
            // (e.g. already taken by another LocalSend), keep the HTTPS server alive.
            try {
                startMulticast();
            } catch (IOException e) {
                Log.w(TAG, "multicast disabled", e);
            }
            startAnnounce();
        } catch (Exception e) {
            Log.e(TAG, "start failed", e);
            stop();
            throw new RuntimeException(e);
        }
        postStatus();
    }

    public synchronized void stop() {
        running = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) { }
        try { if (mcSocket != null) mcSocket.close(); } catch (Exception ignored) { }
        try { if (mcThread != null) mcThread.interrupt(); } catch (Exception ignored) { }
        try { if (announceThread != null) announceThread.interrupt(); } catch (Exception ignored) { }
        try { if (serverThread != null) serverThread.interrupt(); } catch (Exception ignored) { }
        try { if (multicastLock != null && multicastLock.isHeld()) multicastLock.release(); } catch (Exception ignored) { }
        serverSocket = null;
        mcSocket = null;
        joinedInterfaces.clear();
        listenPort = -1;
        Log.i(TAG, "engine stopped, ports released");
    }

    private void acquireMulticastLock() {
        try {
            WifiManager wm = (WifiManager) appContext.getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                multicastLock = wm.createMulticastLock("localsend");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }
        } catch (Exception e) {
            Log.w(TAG, "multicast lock failed", e);
        }
    }

    private void startServer() throws IOException {
        SSLServerSocketFactory ssf = tls.getServerSocketFactory();
        for (int p : new int[]{Constants.PORT, Constants.PORT + 1, Constants.PORT + 2, Constants.PORT + 3}) {
            try {
                SSLServerSocket ss = (SSLServerSocket) ssf.createServerSocket(p);
                ss.setReuseAddress(true);
                TlsManager.enableAllProtocols(ss);
                ss.setSoTimeout(0);
                serverSocket = ss;
                listenPort = p;
                break;
            } catch (IOException e) {
                Log.w(TAG, "port " + p + " in use");
            }
        }
        if (serverSocket == null) throw new IOException("cannot bind any port");
        serverThread = new Thread(new ServerLoop(), "localsend-https");
        serverThread.setDaemon(true);
        serverThread.start();
    }

    private void startMulticast() throws IOException {
        MulticastSocket ms = new MulticastSocket(null);
        ms.setReuseAddress(true);
        ms.bind(new InetSocketAddress(Constants.PORT));
        ms.setSoTimeout(1000);
        mcSocket = ms;
        refreshMulticastMembership();
        mcThread = new Thread(new MulticastLoop(), "localsend-mc");
        mcThread.setDaemon(true);
        mcThread.start();
    }

    private void startAnnounce() {
        announceThread = new Thread(new AnnounceLoop(), "localsend-announce");
        announceThread.setDaemon(true);
        announceThread.start();
    }

    // ------------------------------------------------------------------
    // Announcements
    // ------------------------------------------------------------------

    /** Interfaces we can do LAN multicast on: up, non-loopback, multicast-capable, with IPv4. */
    private static List<NetworkInterface> lanInterfaces() {
        List<NetworkInterface> out = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            if (en == null) return out;
            for (NetworkInterface nif : Collections.list(en)) {
                try {
                    if (!nif.isUp() || nif.isLoopback() || !nif.supportsMulticast()) continue;
                    String n = nif.getName() == null ? "" : nif.getName().toLowerCase();
                    // Skip cellular / VPN / tunnel links: multicast never reaches the LAN there.
                    if (n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("tun")
                            || n.startsWith("ppp") || n.startsWith("dummy") || n.startsWith("ipsec")) continue;
                    for (InetAddress a : Collections.list(nif.getInetAddresses())) {
                        if (a instanceof Inet4Address) {
                            out.add(nif);
                            break;
                        }
                    }
                } catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
        return out;
    }

    private final Set<String> joinedInterfaces = Collections.synchronizedSet(new HashSet<String>());

    /** Joins the multicast group on any LAN interface that appeared since the last call. */
    private void refreshMulticastMembership() {
        MulticastSocket ms = mcSocket;
        if (ms == null) return;
        InetSocketAddress group = new InetSocketAddress(multicastGroup(), Constants.PORT);
        List<NetworkInterface> nifs = lanInterfaces();
        Set<String> present = new HashSet<>();
        for (NetworkInterface nif : nifs) {
            present.add(nif.getName());
            if (joinedInterfaces.contains(nif.getName())) continue;
            try {
                ms.joinGroup(group, nif);
                joinedInterfaces.add(nif.getName());
                Log.i(TAG, "multicast joined on " + nif.getName());
            } catch (Exception e) {
                Log.w(TAG, "multicast join on " + nif.getName() + " failed: " + e.getMessage());
            }
        }
        // Forget interfaces that went away so we re-join when they come back.
        synchronized (joinedInterfaces) {
            joinedInterfaces.retainAll(present);
        }
    }

    private static InetAddress multicastGroup() {
        try {
            return InetAddress.getByName(Constants.MULTICAST_ADDR);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private volatile String lastAnnounceProblem;

    /** Logs a discovery problem once (not every tick) and clears it on recovery. */
    private void announceProblem(String problem) {
        if (problem == null) {
            if (lastAnnounceProblem != null) Log.i(TAG, "announce OK again");
        } else if (!problem.equals(lastAnnounceProblem)) {
            Log.w(TAG, "announce: " + problem);
        }
        lastAnnounceProblem = problem;
    }

    private void sendAnnouncement(boolean announce) {
        if (listenPort <= 0) return;
        List<NetworkInterface> nifs = lanInterfaces();
        if (nifs.isEmpty()) {
            announceProblem("no LAN network (Wi-Fi/Ethernet/hotspot) - waiting");
            return;
        }
        byte[] data = buildDeviceInfo(announce).toString().getBytes(UTF8);
        DatagramPacket pkt = new DatagramPacket(data, data.length, multicastGroup(), Constants.PORT);
        int ok = 0;
        String err = null;
        for (NetworkInterface nif : nifs) {
            MulticastSocket ds = null;
            try {
                ds = new MulticastSocket();
                ds.setNetworkInterface(nif);
                ds.setTimeToLive(4);
                ds.send(pkt);
                ok++;
            } catch (Exception e) {
                err = nif.getName() + ": " + e.getMessage();
            } finally {
                if (ds != null) ds.close();
            }
        }
        announceProblem(ok > 0 ? null : err);
    }

    private final class AnnounceLoop implements Runnable {
        @Override
        public void run() {
            long started = System.currentTimeMillis();
            while (running) {
                refreshMulticastMembership();
                sendAnnouncement(true);
                // Announce often right after start, then back off (peers also answer
                // our announcements via /register, so frequent repeats aren't needed).
                long age = System.currentTimeMillis() - started;
                long delay = age < 30000 ? 5000 : 30000;
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
    }

    /** Burst a few announcements and wait so the UI can refresh immediately. */
    public void discover(final long timeoutMs) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                long end = System.currentTimeMillis() + timeoutMs;
                for (int i = 0; i < 3 && running; i++) {
                    sendAnnouncement(true);
                    try { Thread.sleep(300); } catch (InterruptedException e) { break; }
                }
                long rem = end - System.currentTimeMillis();
                if (rem > 0) {
                    try { Thread.sleep(rem); } catch (InterruptedException ignored) { }
                }
                postDevices();
            }
        }, "localsend-discover").start();
    }

    // ------------------------------------------------------------------
    // Multicast listener
    // ------------------------------------------------------------------

    private final class MulticastLoop implements Runnable {
        @Override
        public void run() {
            byte[] buf = new byte[8192];
            while (running) {
                try {
                    DatagramPacket dp = new DatagramPacket(buf, buf.length);
                    mcSocket.receive(dp);
                    String msg = new String(buf, 0, dp.getLength(), UTF8);
                    try {
                        JSONObject o = new JSONObject(msg);
                        String fp = o.optString("fingerprint", "");
                        if (fp.isEmpty() || fp.equals(fingerprint)) continue;
                        int port = o.optInt("port", Constants.PORT);
                        String ip = dp.getAddress().getHostAddress();
                        addDevice(fp, ip, port, o);
                        maybeRegister(ip, port);
                    } catch (Exception e) {
                        Log.w(TAG, "bad announcement", e);
                    }
                } catch (java.net.SocketTimeoutException e) {
                    // expected; loop continues
                } catch (Exception e) {
                    if (running) {
                        Log.w(TAG, "mc error: " + e.getMessage());
                        try { Thread.sleep(1000); } catch (InterruptedException ie) { break; }
                    }
                }
            }
        }
    }

    private void maybeRegister(final String ip, final int port) {
        long now = System.currentTimeMillis();
        Long last = lastRegistered.get(ip);
        if (last != null && now - last < 2000) return;
        lastRegistered.put(ip, now);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject info = buildDeviceInfo(false);
                    postJson("https://" + ip + ":" + port + Constants.API_V2 + "/register", info);
                } catch (Exception ignored) { }
            }
        }, "localsend-register").start();
    }

    private void addDevice(String fp, String ip, int port, JSONObject info) {
        Models.DiscoveredDevice d = new Models.DiscoveredDevice();
        d.fingerprint = fp;
        d.ip = ip;
        d.port = port;
        d.alias = info.optString("alias", "Unknown");
        d.deviceType = info.optString("deviceType", "?");
        d.deviceModel = info.optString("deviceModel", "");
        d.version = info.optString("version", "1.0");
        d.protocol = info.optString("protocol", "https");
        d.lastSeen = System.currentTimeMillis();
        devices.put(fp, d);
        postDevices();
    }

    // ------------------------------------------------------------------
    // HTTPS server
    // ------------------------------------------------------------------

    private final class ServerLoop implements Runnable {
        @Override
        public void run() {
            while (running && serverSocket != null && !serverSocket.isClosed()) {
                try {
                    final SSLSocket sock = (SSLSocket) serverSocket.accept();
                    TlsManager.enableAllProtocols(sock);
                    sock.setSoTimeout(Constants.READ_TIMEOUT_MS);
                    new Thread(new ConnectionHandler(sock), "localsend-conn").start();
                } catch (IOException e) {
                    if (running) Log.w(TAG, "accept error", e);
                }
            }
        }
    }

    private final class ConnectionHandler implements Runnable {
        private final SSLSocket socket;

        ConnectionHandler(SSLSocket socket) {
            this.socket = socket;
        }

        @Override
        public void run() {
            OutputStream out = null;
            try {
                out = socket.getOutputStream();
                Request req = parseRequest(socket);
                if (req == null) {
                    sendText(out, 400, "Bad request");
                    return;
                }
                String p = req.path.toLowerCase();
                if ("GET".equals(req.method)) {
                    if (p.equals("/api/localsend/v2/info") || p.equals("/api/localsend/v1/info")) {
                        sendJson(out, 200, buildDeviceInfo(false));
                    } else {
                        sendText(out, 404, "Not found");
                    }
                } else if ("POST".equals(req.method)) {
                    if (p.equals("/api/localsend/v2/register")) {
                        handleRegister(socket, req);
                        sendText(out, 200, "OK");
                    } else if (p.equals("/api/localsend/v2/prepare-upload") || p.equals("/api/localsend/v1/send-request")) {
                        handlePrepareUpload(socket, req, out, p.contains("v2"));
                    } else if (p.equals("/api/localsend/v2/upload") || p.equals("/api/localsend/v1/send")) {
                        handleUpload(socket, req, out);
                    } else if (p.equals("/api/localsend/v2/cancel") || p.equals("/api/localsend/v1/cancel")) {
                        handleCancel();
                        sendText(out, 200, "");
                    } else {
                        sendText(out, 404, "Not found");
                    }
                } else {
                    sendText(out, 405, "Method not allowed");
                }
            } catch (Exception e) {
                Log.w(TAG, "handler error", e);
                if (out != null) {
                    try { sendText(out, 500, "error"); } catch (Exception ignored) { }
                }
            } finally {
                try { socket.close(); } catch (Exception ignored) { }
            }
        }
    }

    private static final class Request {
        String method;
        String path;
        final Map<String, String> query = new HashMap<>();
        final Map<String, String> headers = new HashMap<>();
        DataInputStream in;
        int contentLength;
    }

    private Request parseRequest(SSLSocket socket) throws IOException {
        DataInputStream dis = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 64 * 1024));
        ByteArrayOutputStream hb = new ByteArrayOutputStream();
        int prev1 = 0, prev2 = 0, prev3 = 0, b;
        boolean done = false;
        while ((b = dis.read()) != -1) {
            hb.write(b);
            if (prev1 == '\r' && prev2 == '\n' && prev3 == '\r' && b == '\n') {
                done = true;
                break;
            }
            prev1 = prev2;
            prev2 = prev3;
            prev3 = b;
            if (hb.size() > 16384) break;
        }
        if (!done) return null;

        String headerStr = hb.toString("UTF-8");
        String[] lines = headerStr.split("\r\n");
        if (lines.length == 0) return null;
        String[] parts = lines[0].split(" ");
        if (parts.length < 2) return null;

        Request req = new Request();
        req.method = parts[0];
        String full = parts[1];
        int q = full.indexOf('?');
        if (q >= 0) {
            req.path = full.substring(0, q);
            parseQuery(full.substring(q + 1), req.query);
        } else {
            req.path = full;
        }
        for (int i = 1; i < lines.length; i++) {
            String ln = lines[i];
            int c = ln.indexOf(':');
            if (c > 0) req.headers.put(ln.substring(0, c).trim().toLowerCase(), ln.substring(c + 1).trim());
        }
        String cl = req.headers.get("content-length");
        req.contentLength = cl != null ? Integer.parseInt(cl) : 0;
        req.in = dis;
        return req;
    }

    private static void parseQuery(String q, Map<String, String> map) {
        if (q == null || q.isEmpty()) return;
        for (String pair : q.split("&")) {
            int eq = pair.indexOf('=');
            try {
                if (eq >= 0) {
                    map.put(decode(pair.substring(0, eq)), decode(pair.substring(eq + 1)));
                } else {
                    map.put(decode(pair), "");
                }
            } catch (Exception ignored) { }
        }
    }

    private static String decode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    // ------------------------------------------------------------------
    // Receive handlers
    // ------------------------------------------------------------------

    private void handleRegister(SSLSocket socket, Request req) throws IOException {
        byte[] body = readBytes(req.in, req.contentLength);
        String ip = socket.getInetAddress().getHostAddress();
        try {
            JSONObject o = new JSONObject(new String(body, UTF8));
            String fp = o.optString("fingerprint", "");
            if (fp.isEmpty() || fp.equals(fingerprint)) return;
            int port = o.optInt("port", Constants.PORT);
            addDevice(fp, ip, port, o);
        } catch (Exception e) {
            Log.w(TAG, "register parse", e);
        }
    }

    private void handlePrepareUpload(SSLSocket socket, Request req, OutputStream out, boolean isV2) throws IOException, JSONException {
        byte[] body = readBytes(req.in, req.contentLength);
        String senderIp = socket.getInetAddress().getHostAddress();
        String senderName = "Unknown";
        JSONObject files = new JSONObject();
        try {
            JSONObject o = new JSONObject(new String(body, UTF8));
            JSONObject info = o.optJSONObject("info");
            if (info != null) senderName = info.optString("alias", senderName);
            files = o.optJSONObject("files");
            if (files == null) files = new JSONObject();
        } catch (Exception e) {
            Log.w(TAG, "prepare parse", e);
        }

        synchronized (sessionLock) {
            if (sessionId != null) {
                sendText(out, 409, "Busy");
                return;
            }
        }

        Models.PendingRequest pr = new Models.PendingRequest();
        pr.id = UUID.randomUUID().toString();
        pr.senderName = senderName;
        pr.senderIp = senderIp;
        pr.files = files;

        if (!autoAccept) {
            pending.put(pr.id, pr);
            postIncoming(pr);
            try {
                pr.latch.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            pending.remove(pr.id);
            if (!pr.decided.get() || !pr.accepted) {
                sendJson(out, 403, new JSONObject().put("message", "Declined"));
                return;
            }
        } else {
            pr.accepted = true;
            pr.decided.set(true);
        }

        String sid = UUID.randomUUID().toString();
        Map<String, String> tokens = new HashMap<>();
        Map<String, JSONObject> meta = new HashMap<>();
        Iterator<String> it = files.keys();
        while (it.hasNext()) {
            String k = it.next();
            tokens.put(k, UUID.randomUUID().toString());
            meta.put(k, files.getJSONObject(k));
        }

        synchronized (sessionLock) {
            sessionId = sid;
            this.senderIp = senderIp;
            fileTokens = tokens;
            fileMeta = meta;
            receivedCount = 0;
            expectedCount = files.length();
            currentTransfer = new Models.ReceivedTransfer();
            currentTransfer.sessionId = sid;
            currentTransfer.senderName = senderName;
            currentTransfer.senderIp = senderIp;
            currentTransfer.time = System.currentTimeMillis();
            currentTransfer.fileCount = files.length();
            long total = 0;
            Iterator<String> it2 = meta.keySet().iterator();
            while (it2.hasNext()) total += meta.get(it2.next()).optLong("size", 0);
            currentTransfer.totalSize = total;
        }

        JSONObject resp = new JSONObject();
        if (isV2) {
            resp.put("sessionId", sid);
            resp.put("files", new JSONObject(tokens));
        } else {
            Iterator<String> kt = tokens.keySet().iterator();
            while (kt.hasNext()) {
                String k = kt.next();
                resp.put(k, tokens.get(k));
            }
        }
        sendJson(out, 200, resp);
        postStatus();
    }

    private void handleUpload(SSLSocket socket, Request req, OutputStream out) throws IOException {
        String sid = req.query.get("sessionId");
        String fid = req.query.get("fileId");
        String token = req.query.get("token");

        JSONObject meta;
        synchronized (sessionLock) {
            if (sid == null || !sid.equals(sessionId)) {
                sendText(out, 403, "Invalid session");
                return;
            }
            String expected = fileTokens.get(fid);
            if (expected == null || !expected.equals(token)) {
                sendText(out, 403, "Invalid token");
                return;
            }
            meta = fileMeta.get(fid);
        }
        if (meta == null) {
            sendText(out, 400, "Unknown file");
            return;
        }

        String fname = meta.optString("fileName", fid);
        long size = meta.optLong("size", req.contentLength);
        File dir = new File(saveDir, sessionId);
        dir.mkdirs();
        File dest = safeFile(dir, fname);

        long copied;
        FileOutputStream fos = new FileOutputStream(dest);
        try {
            copied = copy(req.in, fos, req.contentLength > 0 ? req.contentLength : size);
        } finally {
            try { fos.close(); } catch (Exception ignored) { }
        }

        Models.ReceivedFile rf = new Models.ReceivedFile();
        rf.name = dest.getName();
        rf.size = copied;
        rf.file = dest;

        boolean complete;
        synchronized (sessionLock) {
            currentTransfer.files.add(rf);
            receivedCount++;
            complete = receivedCount >= expectedCount;
            if (complete) {
                transfers.add(0, currentTransfer);
            }
        }
        postFileReceived(currentTransfer, rf);
        if (complete) {
            postTransferComplete(currentTransfer);
            synchronized (sessionLock) {
                sessionId = null;
                fileTokens = null;
                fileMeta = null;
                currentTransfer = null;
            }
            postStatus();
        }
        sendText(out, 200, "OK");
    }

    private void handleCancel() {
        synchronized (sessionLock) {
            sessionId = null;
            fileTokens = null;
            fileMeta = null;
            currentTransfer = null;
        }
        postStatus();
    }

    public void acceptRequest(String id) {
        Models.PendingRequest pr = pending.get(id);
        if (pr != null) {
            pr.accepted = true;
            pr.decided.set(true);
            pr.latch.countDown();
        }
    }

    public void declineRequest(String id) {
        Models.PendingRequest pr = pending.get(id);
        if (pr != null) {
            pr.accepted = false;
            pr.decided.set(true);
            pr.latch.countDown();
        }
    }

    // ------------------------------------------------------------------
    // Send
    // ------------------------------------------------------------------

    public void sendFiles(final Models.DiscoveredDevice target, final List<Models.OutboxItem> items, final SendCallback cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    List<Models.FileSpec> specs = expand(items);
                    if (specs.isEmpty()) {
                        if (cb != null) cb.onError("Nothing to send.");
                        return;
                    }
                    if (cb != null) cb.onStart();

                    JSONObject filesMeta = new JSONObject();
                    Map<String, Models.FileSpec> idToSpec = new HashMap<>();
                    for (Models.FileSpec fs : specs) {
                        String fid = UUID.randomUUID().toString();
                        JSONObject m = new JSONObject();
                        m.put("id", fid);
                        m.put("fileName", fs.name);
                        m.put("size", fs.size);
                        m.put("fileType", fs.mime);
                        m.put("sha256", JSONObject.NULL);
                        m.put("preview", JSONObject.NULL);
                        filesMeta.put(fid, m);
                        idToSpec.put(fid, fs);
                    }

                    JSONObject body = new JSONObject();
                    body.put("info", buildDeviceInfo(false));
                    body.put("files", filesMeta);

                    String url = "https://" + target.ip + ":" + target.port + Constants.API_V2 + "/prepare-upload";
                    Result resp = postJson(url, body);
                    if (resp.code == 403) {
                        if (cb != null) cb.onError("Transfer declined by receiver.");
                        return;
                    }
                    if (resp.code == 409) {
                        if (cb != null) cb.onError("Receiver is busy with another transfer.");
                        return;
                    }
                    if (resp.code != 200) {
                        if (cb != null) cb.onError("prepare-upload failed (HTTP " + resp.code + ")");
                        return;
                    }

                    JSONObject rj = new JSONObject(resp.body);
                    String sessionId = rj.getString("sessionId");
                    JSONObject tokens = rj.getJSONObject("files");

                    int sent = 0;
                    Iterator<String> it = tokens.keys();
                    while (it.hasNext()) {
                        String fid = it.next();
                        String token = tokens.optString(fid, null);
                        if (token == null || token.equals("null") || token.isEmpty()) continue;
                        Models.FileSpec fs = idToSpec.get(fid);
                        if (fs == null) continue;
                        int st = uploadFile(target, sessionId, fid, token, fs);
                        if (st == 200) sent++;
                        if (cb != null) cb.onProgress(sent, specs.size());
                    }
                    if (cb != null) cb.onDone(sent, specs.size());
                } catch (Exception e) {
                    Log.w(TAG, "send failed", e);
                    if (cb != null) cb.onError(e.getMessage());
                }
            }
        }, "localsend-send").start();
    }

    private List<Models.FileSpec> expand(List<Models.OutboxItem> items) {
        List<Models.FileSpec> out = new ArrayList<>();
        for (Models.OutboxItem it : items) {
            if (it.type == Models.OutboxItem.TYPE_FILE) {
                File f = new File(it.path);
                if (f.exists() && f.isFile()) {
                    out.add(new Models.FileSpec(f, f.getName(), f.length(), guessMime(f.getName())));
                }
            } else if (it.type == Models.OutboxItem.TYPE_APP) {
                List<ApkUtils.ApkFile> apks = ApkUtils.getAppApks(appContext, it.packageName);
                String sane = sanitize(it.label);
                for (ApkUtils.ApkFile a : apks) {
                    File f = new File(a.path);
                    if (!f.exists()) continue;
                    String name = (a.splitName == null)
                            ? (sane + ".apk")
                            : (sane + "-" + a.splitName);
                    out.add(new Models.FileSpec(f, name, f.length(), "application/vnd.android.package-archive"));
                }
            }
        }
        return out;
    }

    private int uploadFile(Models.DiscoveredDevice target, String sessionId, String fileId, String token, Models.FileSpec fs) {
        try {
            String url = "https://" + target.ip + ":" + target.port + Constants.API_V2 + "/upload"
                    + "?sessionId=" + sessionId + "&fileId=" + URLEncoder.encode(fileId, "UTF-8")
                    + "&token=" + URLEncoder.encode(token, "UTF-8");
            HttpsURLConnection con = (HttpsURLConnection) new URL(url).openConnection();
            con.setSSLSocketFactory(tls.getClientSocketFactory());
            con.setHostnameVerifier(DO_NOT_VERIFY);
            con.setRequestMethod("POST");
            con.setConnectTimeout(Constants.CONNECT_TIMEOUT_MS);
            con.setReadTimeout(0);
            con.setRequestProperty("Content-Type", fs.mime);
            setFixedLength(con, fs.size);
            con.setDoOutput(true);
            FileInputStream fis = new FileInputStream(fs.file);
            try {
                OutputStream os = con.getOutputStream();
                copy(fis, os, fs.size);
                os.flush();
            } finally {
                try { fis.close(); } catch (Exception ignored) { }
            }
            int code = con.getResponseCode();
            try { con.getInputStream().close(); } catch (Exception ignored) { }
            try { if (con.getErrorStream() != null) con.getErrorStream().close(); } catch (Exception ignored) { }
            return code;
        } catch (Exception e) {
            Log.w(TAG, "upload failed", e);
            return -1;
        }
    }

    private static final HostnameVerifier DO_NOT_VERIFY = new HostnameVerifier() {
        @Override
        public boolean verify(String hostname, javax.net.ssl.SSLSession session) {
            return true;
        }
    };

    private Result postJson(String url, JSONObject json) {
        Result r = new Result();
        HttpsURLConnection con = null;
        try {
            con = (HttpsURLConnection) new URL(url).openConnection();
            con.setSSLSocketFactory(tls.getClientSocketFactory());
            con.setHostnameVerifier(DO_NOT_VERIFY);
            con.setRequestMethod("POST");
            con.setConnectTimeout(Constants.CONNECT_TIMEOUT_MS);
            con.setReadTimeout(Constants.READ_TIMEOUT_MS);
            con.setRequestProperty("Content-Type", "application/json");
            byte[] data = json.toString().getBytes(UTF8);
            setFixedLength(con, data.length);
            con.setDoOutput(true);
            OutputStream os = con.getOutputStream();
            os.write(data);
            os.flush();
            os.close();
            r.code = con.getResponseCode();
            InputStream is = (r.code >= 200 && r.code < 300) ? con.getInputStream() : con.getErrorStream();
            r.body = readAll(is);
        } catch (Exception e) {
            Log.w(TAG, "postJson failed: " + url, e);
            r.code = -1;
            r.body = e.getMessage();
        } finally {
            if (con != null) con.disconnect();
        }
        return r;
    }

    private static class Result {
        int code;
        String body;
    }

    private static void setFixedLength(HttpsURLConnection con, long size) throws IOException {
        if (Build.VERSION.SDK_INT >= 19) {
            con.setFixedLengthStreamingMode(size);
        } else {
            con.setFixedLengthStreamingMode((int) size);
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private JSONObject buildDeviceInfo(boolean announce) {
        JSONObject info = new JSONObject();
        try {
        info.put("alias", alias);
        info.put("version", Constants.PROTOCOL_VERSION);
        info.put("deviceModel", Build.MANUFACTURER + " " + Build.MODEL);
        info.put("deviceType", "mobile");
        info.put("fingerprint", fingerprint);
        info.put("port", listenPort > 0 ? listenPort : Constants.PORT);
        info.put("protocol", "https");
        info.put("download", false);
        if (announce) info.put("announce", true);
        } catch (JSONException e) {
            Log.w(TAG, "device info", e);
        }
        return info;
    }

    private static byte[] readBytes(DataInputStream in, int length) throws IOException {
        if (length <= 0) return new byte[0];
        byte[] out = new byte[length];
        int off = 0;
        while (off < length) {
            int n = in.read(out, off, length - off);
            if (n < 0) break;
            off += n;
        }
        if (off == length) return out;
        byte[] trimmed = new byte[off];
        System.arraycopy(out, 0, trimmed, 0, off);
        return trimmed;
    }

    private static String readAll(InputStream is) {
        if (is == null) return "";
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
            return bos.toString("UTF-8");
        } catch (Exception e) {
            return "";
        } finally {
            try { is.close(); } catch (Exception ignored) { }
        }
    }

    private static long copy(InputStream in, OutputStream out, long limit) throws IOException {
        byte[] buf = new byte[Constants.CHUNK];
        long total = 0;
        boolean unlimited = limit <= 0;
        while (true) {
            int toRead = unlimited ? buf.length : (int) Math.min(buf.length, limit - total);
            if (toRead <= 0) break;
            int n = in.read(buf, 0, toRead);
            if (n < 0) break;
            out.write(buf, 0, n);
            total += n;
            if (!unlimited && total >= limit) break;
        }
        return total;
    }

    private static File safeFile(File dir, String name) {
        String base = sanitize(name);
        if (base.isEmpty()) base = "file";
        File f = new File(dir, base);
        if (!f.exists()) return f;
        String n = base;
        String ext = "";
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            n = base.substring(0, dot);
            ext = base.substring(dot);
        }
        int i = 1;
        while (f.exists()) {
            f = new File(dir, n + " (" + i + ")" + ext);
            i++;
        }
        return f;
    }

    private static String sanitize(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (Character.isLetterOrDigit(c) || c == '.' || c == '-' || c == '_' || c == ' ') sb.append(c);
            else sb.append('_');
        }
        return sb.toString().trim();
    }

    private static String guessMime(String name) {
        String mime = URLConnection.guessContentTypeFromName(name);
        if (mime == null) mime = "application/octet-stream";
        return mime;
    }

    // ------------------------------------------------------------------
    // HTTP response writers
    // ------------------------------------------------------------------

    private static void sendText(OutputStream out, int code, String text) throws IOException {
        byte[] b = (text != null ? text : "").getBytes(UTF8);
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(code).append(' ').append(statusText(code)).append("\r\n");
        h.append("Content-Type: text/plain\r\n");
        h.append("Content-Length: ").append(b.length).append("\r\n");
        h.append("Connection: close\r\n\r\n");
        out.write(h.toString().getBytes(UTF8));
        out.write(b);
        out.flush();
    }

    private static void sendJson(OutputStream out, int code, JSONObject obj) throws IOException {
        byte[] b = obj.toString().getBytes(UTF8);
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(code).append(' ').append(statusText(code)).append("\r\n");
        h.append("Content-Type: application/json\r\n");
        h.append("Content-Length: ").append(b.length).append("\r\n");
        h.append("Connection: close\r\n\r\n");
        out.write(h.toString().getBytes(UTF8));
        out.write(b);
        out.flush();
    }

    private static String statusText(int code) {
        switch (code) {
            case 200: return "OK";
            case 400: return "Bad Request";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 409: return "Conflict";
            case 500: return "Internal Server Error";
            default: return "Status";
        }
    }

    // ------------------------------------------------------------------
    // Listener dispatch (always on the main thread)
    // ------------------------------------------------------------------

    private void postDevices() {
        if (listener == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (listener != null) listener.onDevicesChanged();
            }
        });
    }

    private void postStatus() {
        if (listener == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (listener != null) listener.onStatusChanged();
            }
        });
    }

    private void postIncoming(final Models.PendingRequest req) {
        if (listener == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (listener != null) listener.onIncomingRequest(req);
            }
        });
    }

    private void postTransferComplete(final Models.ReceivedTransfer t) {
        if (listener == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (listener != null) listener.onTransferComplete(t);
            }
        });
    }

    private void postFileReceived(final Models.ReceivedTransfer t, final Models.ReceivedFile f) {
        if (listener == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (listener != null) listener.onFileReceived(t, f);
            }
        });
    }
}
