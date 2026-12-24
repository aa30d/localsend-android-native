package com.localsend.nativeclient;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.io.IOException;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * On-device TLS smoke test, run by CI on an Android 4.3 emulator:
 * {@code adb shell am start -n com.localsend.nativeclient/.MainActivity --ez selftest_tls true}.
 *
 * <p>Exercises the shrunk BouncyCastle stack on the real runtime: a loopback handshake
 * between {@link LegacyTls} server and {@link SimpleHttpClient}, then an HTTPS request to the
 * app's own running receive server. Results go to logcat with the tag {@code LSelfTest}.
 */
final class SelfTest {
    private static final String TAG = "LSelfTest";
    private static volatile boolean started;

    private SelfTest() {}

    static void runAsync(final Context context) {
        if (started) return;
        started = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Log.i(TAG, "start sdk=" + Build.VERSION.SDK_INT + " legacyTls=" + Engine.USE_LEGACY_TLS);
                    String loop = loopback(context);
                    String engine = engineInfo();
                    Log.i(TAG, "RESULT OK loopback=[" + loop + "] engine=[" + engine + "]");
                } catch (Throwable t) {
                    Log.e(TAG, "RESULT FAIL " + Engine.describeError(t), t);
                }
            }
        }, "selftest").start();
    }

    private static String loopback(Context context) throws Exception {
        DeviceIdentity id = DeviceIdentity.get(context);
        final LegacyTls server = new LegacyTls(id.privateKey, id.certificate);
        final ServerSocket ss = new ServerSocket(0);
        final Throwable[] err = new Throwable[1];
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Socket s = ss.accept();
                    LegacyTls.Conn c = server.accept(s);
                    HttpIo.Request req = HttpIo.read(c.in());
                    byte[] body = HttpIo.readBody(req, 1 << 20);
                    HttpIo.respond(c.out(), 200, "text/plain", ("got " + body.length).getBytes("UTF-8"));
                    c.close();
                } catch (Throwable e) {
                    err[0] = e;
                }
            }
        });
        t.start();
        long t0 = System.currentTimeMillis();
        final byte[] payload = new byte[256 * 1024];
        SimpleHttpClient.Response r = SimpleHttpClient.request("POST",
                "https://127.0.0.1:" + ss.getLocalPort() + "/selftest", "application/octet-stream",
                payload.length, new SimpleHttpClient.Body() {
                    @Override
                    public void writeTo(OutputStream out) throws IOException {
                        out.write(payload);
                    }
                }, 5000, 20000, 1 << 16);
        t.join(20000);
        ss.close();
        if (err[0] != null) throw new IOException("loopback server: " + Engine.describeError(err[0]), err[0]);
        if (r.code != 200 || !("got " + payload.length).equals(r.bodyText())) {
            throw new IOException("loopback bad response " + r.code + " " + r.bodyText());
        }
        return r.tlsProtocol + " " + (System.currentTimeMillis() - t0) + "ms";
    }

    /** Talks HTTPS to the app's own receive server (BouncyCastle server on API < 21). */
    private static String engineInfo() throws Exception {
        Engine e = null;
        for (int i = 0; i < 60; i++) {
            e = LocalSendApp.getEngine();
            if (e != null && e.isRunning() && e.getListenPort() > 0) break;
            Thread.sleep(1000);
        }
        if (e == null || !e.isRunning()) {
            throw new IOException("engine not running: " + LocalSendApp.getLastError());
        }
        String url = "https://127.0.0.1:" + e.getListenPort() + "/api/localsend/v2/info";
        if (!Engine.USE_LEGACY_TLS) return "skipped (system TLS) port " + e.getListenPort();
        SimpleHttpClient.Response r = SimpleHttpClient.request("GET", url, null, 0, null, 5000, 10000, 1 << 16);
        if (r.code != 200 || !r.bodyText().contains("fingerprint")) {
            throw new IOException("info bad response " + r.code + " " + r.bodyText());
        }
        return r.tlsProtocol + " " + r.bodyText();
    }
}
