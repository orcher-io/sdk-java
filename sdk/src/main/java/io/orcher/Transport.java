package io.orcher;

/** How a worker gets its work from the engine. */
public enum Transport {
    /** The worker asks for work, with requests that wait until there is some. */
    POLL,
    /**
     * The worker keeps one stream open, on which the engine sends work as the worker has room for
     * it, and a cancelled task hears of it at once. The worker polls when the engine does not serve
     * streams. It is the default.
     */
    STREAM
}
