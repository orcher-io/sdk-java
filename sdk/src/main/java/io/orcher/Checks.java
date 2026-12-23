package io.orcher;

import java.time.Duration;

/** Checks of what a program sets. */
final class Checks {
    private Checks() {}

    static Duration aboveZero(Duration timeout) {
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("a timeout must be above zero, got " + timeout);
        }
        return timeout;
    }

    static int notNegative(String what, int n) {
        return atLeast(what, n, 0);
    }

    static int atLeast(String what, int n, int least) {
        if (n < least) {
            throw new IllegalArgumentException(what + " must be at least " + least + ", got " + n);
        }
        return n;
    }
}
