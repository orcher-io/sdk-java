package io.orcher.internal;

/** A call the core library refused. */
public final class CoreException extends Exception {
    private static final long serialVersionUID = 1L;

    private final long status;
    private final transient byte[] encoded;

    CoreException(long status, byte[] encoded) {
        super("the ORCHER core library refused the call (status " + status + ")");
        this.status = status;
        this.encoded = encoded == null ? new byte[0] : encoded;
    }

    /** The library's status, always negative. */
    public long status() {
        return status;
    }

    /** An encoded {@code orcher.client.v1.ClientError}. */
    public byte[] encoded() {
        return encoded == null ? new byte[0] : encoded.clone();
    }
}
