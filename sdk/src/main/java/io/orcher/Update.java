package io.orcher;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A static method that changes the state of a running workflow when a client asks it to.
 *
 * <pre>{@code
 * @Update(name = "change-address")
 * static boolean changeAddress(WorkflowContext ctx, Address address) {
 *     ctx.setState("address", address);
 *     return true;
 * }
 *
 * boolean changed = handle.update(Orders::changeAddress, address);
 * }</pre>
 *
 * <p>It takes a {@link WorkflowContext} and at most one argument. It runs again on every replay,
 * where the update first came, so what it does to the workflow's state lasts. It only reads and
 * changes that state, and can't run steps or wait. What it throws goes to the client.
 *
 * <p>An abstract method of an interface is an update that a workflow handles with its own
 * variables, with {@link WorkflowContext#registerUpdateHandler}, or that another program handles.
 */
@Documented
@Retention(RetentionPolicy.CLASS)
@Target(ElementType.METHOD)
public @interface Update {
    /** What clients ask for it by. The default is the method's name. */
    String name() default "";
}
