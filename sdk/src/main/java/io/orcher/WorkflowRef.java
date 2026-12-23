package io.orcher;

import java.io.Serializable;

/**
 * A reference to a {@link Workflow} method, such as {@code Orders::confirmOrder}, or to a {@link
 * Query} or an {@link Update} method.
 *
 * <p>It names the workflow and gives the compiler its types. It is never called where it is passed,
 * and a lambda is refused. The compiler picks the shape that fits; there is no need to name one.
 */
public interface WorkflowRef extends Serializable {
    /** A static method with an input and a result. */
    @FunctionalInterface
    interface Function<I, O> extends WorkflowRef {
        O run(WorkflowContext ctx, I input) throws Exception;
    }

    /** A static method with an input. */
    @FunctionalInterface
    interface Action<I> extends WorkflowRef {
        void run(WorkflowContext ctx, I input) throws Exception;
    }

    /** A static method with a result. */
    @FunctionalInterface
    interface NoInputFunction<O> extends WorkflowRef {
        O run(WorkflowContext ctx) throws Exception;
    }

    /** A static method with neither. */
    @FunctionalInterface
    interface NoInputAction extends WorkflowRef {
        void run(WorkflowContext ctx) throws Exception;
    }

    /** An abstract method, of what another program runs, with an input and a result. */
    @FunctionalInterface
    interface Method<T, I, O> extends WorkflowRef {
        O run(T instance, WorkflowContext ctx, I input) throws Exception;
    }

    /** An abstract method, of what another program runs, with an input. */
    @FunctionalInterface
    interface ActionMethod<T, I> extends WorkflowRef {
        void run(T instance, WorkflowContext ctx, I input) throws Exception;
    }

    /** An abstract method, of what another program runs, with a result. */
    @FunctionalInterface
    interface NoInputMethod<T, O> extends WorkflowRef {
        O run(T instance, WorkflowContext ctx) throws Exception;
    }

    /** An abstract method, of what another program runs, with neither. */
    @FunctionalInterface
    interface NoInputActionMethod<T> extends WorkflowRef {
        void run(T instance, WorkflowContext ctx) throws Exception;
    }
}
