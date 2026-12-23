package com.localsend.nativeclient;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Generates an RSA key pair and a self-signed X.509 v3 certificate using nothing but
 * {@code java.security} plus a tiny DER encoder.
 *
 * <p>Android has no public certificate-builder API (and we deliberately ship no
 * BouncyCastle), so the TBSCertificate is assembled by hand. Pure Java — no Android
 * classes — so it is unit-tested on the JVM in CI.
 */
public final class CertBuilder {

    private CertBuilder() {}

    public static final class Result {
        public final PrivateKey privateKey;
        public final X509Certificate certificate;

        Result(PrivateKey k, X509Certificate c) {
            privateKey = k;
            certificate = c;
        }
    }

    private static final String OID_SHA256_RSA = "1.2.840.113549.1.1.11";
    private static final String OID_SHA1_RSA = "1.2.840.113549.1.1.5";
    private static final String OID_CN = "2.5.4.3";

    public static Result generate(String commonName, int keyBits) throws Exception {
        SecureRandom rnd = new SecureRandom();
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(keyBits, rnd);
        KeyPair kp = kpg.generateKeyPair();

        // Prefer SHA-256; fall back to SHA-1 on runtimes lacking it.
        String sigAlg = "SHA256withRSA";
        String sigOid = OID_SHA256_RSA;
        Signature signer;
        try {
            signer = Signature.getInstance(sigAlg);
        } catch (Exception e) {
            sigAlg = "SHA1withRSA";
            sigOid = OID_SHA1_RSA;
            signer = Signature.getInstance(sigAlg);
        }

        byte[] algId = seq(oid(sigOid), nul());
        byte[] name = seq(set(seq(oid(OID_CN), utf8(commonName))));

        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        cal.add(Calendar.DAY_OF_YEAR, -1);
        Date notBefore = cal.getTime();
        cal.add(Calendar.YEAR, 20);
        Date notAfter = cal.getTime();

        BigInteger serial = new BigInteger(63, rnd).add(BigInteger.ONE);

        byte[] tbs = seq(
                tlv(0xA0, integer(BigInteger.valueOf(2))), // [0] EXPLICIT version v3
                integer(serial),
                algId,
                name,                                       // issuer
                seq(time(notBefore), time(notAfter)),       // validity
                name,                                       // subject (self-signed)
                kp.getPublic().getEncoded()                 // SubjectPublicKeyInfo
        );

        signer.initSign(kp.getPrivate());
        signer.update(tbs);
        byte[] sig = signer.sign();

        byte[] der = seq(tbs, algId, bitString(sig));

        X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(der));
        cert.verify(kp.getPublic());
        return new Result(kp.getPrivate(), cert);
    }

    // ------------------------------------------------------------------
    // Minimal DER encoder
    // ------------------------------------------------------------------

    static byte[] tlv(int tag, byte[]... parts) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (byte[] p : parts) body.write(p, 0, p.length);
        byte[] b = body.toByteArray();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        int n = b.length;
        if (n < 0x80) {
            out.write(n);
        } else {
            int bytes = 0;
            for (int t = n; t > 0; t >>>= 8) bytes++;
            out.write(0x80 | bytes);
            for (int i = bytes - 1; i >= 0; i--) out.write((n >>> (8 * i)) & 0xff);
        }
        out.write(b, 0, b.length);
        return out.toByteArray();
    }

    static byte[] seq(byte[]... parts) {
        return tlv(0x30, parts);
    }

    static byte[] set(byte[]... parts) {
        return tlv(0x31, parts);
    }

    static byte[] integer(BigInteger v) {
        return tlv(0x02, v.toByteArray());
    }

    static byte[] nul() {
        return new byte[]{0x05, 0x00};
    }

    static byte[] utf8(String s) {
        try {
            return tlv(0x0C, s.getBytes("UTF-8"));
        } catch (java.io.UnsupportedEncodingException e) {
            throw new RuntimeException(e);
        }
    }

    static byte[] bitString(byte[] b) {
        return tlv(0x03, new byte[]{0x00}, b);
    }

    static byte[] oid(String dotted) {
        String[] p = dotted.split("\\.");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(Integer.parseInt(p[0]) * 40 + Integer.parseInt(p[1]));
        for (int i = 2; i < p.length; i++) {
            long v = Long.parseLong(p[i]);
            byte[] tmp = new byte[10];
            int n = 0;
            tmp[n++] = (byte) (v & 0x7f);
            v >>>= 7;
            while (v > 0) {
                tmp[n++] = (byte) (0x80 | (v & 0x7f));
                v >>>= 7;
            }
            for (int j = n - 1; j >= 0; j--) out.write(tmp[j]);
        }
        return tlv(0x06, out.toByteArray());
    }

    static byte[] time(Date d) {
        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        c.setTime(d);
        boolean utc = c.get(Calendar.YEAR) < 2050; // RFC 5280 4.1.2.5
        SimpleDateFormat f = new SimpleDateFormat(utc ? "yyMMddHHmmss'Z'" : "yyyyMMddHHmmss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        try {
            return tlv(utc ? 0x17 : 0x18, f.format(d).getBytes("US-ASCII"));
        } catch (java.io.UnsupportedEncodingException e) {
            throw new RuntimeException(e);
        }
    }
}
