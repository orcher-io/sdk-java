package io.orcher.internal;

import com.google.protobuf.ByteString;
import io.orcher.ChildWorkflowCall;
import io.orcher.ChildWorkflowFailedException;
import io.orcher.ChildWorkflowHandle;
import io.orcher.ChildWorkflowStart;
import io.orcher.OrphanPolicy;
import io.orcher.RetryPolicy;
import io.orcher.internal.Registry.WorkflowDefinition;
import io.orcher.internal.proto.kernel.CancelChild;
import io.orcher.internal.proto.kernel.Command;
import io.orcher.internal.proto.kernel.Outcome;
import io.orcher.internal.proto.kernel.SendEvent;
import io.orcher.internal.proto.kernel.StartChild;
import java.time.Duration;
import java.util.function.Consumer;

/** The child workflows of a run. */
final class Children {
    private Children() {}

    static String notEmpty(String what, String text) {
        if (text.isEmpty()) {
            throw new IllegalArgumentException(what + " is empty");
        }
        return text;
    }

    static Duration aboveZero(Duration timeout) {
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("a timeout must be above zero, got " + timeout);
        }
        return timeout;
    }

    /** One child, whether or not its result is waited for. */
    static final class Child<O> {
        private final Run run;
        private final WorkflowDefinition definition;
        private final String what;
        private final StartChild.Builder start;
        private final Run.Call call;

        /** An option was refused: what is left of the call is not what the program meant. */
        private boolean invalid;

        Child(Run run, WorkflowDefinition definition, Object input) {
            this.run = run;
            this.definition = definition;
            what = "child workflow \"" + definition.name + "\"";
            start =
                    StartChild.newBuilder()
                            .setWorkflowType(definition.name)
                            .setTaskQueue(run.ref.getTaskQueue())
                            .setOrphanPolicy(
                                    io.orcher.internal.proto.kernel.OrphanPolicy
                                            .ORPHAN_POLICY_CANCEL);
            call = run.issue(StepNames.Kind.CHILD, definition.name, this::command);
            if (!call.isAnswered()) {
                // Now, since the workflow may change the input later.
                invalid = true;
                start.addInput(
                        Codec.payload(run.runner.codec.encode(input, "the input of " + what)));
                invalid = false;
            }
        }

        private Command.Builder command(boolean satisfied) {
            if (invalid) {
                return null;
            }
            var command =
                    satisfied
                            ? StartChild.newBuilder().setWorkflowType(definition.name)
                            : start.clone();
            return Command.newBuilder().setStartChild(command.setWorkflowId(call.id()));
        }

        private void option(String name, Consumer<StartChild.Builder> change) {
            run.checkUsable();
            if (call.isSealed()) {
                throw new IllegalStateException(
                        what
                                + ": "
                                + name
                                + " was set after the child was started; chain options onto the"
                                + " call");
            }
            invalid = true;
            change.accept(start);
            invalid = false;
        }

        void workflowId(String id) {
            option("workflowId", start -> call.name(notEmpty(what + ": the workflow id", id)));
        }

        void taskQueue(String queue) {
            option(
                    "taskQueue",
                    start -> start.setTaskQueue(notEmpty(what + ": the task queue", queue)));
        }

        void executionTimeout(Duration timeout) {
            option(
                    "executionTimeout",
                    start -> start.setExecutionTimeout(Times.of(aboveZero(timeout))));
        }

        void orphanPolicy(OrphanPolicy policy) {
            option(
                    "orphanPolicy",
                    start ->
                            start.setOrphanPolicy(
                                    io.orcher.internal.proto.kernel.OrphanPolicy.valueOf(
                                            "ORPHAN_POLICY_" + policy.name())));
        }

        void retryPolicy(RetryPolicy policy) {
            option("retryPolicy", start -> start.setRetryPolicy(RunContext.encoded(policy)));
        }

        @SuppressWarnings("unchecked") // the processor took the type from the workflow's method
        O result() {
            Outcome outcome = call.await();
            String reason = outcome.getFailure().getMessage();
            switch (outcome.getEnd()) {
                case END_CANCELLED -> reason = "it was cancelled";
                case END_TIMED_OUT -> reason = "it timed out";
                case END_TERMINATED ->
                        reason = "it was terminated" + (reason.isEmpty() ? "" : ": " + reason);
                case END_FAILED -> {}
                default -> {
                    if (!outcome.hasFailure()) {
                        return (O)
                                run.runner.codec.decode(
                                        outcome.getValue().getData(),
                                        definition.output,
                                        "the result of " + what);
                    }
                }
            }
            throw new ChildWorkflowFailedException(
                    definition.name,
                    call.id(),
                    reason,
                    Failures.code(outcome.getFailure(), outcome.getEnd()));
        }
    }

    record Called<O>(Child<O> child) implements ChildWorkflowCall<O> {
        @Override
        public ChildWorkflowCall<O> workflowId(String id) {
            child.workflowId(id);
            return this;
        }

        @Override
        public ChildWorkflowCall<O> taskQueue(String queue) {
            child.taskQueue(queue);
            return this;
        }

        @Override
        public ChildWorkflowCall<O> executionTimeout(Duration timeout) {
            child.executionTimeout(timeout);
            return this;
        }

        @Override
        public ChildWorkflowCall<O> orphanPolicy(OrphanPolicy policy) {
            child.orphanPolicy(policy);
            return this;
        }

        @Override
        public ChildWorkflowCall<O> retryPolicy(RetryPolicy policy) {
            child.retryPolicy(policy);
            return this;
        }

        @Override
        public O await() {
            return child.result();
        }
    }

    record Started<O>(Child<O> child) implements ChildWorkflowStart<O> {
        Started {
            child.call.keep();
        }

        @Override
        public ChildWorkflowStart<O> workflowId(String id) {
            child.workflowId(id);
            return this;
        }

        @Override
        public ChildWorkflowStart<O> taskQueue(String queue) {
            child.taskQueue(queue);
            return this;
        }

        @Override
        public ChildWorkflowStart<O> executionTimeout(Duration timeout) {
            child.executionTimeout(timeout);
            return this;
        }

        @Override
        public ChildWorkflowStart<O> orphanPolicy(OrphanPolicy policy) {
            child.orphanPolicy(policy);
            return this;
        }

        @Override
        public ChildWorkflowStart<O> retryPolicy(RetryPolicy policy) {
            child.retryPolicy(policy);
            return this;
        }

        @Override
        public ChildWorkflowHandle<O> handle() {
            // The handle names the child, so its id no longer changes.
            child.call.seal();
            return new Handle<>(child);
        }
    }

    private record Handle<O>(Child<O> child) implements ChildWorkflowHandle<O> {
        @Override
        public String workflowId() {
            return child.call.id();
        }

        @Override
        public String runId() {
            child.run.checkTurn();
            return child.run.childRun(workflowId());
        }

        @Override
        public String workflowType() {
            return child.definition.name;
        }

        @Override
        public O result() {
            return child.result();
        }

        @Override
        public void sendEvent(String eventName, Object value) {
            ByteString data =
                    child.run.runner.codec.encode(value, "the event \"" + eventName + "\"");
            once(
                    "send_event:" + workflowId() + ":" + eventName,
                    Command.newBuilder()
                            .setSendEvent(
                                    SendEvent.newBuilder()
                                            .setWorkflowId(workflowId())
                                            .setName(eventName)
                                            .setPayload(Codec.payload(data))));
        }

        @Override
        public void cancel() {
            once(
                    "cancel_child:" + workflowId(),
                    Command.newBuilder()
                            .setCancelChild(CancelChild.newBuilder().setStepId(workflowId())));
        }

        /**
         * Has the engine do what history could not say was done: a recorded value says it, so that
         * a replay does not ask again.
         */
        private void once(String stepName, Command.Builder command) {
            child.run.checkUsable();
            child.run.recordValue(stepName, command.build(), () -> ByteString.copyFromUtf8("null"));
        }
    }
}
