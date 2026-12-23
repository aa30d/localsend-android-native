package com.localsend.nativeclient;

import android.content.Context;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.security.KeyManagementException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Loads the bundled self-signed keystore and exposes the SSL material LocalSend needs.
 *
 * <p>Two factory flavours are provided:
 * <ul>
 *   <li>a server factory backed by our keystore (used by the receive HTTPS server), and</li>
 *   <li>a client factory that trusts every certificate (LocalSend peers are all self-signed).</li>
 * </ul>
 *
 * <p>All supported TLS protocol versions are enabled so an old Android (4.0+) can still
 * negotiate a handshake with modern LocalSend clients.
 */
public final class TlsManager {

    private final KeyStore keyStore;
    private final String password;
    private final SSLContext serverCtx;
    private final SSLSocketFactory clientFactory;
    private String fingerprint;

    public TlsManager(Context context) throws Exception {
        this.password = Constants.KEYSTORE_PASSWORD;

        keyStore = KeyStore.getInstance("PKCS12");
        InputStream in = null;
        try {
            in = context.getResources().openRawResource(R.raw.localsend_keystore);
            keyStore.load(in, password.toCharArray());
        } finally {
            if (in != null) {
                try { in.close(); } catch (IOException ignored) { }
            }
        }

        // Fingerprint = SHA-256 of the DER-encoded certificate.
        String alias = findAlias(keyStore);
        Certificate cert = keyStore.getCertificate(alias);
        byte[] der = cert.getEncoded();
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        fingerprint = toHex(md.digest(der));

        // Server context (our own cert).
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keyStore, password.toCharArray());
        serverCtx = SSLContext.getInstance("TLS");
        serverCtx.init(kmf.getKeyManagers(), null, null);

        // Client context (trust everyone).
        TrustManager[] trustAll = new TrustManager[]{
                new X509TrustManager() {
                    @Override
                    public void checkClientTrusted(X509Certificate[] chain, String authType) { }

                    @Override
                    public void checkServerTrusted(X509Certificate[] chain, String authType) { }

                    @Override
                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }
                }
        };
        SSLContext clientCtx = SSLContext.getInstance("TLS");
        clientCtx.init(null, trustAll, new SecureRandom());
        clientFactory = new CompatSSLSocketFactory(clientCtx.getSocketFactory());
    }

    public SSLServerSocketFactory getServerSocketFactory() {
        return serverCtx.getServerSocketFactory();
    }

    public SSLSocketFactory getClientSocketFactory() {
        return clientFactory;
    }

    public String getFingerprint() {
        return fingerprint;
    }

    /** Enable every TLS version the runtime supports on a freshly created socket. */
    public static void enableAllProtocols(SSLSocket socket) {
        try {
            String[] supported = socket.getSupportedProtocols();
            java.util.ArrayList<String> wanted = new java.util.ArrayList<>();
            for (String p : supported) {
                String u = p.toUpperCase();
                if (u.startsWith("TLS")) wanted.add(p);
            }
            if (!wanted.isEmpty()) {
                socket.setEnabledProtocols(wanted.toArray(new String[0]));
            }
        } catch (Exception ignored) { }
    }

    public static void enableAllProtocols(SSLServerSocket socket) {
        try {
            String[] supported = socket.getSupportedProtocols();
            java.util.ArrayList<String> wanted = new java.util.ArrayList<>();
            for (String p : supported) {
                String u = p.toUpperCase();
                if (u.startsWith("TLS")) wanted.add(p);
            }
            if (!wanted.isEmpty()) {
                socket.setEnabledProtocols(wanted.toArray(new String[0]));
            }
        } catch (Exception ignored) { }
    }

    private static String findAlias(KeyStore ks) throws Exception {
        java.util.Enumeration<String> aliases = ks.aliases();
        while (aliases.hasMoreElements()) {
            String a = aliases.nextElement();
            if (ks.isKeyEntry(a)) return a;
        }
        aliases = ks.aliases();
        if (aliases.hasMoreElements()) return aliases.nextElement();
        throw new IllegalStateException("no key in keystore");
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    /**
     * Wraps a delegate {@link SSLSocketFactory} and enables all supported TLS protocol
     * versions on every socket it produces. Needed so HttpsURLConnection on older
     * platforms offers TLS 1.2 to peers that require it.
     */
    private static class CompatSSLSocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory delegate;

        CompatSSLSocketFactory(SSLSocketFactory delegate) {
            this.delegate = delegate;
        }

        private Socket patch(Socket s) {
            if (s instanceof SSLSocket) {
                enableAllProtocols((SSLSocket) s);
            }
            return s;
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket() throws IOException {
            return patch(delegate.createSocket());
        }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            return patch(delegate.createSocket(s, host, port, autoClose));
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException, UnknownHostException {
            return patch(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort)
                throws IOException, UnknownHostException {
            return patch(delegate.createSocket(host, port, localHost, localPort));
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return patch(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort)
                throws IOException {
            return patch(delegate.createSocket(address, port, localAddress, localPort));
        }
    }
}
