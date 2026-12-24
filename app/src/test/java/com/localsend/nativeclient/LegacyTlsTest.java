package com.localsend.nativeclient;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.Charset;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Interop tests for the bundled BouncyCastle TLS path used on Android &lt; 5, against the
 * JDK's TLS stack (which, like the official LocalSend apps, prefers TLS 1.3 / AES-GCM).
 */
public class LegacyTlsTest {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static CertBuilder.Result identity;

    @BeforeClass
    public static void setUp() throws Exception {
        identity = CertBuilder.generate("LocalSend User", 2048);
    }

    private static String fp(byte[] der) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(der);
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static SSLContext trustAllClient(final AtomicReference<X509Certificate> seen) throws Exception {
        TrustManager[] trustAll = {new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] chain, String t) { }
            public void checkServerTrusted(X509Certificate[] chain, String t) { if (seen != null) seen.set(chain[0]); }
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }};
        SSLContext c = SSLContext.getInstance("TLS");
        c.init(null, trustAll, null);
        return c;
    }

    /** Echo server: replies with the request body (as LocalSend's server would with JSON). */
    private static void serveOne(InputStream in, OutputStream out, boolean chunkedReply) throws IOException {
        HttpIo.Request req = HttpIo.read(in);
        byte[] body = HttpIo.readBody(req, 64 << 20);
        String info = req.method + " " + req.path + " sid=" + req.query.get("sessionId") + " len=" + body.length;
        if (chunkedReply) {
            byte[] b = info.getBytes(UTF8);
            String head = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n";
            out.write(head.getBytes(UTF8));
            out.write((Integer.toHexString(b.length) + "\r\n").getBytes(UTF8));
            out.write(b);
            out.write("\r\n0\r\n\r\n".getBytes(UTF8));
            out.flush();
        } else {
            HttpIo.respond(out, 200, "text/plain", info.getBytes(UTF8));
        }
    }

    // ------------------------------------------------------------------
    // BouncyCastle server <- JDK client (official app sending to an Android 4.x device)
    // ------------------------------------------------------------------

    private void bcServerWithJdkClient(String protocol, String cipher) throws Exception {
        final LegacyTls server = new LegacyTls(identity.privateKey, identity.certificate);
        final ServerSocket ss = new ServerSocket(0);
        final AtomicReference<Throwable> err = new AtomicReference<>();
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    Socket s = ss.accept();
                    LegacyTls.Conn c = server.accept(s);
                    serveOne(c.in(), c.out(), false);
                    c.close();
                } catch (Throwable e) {
                    err.set(e);
                }
            }
        });
        t.start();

        AtomicReference<X509Certificate> seen = new AtomicReference<>();
        final SSLSocketFactory base = trustAllClient(seen).getSocketFactory();
        SSLSocketFactory restricted = new DelegatingFactory(base, protocol, cipher);
        HttpsURLConnection con = (HttpsURLConnection) new URL(
                "https://127.0.0.1:" + ss.getLocalPort() + "/api/localsend/v2/upload?sessionId=abc").openConnection();
        con.setSSLSocketFactory(restricted);
        con.setHostnameVerifier(new HostnameVerifier() {
            public boolean verify(String h, SSLSession s) { return true; }
        });
        con.setRequestMethod("POST");
        con.setDoOutput(true);
        byte[] payload = new byte[300 * 1024];
        new Random(1).nextBytes(payload);
        con.setFixedLengthStreamingMode(payload.length);
        con.getOutputStream().write(payload);
        assertEquals(200, con.getResponseCode());
        String body = readAll(con.getInputStream());
        con.disconnect();
        t.join(10000);
        ss.close();
        if (err.get() != null) throw new AssertionError("server failed", err.get());
        assertEquals("POST /api/localsend/v2/upload sid=abc len=" + payload.length, body);
        assertEquals(fp(identity.certificate.getEncoded()), fp(seen.get().getEncoded()));
    }

    @Test
    public void bcServer_jdkClient_tls13() throws Exception {
        bcServerWithJdkClient("TLSv1.3", null);
    }

    @Test
    public void bcServer_jdkClient_tls12_ecdheGcm() throws Exception {
        bcServerWithJdkClient("TLSv1.2", "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256");
    }

    @Test
    public void bcServer_jdkClient_tls12_default() throws Exception {
        bcServerWithJdkClient("TLSv1.2", null);
    }

    // ------------------------------------------------------------------
    // SimpleHttpClient (BouncyCastle) -> JDK server (Android 4.x sending to the official app)
    // ------------------------------------------------------------------

    private void simpleClientWithJdkServer(String protocol, boolean chunked) throws Exception {
        char[] pw = "pw".toCharArray();
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        ks.load(null, null);
        ks.setKeyEntry("k", identity.privateKey, pw, new Certificate[]{identity.certificate});
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, pw);
        SSLContext sc = SSLContext.getInstance("TLS");
        sc.init(kmf.getKeyManagers(), null, null);
        final SSLServerSocket ss = (SSLServerSocket) sc.getServerSocketFactory().createServerSocket(0);
        ss.setEnabledProtocols(new String[]{protocol});
        final boolean ch = chunked;
        final AtomicReference<Throwable> err = new AtomicReference<>();
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    SSLSocket s = (SSLSocket) ss.accept();
                    serveOne(s.getInputStream(), s.getOutputStream(), ch);
                    s.close();
                } catch (Throwable e) {
                    err.set(e);
                }
            }
        });
        t.start();

        final byte[] payload = new byte[200 * 1024 + 7];
        new Random(2).nextBytes(payload);
        SimpleHttpClient.Response r = SimpleHttpClient.request("POST",
                "https://127.0.0.1:" + ss.getLocalPort() + "/api/localsend/v2/prepare-upload?sessionId=x%20y",
                "application/octet-stream", payload.length, new SimpleHttpClient.Body() {
                    public void writeTo(OutputStream out) throws IOException {
                        out.write(payload);
                    }
                }, 5000, 10000, 1 << 20);
        t.join(10000);
        ss.close();
        if (err.get() != null) throw new AssertionError("server failed", err.get());
        assertEquals(200, r.code);
        assertEquals("POST /api/localsend/v2/prepare-upload sid=x y len=" + payload.length, r.bodyText());
        assertNotNull(r.peerCertificate);
        assertArrayEquals(identity.certificate.getEncoded(), r.peerCertificate);
        assertTrue(r.tlsProtocol, r.tlsProtocol.contains(protocol.equals("TLSv1.3") ? "1.3" : "1.2"));
    }

    @Test
    public void simpleClient_jdkServer_tls13() throws Exception {
        simpleClientWithJdkServer("TLSv1.3", false);
    }

    @Test
    public void simpleClient_jdkServer_tls12_chunked() throws Exception {
        simpleClientWithJdkServer("TLSv1.2", true);
    }

    // ------------------------------------------------------------------
    // Both ends BouncyCastle (two Android 4.x devices)
    // ------------------------------------------------------------------

    @Test
    public void simpleClient_bcServer() throws Exception {
        final LegacyTls server = new LegacyTls(identity.privateKey, identity.certificate);
        final ServerSocket ss = new ServerSocket(0);
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    Socket s = ss.accept();
                    LegacyTls.Conn c = server.accept(s);
                    serveOne(c.in(), c.out(), false);
                    c.close();
                } catch (Throwable ignored) { }
            }
        });
        t.start();
        SimpleHttpClient.Response r = SimpleHttpClient.request("POST",
                "https://127.0.0.1:" + ss.getLocalPort() + "/api/localsend/v2/register", "application/json", 2,
                new SimpleHttpClient.Body() {
                    public void writeTo(OutputStream out) throws IOException {
                        out.write("{}".getBytes(UTF8));
                    }
                }, 5000, 10000, 1 << 20);
        t.join(10000);
        ss.close();
        assertEquals(200, r.code);
        assertEquals("POST /api/localsend/v2/register sid=null len=2", r.bodyText());
        assertArrayEquals(identity.certificate.getEncoded(), r.peerCertificate);
    }

    @Test
    public void readsResponseWithoutBodyLength() throws Exception {
        byte[] raw = ("HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 403 Forbidden\r\nX-A: b\r\n\r\n{\"message\":\"no\"}")
                .getBytes(UTF8);
        SimpleHttpClient.Response r = SimpleHttpClient.readResponse(new java.io.ByteArrayInputStream(raw),
                1 << 20, false);
        assertEquals(403, r.code);
        assertEquals("b", r.headers.get("x-a"));
        assertEquals("{\"message\":\"no\"}", r.bodyText());
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        int n;
        while ((n = in.read(b)) != -1) bos.write(b, 0, n);
        return new String(bos.toByteArray(), UTF8);
    }

    /** Restricts protocol / cipher of JDK client sockets, to mimic specific peers. */
    private static final class DelegatingFactory extends SSLSocketFactory {
        private final SSLSocketFactory d;
        private final String protocol;
        private final String cipher;

        DelegatingFactory(SSLSocketFactory d, String protocol, String cipher) {
            this.d = d;
            this.protocol = protocol;
            this.cipher = cipher;
        }

        private Socket p(Socket s) {
            SSLSocket ss = (SSLSocket) s;
            ss.setEnabledProtocols(new String[]{protocol});
            if (cipher != null) {
                assertTrue(Arrays.asList(ss.getSupportedCipherSuites()).contains(cipher));
                ss.setEnabledCipherSuites(new String[]{cipher});
            }
            return s;
        }

        public String[] getDefaultCipherSuites() { return d.getDefaultCipherSuites(); }
        public String[] getSupportedCipherSuites() { return d.getSupportedCipherSuites(); }
        public Socket createSocket(Socket s, String h, int port, boolean a) throws IOException { return p(d.createSocket(s, h, port, a)); }
        public Socket createSocket() throws IOException { return p(d.createSocket()); }
        public Socket createSocket(String h, int port) throws IOException { return p(d.createSocket(h, port)); }
        public Socket createSocket(String h, int port, java.net.InetAddress l, int lp) throws IOException { return p(d.createSocket(h, port, l, lp)); }
        public Socket createSocket(java.net.InetAddress h, int port) throws IOException { return p(d.createSocket(h, port)); }
        public Socket createSocket(java.net.InetAddress h, int port, java.net.InetAddress l, int lp) throws IOException { return p(d.createSocket(h, port, l, lp)); }
    }
}
