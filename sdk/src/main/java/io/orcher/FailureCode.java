package io.orcher;

/** Why a task failed. */
public enum FailureCode {
    UNSPECIFIED,
    APPLICATION,
    TIMED_OUT,
    CANCELLED,
    TERMINATED,
    NON_DETERMINISM,
    PAYLOAD_TOO_LARGE,
    INVALID_COMMAND
}
