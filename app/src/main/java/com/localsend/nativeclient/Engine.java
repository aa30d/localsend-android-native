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

import java.io.ByteArrayOutputStream;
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
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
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

        /** Byte-level progress of an incoming transfer; {@code null} when it ended. */
        void onReceiveProgress(Models.Progress p);
    }

    public interface SendCallback {
        void onStart();

        void onError(String msg);

        void onProgress(int done, int total);

        /** Byte-level progress (throttled, called from the send thread). */
        void onBytes(Models.Progress p);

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
    /** SAF tree chosen in Settings (API 21+); null = save by path into {@link #saveDir}. */
    private volatile String saveTreeUri;
    /** Put single received files into Images/, Videos/, Apps/ … sub-folders. */
    private volatile boolean groupByType = true;
    private boolean autoAccept = true;

    private final Map<String, Models.DiscoveredDevice> devices = new ConcurrentHashMap<>();
    private final Map<String, Long> lastRegistered = new ConcurrentHashMap<>();

    private volatile boolean running = false;
    private MulticastSocket mcSocket;
    private Thread mcThread;
    private Thread announceThread;
    private WifiManager.MulticastLock multicastLock;

    private java.net.ServerSocket serverSocket;

    /** Encryption setting: HTTPS server (default) or plain HTTP, like the official app. */
    private volatile boolean https = true;
    /** Fingerprint of the last client certificate a sender presented (self-test only). */
    static volatile String lastClientCertFingerprint;
    private int listenPort = -1;
    private Thread serverThread;

    // Receive session state.
    private final Object sessionLock = new Object();
    private String sessionId;
    private String senderIp;
    private Map<String, String> fileTokens;
    private Map<String, JSONObject> fileMeta;
    private Models.ReceivedTransfer currentTransfer;
    private volatile RateMeter receiveMeter;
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

    public void setSaveTreeUri(String uri) {
        this.saveTreeUri = uri;
    }

    public void setGroupByType(boolean v) {
        this.groupByType = v;
    }

    /** The receive session in progress (null when idle). */
    public Models.ReceivedTransfer getCurrentTransfer() {
        synchronized (sessionLock) {
            return currentTransfer;
        }
    }

    public interface AddCallback {
        /** {@code device} is null on failure; {@code error} then says why. */
        void onResult(Models.DiscoveredDevice device, String error);
    }

    /**
     * Adds a device by address, like "send to IP" in the official app: POST /register to it
     * (HTTPS, then plain HTTP for peers running with encryption off).
     */
    public void addDeviceByIp(final String ip, final int port, final AddCallback cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                String err = null;
                for (String proto : new String[]{"https", "http"}) {
                    Result r = postJson(baseUrl(proto, ip, port) + "/register", buildDeviceInfo(false),
                            4000, 6000, true);
                    if (r.code == 200) {
                        onRegisterResponse(ip, port, proto, r, null);
                        for (Models.DiscoveredDevice d : devices.values()) {
                            if (ip.equals(d.ip) && d.port == port) {
                                if (cb != null) cb.onResult(d, null);
                                return;
                            }
                        }
                        err = L.s(R.string.err_no_identity);
                        break;
                    }
                    if (err == null) err = r.code == -1 ? r.body : "HTTP " + r.code;
                }
                if (cb != null) cb.onResult(null, err);
            }
        }, "localsend-add-ip").start();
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
            https = LocalSendApp.getEncryption();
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
                java.net.ServerSocket ss;
                if (!https) {
                    // Encryption off: plain HTTP, announced as "protocol": "http".
                    ss = new java.net.ServerSocket();
                    ss.setReuseAddress(true);
                    ss.bind(new InetSocketAddress(p));
                } else {
                    SSLServerSocket sss = (SSLServerSocket) ssf.createServerSocket(p);
                    sss.setReuseAddress(true);
                    TlsManager.enableAllProtocols(sss);
                    // Like the official app, ask senders for their certificate (optional).
                    sss.setWantClientAuth(true);
                    ss = sss;
                }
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
                    String n = nif.getName() == null ? "" : nif.getName().toLowerCase(java.util.Locale.US);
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

    /** Burst a few announcements (+ HTTP subnet scan) so the UI can refresh immediately. */
    public void discover(final long timeoutMs) {
        scanSubnet();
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
                        String proto = o.optString("protocol", "https");
                        String ip = dp.getAddress().getHostAddress();
                        addDevice(fp, ip, port, o);
                        // Spec 3.1: only reply when announce == true ("announcement" in v1).
                        if (o.optBoolean("announce", false) || o.optBoolean("announcement", false)) {
                            respondToAnnouncement(ip, port, proto, fp);
                        }
                    } catch (Exception e) {
                        Log.w(TAG, "bad announcement: " + e.getMessage());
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

    /**
     * Spec 3.1 response: POST our info to the announcer's /register (its reply carries its
     * info too); if that fails, fall back to a multicast reply with announce=false.
     */
    private void respondToAnnouncement(final String ip, final int port, final String proto, final String announcedFp) {
        long now = System.currentTimeMillis();
        Long last = lastRegistered.get(ip);
        if (last != null && now - last < 2000) return;
        lastRegistered.put(ip, now);
        new Thread(new Runnable() {
            @Override
            public void run() {
                Result r = postJson(baseUrl(proto, ip, port) + "/register", buildDeviceInfo(false),
                        3000, 5000, true);
                if (r.code == 200) {
                    onRegisterResponse(ip, port, proto, r, announcedFp);
                } else {
                    sendAnnouncement(false);
                }
            }
        }, "localsend-register").start();
    }

    /** Adds the peer described by a /register response (spec 3.1 / 3.2). */
    private void onRegisterResponse(String ip, int port, String proto, Result r, String knownFp) {
        JSONObject info;
        try {
            info = new JSONObject(r.body == null ? "" : r.body);
        } catch (Exception e) {
            info = new JSONObject();
        }
        String fp = knownFp;
        if (fp == null || fp.isEmpty()) fp = info.optString("fingerprint", "");
        if (fp.isEmpty() && r.certFingerprint != null) fp = r.certFingerprint;
        if (fp.isEmpty() || fp.equals(fingerprint)) return;
        if (r.certFingerprint != null && r.certFingerprint.equals(fingerprint)) return; // ourselves
        try {
            if (!info.has("port")) info.put("port", port);
            // The protocol that actually answered, not what the body claims.
            info.put("protocol", proto);
        } catch (JSONException ignored) { }
        addDevice(fp, ip, port, info);
    }

    private volatile boolean scanning;

    public boolean isScanning() {
        return scanning;
    }

    /**
     * Spec 3.2 "HTTP legacy mode": POST /register to every address of the local /24
     * subnets. Finds peers on networks that drop multicast (common on guest Wi-Fi,
     * some routers and hotspots).
     */
    public void scanSubnet() {
        if (scanning || !running) return;
        scanning = true;
        postStatus();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Set<String> own = new HashSet<>();
                    Set<String> targets = new java.util.LinkedHashSet<>();
                    for (NetworkInterface nif : lanInterfaces()) {
                        for (InetAddress a : Collections.list(nif.getInetAddresses())) {
                            if (!(a instanceof Inet4Address)) continue;
                            own.add(a.getHostAddress());
                            byte[] b = a.getAddress();
                            String prefix = (b[0] & 0xff) + "." + (b[1] & 0xff) + "." + (b[2] & 0xff) + ".";
                            for (int i = 1; i < 255; i++) targets.add(prefix + i);
                        }
                    }
                    targets.removeAll(own);
                    if (targets.isEmpty()) return;
                    final JSONObject info = buildDeviceInfo(false);
                    java.util.concurrent.ExecutorService ex = java.util.concurrent.Executors.newFixedThreadPool(32);
                    for (final String ip : targets) {
                        ex.execute(new Runnable() {
                            @Override
                            public void run() {
                                if (!running) return;
                                String proto = "https";
                                Result r = postJson(baseUrl(proto, ip, Constants.PORT) + "/register",
                                        info, 800, 3000, true);
                                if (r.code == -1 && r.wrongProtocol && running) {
                                    proto = "http"; // peer has encryption turned off
                                    r = postJson(baseUrl(proto, ip, Constants.PORT) + "/register", info, 800, 3000, true);
                                }
                                if (r.code == 200) onRegisterResponse(ip, Constants.PORT, proto, r, null);
                            }
                        });
                    }
                    ex.shutdown();
                    ex.awaitTermination(90, TimeUnit.SECONDS);
                } catch (Exception e) {
                    Log.w(TAG, "subnet scan: " + e.getMessage());
                } finally {
                    scanning = false;
                    postDevices();
                    postStatus();
                }
            }
        }, "localsend-scan").start();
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
        for (Map.Entry<String, Models.DiscoveredDevice> e : devices.entrySet()) {
            Models.DiscoveredDevice o = e.getValue();
            if (!e.getKey().equals(fp) && ip.equals(o.ip) && port == o.port) devices.remove(e.getKey());
        }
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
                    final java.net.Socket sock = serverSocket.accept();
                    if (sock instanceof SSLSocket) TlsManager.enableAllProtocols((SSLSocket) sock);
                    sock.setSoTimeout(Constants.READ_TIMEOUT_MS);
                    new Thread(new ConnectionHandler(sock), "localsend-conn").start();
                } catch (IOException e) {
                    if (running) Log.w(TAG, "accept error", e);
                }
            }
        }
    }

    private final class ConnectionHandler implements Runnable {
        private final java.net.Socket socket;

        ConnectionHandler(java.net.Socket socket) {
            this.socket = socket;
        }

        @Override
        public void run() {
            OutputStream out = null;
            try {
                if (socket instanceof SSLSocket) rememberClientCert((SSLSocket) socket);
                InputStream in = socket.getInputStream();
                out = socket.getOutputStream();
                HttpIo.Request req = HttpIo.read(in);
                if (req == null) {
                    respondMessage(out, 400, "Bad request");
                    return;
                }
                if (req.expectsContinue()) HttpIo.writeContinue(out);
                route(req, out, socket.getInetAddress().getHostAddress());
            } catch (Exception e) {
                Log.w(TAG, "handler error: " + e);
                if (out != null) {
                    try { respondMessage(out, 500, "Unknown error by receiver"); } catch (Exception ignored) { }
                }
            } finally {
                if (out != null) {
                    try { out.flush(); } catch (Exception ignored) { }
                }
                try { socket.close(); } catch (Exception ignored) { }
            }
        }
    }

    private static void rememberClientCert(SSLSocket s) {
        try {
            java.security.cert.Certificate[] c = s.getSession().getPeerCertificates();
            if (c != null && c.length > 0) {
                lastClientCertFingerprint = toHex(MessageDigest.getInstance("SHA-256").digest(c[0].getEncoded()));
            }
        } catch (Exception ignored) {
            // No client certificate (older senders): fine, it is optional.
        }
    }

    private void route(HttpIo.Request req, OutputStream out, String ip) throws Exception {
        String p = req.path.toLowerCase(Locale.US);
        while (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        boolean post = "POST".equals(req.method);
        boolean get = "GET".equals(req.method);

        if (p.equals("/api/localsend/v2/info") || p.equals("/api/localsend/v1/info")) {
            if (!get && !post) { respondMessage(out, 405, "Method not allowed"); return; }
            HttpIo.drain(req, 64 * 1024);
            sendJson(out, 200, buildDeviceInfo(false));
        } else if (p.equals("/api/localsend/v2/register") || p.equals("/api/localsend/v1/register")) {
            if (!post) { respondMessage(out, 405, "Method not allowed"); return; }
            handleRegister(req, out, ip);
        } else if (p.equals("/api/localsend/v2/prepare-upload") || p.equals("/api/localsend/v1/send-request")) {
            if (!post) { respondMessage(out, 405, "Method not allowed"); return; }
            handlePrepareUpload(req, out, ip, p.contains("/v2/"));
        } else if (p.equals("/api/localsend/v2/upload") || p.equals("/api/localsend/v1/send")) {
            if (!post) { respondMessage(out, 405, "Method not allowed"); return; }
            handleUpload(req, out, ip);
        } else if (p.equals("/api/localsend/v2/cancel") || p.equals("/api/localsend/v1/cancel")) {
            if (!post) { respondMessage(out, 405, "Method not allowed"); return; }
            handleCancel(req, out, ip);
        } else if (p.equals("/api/localsend/v2/prepare-download") || p.equals("/api/localsend/v2/download")) {
            // We advertise download=false: the reverse-transfer API is not offered.
            respondMessage(out, 403, "Rejected");
        } else {
            respondMessage(out, 404, "Not found");
        }
    }

    private static void respondMessage(OutputStream out, int code, String message) throws IOException {
        JSONObject o = new JSONObject();
        try {
            o.put("message", message);
        } catch (JSONException ignored) { }
        sendJson(out, code, o);
    }

    // ------------------------------------------------------------------
    // Receive handlers (spec section 3 + 4)
    // ------------------------------------------------------------------

    /** Spec 3.1/3.2: remember the caller and answer with our own info as JSON. */
    private void handleRegister(HttpIo.Request req, OutputStream out, String ip) throws IOException {
        JSONObject o;
        try {
            o = new JSONObject(new String(HttpIo.readBody(req, 64 * 1024), UTF8));
        } catch (Exception e) {
            respondMessage(out, 400, "Invalid body");
            return;
        }
        String fp = o.optString("fingerprint", "");
        if (!fp.isEmpty() && !fp.equals(fingerprint)) {
            addDevice(fp, ip, o.optInt("port", Constants.PORT), o);
        }
        sendJson(out, 200, buildDeviceInfo(false));
    }

    /** A session whose sender went silent (crash, network loss) must not block us forever. */
    private static final long SESSION_IDLE_MS = 60000;
    private volatile long sessionLastActivity;
    private int activeUploads;
    private boolean sessionPendingDecision;
    private final Set<String> finishedFiles = new HashSet<>();

    /** Caller holds sessionLock. Returns a transfer to announce (or null). */
    private Models.ReceivedTransfer expireStaleSessionLocked() {
        if (sessionId != null && activeUploads == 0
                && System.currentTimeMillis() - sessionLastActivity > SESSION_IDLE_MS) {
            Log.w(TAG, "session " + sessionId + " expired (sender idle)");
            return finishSessionLocked();
        }
        return null;
    }

    /** Caller holds sessionLock. Ends the session; keeps it in history if anything arrived. */
    private Models.ReceivedTransfer finishSessionLocked() {
        Models.ReceivedTransfer t = currentTransfer;
        sessionId = null;
        senderIp = null;
        fileTokens = null;
        fileMeta = null;
        currentTransfer = null;
        if (receiveMeter != null) {
            receiveMeter = null;
            postReceiveProgress(null);
        }
        finishedFiles.clear();
        activeUploads = 0;
        if (t != null && !t.files.isEmpty()) {
            transfers.add(0, t);
            return t;
        }
        return null;
    }

    private void announceFinished(Models.ReceivedTransfer t) {
        if (t != null) postTransferComplete(t);
        postStatus();
    }

    private void handlePrepareUpload(HttpIo.Request req, OutputStream out, String ip, boolean isV2)
            throws IOException, JSONException {
        JSONObject files;
        JSONObject info;
        try {
            JSONObject o = new JSONObject(new String(HttpIo.readBody(req, 16 * 1024 * 1024), UTF8));
            files = o.getJSONObject("files");
            info = o.optJSONObject("info");
            Iterator<String> it = files.keys();
            while (it.hasNext()) {
                JSONObject f = files.getJSONObject(it.next());
                if (!f.has("fileName") || !f.has("size")) throw new JSONException("file without fileName/size");
            }
        } catch (Exception e) {
            respondMessage(out, 400, "Invalid body");
            return;
        }
        if (files.length() == 0) {
            HttpIo.respond(out, 204, null, null); // Finished (no file transfer needed)
            return;
        }
        String senderName = info != null ? info.optString("alias", "Unknown") : "Unknown";
        String senderFp = info != null ? info.optString("fingerprint", "") : "";
        if (info != null && !senderFp.isEmpty() && !senderFp.equals(fingerprint)) {
            // Make the sender reachable for replies (chat), even if discovery missed it.
            addDevice(senderFp, ip, info.optInt("port", Constants.PORT), info);
        }

        // A text message (official app: exactly one text/plain file carrying a "preview").
        // It needs no upload: show it and answer 204 like the official receiver.
        if (files.length() == 1) {
            JSONObject f = files.getJSONObject(files.keys().next());
            String ft = f.optString("fileType", "");
            if ((ft.equals("text/plain") || ft.equals("text")) && !f.isNull("preview")
                    && f.optString("preview", "").length() > 0) {
                Models.ReceivedTransfer msg = new Models.ReceivedTransfer();
                msg.sessionId = UUID.randomUUID().toString();
                fillSender(msg, senderName, ip, senderFp, info);
                msg.text = f.optString("preview", "");
                msg.time = System.currentTimeMillis();
                msg.complete = true;
                synchronized (sessionLock) {
                    transfers.add(0, msg);
                }
                HttpIo.respond(out, 204, null, null);
                postTransferComplete(msg);
                return;
            }
        }

        Models.ReceivedTransfer expired;
        synchronized (sessionLock) {
            expired = expireStaleSessionLocked();
            if (sessionId != null || sessionPendingDecision) {
                respondMessage(out, 409, "Blocked by another session");
                return;
            }
            sessionPendingDecision = true;
        }
        if (expired != null) announceFinished(expired);

        try {
            Models.PendingRequest pr = new Models.PendingRequest();
            pr.id = UUID.randomUUID().toString();
            pr.senderName = senderName;
            pr.senderIp = ip;
            pr.senderFingerprint = senderFp;
            pr.files = files;
            Iterator<String> sz = files.keys();
            while (sz.hasNext()) pr.totalSize += files.getJSONObject(sz.next()).optLong("size", 0);

            if (!autoAccept) {
                pending.put(pr.id, pr);
                postIncoming(pr);
                try {
                    pr.latch.await(60, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                pending.remove(pr.id);
                postStatus();
                if (!pr.decided.get() || !pr.accepted) {
                    respondMessage(out, 403, "Rejected");
                    return;
                }
            }

            String sid = UUID.randomUUID().toString();
            Map<String, String> tokens = new HashMap<>();
            Map<String, JSONObject> meta = new HashMap<>();
            long total = 0;
            Iterator<String> it = files.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONObject m = files.getJSONObject(k);
                tokens.put(k, UUID.randomUUID().toString());
                meta.put(k, m);
                total += m.optLong("size", 0);
            }

            synchronized (sessionLock) {
                sessionId = sid;
                senderIp = ip;
                fileTokens = tokens;
                fileMeta = meta;
                finishedFiles.clear();
                activeUploads = 0;
                sessionLastActivity = System.currentTimeMillis();
                currentTransfer = new Models.ReceivedTransfer();
                currentTransfer.sessionId = sid;
                fillSender(currentTransfer, senderName, ip, senderFp, info);
                currentTransfer.time = System.currentTimeMillis();
                currentTransfer.fileCount = files.length();
                currentTransfer.totalSize = total;
                receiveMeter = new RateMeter(false, senderName, total, files.length());
            }

            JSONObject resp = new JSONObject();
            if (isV2) {
                JSONObject t = new JSONObject();
                for (Map.Entry<String, String> e : tokens.entrySet()) t.put(e.getKey(), e.getValue());
                resp.put("sessionId", sid);
                resp.put("files", t);
            } else {
                for (Map.Entry<String, String> e : tokens.entrySet()) resp.put(e.getKey(), e.getValue());
            }
            sendJson(out, 200, resp);
            postStatus();
        } finally {
            synchronized (sessionLock) {
                sessionPendingDecision = false;
            }
        }
    }

    private static void fillSender(Models.ReceivedTransfer t, String name, String ip, String fp, JSONObject info) {
        t.senderName = name;
        t.senderIp = ip;
        t.senderFingerprint = fp;
        if (info != null) {
            t.senderDeviceType = info.optString("deviceType", null);
            t.senderDeviceModel = info.optString("deviceModel", null);
            t.senderPort = info.optInt("port", Constants.PORT);
            t.senderProtocol = info.optString("protocol", "https");
        } else {
            t.senderPort = Constants.PORT;
            t.senderProtocol = "https";
        }
    }

    private void handleUpload(HttpIo.Request req, OutputStream out, String ip) throws IOException {
        String sid = req.query.get("sessionId");
        String fid = req.query.get("fileId");
        String token = req.query.get("token");
        // v2 sends sessionId+fileId+token; legacy v1 (/send) only fileId+token.
        if (isEmpty(fid) || isEmpty(token) || (sid != null && sid.isEmpty())) {
            respondMessage(out, 400, "Missing parameters");
            return;
        }

        JSONObject meta;
        String activeSid;
        Models.ReceivedTransfer expired;
        synchronized (sessionLock) {
            expired = expireStaleSessionLocked();
            if (sessionId == null) {
                respondMessage(out, 403, "Invalid token or IP address");
                if (expired != null) announceFinished(expired);
                return;
            }
            if (sid != null && !sid.equals(sessionId)) {
                respondMessage(out, 409, "Blocked by another session");
                return;
            }
            if (!ip.equals(senderIp)) {
                respondMessage(out, 403, "Invalid token or IP address");
                return;
            }
            String expected = fileTokens.get(fid);
            if (expected == null || !expected.equals(token) || finishedFiles.contains(fid)) {
                respondMessage(out, 403, "Invalid token or IP address");
                return;
            }
            meta = fileMeta.get(fid);
            activeSid = sessionId;
            activeUploads++;
            sessionLastActivity = System.currentTimeMillis();
        }

        String fname = meta.optString("fileName", fid);
        String fmime = meta.optString("fileType", null);
        String sha = meta.isNull("sha256") ? null : meta.optString("sha256", null);
        if (sha != null && sha.trim().isEmpty()) sha = null;

        Dest dest = null;
        long copied = 0;
        int failCode = 0;
        try {
            dest = openDestination(fname, fmime);
            MessageDigest md = sha != null ? MessageDigest.getInstance("SHA-256") : null;
            byte[] buf = new byte[Constants.CHUNK];
            int n;
            RateMeter meter = receiveMeter;
            if (meter != null) meter.setCurrentFile(fname);
            try {
                while ((n = req.body.read(buf)) != -1) {
                    dest.out.write(buf, 0, n);
                    if (md != null) md.update(buf, 0, n);
                    copied += n;
                    sessionLastActivity = System.currentTimeMillis();
                    if (meter != null && meter.add(n)) postReceiveProgress(meter.snapshot());
                }
            } finally {
                dest.out.close();
            }
            if (md != null && !toHex(md.digest()).equalsIgnoreCase(sha.trim())) {
                Log.w(TAG, "sha256 mismatch for " + fname);
                failCode = 422;
            }
        } catch (Exception e) {
            Log.w(TAG, "upload of " + fname + " failed: " + e);
            failCode = 500;
        }

        Models.ReceivedTransfer done = null;
        Models.ReceivedTransfer tr = null;
        Models.ReceivedFile rf = null;
        synchronized (sessionLock) {
            activeUploads = Math.max(0, activeUploads - 1);
            sessionLastActivity = System.currentTimeMillis();
            boolean stillActive = activeSid.equals(sessionId);
            if (failCode == 0 && !stillActive) failCode = 409; // cancelled meanwhile
            if (failCode == 0) {
                rf = new Models.ReceivedFile();
                rf.name = dest.name;
                rf.size = copied;
                rf.file = dest.file;
                rf.uri = dest.uri;
                rf.mime = fmime;
                tr = currentTransfer;
                tr.files.add(rf);
                finishedFiles.add(fid);
                if (receiveMeter != null) {
                    receiveMeter.fileDone();
                    postReceiveProgress(receiveMeter.snapshot());
                }
                if (finishedFiles.size() >= fileTokens.size()) done = finishSessionLocked();
            }
        }
        if (failCode != 0) {
            if (dest != null) dest.delete(appContext);
            respondMessage(out, failCode, failCode == 422 ? "Checksum mismatch (sha256)"
                    : failCode == 409 ? "Blocked by another session" : "Unknown error by receiver");
            return;
        }
        if (dest.file != null) scanMedia(dest.file);
        HttpIo.respond(out, 200, null, null);
        postFileReceived(tr, rf);
        if (done != null) announceFinished(done);
    }

    private void handleCancel(HttpIo.Request req, OutputStream out, String ip) throws IOException {
        String sid = req.query.get("sessionId");
        Models.ReceivedTransfer t = null;
        boolean cancelled = false;
        synchronized (sessionLock) {
            if (sessionId != null && (sid == null || sid.equals(sessionId))
                    && (senderIp == null || senderIp.equals(ip))) {
                t = finishSessionLocked();
                cancelled = true;
            }
        }
        HttpIo.respond(out, 200, null, null);
        if (cancelled) announceFinished(t);
    }

    private static boolean isEmpty(String s) {
        return s == null || s.isEmpty();
    }

    // ------------------------------------------------------------------
    // Storage
    // ------------------------------------------------------------------

    private static final class Dest {
        final File file;   // saved by path, or null
        final String uri;  // saved through SAF, or null
        final String name;
        final OutputStream out;

        Dest(File file, OutputStream out) {
            this.file = file;
            this.uri = null;
            this.name = file.getName();
            this.out = out;
        }

        Dest(String uri, String name, OutputStream out) {
            this.file = null;
            this.uri = uri;
            this.name = name;
            this.out = out;
        }

        void delete(Context c) {
            if (file != null) file.delete();
            if (uri != null) SafStorage.delete(c, uri);
        }
    }

    /** App-private fallback when the public Download/LocalSend folder isn't writable. */
    private File fallbackDir() {
        File base = appContext.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS);
        if (base == null) base = appContext.getFilesDir();
        return new File(base, "LocalSend");
    }

    /**
     * Splits a received "fileName" into safe path segments. Folder transfers send relative
     * paths ("Photos/2024/a.jpg"); ".." and empty segments are dropped so nothing can
     * escape the save folder.
     */
    static List<String> safeSegments(String name) {
        List<String> out = new ArrayList<>();
        if (name != null) {
            for (String part : name.replace('\\', '/').split("/")) {
                String p = sanitize(part);
                if (p.isEmpty() || p.equals(".") || p.equals("..")) continue;
                while (p.startsWith(".")) p = p.substring(1); // no hidden files / ".." remnants
                if (p.isEmpty()) continue;
                out.add(p);
                if (out.size() > 32) break;
            }
        }
        if (out.isEmpty()) out.add("file");
        return out;
    }

    /**
     * Opens a new file for {@code name} in the save folder: inside its sub-folders for folder
     * transfers, else in the per-type folder (Images/, Apps/ …) when grouping is on. Uses the
     * SAF folder from Settings if one was chosen. Picks "name (n).ext" on collisions. Under
     * scoped storage, files of other apps in Download/ can be invisible yet still block a
     * name, so open failures move on to the next name, and finally to the app folder.
     */
    private Dest openDestination(String name, String mime) throws IOException {
        List<String> dirs = safeSegments(name);
        String base = dirs.remove(dirs.size() - 1);
        if (dirs.isEmpty() && groupByType) dirs.add(FileKinds.folderName(FileKinds.of(base, mime)));

        String tree = saveTreeUri;
        if (tree != null && Build.VERSION.SDK_INT >= 21) {
            try {
                String uri = SafStorage.createFile(appContext, tree, dirs, base);
                OutputStream os = appContext.getContentResolver().openOutputStream(android.net.Uri.parse(uri));
                if (os == null) throw new IOException("provider returned no stream");
                return new Dest(uri, SafStorage.displayName(appContext, uri, base),
                        new java.io.BufferedOutputStream(os, Constants.CHUNK));
            } catch (Exception e) {
                Log.w(TAG, "cannot write to the chosen folder, using a local one: " + e);
            }
        }

        String stem = base;
        String ext = "";
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            stem = base.substring(0, dot);
            ext = base.substring(dot);
        }
        IOException last = null;
        File primary = saveDir;
        File fallback = fallbackDir();
        File[] roots = (primary == null || primary.equals(fallback))
                ? new File[]{fallback} : new File[]{primary, fallback};
        for (File root : roots) {
            File dir = root;
            for (String d : dirs) dir = new File(dir, d);
            dir.mkdirs();
            int failures = 0;
            for (int i = 0; i < 1000 && failures < 5; i++) {
                File f = new File(dir, i == 0 ? base : stem + " (" + i + ")" + ext);
                if (f.exists()) continue;
                try {
                    return new Dest(f, new java.io.BufferedOutputStream(new FileOutputStream(f), Constants.CHUNK));
                } catch (IOException e) {
                    last = e;
                    failures++;
                }
            }
            Log.w(TAG, "cannot write to " + dir + (last != null ? ": " + last.getMessage() : ""));
        }
        throw last != null ? last : new IOException("no writable folder");
    }

    /** Makes received files show up in Downloads/Files apps and over USB (MTP). */
    private void scanMedia(File f) {
        try {
            android.media.MediaScannerConnection.scanFile(appContext,
                    new String[]{f.getAbsolutePath()}, null, null);
        } catch (Exception ignored) { }
    }

    private static String toHex(byte[] d) {
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format(java.util.Locale.US, "%02x", b));
        return sb.toString();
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
                String sessionId = null;
                boolean finished = false;
                // Speak the protocol the receiver uses *now*: it may have switched encryption
                // since we last saw it, and saved conversations remember the old one.
                Result reach = resolveProtocol(target);
                if (reach != null) {
                    if (cb != null) cb.onError(L.s(R.string.cannot_reach, target.alias) + ": " + reach.body);
                    return;
                }
                String base = baseUrl(target.protocol, target.ip, target.port);
                try {
                    List<Models.FileSpec> specs = expand(items);
                    if (specs.isEmpty()) {
                        if (cb != null) cb.onError(L.s(R.string.err_nothing_to_send));
                        return;
                    }
                    if (cb != null) cb.onStart();

                    JSONObject filesMeta = new JSONObject();
                    Map<String, Models.FileSpec> idToSpec = new HashMap<>();
                    java.text.SimpleDateFormat iso = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
                    iso.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                    for (Models.FileSpec fs : specs) {
                        String fid = UUID.randomUUID().toString();
                        JSONObject m = new JSONObject();
                        m.put("id", fid);
                        m.put("fileName", fs.name);
                        m.put("size", fs.size);
                        m.put("fileType", fs.mime);
                        m.put("sha256", JSONObject.NULL);
                        m.put("preview", fs.preview != null ? fs.preview : JSONObject.NULL);
                        long mod = fs.modified;
                        if (mod > 0) {
                            JSONObject md = new JSONObject();
                            md.put("modified", iso.format(new java.util.Date(mod)));
                            m.put("metadata", md);
                        }
                        filesMeta.put(fid, m);
                        idToSpec.put(fid, fs);
                    }

                    JSONObject body = new JSONObject();
                    body.put("info", buildDeviceInfo(false));
                    body.put("files", filesMeta);

                    // The receiver may show an accept dialog: allow plenty of time.
                    Result resp = postJson(base + "/prepare-upload", body,
                            Constants.CONNECT_TIMEOUT_MS, 120000, false);
                    if (resp.code == -1 && resp.wrongProtocol) {
                        // The receiver may have switched encryption on/off since we last saw it.
                        String other = otherProtocol(target.protocol);
                        Result probe = postJson(baseUrl(other, target.ip, target.port) + "/register",
                                buildDeviceInfo(false), Constants.CONNECT_TIMEOUT_MS, 5000, true);
                        if (probe.code == 200) {
                            Log.i(TAG, target.ip + " now uses " + other);
                            target.protocol = other;
                            base = baseUrl(other, target.ip, target.port);
                            resp = postJson(base + "/prepare-upload", body, Constants.CONNECT_TIMEOUT_MS, 120000, false);
                        }
                    }
                    switch (resp.code) {
                        case 200:
                            break;
                        case 204:
                            finished = true;
                            if (cb != null) cb.onDone(specs.size(), specs.size());
                            return;
                        case 401:
                            if (cb != null) cb.onError(L.s(R.string.err_pin));
                            return;
                        case 403:
                            if (cb != null) cb.onError(L.s(R.string.err_declined));
                            return;
                        case 409:
                            if (cb != null) cb.onError(L.s(R.string.err_busy));
                            return;
                        case 429:
                            if (cb != null) cb.onError(L.s(R.string.err_too_many));
                            return;
                        case -1:
                            if (cb != null) cb.onError(L.s(R.string.cannot_reach, target.alias) + ": " + resp.body);
                            return;
                        default:
                            if (cb != null) cb.onError(L.s(R.string.err_prepare, String.valueOf(resp.code)));
                            return;
                    }

                    JSONObject rj = new JSONObject(resp.body);
                    sessionId = rj.getString("sessionId");
                    JSONObject tokens = rj.optJSONObject("files");
                    if (tokens == null) tokens = new JSONObject();

                    // Receiver may accept only some files (partial accept).
                    int accepted = 0;
                    long acceptedBytes = 0;
                    Iterator<String> ci = tokens.keys();
                    while (ci.hasNext()) {
                        String fid = ci.next();
                        Models.FileSpec fs = idToSpec.get(fid);
                        if (fs == null || tokens.isNull(fid) || tokens.optString(fid, "").isEmpty()) continue;
                        accepted++;
                        acceptedBytes += fs.size;
                    }
                    RateMeter meter = new RateMeter(true, target.alias, acceptedBytes, accepted);
                    if (cb != null) cb.onBytes(meter.snapshot());
                    int sent = 0;
                    Iterator<String> it = tokens.keys();
                    while (it.hasNext()) {
                        String fid = it.next();
                        String token = tokens.isNull(fid) ? null : tokens.optString(fid, null);
                        if (token == null || token.isEmpty()) continue;
                        Models.FileSpec fs = idToSpec.get(fid);
                        if (fs == null) continue;
                        meter.setCurrentFile(fs.name);
                        int st = uploadFile(base, sessionId, fid, token, fs, meter, cb);
                        if (st == 200 || st == 204) {
                            sent++;
                            meter.fileDone();
                        } else if (st == 403 || st == 409) {
                            if (cb != null) cb.onError(L.s(R.string.err_aborted, String.valueOf(st)));
                            return;
                        } else {
                            if (cb != null) cb.onError(L.s(R.string.err_upload, fs.name, String.valueOf(st)));
                            return;
                        }
                        if (cb != null) {
                            cb.onBytes(meter.snapshot());
                            cb.onProgress(sent, accepted);
                        }
                    }
                    finished = sent == accepted;
                    if (cb != null) cb.onDone(sent, accepted);
                } catch (Exception e) {
                    Log.w(TAG, "send failed", e);
                    if (cb != null) cb.onError(describeError(e));
                } finally {
                    // Spec 4.3: tell the receiver to drop an unfinished session.
                    if (sessionId != null && !finished) {
                        try {
                            postJson(base + "/cancel?sessionId=" + URLEncoder.encode(sessionId, "UTF-8"),
                                    null, Constants.CONNECT_TIMEOUT_MS, 5000, true);
                        } catch (Exception ignored) { }
                    }
                }
            }
        }, "localsend-send").start();
    }

    private List<Models.FileSpec> expand(List<Models.OutboxItem> items) throws IOException {
        List<Models.FileSpec> out = new ArrayList<>();
        for (Models.OutboxItem it : items) {
            if (it.type == Models.OutboxItem.TYPE_FILE) {
                File f = new File(it.path);
                if (f.exists() && f.isFile()) {
                    out.add(new Models.FileSpec(f, f.getName(), f.length(), guessMime(f.getName())));
                }
            } else if (it.type == Models.OutboxItem.TYPE_URI) {
                Models.FileSpec fs = specForUri(it);
                out.add(fs);
            } else if (it.type == Models.OutboxItem.TYPE_TEXT) {
                byte[] data = (it.text == null ? "" : it.text).getBytes(UTF8);
                Models.FileSpec fs = new Models.FileSpec(null, UUID.randomUUID() + ".txt", data.length, "text/plain");
                fs.data = data;
                fs.preview = it.text;
                out.add(fs);
            } else if (it.type == Models.OutboxItem.TYPE_FOLDER) {
                // Relative names ("Folder/sub/file") make receivers rebuild the tree.
                String root = sanitizeSegment(it.label);
                if (it.uri != null && Build.VERSION.SDK_INT >= 21) {
                    SafStorage.listTree(appContext, it.uri, root, out);
                } else if (it.path != null) {
                    walk(new File(it.path), root, out, 0);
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
                // Expansion files keep their standard names so the receiver can put them back.
                for (File obb : ApkUtils.obbFiles(it.packageName)) {
                    out.add(new Models.FileSpec(obb, obb.getName(), obb.length(), "application/octet-stream"));
                }
            }
        }
        return out;
    }

    private static void walk(File dir, String prefix, List<Models.FileSpec> out, int depth) {
        File[] list = dir.listFiles();
        if (list == null || depth > 32) return;
        java.util.Arrays.sort(list);
        for (File f : list) {
            String name = prefix + "/" + f.getName();
            if (f.isDirectory()) {
                walk(f, name, out, depth + 1);
            } else if (f.isFile() && f.canRead()) {
                out.add(new Models.FileSpec(f, name, f.length(), guessMime(f.getName())));
            }
        }
    }

    /** A folder name usable as the first segment of a relative path. */
    static String sanitizeSegment(String s) {
        String r = s == null ? "" : s.replace('/', '_').replace('\\', '_').trim();
        return r.isEmpty() ? "Folder" : r;
    }

    /** Builds an upload spec for a content URI; counts the bytes if the provider didn't say. */
    private Models.FileSpec specForUri(Models.OutboxItem it) throws IOException {
        String name = it.label != null && !it.label.isEmpty() ? it.label : "file";
        String mime = it.mime != null ? it.mime : guessMime(name);
        long size = it.size;
        if (size < 0) {
            InputStream in = openSource(it.uri);
            try {
                size = copy(in, new OutputStream() {
                    @Override public void write(int b) { }
                    @Override public void write(byte[] b, int off, int len) { }
                }, -1, null, null);
            } finally {
                try { in.close(); } catch (Exception ignored) { }
            }
            it.size = size;
        }
        Models.FileSpec fs = new Models.FileSpec(null, name, size, mime);
        fs.uri = it.uri;
        return fs;
    }

    private InputStream openSource(String uri) throws IOException {
        android.net.Uri u = android.net.Uri.parse(uri);
        InputStream in;
        try {
            in = appContext.getContentResolver().openInputStream(u);
        } catch (SecurityException e) {
            throw new IOException("No permission to read " + u.getLastPathSegment()
                    + " (re-add the file): " + e.getMessage());
        }
        if (in == null) throw new IOException("Cannot open " + uri);
        return in;
    }

    private InputStream openSpec(Models.FileSpec fs) throws IOException {
        if (fs.data != null) return new java.io.ByteArrayInputStream(fs.data);
        if (fs.file != null) return new FileInputStream(fs.file);
        return openSource(fs.uri);
    }

    /** Uploads one file; returns the HTTP status, throws on network / TLS failures. */
    private int uploadFile(String base, String sessionId, String fileId, String token, Models.FileSpec fs,
                           final RateMeter meter, final SendCallback cb) throws IOException {
        HttpURLConnection con = null;
        try {
            String url = base + "/upload"
                    + "?sessionId=" + URLEncoder.encode(sessionId, "UTF-8")
                    + "&fileId=" + URLEncoder.encode(fileId, "UTF-8")
                    + "&token=" + URLEncoder.encode(token, "UTF-8");
            con = open(url);
            con.setRequestMethod("POST");
            con.setConnectTimeout(Constants.CONNECT_TIMEOUT_MS);
            con.setReadTimeout(120000);
            con.setRequestProperty("Content-Type", fs.mime);
            setFixedLength(con, fs.size);
            con.setDoOutput(true);
            InputStream fis = openSpec(fs);
            try {
                OutputStream os = con.getOutputStream();
                copy(fis, os, fs.size, meter, cb);
                os.flush();
                os.close();
            } finally {
                try { fis.close(); } catch (Exception ignored) { }
            }
            int code = con.getResponseCode();
            readAll(code < 400 ? con.getInputStream() : con.getErrorStream());
            return code;
        } finally {
            if (con != null) con.disconnect();
        }
    }

    private static final HostnameVerifier DO_NOT_VERIFY = new HostnameVerifier() {
        @Override
        public boolean verify(String hostname, javax.net.ssl.SSLSession session) {
            return true;
        }
    };

    /** Base API URL for a peer; honours peers running with encryption off ("http"). */
    private static String baseUrl(String protocol, String ip, int port) {
        String scheme = "http".equalsIgnoreCase(protocol) ? "http" : "https";
        return scheme + "://" + ip + ":" + port + Constants.API_V2;
    }

    /**
     * Finds out whether the receiver currently runs HTTPS or plain HTTP with a /register call
     * (its usual protocol first) and updates {@code t.protocol}. Returns null when it answered,
     * or the failed result when it cannot be reached at all.
     */
    private Result resolveProtocol(Models.DiscoveredDevice t) {
        String first = "http".equalsIgnoreCase(t.protocol) ? "http" : "https";
        Result firstTry = null;
        for (String p : new String[]{first, otherProtocol(first)}) {
            Result r = postJson(baseUrl(p, t.ip, t.port) + "/register", buildDeviceInfo(false),
                    Constants.CONNECT_TIMEOUT_MS, 8000, true);
            if (firstTry == null) firstTry = r;
            if (r.code == 200) {
                if (!p.equalsIgnoreCase(t.protocol)) Log.i(TAG, t.ip + " uses " + p + " now");
                t.protocol = p;
                onRegisterResponse(t.ip, t.port, p, r, null); // refreshes the saved conversation too
                return null;
            }
            if (r.code > 0) {
                // It answered in this protocol (e.g. an old peer without /register): keep it.
                t.protocol = p;
                return null;
            }
            if (!r.wrongProtocol) break; // nothing there: no point trying the other protocol
        }
        return firstTry;
    }

    /** Client TLS (trust-all, presents our certificate); for the self-test. */
    javax.net.ssl.SSLSocketFactory clientSocketFactory() {
        return tls != null ? tls.getClientSocketFactory() : null;
    }

    boolean isHttps() {
        return https;
    }

    private HttpURLConnection open(String url) throws IOException {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        if (con instanceof HttpsURLConnection) {
            HttpsURLConnection s = (HttpsURLConnection) con;
            s.setSSLSocketFactory(tls.getClientSocketFactory());
            s.setHostnameVerifier(DO_NOT_VERIFY);
        }
        con.setUseCaches(false);
        return con;
    }

    /** POSTs JSON (or an empty body when {@code json} is null). */
    private Result postJson(String url, JSONObject json, int connectTimeout, int readTimeout, boolean quiet) {
        Result r = new Result();
        HttpURLConnection con = null;
        try {
            con = open(url);
            con.setRequestMethod("POST");
            con.setConnectTimeout(connectTimeout);
            con.setReadTimeout(readTimeout);
            byte[] data = json == null ? new byte[0] : json.toString().getBytes(UTF8);
            if (json != null) con.setRequestProperty("Content-Type", "application/json");
            setFixedLength(con, data.length);
            con.setDoOutput(true);
            OutputStream os = con.getOutputStream();
            r.connected = true; // TCP connect and TLS handshake done
            os.write(data);
            os.flush();
            os.close();
            r.code = con.getResponseCode();
            // HTTPS: the peer's real fingerprint is the SHA-256 of its certificate (spec 2).
            if (con instanceof HttpsURLConnection) {
                try {
                    java.security.cert.Certificate[] certs = ((HttpsURLConnection) con).getServerCertificates();
                    if (certs != null && certs.length > 0) {
                        r.certFingerprint = toHex(MessageDigest.getInstance("SHA-256").digest(certs[0].getEncoded()));
                    }
                } catch (Exception ignored) { }
            }
            InputStream is = (r.code >= 200 && r.code < 300) ? con.getInputStream() : con.getErrorStream();
            r.body = readAll(is);
        } catch (Exception e) {
            if (!quiet) Log.w(TAG, "POST " + url + " failed: " + e);
            r.code = -1;
            r.body = describeError(e);
            r.wrongProtocol = looksLikeWrongProtocol(url, e, r.connected);
        } finally {
            if (con != null) con.disconnect();
        }
        return r;
    }

    private static class Result {
        int code;
        String body;
        String certFingerprint;
        boolean connected;
        /** Something answered, but probably speaks the other protocol (HTTP vs HTTPS). */
        boolean wrongProtocol;
    }

    /**
     * A peer whose encryption setting changed: TLS against a plain HTTP server fails during
     * the handshake, plain HTTP against a TLS server gets the connection dropped. Unreachable
     * hosts (refused, no route, connect timeout) are not worth a second try.
     */
    private static boolean looksLikeWrongProtocol(String url, Exception e, boolean connected) {
        if (e instanceof java.net.ConnectException || e instanceof java.net.NoRouteToHostException
                || e instanceof java.net.UnknownHostException) return false;
        boolean tlsUrl = url.regionMatches(true, 0, "https:", 0, 6);
        if (tlsUrl) return !connected && !(e instanceof java.net.SocketTimeoutException);
        return !(e instanceof java.net.SocketTimeoutException);
    }

    private static String otherProtocol(String protocol) {
        return "http".equalsIgnoreCase(protocol) ? "https" : "http";
    }

    private static void setFixedLength(HttpURLConnection con, long size) throws IOException {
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
        info.put("protocol", https ? "https" : "http");
        info.put("download", false);
        if (announce) info.put("announce", true);
        } catch (JSONException e) {
            Log.w(TAG, "device info", e);
        }
        return info;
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

    private static long copy(InputStream in, OutputStream out, long limit,
                             RateMeter meter, SendCallback cb) throws IOException {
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
            if (meter != null && meter.add(n) && cb != null) cb.onBytes(meter.snapshot());
            if (!unlimited && total >= limit) break;
        }
        return total;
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

    static String guessMime(String name) {
        String mime = null;
        try {
            String ext = FileKinds.extension(name);
            if (!ext.isEmpty()) mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        } catch (Throwable ignored) { }
        if (mime == null) mime = java.net.URLConnection.guessContentTypeFromName(name);
        if (mime == null) mime = "application/octet-stream";
        return mime;
    }

    // ------------------------------------------------------------------
    // HTTP response writers
    // ------------------------------------------------------------------

    private static void sendJson(OutputStream out, int code, JSONObject obj) throws IOException {
        HttpIo.respond(out, code, "application/json", obj.toString().getBytes(UTF8));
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

    private void postReceiveProgress(final Models.Progress p) {
        if (listener == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (listener != null) listener.onReceiveProgress(p);
            }
        });
    }

    /**
     * Human-readable error including the exception type, so TLS problems on old Android
     * ("SSLHandshakeException: ... handshake failure") are recognisable in bug reports.
     */
    static String describeError(Throwable e) {
        StringBuilder sb = new StringBuilder();
        Throwable t = e;
        int depth = 0;
        while (t != null && depth < 4) {
            if (depth > 0) sb.append("\n  caused by: ");
            sb.append(t.getClass().getSimpleName());
            if (t.getMessage() != null) sb.append(": ").append(t.getMessage());
            Throwable c = t.getCause();
            if (c == t) break;
            t = c;
            depth++;
        }
        if (isTlsError(e)) {
            sb.append("\n\n").append(TlsManager.tlsHint());
        }
        return sb.toString();
    }

    /** True for TLS failures (javax.net.ssl and provider-specific SSL exceptions). */
    private static boolean isTlsError(Throwable e) {
        int depth = 0;
        for (Throwable t = e; t != null && depth < 8; t = t.getCause(), depth++) {
            if (t instanceof javax.net.ssl.SSLException) return true;
            String n = t.getClass().getName();
            if (n.contains("SSL")) return true;
            if (t.getCause() == t) break;
        }
        return false;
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
