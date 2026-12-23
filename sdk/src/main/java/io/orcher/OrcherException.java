package io.orcher;

/** What the SDK throws, but for a mistake in how it is called. */
public class OrcherException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public OrcherException(String message) {
        super(message);
    }

    public OrcherException(String message, Throwable cause) {
        super(message, cause);
    }
}
