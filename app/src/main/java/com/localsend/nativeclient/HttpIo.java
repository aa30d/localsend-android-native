package com.localsend.nativeclient;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Minimal HTTP/1.1 server-side I/O used by the LocalSend receive server.
 *
 * <p>Pure Java (no Android classes) so it is unit-tested on the JVM. Handles what real
 * LocalSend clients send: fixed {@code Content-Length} bodies, {@code Transfer-Encoding:
 * chunked} bodies, {@code Expect: 100-continue}, and URL-encoded query parameters.
 */
public final class HttpIo {

    private HttpIo() {}

    public static final int MAX_HEADER_BYTES = 32 * 1024;

    public static final class Request {
        public String method;
        /** Path without query string, as sent (not lower-cased). */
        public String path;
        public final Map<String, String> query = new HashMap<>();
        /** Header names are lower-cased. */
        public final Map<String, String> headers = new HashMap<>();
        /** Body stream: bounded to Content-Length, or de-chunked. Never reads past the body. */
        public InputStream body;
        /** Declared body length, or -1 when chunked / unknown. */
        public long contentLength;
        public boolean chunked;

        public String header(String name) {
            return headers.get(name.toLowerCase(Locale.US));
        }

        public boolean expectsContinue() {
            String e = header("expect");
            return e != null && e.trim().equalsIgnoreCase("100-continue");
        }
    }

    /** Parses one request head. Returns null on EOF / malformed input. */
    public static Request read(InputStream raw) throws IOException {
        InputStream in = raw instanceof BufferedInputStream ? raw : new BufferedInputStream(raw, 64 * 1024);
        ByteArrayOutputStream hb = new ByteArrayOutputStream();
        int p1 = 0, p2 = 0, p3 = 0, b;
        boolean done = false;
        while ((b = in.read()) != -1) {
            hb.write(b);
            if (p1 == '\r' && p2 == '\n' && p3 == '\r' && b == '\n') {
                done = true;
                break;
            }
            // Tolerate bare-LF clients.
            if (p3 == '\n' && b == '\n') {
                done = true;
                break;
            }
            p1 = p2;
            p2 = p3;
            p3 = b;
            if (hb.size() > MAX_HEADER_BYTES) return null;
        }
        if (!done) return null;

        String[] lines = hb.toString("ISO-8859-1").split("\r?\n");
        if (lines.length == 0) return null;
        String[] parts = lines[0].trim().split(" ");
        if (parts.length < 2) return null;

        Request req = new Request();
        req.method = parts[0].toUpperCase(Locale.US);
        String target = parts[1];
        int q = target.indexOf('?');
        if (q >= 0) {
            req.path = target.substring(0, q);
            parseQuery(target.substring(q + 1), req.query);
        } else {
            req.path = target;
        }
        for (int i = 1; i < lines.length; i++) {
            String ln = lines[i];
            int c = ln.indexOf(':');
            if (c > 0) {
                req.headers.put(ln.substring(0, c).trim().toLowerCase(Locale.US), ln.substring(c + 1).trim());
            }
        }

        String te = req.header("transfer-encoding");
        if (te != null && te.toLowerCase(Locale.US).contains("chunked")) {
            req.chunked = true;
            req.contentLength = -1;
            req.body = new ChunkedInputStream(in);
        } else {
            long len = 0;
            String cl = req.header("content-length");
            if (cl != null) {
                try {
                    len = Long.parseLong(cl.trim());
                } catch (NumberFormatException e) {
                    return null;
                }
            }
            if (len < 0) return null;
            req.contentLength = len;
            req.body = new BoundedInputStream(in, len);
        }
        return req;
    }

    /** Reads the whole (small) body, e.g. JSON. Throws if it exceeds {@code max} bytes. */
    public static byte[] readBody(Request req, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = req.body.read(buf)) != -1) {
            out.write(buf, 0, n);
            if (out.size() > max) throw new IOException("body too large");
        }
        return out.toByteArray();
    }

    /** Drains any unread body so the client isn't left blocked writing it. Best effort. */
    public static void drain(Request req, long max) {
        try {
            byte[] buf = new byte[8192];
            long total = 0;
            int n;
            while (total < max && (n = req.body.read(buf)) != -1) total += n;
        } catch (IOException ignored) { }
    }

    public static void writeContinue(OutputStream out) throws IOException {
        out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes("ISO-8859-1"));
        out.flush();
    }

    public static void respond(OutputStream out, int code, String contentType, byte[] body) throws IOException {
        if (body == null) body = new byte[0];
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(code).append(' ').append(statusText(code)).append("\r\n");
        if (body.length > 0 && contentType != null) h.append("Content-Type: ").append(contentType).append("\r\n");
        h.append("Content-Length: ").append(body.length).append("\r\n");
        h.append("Connection: close\r\n\r\n");
        out.write(h.toString().getBytes("ISO-8859-1"));
        if (body.length > 0) out.write(body);
        out.flush();
    }

    public static String statusText(int code) {
        switch (code) {
            case 100: return "Continue";
            case 200: return "OK";
            case 204: return "No Content";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 409: return "Conflict";
            case 422: return "Unprocessable Entity";
            case 429: return "Too Many Requests";
            case 500: return "Internal Server Error";
            default: return "Status";
        }
    }

    public static void parseQuery(String q, Map<String, String> map) {
        if (q == null || q.isEmpty()) return;
        for (String pair : q.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            if (eq >= 0) {
                map.put(decode(pair.substring(0, eq)), decode(pair.substring(eq + 1)));
            } else {
                map.put(decode(pair), "");
            }
        }
    }

    private static String decode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    /** Limits reads to exactly {@code remaining} bytes (never consumes past the body). */
    static final class BoundedInputStream extends InputStream {
        private final InputStream in;
        private long remaining;

        BoundedInputStream(InputStream in, long length) {
            this.in = in;
            this.remaining = length;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) return -1;
            int b = in.read();
            if (b < 0) throw new IOException("unexpected end of body");
            remaining--;
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) return -1;
            int n = in.read(b, off, (int) Math.min(len, remaining));
            if (n < 0) throw new IOException("unexpected end of body (" + remaining + " bytes missing)");
            remaining -= n;
            return n;
        }

        @Override
        public int available() throws IOException {
            return (int) Math.min(in.available(), remaining);
        }
    }

    /** Decodes an HTTP/1.1 chunked body; returns -1 after the terminating 0-size chunk. */
    static final class ChunkedInputStream extends InputStream {
        private final InputStream in;
        private long chunkLeft = 0;
        private boolean eof = false;
        private boolean first = true;

        ChunkedInputStream(InputStream in) {
            this.in = in;
        }

        private String readLine() throws IOException {
            StringBuilder sb = new StringBuilder();
            int c;
            while ((c = in.read()) != -1) {
                if (c == '\n') break;
                if (c != '\r') sb.append((char) c);
                if (sb.length() > 4096) throw new IOException("chunk line too long");
            }
            if (c == -1 && sb.length() == 0) throw new IOException("unexpected end of chunked body");
            return sb.toString();
        }

        private boolean nextChunk() throws IOException {
            if (!first) readLine(); // CRLF after previous chunk data
            first = false;
            String line = readLine();
            int semi = line.indexOf(';');
            if (semi >= 0) line = line.substring(0, semi);
            line = line.trim();
            if (line.isEmpty()) throw new IOException("empty chunk size");
            chunkLeft = Long.parseLong(line, 16);
            if (chunkLeft == 0) {
                // Trailers until empty line.
                while (!readLine().isEmpty()) { }
                eof = true;
                return false;
            }
            return true;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n <= 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (eof) return -1;
            if (chunkLeft == 0 && !nextChunk()) return -1;
            int n = in.read(b, off, (int) Math.min(len, chunkLeft));
            if (n < 0) throw new IOException("unexpected end of chunk");
            chunkLeft -= n;
            return n;
        }
    }
}
