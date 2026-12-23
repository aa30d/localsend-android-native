package com.localsend.nativeclient;

public final class Constants {
    private Constants() {}

    /** LocalSend UDP multicast group + port (TCP control/transfer runs on the same port range). */
    public static final String MULTICAST_ADDR = "224.0.0.167";
    public static final int PORT = 53317;

    /** We speak the LocalSend v2 protocol. */
    public static final String PROTOCOL_VERSION = "2.0";

    /** Alias/password of the in-memory keystore holding the per-device TLS identity. */
    public static final String KEYSTORE_PASSWORD = "localsend";
    public static final String KEYSTORE_ALIAS = "localsend";

    public static final int READ_TIMEOUT_MS = 30_000;
    public static final int CONNECT_TIMEOUT_MS = 10_000;
    public static final int UPLOAD_TIMEOUT_MS = 0; // streaming; rely on read timeout
    public static final int CHUNK = 64 * 1024;

    public static final String API_V2 = "/api/localsend/v2";
}
