package com.localsend.nativeclient;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSession;

/**
 * CI only (adb: --ez selftest_tls true). Talks to the app's own running receive server the way
 * other LocalSend devices do: over HTTPS (system TLS) presenting this device's certificate as a
 * client certificate, as current official receivers require (mutual TLS). Checks that the server
 * saw that certificate. With encryption off it uses plain HTTP. Results go to logcat with the
 * tag {@code LSelfTest}.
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
                    Log.i(TAG, "start sdk=" + Build.VERSION.SDK_INT + " encryption=" + LocalSendApp.getEncryption());
                    Log.i(TAG, "RESULT OK " + engineInfo());
                } catch (Throwable t) {
                    Log.e(TAG, "RESULT FAIL " + Engine.describeError(t), t);
                }
            }
        }, "selftest").start();
    }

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
        String scheme = e.isHttps() ? "https" : "http";
        URL url = new URL(scheme + "://127.0.0.1:" + e.getListenPort() + "/api/localsend/v2/info");
        HttpURLConnection con = (HttpURLConnection) url.openConnection();
        String cipher = "";
        try {
            if (con instanceof HttpsURLConnection) {
                HttpsURLConnection s = (HttpsURLConnection) con;
                s.setSSLSocketFactory(e.clientSocketFactory());
                s.setHostnameVerifier(new HostnameVerifier() {
                    @Override
                    public boolean verify(String hostname, SSLSession session) {
                        return true;
                    }
                });
            }
            con.setConnectTimeout(5000);
            con.setReadTimeout(10000);
            int code = con.getResponseCode();
            if (con instanceof HttpsURLConnection) cipher = ((HttpsURLConnection) con).getCipherSuite();
            String body = readAll(code < 400 ? con.getInputStream() : con.getErrorStream());
            if (code != 200 || !body.contains("fingerprint")) {
                throw new IOException("info bad response " + code + " " + body);
            }
        } finally {
            con.disconnect();
        }
        if (e.isHttps()) {
            String seen = Engine.lastClientCertFingerprint;
            if (seen == null || !seen.equalsIgnoreCase(e.getFingerprint())) {
                throw new IOException("server did not receive our client certificate (got " + seen + ")");
            }
            return "https mTLS ok cipher=" + cipher;
        }
        return "http ok";
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toString("UTF-8");
        } finally {
            in.close();
        }
    }
}
