package com.localsend.nativeclient;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

public class HttpIoTest {

    private static InputStream in(String s) throws Exception {
        return new ByteArrayInputStream(s.getBytes("ISO-8859-1"));
    }

    @Test
    public void parsesUploadWithContentLengthAndQuery() throws Exception {
        String raw = "POST /api/localsend/v2/upload?sessionId=a%20b&fileId=f1&token=t%2B1 HTTP/1.1\r\n"
                + "Host: 192.168.1.2:53317\r\n"
                + "Content-Type: application/octet-stream\r\n"
                + "Content-Length: 5\r\n\r\n"
                + "helloEXTRA";
        HttpIo.Request r = HttpIo.read(in(raw));
        assertEquals("POST", r.method);
        assertEquals("/api/localsend/v2/upload", r.path);
        assertEquals("a b", r.query.get("sessionId"));
        assertEquals("f1", r.query.get("fileId"));
        assertEquals("t+1", r.query.get("token"));
        assertEquals(5, r.contentLength);
        assertFalse(r.chunked);
        // Must stop exactly at Content-Length (never consume the next bytes).
        assertEquals("hello", new String(HttpIo.readBody(r, 1024), "UTF-8"));
    }

    @Test
    public void parsesChunkedBodyWithExtensionsAndTrailers() throws Exception {
        String raw = "POST /api/localsend/v2/prepare-upload HTTP/1.1\r\n"
                + "Transfer-Encoding: chunked\r\n\r\n"
                + "7;ext=1\r\n{\"info\"\r\n"
                + "5\r\n:{}}\n\r\n"
                + "0\r\nX-Trailer: y\r\n\r\n";
        HttpIo.Request r = HttpIo.read(in(raw));
        assertTrue(r.chunked);
        assertEquals(-1, r.contentLength);
        assertEquals("{\"info\":{}}\n", new String(HttpIo.readBody(r, 1024), "UTF-8"));
    }

    @Test
    public void largeChunkedBinaryRoundTrip() throws Exception {
        byte[] data = new byte[300_000];
        for (int i = 0; i < data.length; i++) data[i] = (byte) (i * 31);
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        raw.write("POST /api/localsend/v2/upload?sessionId=s&fileId=f&token=t HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n".getBytes("ISO-8859-1"));
        int off = 0;
        while (off < data.length) {
            int n = Math.min(65_000, data.length - off);
            raw.write((Integer.toHexString(n) + "\r\n").getBytes("ISO-8859-1"));
            raw.write(data, off, n);
            raw.write("\r\n".getBytes("ISO-8859-1"));
            off += n;
        }
        raw.write("0\r\n\r\n".getBytes("ISO-8859-1"));
        HttpIo.Request r = HttpIo.read(new ByteArrayInputStream(raw.toByteArray()));
        assertArrayEquals(data, HttpIo.readBody(r, 1_000_000));
    }

    @Test
    public void emptyBodyDoesNotBlock() throws Exception {
        HttpIo.Request r = HttpIo.read(in("POST /api/localsend/v2/cancel?sessionId=x HTTP/1.1\r\nContent-Length: 0\r\n\r\n"));
        assertEquals(0, HttpIo.readBody(r, 10).length);
        HttpIo.Request r2 = HttpIo.read(in("GET /api/localsend/v2/info HTTP/1.1\r\nHost: x\r\n\r\n"));
        assertEquals("GET", r2.method);
        assertEquals(0, HttpIo.readBody(r2, 10).length);
    }

    @Test
    public void expectContinueAndHeaderCase() throws Exception {
        HttpIo.Request r = HttpIo.read(in("POST /x HTTP/1.1\r\nEXPECT: 100-Continue\r\nContent-LENGTH: 0\r\n\r\n"));
        assertTrue(r.expectsContinue());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        HttpIo.writeContinue(out);
        assertEquals("HTTP/1.1 100 Continue\r\n\r\n", out.toString("ISO-8859-1"));
    }

    @Test
    public void truncatedBodyIsAnError() throws Exception {
        HttpIo.Request r = HttpIo.read(in("POST /x HTTP/1.1\r\nContent-Length: 10\r\n\r\nabc"));
        try {
            HttpIo.readBody(r, 100);
            fail("expected IOException");
        } catch (IOException expected) { }
    }

    @Test
    public void malformedRequestsReturnNull() throws Exception {
        assertNull(HttpIo.read(in("")));
        assertNull(HttpIo.read(in("GARBAGE\r\n\r\n")));
        assertNull(HttpIo.read(in("POST /x HTTP/1.1\r\nContent-Length: abc\r\n\r\n")));
    }

    @Test
    public void responsesAreWellFormed() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        HttpIo.respond(out, 204, null, null);
        assertEquals("HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
                out.toString("ISO-8859-1"));
        out.reset();
        HttpIo.respond(out, 200, "application/json", "{}".getBytes("UTF-8"));
        assertEquals("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 2\r\n"
                + "Connection: close\r\n\r\n{}", out.toString("ISO-8859-1"));
        assertEquals("Unprocessable Entity", HttpIo.statusText(422));
        assertEquals("Too Many Requests", HttpIo.statusText(429));
    }
}
