package io.orcher.internal;

import com.google.protobuf.ByteString;
import io.orcher.RetryPolicy;
import java.time.Duration;

/** A restart, as sdk-core takes it. */
final class Restart extends io.orcher.RestartFresh {
    private static final long serialVersionUID = 1L;

    private final transient io.orcher.internal.proto.kernel.RestartFresh.Builder command =
            io.orcher.internal.proto.kernel.RestartFresh.newBuilder();

    Restart(ByteString input) {
        command.addInput(Codec.payload(input));
    }

    io.orcher.internal.proto.kernel.RestartFresh command() {
        return command.build();
    }

    @Override
    public Restart workflowType(String name) {
        command.setWorkflowType(Children.notEmpty("the workflow type", name));
        return this;
    }

    @Override
    public Restart taskQueue(String queue) {
        command.setTaskQueue(Children.notEmpty("the task queue", queue));
        return this;
    }

    @Override
    public Restart timeout(Duration timeout) {
        command.setExecutionTimeout(Times.of(Children.aboveZero(timeout)));
        return this;
    }

    @Override
    public Restart retryPolicy(RetryPolicy policy) {
        command.setRetryPolicy(RunContext.encoded(policy));
        return this;
    }
}
