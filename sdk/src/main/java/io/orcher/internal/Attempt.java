package io.orcher.internal;

import com.google.protobuf.InvalidProtocolBufferException;
import io.orcher.ApplicationException;
import io.orcher.OrcherException;
import io.orcher.StreamWriter;
import io.orcher.TaskCanceledException;
import io.orcher.TaskContext;
import io.orcher.UsageRecord;
import io.orcher.internal.proto.host.StreamAppend;
import io.orcher.internal.proto.host.TaskAssignment;
import io.orcher.internal.proto.host.TaskHeartbeat;
import io.orcher.internal.proto.host.TaskOutcome;
import io.orcher.internal.proto.host.TaskUsage;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** One attempt of a task, on the thread that makes it. */
public final class Attempt implements TaskContext {
    /** Why an attempt is to stop. */
    public enum Stop {
        CANCELLED("the engine asked the task to stop"),
        TIMED_OUT("the attempt ran out of time"),
        WORKER("the worker is stopping");

        final String message;

        Stop(String message) {
            this.message = message;
        }
    }

    /** The longest finish reason the engine keeps, in bytes. */
    private static final int MAX_FINISH_REASON = 128;

    private static final BigInteger MAX_MICROS = BigInteger.valueOf(Long.MAX_VALUE);

    private final TaskAssignment assignment;
    private final Codec codec;
    private final TaskRunner.Reports reports;
    private final Thread thread = Thread.currentThread();

    private boolean ended;
    private Stop stopped;
    private final TaskUsage.Builder usage = TaskUsage.newBuilder();
    private long rateLimitUsed;
    private boolean failureLogged;

    public Attempt(TaskAssignment assignment, Codec codec, TaskRunner.Reports reports) {
        this.assignment = assignment;
        this.codec = codec;
        this.reports = reports;
    }

    /** Asks the task to stop, by interrupting its thread. The first reason stands. */
    public synchronized void stop(Stop reason) {
        if (!ended && stopped == null) {
            stopped = reason;
            thread.interrupt();
        }
    }

    /**
     * Called on the task's own thread once its code has ended. It is not interrupted from here on,
     * so its outcome can be reported.
     */
    synchronized void end() {
        ended = true;
        Thread.interrupted();
    }

    /** Says that an interceptor has logged why it failed. */
    public void failureLogged() {
        failureLogged = true;
    }

    boolean isFailureLogged() {
        return failureLogged;
    }

    synchronized Stop stopped() {
        return stopped;
    }

    byte[] token() {
        return assignment.getToken().toByteArray();
    }

    /** Adds what the task recorded. */
    public synchronized void addTo(TaskOutcome.Builder outcome) {
        outcome.setRateLimitUsedCost(rateLimitUsed);
        TaskUsage used = usage.build();
        if (!used.equals(TaskUsage.getDefaultInstance())) {
            outcome.setUsage(used);
        }
    }

    @Override
    public String workflowId() {
        return assignment.getRun().getWorkflowId();
    }

    @Override
    public String runId() {
        return assignment.getRun().getRunId();
    }

    @Override
    public String taskId() {
        return assignment.getTaskId();
    }

    @Override
    public String taskType() {
        return assignment.getTaskType();
    }

    @Override
    public int attempt() {
        return Math.max(assignment.getAttempt(), 1);
    }

    @Override
    public boolean isCancelled() {
        return stopped() == Stop.CANCELLED;
    }

    @Override
    public Duration heartbeatTimeout() {
        return Times.of(assignment.getHeartbeatTimeout());
    }

    @Override
    public void heartbeat() {
        send(TaskHeartbeat.newBuilder());
    }

    @Override
    public void heartbeat(Object details) {
        send(
                TaskHeartbeat.newBuilder()
                        .setDetails(Codec.payload(codec.encode(details, "a heartbeat's details"))));
    }

    private void send(TaskHeartbeat.Builder heartbeat) {
        Stop reason;
        synchronized (this) {
            if (ended) {
                throw new IllegalStateException("the task has ended");
            }
            reason = stopped;
        }
        if (reason == null) {
            try {
                if (!reports.heartbeat(heartbeat.setToken(assignment.getToken()).build())) {
                    return;
                }
            } catch (CoreException e) {
                throw Errors.of(e);
            } catch (InvalidProtocolBufferException e) {
                throw new OrcherException("a heartbeat's answer can't be read", e);
            }
            stop(Stop.CANCELLED);
            reason = Stop.CANCELLED;
        }
        throw new TaskCanceledException(reason.message);
    }

    @Override
    public StreamWriter stream(String name) {
        return reports.writer(
                name,
                codec,
                () -> StreamAppend.newBuilder().setTaskToken(assignment.getToken()),
                () -> stop(Stop.CANCELLED));
    }

    @Override
    public synchronized void recordRateLimitUse(long used) {
        if (used < 0) {
            throw new IllegalArgumentException("a use is 0 or more, got " + used);
        }
        rateLimitUsed = used;
    }

    @Override
    public synchronized UsageRecord recordUsage(long inputTokens, long outputTokens) {
        if (inputTokens < 0 || outputTokens < 0) {
            throw invalid("tokens are 0 or more, got " + inputTokens + " and " + outputTokens);
        }
        usage.setInputTokens(sum(usage.getInputTokens(), inputTokens));
        usage.setOutputTokens(sum(usage.getOutputTokens(), outputTokens));
        return new Record();
    }

    private static long sum(long a, long b) {
        return a > Long.MAX_VALUE - b ? Long.MAX_VALUE : a + b;
    }

    /** A mistake in what is recorded, which another attempt would make again. */
    private static ApplicationException invalid(String message) {
        return ApplicationException.nonRetryable("InvalidUsage", message);
    }

    private final class Record implements UsageRecord {
        @Override
        public UsageRecord finishReason(String reason) {
            if (reason.getBytes(StandardCharsets.UTF_8).length > MAX_FINISH_REASON) {
                throw invalid(
                        "a finish reason is at most "
                                + MAX_FINISH_REASON
                                + " bytes, got \""
                                + reason
                                + "\"");
            }
            synchronized (Attempt.this) {
                usage.setFinishReason(reason);
            }
            return this;
        }

        @Override
        public UsageRecord cost(double amount, String currency) {
            if (!currency.matches("[A-Z]{3}")) {
                throw invalid(
                        "a currency is an ISO 4217 code of three upper-case letters, got \""
                                + currency
                                + "\"");
            }
            if (!(amount >= 0) || Double.isInfinite(amount)) {
                throw invalid("a cost is a finite amount of 0 or more, got " + amount);
            }
            // From its shortest decimal form, so that 0.0041 is exactly 4100 millionths.
            BigInteger micros =
                    BigDecimal.valueOf(amount)
                            .movePointRight(6)
                            .setScale(0, RoundingMode.HALF_EVEN)
                            .toBigInteger();
            if (micros.compareTo(MAX_MICROS) > 0) {
                throw invalid("a cost of " + amount + " is too large to record");
            }
            synchronized (Attempt.this) {
                String known = usage.getCurrency();
                if (!known.isEmpty() && !known.equals(currency)) {
                    throw invalid(
                            "this attempt's cost is in "
                                    + known
                                    + "; record every cost of one attempt in the same currency,"
                                    + " not "
                                    + currency);
                }
                usage.setCurrency(currency);
                usage.setCostMicros(sum(usage.getCostMicros(), micros.longValueExact()));
            }
            return this;
        }
    }
}
