package io.orcher;

import java.io.Serializable;

/**
 * A reference to a {@link Task} method, such as {@code Orders::sendConfirmation}.
 *
 * <p>It names the task and gives the compiler its types. It is never called where it is passed, and
 * a lambda is refused. The compiler picks the shape that fits; there is no need to name one.
 */
public interface TaskRef extends Serializable {
    /** A static method with an input and a result. */
    @FunctionalInterface
    interface Function<I, O> extends TaskRef {
        O run(TaskContext ctx, I input) throws Exception;
    }

    /** A static method with an input. */
    @FunctionalInterface
    interface Action<I> extends TaskRef {
        void run(TaskContext ctx, I input) throws Exception;
    }

    /** A static method with a result. */
    @FunctionalInterface
    interface NoInputFunction<O> extends TaskRef {
        O run(TaskContext ctx) throws Exception;
    }

    /** A static method with neither. */
    @FunctionalInterface
    interface NoInputAction extends TaskRef {
        void run(TaskContext ctx) throws Exception;
    }

    /** An instance method with an input and a result. */
    @FunctionalInterface
    interface Method<T, I, O> extends TaskRef {
        O run(T instance, TaskContext ctx, I input) throws Exception;
    }

    /** An instance method with an input. */
    @FunctionalInterface
    interface ActionMethod<T, I> extends TaskRef {
        void run(T instance, TaskContext ctx, I input) throws Exception;
    }

    /** An instance method with a result. */
    @FunctionalInterface
    interface NoInputMethod<T, O> extends TaskRef {
        O run(T instance, TaskContext ctx) throws Exception;
    }

    /** An instance method with neither. */
    @FunctionalInterface
    interface NoInputActionMethod<T> extends TaskRef {
        void run(T instance, TaskContext ctx) throws Exception;
    }
}
