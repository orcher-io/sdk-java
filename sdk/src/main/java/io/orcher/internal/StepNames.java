package io.orcher.internal;

import io.orcher.internal.proto.kernel.RunRef;
import io.orcher.internal.proto.kernel.RunStarted;

/** How steps are named. It is sdk-core's rule, except where runs from before it are replayed. */
interface StepNames {
    /** sdk-core's rule. */
    StepNames KERNEL = (kind, sequence, name) -> kind.word + "-" + sequence;

    /** A kind of durable call, as its step's id names it. */
    enum Kind {
        TASK("task"),
        TIMER("timer"),
        VALUE("value"),
        AWAIT("await"),
        CHILD("child");

        final String word;

        Kind(String word) {
            this.word = word;
        }
    }

    /**
     * @param name what the call is for, such as the task's name
     */
    String name(Kind kind, long sequence, String name);

    /**
     * The workflow id of a child that the code does not name. Runs that continue one another have
     * one lineage, so a retried run finds the children it had.
     */
    default String child(RunRef parent, RunStarted started, long sequence) {
        return started.getHistoryLineage() + "-child-" + sequence;
    }
}
