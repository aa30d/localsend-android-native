package com.localsend.nativeclient;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Minimal HTTP/1.1 client running over {@link LegacyTls} (one request per connection).
 * Used instead of HttpsURLConnection on Android &lt; 5 so HTTPS works with modern peers.
 * Pure Java (no Android APIs) so it is unit-tested on the JVM.
 */
public final class SimpleHttpClient {

    private static final Charset ASCII = Charset.forName("US-ASCII");
    private static final Charset UTF8 = Charset.forName("UTF-8");

    public interface Body {
        void writeTo(OutputStream out) throws IOException;
    }

    public static final class Response {
        public int code;
        public byte[] body = new byte[0];
        public Map<String, String> headers = new HashMap<>();
        public byte[] peerCertificate;
        public String tlsProtocol;

        public String bodyText() {
            return new String(body, UTF8);
        }
    }

    private SimpleHttpClient() {}

    /**
     * Sends a request over a fresh TLS connection.
     *
     * @param body   request body writer, or null for an empty body
     * @param length exact body length (sent as Content-Length)
     */
    public static Response request(String method, String url, String contentType, long length, Body body,
                                   int connectTimeoutMs, int readTimeoutMs, int maxResponseBytes)
            throws IOException {
        URL u = new URL(url);
        if (!"https".equalsIgnoreCase(u.getProtocol())) {
            throw new IOException("SimpleHttpClient only handles https URLs");
        }
        int port = u.getPort() > 0 ? u.getPort() : 443;
        String path = u.getFile();
        if (path == null || path.isEmpty()) path = "/";

        LegacyTls.Conn conn = LegacyTls.connect(u.getHost(), port, connectTimeoutMs, readTimeoutMs);
        try {
            OutputStream out = new BufferedOutputStream(conn.out(), 16 * 1024);
            StringBuilder h = new StringBuilder();
            h.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            h.append("Host: ").append(u.getHost()).append(':').append(port).append("\r\n");
            h.append("User-Agent: LocalSendNative\r\n");
            h.append("Accept: */*\r\n");
            h.append("Connection: close\r\n");
            if (contentType != null) h.append("Content-Type: ").append(contentType).append("\r\n");
            if (body != null || "POST".equals(method) || "PUT".equals(method)) {
                h.append("Content-Length: ").append(Math.max(0, length)).append("\r\n");
            }
            h.append("\r\n");
            out.write(h.toString().getBytes(ASCII));
            if (body != null) body.writeTo(out);
            out.flush();

            Response r = readResponse(new BufferedInputStream(conn.in(), 16 * 1024), maxResponseBytes,
                    "HEAD".equals(method));
            r.peerCertificate = conn.peerCertificate();
            r.tlsProtocol = conn.protocol();
            return r;
        } finally {
            conn.close();
        }
    }

    static Response readResponse(InputStream in, int maxBody, boolean head) throws IOException {
        Response r = new Response();
        while (true) {
            String status = readLine(in);
            if (status == null) throw new IOException("Connection closed before HTTP response");
            if (status.isEmpty()) continue;
            String[] parts = status.split(" ", 3);
            if (parts.length < 2 || !parts[0].startsWith("HTTP/")) {
                throw new IOException("Bad HTTP status line: " + status);
            }
            try {
                r.code = Integer.parseInt(parts[1].trim());
            } catch (NumberFormatException e) {
                throw new IOException("Bad HTTP status line: " + status);
            }
            r.headers.clear();
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int c = line.indexOf(':');
                if (c > 0) {
                    r.headers.put(line.substring(0, c).trim().toLowerCase(Locale.US), line.substring(c + 1).trim());
                }
            }
            if (r.code >= 100 && r.code < 200) continue; // interim (100 Continue)
            break;
        }
        if (head || r.code == 204 || r.code == 304) return r;

        InputStream body;
        String te = r.headers.get("transfer-encoding");
        String cl = r.headers.get("content-length");
        if (te != null && te.toLowerCase(Locale.US).contains("chunked")) {
            body = new HttpIo.ChunkedInputStream(in);
        } else if (cl != null) {
            long len;
            try {
                len = Long.parseLong(cl);
            } catch (NumberFormatException e) {
                throw new IOException("Bad Content-Length: " + cl);
            }
            body = new HttpIo.BoundedInputStream(in, len);
        } else {
            body = in; // until close
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        try {
            int n;
            while ((n = body.read(buf)) != -1) {
                if (bos.size() + n > maxBody) throw new IOException("HTTP response too large");
                bos.write(buf, 0, n);
            }
        } catch (IOException e) {
            // A peer closing TCP without TLS close_notify after a read-until-close body is normal.
            if (body != in || !isNoCloseNotify(e)) throw e;
        }
        r.body = bos.toByteArray();
        return r;
    }

    private static boolean isNoCloseNotify(Throwable e) {
        return e.getClass().getSimpleName().contains("NoCloseNotify");
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        boolean any = false;
        while ((c = in.read()) != -1) {
            any = true;
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
            if (sb.length() > 16 * 1024) throw new IOException("HTTP header line too long");
        }
        if (!any) return null;
        return sb.toString();
    }
}
