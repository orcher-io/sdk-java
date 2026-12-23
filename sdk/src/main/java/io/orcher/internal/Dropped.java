package io.orcher.internal;

/** Ends the code of a run that is dropped. Not an exception, so that user code lets it pass. */
final class Dropped extends Error {
    private static final long serialVersionUID = 1L;

    Dropped() {
        super("the worker no longer runs this workflow here", null, false, false);
    }
}
