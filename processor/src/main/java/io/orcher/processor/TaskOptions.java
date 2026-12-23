package io.orcher.processor;

import java.util.regex.Pattern;
import javax.lang.model.element.AnnotationMirror;

/** The options that {@code @Task} declares, as calls on a TaskEntry. */
final class TaskOptions {
    private static final Pattern DURATION = Pattern.compile("(\\d{1,12})(ms|s|m|h)");
    private static final int UNLIMITED = -1;

    private TaskOptions() {}

    static String of(AnnotationMirror task) throws OrcherProcessor.Refused {
        var calls = new StringBuilder();
        String indent = "\n                ";
        var attempts = (Integer) Annotations.value(task, "retry");
        var policy = (AnnotationMirror) Annotations.value(task, "retryPolicy");
        if (attempts != null && policy != null) {
            throw new OrcherProcessor.Refused("set retry or retryPolicy, not both");
        }
        if (policy != null) {
            attempts = (Integer) Annotations.value(policy, "maxAttempts");
        }
        if (attempts != null && attempts < 1 && attempts != UNLIMITED) {
            throw new OrcherProcessor.Refused(
                    "a task runs at least once, or RetryPolicy.UNLIMITED times, not " + attempts);
        }
        if (attempts != null || policy != null) {
            Object factor = policy == null ? null : Annotations.value(policy, "backoffCoefficient");
            double coefficient = factor == null ? 2 : (Double) factor;
            if (!(coefficient >= 1) || Double.isInfinite(coefficient)) {
                throw new OrcherProcessor.Refused(
                        "a backoff coefficient is at least 1, not " + coefficient);
            }
            calls.append(indent)
                    .append(".retry(")
                    .append(attempts == null ? 3 : attempts)
                    .append(", ")
                    .append(millis(policy, "initialInterval", 1_000))
                    .append("L, ")
                    .append(millis(policy, "maxInterval", 60_000))
                    .append("L, ")
                    .append(coefficient);
            if (policy != null) {
                for (String type : Annotations.strings(policy, "nonRetryableErrorTypes")) {
                    calls.append(", ").append(Annotations.literal(type));
                }
            }
            calls.append(")");
        }
        for (String timeout : new String[] {"timeout", "heartbeatTimeout"}) {
            long millis = millis(task, timeout, 0);
            if (Annotations.value(task, timeout) != null) {
                if (millis == 0) {
                    throw new OrcherProcessor.Refused(timeout + " must be above zero");
                }
                calls.append(indent).append("." + timeout + "(").append(millis).append("L)");
            }
        }
        if (Annotations.value(task, "priority") instanceof Integer priority) {
            if (priority < 0) {
                throw new OrcherProcessor.Refused("a priority is 0 or more, not " + priority);
            }
            calls.append(indent).append(".priority(").append(priority).append(")");
        }
        return calls.toString();
    }

    private static long millis(AnnotationMirror annotation, String element, long byDefault)
            throws OrcherProcessor.Refused {
        String text = annotation == null ? null : Annotations.string(annotation, element);
        if (text == null) {
            return byDefault;
        }
        var written = DURATION.matcher(text);
        if (!written.matches()) {
            throw new OrcherProcessor.Refused(
                    element
                            + " is a number and a unit, such as \"500ms\", \"30s\", \"5m\" or"
                            + " \"2h\", not \""
                            + text
                            + "\"");
        }
        long unit =
                switch (written.group(2)) {
                    case "ms" -> 1;
                    case "s" -> 1_000;
                    case "m" -> 60_000;
                    default -> 3_600_000;
                };
        return Long.parseLong(written.group(1)) * unit;
    }
}
