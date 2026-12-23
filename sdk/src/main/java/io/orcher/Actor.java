package io.orcher;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A kind of thing that has a key and state of its own, such as a user's shopping cart. Its methods
 * marked {@link Operation} work on it.
 *
 * <pre>{@code
 * @Actor(name = "ShoppingCart")
 * class ShoppingCart {
 *     @Operation
 *     int addItem(ActorContext ctx, Item item) {
 *         return ctx.state().update("count", Integer.class, 0, n -> n + 1);
 *     }
 *
 *     @Operation(mode = Operation.Mode.SHARED)
 *     int count(SharedActorContext ctx) {
 *         return ctx.state().get("count", Integer.class).orElse(0);
 *     }
 * }
 *
 * int items = client.actor(ShoppingCart.class, "user-42").invoke(ShoppingCart::addItem, item);
 * }</pre>
 *
 * <p>A worker runs the operations of every actor on one object of the class, so what belongs to an
 * actor goes in its state and not in fields. The worker makes the object itself when the class has
 * a constructor without parameters. One that needs something, such as a database, is given to it
 * with {@link Worker#registerActorInstance}.
 *
 * <p>An interface describes an actor that another program runs, in Java or not.
 */
@Documented
@Retention(RetentionPolicy.CLASS)
@Target(ElementType.TYPE)
public @interface Actor {
    /** What the engine knows the actor by. The default is the class's simple name. */
    String name() default "";
}
