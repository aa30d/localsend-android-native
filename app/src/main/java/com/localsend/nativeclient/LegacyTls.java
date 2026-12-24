package com.localsend.nativeclient;

import org.bouncycastle.crypto.params.AsymmetricKeyParameter;
import org.bouncycastle.crypto.params.RSAKeyParameters;
import org.bouncycastle.crypto.params.RSAPrivateCrtKeyParameters;
import org.bouncycastle.tls.AlertDescription;
import org.bouncycastle.tls.Certificate;
import org.bouncycastle.tls.CertificateEntry;
import org.bouncycastle.tls.CertificateRequest;
import org.bouncycastle.tls.DefaultTlsClient;
import org.bouncycastle.tls.DefaultTlsServer;
import org.bouncycastle.tls.HashAlgorithm;
import org.bouncycastle.tls.ProtocolVersion;
import org.bouncycastle.tls.SignatureAlgorithm;
import org.bouncycastle.tls.SignatureAndHashAlgorithm;
import org.bouncycastle.tls.TlsAuthentication;
import org.bouncycastle.tls.TlsClientProtocol;
import org.bouncycastle.tls.TlsCredentials;
import org.bouncycastle.tls.TlsFatalAlert;
import org.bouncycastle.tls.TlsServerCertificate;
import org.bouncycastle.tls.TlsServerProtocol;
import org.bouncycastle.tls.TlsUtils;
import org.bouncycastle.tls.crypto.TlsCertificate;
import org.bouncycastle.tls.crypto.TlsCryptoParameters;
import org.bouncycastle.tls.crypto.impl.bc.BcDefaultTlsCredentialedSigner;
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.cert.X509Certificate;
import java.util.Vector;

/**
 * A bundled, pure-Java TLS stack (BouncyCastle low-level TLS API) for old Android.
 *
 * <p>Android 4.x (API &lt; 20) ships an OpenSSL without AES-GCM and with TLS 1.2 disabled by
 * default, while current official LocalSend apps (Dart / BoringSSL) only accept modern cipher
 * suites. With this class the app speaks TLS 1.2 / 1.3 with ECDHE + AES-GCM / ChaCha20 on any
 * Android version, both as a server (receiving) and as a client (sending).
 *
 * <p>Uses only the lightweight BC crypto API (no JCA provider registration / reflection), so
 * R8 can shrink the library to the handful of classes that are actually used.
 *
 * <p>This class deliberately has no Android dependencies, so it is covered by JVM unit tests.
 */
public final class LegacyTls {

    /** Decrypted streams of an established TLS connection. */
    public interface Conn {
        InputStream in();

        OutputStream out();

        /** DER of the peer's leaf certificate (client side), or null. */
        byte[] peerCertificate();

        String protocol();

        void close();
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final BcTlsCrypto crypto;
    private final AsymmetricKeyParameter serverKey;
    private final TlsCertificate serverCert;

    /** Server identity: our RSA key and self-signed certificate. */
    public LegacyTls(PrivateKey key, X509Certificate cert) throws Exception {
        this.crypto = new BcTlsCrypto(RANDOM);
        this.serverKey = toBcKey(key);
        this.serverCert = crypto.createCertificate(cert.getEncoded());
    }

    static AsymmetricKeyParameter toBcKey(PrivateKey key) {
        if (key instanceof RSAPrivateCrtKey) {
            RSAPrivateCrtKey k = (RSAPrivateCrtKey) key;
            return new RSAPrivateCrtKeyParameters(k.getModulus(), k.getPublicExponent(),
                    k.getPrivateExponent(), k.getPrimeP(), k.getPrimeQ(),
                    k.getPrimeExponentP(), k.getPrimeExponentQ(), k.getCrtCoefficient());
        }
        if (key instanceof RSAPrivateKey) {
            RSAPrivateKey k = (RSAPrivateKey) key;
            return new RSAKeyParameters(true, k.getModulus(), k.getPrivateExponent());
        }
        throw new IllegalArgumentException("Unsupported key type " + key.getAlgorithm());
    }

    // ------------------------------------------------------------------
    // Server
    // ------------------------------------------------------------------

    /** Performs the server handshake on an accepted plain socket. */
    public Conn accept(final Socket socket) throws IOException {
        final TlsServerProtocol proto = new TlsServerProtocol(socket.getInputStream(), socket.getOutputStream());
        final Server server = new Server();
        proto.accept(server);
        return new Conn() {
            @Override public InputStream in() { return proto.getInputStream(); }
            @Override public OutputStream out() { return proto.getOutputStream(); }
            @Override public byte[] peerCertificate() { return null; }
            @Override public String protocol() { return String.valueOf(server.negotiated); }
            @Override public void close() {
                try { proto.close(); } catch (Exception ignored) { }
                try { socket.close(); } catch (Exception ignored) { }
            }
        };
    }

    private final class Server extends DefaultTlsServer {
        volatile ProtocolVersion negotiated;

        Server() {
            super(crypto);
        }

        @Override
        protected ProtocolVersion[] getSupportedVersions() {
            return ProtocolVersion.TLSv13.downTo(ProtocolVersion.TLSv10);
        }

        @Override
        public void notifyHandshakeComplete() throws IOException {
            super.notifyHandshakeComplete();
            negotiated = context.getServerVersion();
        }

        @Override
        public TlsCredentials getCredentials() throws IOException {
            boolean tls13 = TlsUtils.isTLSv13(context);
            @SuppressWarnings("rawtypes")
            Vector clientSigAlgs = context.getSecurityParametersHandshake().getClientSigAlgs();
            SignatureAndHashAlgorithm alg = chooseRsaSigAlg(context.getServerVersion(), clientSigAlgs, tls13);
            Certificate chain = tls13
                    ? new Certificate(TlsUtils.EMPTY_BYTES, new CertificateEntry[]{new CertificateEntry(serverCert, null)})
                    : new Certificate(new TlsCertificate[]{serverCert});
            return new BcDefaultTlsCredentialedSigner(new TlsCryptoParameters(context), crypto,
                    serverKey, chain, alg);
        }
    }

    /** Picks an RSA signature scheme the client offered (PSS for TLS 1.3, PKCS#1 preferred for 1.2). */
    @SuppressWarnings("rawtypes")
    static SignatureAndHashAlgorithm chooseRsaSigAlg(ProtocolVersion v, Vector offered, boolean tls13)
            throws IOException {
        if (!tls13 && !TlsUtils.isSignatureAlgorithmsExtensionAllowed(v)) {
            return null; // TLS 1.0 / 1.1: implicit MD5+SHA1
        }
        if (offered == null) {
            if (tls13) throw new TlsFatalAlert(AlertDescription.missing_extension);
            return new SignatureAndHashAlgorithm(HashAlgorithm.sha1, SignatureAlgorithm.rsa);
        }
        SignatureAndHashAlgorithm[] pref = tls13
                ? new SignatureAndHashAlgorithm[]{
                    SignatureAndHashAlgorithm.rsa_pss_rsae_sha256,
                    SignatureAndHashAlgorithm.rsa_pss_rsae_sha384,
                    SignatureAndHashAlgorithm.rsa_pss_rsae_sha512}
                : new SignatureAndHashAlgorithm[]{
                    new SignatureAndHashAlgorithm(HashAlgorithm.sha256, SignatureAlgorithm.rsa),
                    new SignatureAndHashAlgorithm(HashAlgorithm.sha384, SignatureAlgorithm.rsa),
                    new SignatureAndHashAlgorithm(HashAlgorithm.sha512, SignatureAlgorithm.rsa),
                    SignatureAndHashAlgorithm.rsa_pss_rsae_sha256,
                    new SignatureAndHashAlgorithm(HashAlgorithm.sha1, SignatureAlgorithm.rsa)};
        for (SignatureAndHashAlgorithm want : pref) {
            for (Object o : offered) {
                if (want.equals(o)) return want;
            }
        }
        throw new TlsFatalAlert(AlertDescription.handshake_failure);
    }

    // ------------------------------------------------------------------
    // Client
    // ------------------------------------------------------------------

    /** Opens a TCP connection and performs a trust-all client handshake (peers are self-signed). */
    public static Conn connect(String host, int port, int connectTimeoutMs, int readTimeoutMs) throws IOException {
        final Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), connectTimeoutMs);
            socket.setSoTimeout(readTimeoutMs);
            socket.setTcpNoDelay(true);
            final TlsClientProtocol proto = new TlsClientProtocol(socket.getInputStream(), socket.getOutputStream());
            final Client client = new Client(new BcTlsCrypto(RANDOM));
            proto.connect(client);
            return new Conn() {
                @Override public InputStream in() { return proto.getInputStream(); }
                @Override public OutputStream out() { return proto.getOutputStream(); }
                @Override public byte[] peerCertificate() { return client.peerCert; }
                @Override public String protocol() { return String.valueOf(client.negotiated); }
                @Override public void close() {
                    try { proto.close(); } catch (Exception ignored) { }
                    try { socket.close(); } catch (Exception ignored) { }
                }
            };
        } catch (IOException e) {
            try { socket.close(); } catch (Exception ignored) { }
            throw e;
        } catch (RuntimeException e) {
            try { socket.close(); } catch (Exception ignored) { }
            throw new IOException("TLS handshake failed: " + e, e);
        }
    }

    private static final class Client extends DefaultTlsClient {
        volatile byte[] peerCert;
        volatile ProtocolVersion negotiated;

        Client(BcTlsCrypto crypto) {
            super(crypto);
        }

        @Override
        protected ProtocolVersion[] getSupportedVersions() {
            return ProtocolVersion.TLSv13.downTo(ProtocolVersion.TLSv10);
        }

        @Override
        public void notifyHandshakeComplete() throws IOException {
            super.notifyHandshakeComplete();
            negotiated = context.getServerVersion();
        }

        @Override
        public TlsAuthentication getAuthentication() {
            return new TlsAuthentication() {
                @Override
                public void notifyServerCertificate(TlsServerCertificate serverCertificate) throws IOException {
                    // LocalSend peers use self-signed certs; identity is the fingerprint, not a CA.
                    Certificate c = serverCertificate.getCertificate();
                    if (c != null && !c.isEmpty()) peerCert = c.getCertificateAt(0).getEncoded();
                }

                @Override
                public TlsCredentials getClientCredentials(CertificateRequest certificateRequest) {
                    return null;
                }
            };
        }
    }
}
