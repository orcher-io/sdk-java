package io.orcher;

/** What happens to a child workflow that still runs when its parent ends. */
public enum OrphanPolicy {
    /** The child is ended at once, with no chance to clean up. */
    TERMINATE,
    /** The child is asked to cancel, so that it can clean up. It is the default. */
    CANCEL,
    /** The child runs on. */
    ABANDON
}
