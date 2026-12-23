package io.orcher;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * Undoes the steps of a workflow when a later one fails: each step that succeeds leaves a
 * compensation, and these run in reverse order.
 *
 * <pre>{@code
 * var saga = new Saga();
 * Hotel hotel = saga.addStep(() -> ctx.executeTask(Trips::bookHotel, trip).await())
 *         .withCompensation(() -> ctx.executeTask(Trips::cancelHotel, trip).await())
 *         .execute();
 * Flight flight = saga.addStep(() -> ctx.executeTask(Trips::bookFlight, trip).await())
 *         .execute(); // when it fails, the hotel is cancelled, and it throws
 * saga.commit();
 * }</pre>
 *
 * <p>A saga belongs to one run of a workflow and is rebuilt when the run is replayed.
 */
public final class Saga {
    private record Compensation(String name, Action undo) {}

    private final List<Compensation> compensations = new ArrayList<>();
    private boolean completed;
    private int steps;

    /** A step that does what {@code action} does, once {@link Step#execute} is called. */
    public <T> Step<T> addStep(Callable<T> action) {
        return new Step<>(action);
    }

    /** {@link #addStep(Callable)} for a step without a result. */
    public Step<Void> addStep(Action action) {
        return new Step<>(
                () -> {
                    action.run();
                    return null;
                });
    }

    /**
     * A step to run with {@link #execute}.
     *
     * @param <T> what the step returns
     */
    public final class Step<T> {
        private final Callable<T> action;
        private Action compensation;
        private String name;

        private Step(Callable<T> action) {
            this.action = action;
        }

        /** Undoes the step with {@code compensation} if a later one fails. */
        public Step<T> withCompensation(Action compensation) {
            this.compensation = compensation;
            return this;
        }

        /**
         * Names the step's compensation in a {@link SagaCompensationException}. The default is
         * "step_" and the step's number, from 1.
         */
        public Step<T> name(String name) {
            this.name = name;
            return this;
        }

        /**
         * Runs the step. If it fails, the compensations of the steps before it run, and then its
         * exception is thrown. A checked one is the cause of an {@link OrcherException}.
         *
         * @throws SagaCompensationException when a compensation failed too
         */
        public T execute() {
            T result;
            try {
                result = action.call();
            } catch (Exception e) {
                try {
                    compensate();
                } catch (SagaCompensationException failed) {
                    throw new SagaCompensationException(failed.failed(), failed.reason(), e);
                }
                throw e instanceof RuntimeException unchecked
                        ? unchecked
                        : new OrcherException(e.toString(), e);
            }
            if (compensation == null) {
                steps++;
            } else {
                addCompensation(name, compensation);
            }
            return result;
        }
    }

    /**
     * Adds what undoes something the workflow did itself, for a compensation that needs its result.
     *
     * @param name for a {@link SagaCompensationException}; null for "step_" and a number
     */
    public void addCompensation(String name, Action compensation) {
        steps++;
        compensations.add(new Compensation(name == null ? "step_" + steps : name, compensation));
    }

    /**
     * Runs the compensations, the last added first. All of them run, also when one fails. It does
     * nothing once the saga is completed, by {@link #commit} or by compensating.
     *
     * @return how many ran
     * @throws SagaCompensationException when one of them failed
     */
    public int compensate() {
        if (completed) {
            return 0;
        }
        completed = true;
        var failed = new ArrayList<String>();
        Exception reason = null;
        for (Compensation compensation : compensations.reversed()) {
            try {
                compensation.undo.run();
            } catch (Exception e) {
                failed.add(compensation.name);
                reason = reason == null ? e : reason;
            }
        }
        if (reason != null) {
            throw new SagaCompensationException(failed, reason, null);
        }
        return compensations.size();
    }

    /** Completes the saga, so that nothing is undone. */
    public void commit() {
        completed = true;
    }

    /** Whether the saga was committed or compensated. */
    public boolean isCompleted() {
        return completed;
    }
}
