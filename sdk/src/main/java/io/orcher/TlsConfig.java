package io.orcher;

/**
 * TLS beyond what an https URL gives by itself. Certificates and keys are PEM.
 *
 * <pre>{@code
 * TlsConfig.create().caCert(Files.readAllBytes(path))
 * }</pre>
 */
public final class TlsConfig {
    private static final byte[] NONE = {};

    final byte[] caCert;
    final byte[] clientCert;
    final byte[] clientKey;
    final String domainName;

    private TlsConfig(byte[] caCert, byte[] clientCert, byte[] clientKey, String domainName) {
        this.caCert = caCert;
        this.clientCert = clientCert;
        this.clientKey = clientKey;
        this.domainName = domainName;
    }

    public static TlsConfig create() {
        return new TlsConfig(NONE, NONE, NONE, "");
    }

    /** The authority to verify the engine against. The default is the system's. */
    public TlsConfig caCert(byte[] pem) {
        return new TlsConfig(pem.clone(), clientCert, clientKey, domainName);
    }

    /** Identifies this side, for mutual TLS. */
    public TlsConfig clientCert(byte[] certPem, byte[] keyPem) {
        return new TlsConfig(caCert, certPem.clone(), keyPem.clone(), domainName);
    }

    /** The name in the engine's certificate, when it is not the URL's host. */
    public TlsConfig domainName(String name) {
        return new TlsConfig(caCert, clientCert, clientKey, name);
    }
}
