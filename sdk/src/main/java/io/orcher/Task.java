package io.orcher;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A method that a workflow calls as a task: work that reads or changes the outside world.
 *
 * <pre>{@code
 * @Task(name = "send-confirmation", retry = 3)
 * static String sendConfirmation(TaskContext ctx, Order order) {
 *     return mailer.send(order.email());
 * }
 * }</pre>
 *
 * <p>It takes a {@link TaskContext} and at most one input. A worker in the same program runs it
 * without being told of it. A task that fails is retried, so it may run more than once.
 *
 * <p>A task that needs what its worker holds, such as a database, is an instance method. The worker
 * is given the object with {@link Worker#registerTaskInstance}.
 *
 * <p>An abstract method of an interface is a task that another program runs, in Java or not.
 *
 * <p>Durations are written as a number and a unit: {@code "500ms"}, {@code "30s"}, {@code "5m"} or
 * {@code "2h"}. An option chained onto the call takes the place of the one here.
 */
@Documented
@Retention(RetentionPolicy.CLASS)
@Target(ElementType.METHOD)
public @interface Task {
    /** What the engine knows the task by. The default is the method's name. */
    String name() default "";

    /**
     * How many times the task runs at most, the first included. {@link RetryPolicy#UNLIMITED}
     * retries for as long as it takes.
     */
    int retry() default 3;

    /** How it is retried, in place of {@link #retry}. */
    Retry retryPolicy() default @Retry;

    /** How long one attempt may run. */
    String timeout() default "5m";

    /**
     * How long an attempt may go without a heartbeat from its code before the engine gives up on
     * it. By default the code need not heartbeat: the worker does while the task runs.
     */
    String heartbeatTimeout() default "";

    /** The task runs before waiting tasks of a lower priority. */
    int priority() default 0;
}
