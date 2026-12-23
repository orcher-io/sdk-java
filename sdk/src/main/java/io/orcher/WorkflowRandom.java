package io.orcher;

import java.util.List;

/**
 * Random values that a replay repeats. They are the values the other ORCHER SDKs give for the same
 * run.
 */
public interface WorkflowRandom {
    /** A random (version 4) UUID. */
    String uuid();

    /** A number from 0 up to but not including 1. */
    double random();

    /** A number from {@code low} up to but not including {@code high}. */
    long randomRange(long low, long high);

    /** True or false. */
    boolean bool();

    /** One of the items. */
    <T> T choose(List<T> items);

    /** That many different items in a random order, or all of them when there are fewer. */
    <T> List<T> chooseMultiple(List<T> items, int count);

    /** Puts the items in a random order. */
    void shuffle(List<?> items);
}
