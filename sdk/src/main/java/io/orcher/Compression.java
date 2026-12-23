package io.orcher;

/**
 * How values are compressed before they are sent, and before they are encrypted. A client and the
 * workers it works with need the same.
 */
public enum Compression {
    /** Values are sent as they are. */
    NONE,
    GZIP
}
