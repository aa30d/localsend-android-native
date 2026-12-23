package com.localsend.nativeclient;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

public class CertBuilderTest {

    private static String fp(X509Certificate c) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(c.getEncoded());
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    @Test
    public void generatesValidSelfSignedV3Cert() throws Exception {
        CertBuilder.Result r = CertBuilder.generate("LocalSend User", 2048);
        X509Certificate c = r.certificate;
        assertEquals(3, c.getVersion());
        assertEquals("CN=LocalSend User", c.getSubjectX500Principal().getName());
        assertEquals(c.getSubjectX500Principal(), c.getIssuerX500Principal());
        c.checkValidity();
        c.verify(c.getPublicKey());
        assertEquals("SHA256withRSA", c.getSigAlgName());

        // Round-trip the DER exactly like DeviceIdentity does after a restart.
        X509Certificate again = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(c.getEncoded()));
        assertEquals(c, again);
    }

    @Test
    public void eachInstallGetsUniqueFingerprint() throws Exception {
        String a = fp(CertBuilder.generate("LocalSend User", 1024).certificate);
        String b = fp(CertBuilder.generate("LocalSend User", 1024).certificate);
        assertEquals(64, a.length());
        assertNotEquals(a, b);
    }

    @Test
    public void tlsHandshakeWithGeneratedIdentity() throws Exception {
        CertBuilder.Result r = CertBuilder.generate("LocalSend User", 2048);
        char[] pw = "localsend".toCharArray();
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        ks.load(null, null);
        ks.setKeyEntry("localsend", r.privateKey, pw, new Certificate[]{r.certificate});

        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, pw);
        SSLContext server = SSLContext.getInstance("TLS");
        server.init(kmf.getKeyManagers(), null, null);

        final AtomicReference<X509Certificate> seen = new AtomicReference<>();
        TrustManager[] trustAll = {new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] chain, String t) { }
            public void checkServerTrusted(X509Certificate[] chain, String t) { seen.set(chain[0]); }
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }};
        SSLContext client = SSLContext.getInstance("TLS");
        client.init(null, trustAll, null);

        final SSLServerSocket ss = (SSLServerSocket) server.getServerSocketFactory().createServerSocket(0);
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    SSLSocket s = (SSLSocket) ss.accept();
                    InputStream in = s.getInputStream();
                    int b = in.read();
                    OutputStream out = s.getOutputStream();
                    out.write(b + 1);
                    out.flush();
                    s.close();
                } catch (Exception ignored) { }
            }
        });
        t.start();

        SSLSocket c = (SSLSocket) client.getSocketFactory().createSocket("127.0.0.1", ss.getLocalPort());
        c.getOutputStream().write(41);
        c.getOutputStream().flush();
        assertEquals(42, c.getInputStream().read());
        c.close();
        t.join(5000);
        ss.close();

        assertTrue(seen.get() != null);
        assertEquals(fp(r.certificate), fp(seen.get()));
    }
}
