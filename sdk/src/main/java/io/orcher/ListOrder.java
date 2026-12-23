package io.orcher;

/** The order of a list of workflows. */
public enum ListOrder {
    /** The first started first. */
    START_TIME_ASCENDING("LIST_ORDER_START_TIME_ASC"),
    /** The last started first. */
    START_TIME_DESCENDING("LIST_ORDER_START_TIME_DESC"),
    /** The first ended first. */
    CLOSE_TIME_ASCENDING("LIST_ORDER_CLOSE_TIME_ASC"),
    /** The last ended first. */
    CLOSE_TIME_DESCENDING("LIST_ORDER_CLOSE_TIME_DESC");

    /** The protocol's name for it. */
    final String wire;

    ListOrder(String wire) {
        this.wire = wire;
    }
}
