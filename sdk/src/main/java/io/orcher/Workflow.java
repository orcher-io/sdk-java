package io.orcher;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A static method that runs as a workflow.
 *
 * <pre>{@code
 * @Workflow(name = "confirm-order")
 * static String confirmOrder(WorkflowContext ctx, Order order) {
 *     return ctx.executeTask(Orders::sendConfirmation, order).await();
 * }
 * }</pre>
 *
 * <p>It takes a {@link WorkflowContext} and at most one input. A worker in the same program runs it
 * without being told of it.
 *
 * <p>The method is run again from its start to rebuild its state, so it must do the same each time:
 * anything that reads or changes the outside world belongs in a task or in {@link
 * WorkflowContext#execute}, and time, random values and concurrency come from the context.
 *
 * <p>The worker ends the thread of a workflow it no longer needs to keep, wherever that waits, so a
 * {@code finally} block runs also when the workflow goes on elsewhere. It must have no effect
 * outside the workflow.
 *
 * <p>An abstract method of an interface is a workflow that another program runs, in Java or not.
 */
@Documented
@Retention(RetentionPolicy.CLASS)
@Target(ElementType.METHOD)
public @interface Workflow {
    /**
     * What the engine knows the workflow by. The default is the method's name. Runs already started
     * need it to stay the same.
     */
    String name() default "";
}
