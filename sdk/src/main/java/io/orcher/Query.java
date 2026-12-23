package io.orcher;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A static method that answers a question about a running workflow, from the workflow's state.
 *
 * <pre>{@code
 * @Query(name = "get-status")
 * static String getStatus(WorkflowContext ctx) {
 *     return ctx.getState("status", String.class).orElse("new");
 * }
 *
 * String status = handle.query(Orders::getStatus);
 * }</pre>
 *
 * <p>It takes a {@link WorkflowContext} and at most one argument. It changes nothing, and can't run
 * steps or wait.
 *
 * <p>An abstract method of an interface is a query that a workflow answers from its own variables,
 * with {@link WorkflowContext#registerQueryHandler}, or that another program answers.
 */
@Documented
@Retention(RetentionPolicy.CLASS)
@Target(ElementType.METHOD)
public @interface Query {
    /** What clients ask for it by. The default is the method's name. */
    String name() default "";
}
