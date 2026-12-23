package io.orcher;

import java.io.Serializable;

/**
 * A reference to an {@link Operation} method, such as {@code ShoppingCart::addItem}.
 *
 * <p>It names the operation and gives the compiler its types. It is never called where it is
 * passed, and a lambda is refused. The compiler picks the shape that fits; there is no need to name
 * one.
 */
public interface OperationRef extends Serializable {
    /** An operation with an input and a result. */
    @FunctionalInterface
    interface Method<T, I, O> extends OperationRef {
        O run(T actor, ActorContext ctx, I input) throws Exception;
    }

    /** An operation with an input. */
    @FunctionalInterface
    interface ActionMethod<T, I> extends OperationRef {
        void run(T actor, ActorContext ctx, I input) throws Exception;
    }

    /** An operation with a result. */
    @FunctionalInterface
    interface NoInputMethod<T, O> extends OperationRef {
        O run(T actor, ActorContext ctx) throws Exception;
    }

    /** An operation with neither. */
    @FunctionalInterface
    interface NoInputActionMethod<T> extends OperationRef {
        void run(T actor, ActorContext ctx) throws Exception;
    }
}
