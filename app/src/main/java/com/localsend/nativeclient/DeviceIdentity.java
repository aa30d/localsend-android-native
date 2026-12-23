package com.localsend.nativeclient;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;

/**
 * Per-install TLS identity. Generated once on first start (RSA-2048 + self-signed cert),
 * persisted as raw PKCS#8 / DER in private storage, and loaded into an in-memory
 * keystore of the platform's default type.
 *
 * <p>Avoids PKCS12 files entirely: modern PKCS12 (AES + HMAC-SHA256 MAC) cannot be parsed
 * by Android's bundled BouncyCastle. A unique identity per device also matters for the
 * protocol: the certificate fingerprint is LocalSend's device ID.
 */
public final class DeviceIdentity {

    private static final String TAG = "DeviceIdentity";
    private static final String KEY_FILE = "tls_key.pk8";
    private static final String CERT_FILE = "tls_cert.der";

    private static DeviceIdentity cached;

    public final PrivateKey privateKey;
    public final X509Certificate certificate;

    private DeviceIdentity(PrivateKey k, X509Certificate c) {
        privateKey = k;
        certificate = c;
    }

    /** Loads (or generates on first use) the identity. Slow the first time: call off the UI thread. */
    public static synchronized DeviceIdentity get(Context context) throws Exception {
        if (cached != null) return cached;
        File dir = context.getFilesDir();
        File kf = new File(dir, KEY_FILE);
        File cf = new File(dir, CERT_FILE);

        if (kf.isFile() && cf.isFile()) {
            try {
                PrivateKey key = KeyFactory.getInstance("RSA")
                        .generatePrivate(new PKCS8EncodedKeySpec(readFile(kf)));
                X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(readFile(cf)));
                cached = new DeviceIdentity(key, cert);
                return cached;
            } catch (Exception e) {
                Log.w(TAG, "stored identity unreadable, regenerating", e);
            }
        }

        long t0 = System.currentTimeMillis();
        CertBuilder.Result r = CertBuilder.generate("LocalSend User", 2048);
        Log.i(TAG, "generated TLS identity in " + (System.currentTimeMillis() - t0) + " ms");
        writeFileAtomic(kf, r.privateKey.getEncoded());
        writeFileAtomic(cf, r.certificate.getEncoded());
        cached = new DeviceIdentity(r.privateKey, r.certificate);
        return cached;
    }

    /** Builds an in-memory keystore holding this identity. */
    public KeyStore toKeyStore(String alias, char[] password) throws Exception {
        Exception last = null;
        for (String type : new String[]{KeyStore.getDefaultType(), "BKS", "PKCS12", "JKS"}) {
            try {
                KeyStore ks = KeyStore.getInstance(type);
                ks.load(null, null);
                ks.setKeyEntry(alias, privateKey, password, new Certificate[]{certificate});
                return ks;
            } catch (Exception e) {
                last = e;
            }
        }
        throw last;
    }

    private static byte[] readFile(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] b = new byte[(int) f.length()];
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n < 0) throw new IOException("short read: " + f);
                off += n;
            }
            return b;
        } finally {
            in.close();
        }
    }

    private static void writeFileAtomic(File f, byte[] data) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            out.write(data);
            out.getFD().sync();
        } finally {
            out.close();
        }
        if (!tmp.renameTo(f)) {
            f.delete();
            if (!tmp.renameTo(f)) throw new IOException("rename failed: " + f);
        }
    }
}
