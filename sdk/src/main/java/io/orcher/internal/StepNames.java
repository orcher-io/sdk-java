package io.orcher.internal;

/** How steps are named. It is sdk-core's rule, except where runs from before it are replayed. */
interface StepNames {
    /** sdk-core's rule. */
    StepNames KERNEL = (kind, sequence, name) -> kind.word + "-" + sequence;

    /** A kind of durable call, as its step's id names it. */
    enum Kind {
        TASK("task"),
        TIMER("timer"),
        VALUE("value");

        final String word;

        Kind(String word) {
            this.word = word;
        }
    }

    /**
     * @param name what the call is for, such as the task's name
     */
    String name(Kind kind, long sequence, String name);
}
