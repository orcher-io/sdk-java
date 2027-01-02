package io.orcher.opentelemetry;

import io.opentelemetry.api.common.AttributeKey;
import io.orcher.internal.Ending;

/** What spans and measurements are labelled with, the same in every Orcher SDK. */
final class Keys {
    /** The name of this instrumentation. */
    static final String SCOPE = "io.orcher.opentelemetry";

    static final AttributeKey<String> WORKFLOW_ID = AttributeKey.stringKey("orcher.workflow.id");
    static final AttributeKey<String> RUN_ID = AttributeKey.stringKey("orcher.workflow.run_id");
    static final AttributeKey<String> WORKFLOW_TYPE =
            AttributeKey.stringKey("orcher.workflow.type");
    static final AttributeKey<String> TASK_NAME = AttributeKey.stringKey("orcher.task.name");
    static final AttributeKey<String> TASK_ID = AttributeKey.stringKey("orcher.task.id");
    static final AttributeKey<Long> TASK_ATTEMPT = AttributeKey.longKey("orcher.task.attempt");
    static final AttributeKey<String> ACTOR_NAME = AttributeKey.stringKey("orcher.actor.name");
    static final AttributeKey<String> ACTOR_KEY = AttributeKey.stringKey("orcher.actor.key");
    static final AttributeKey<String> ACTOR_OPERATION =
            AttributeKey.stringKey("orcher.actor.operation");
    static final AttributeKey<String> OUTCOME = AttributeKey.stringKey("orcher.outcome");

    private Keys() {}

    static String outcome(Ending ending) {
        return switch (ending) {
            case COMPLETED -> "completed";
            case FAILED -> "failed";
            case CANCELLED -> "cancelled";
            case RESTARTED_FRESH -> "restarted_fresh";
        };
    }
}
