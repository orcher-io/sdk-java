package io.orcher.internal;

import io.orcher.ApplicationException;
import io.orcher.Interceptor;
import io.orcher.SharedActorContext;
import io.orcher.TaskContext;
import io.orcher.WorkflowContext;
import java.lang.invoke.MethodType;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.List;

/**
 * What interceptors do around one kind of code, the first one outermost.
 *
 * @param <C> the context of the code
 */
record Within<C>(List<Around<C>> arounds) {
    @FunctionalInterface
    interface Around<C> {
        Object run(C ctx, Object input, Interceptor.Next<C> next) throws Exception;
    }

    static Within<WorkflowContext> workflows(List<Interceptor> interceptors) {
        return new Within<>(
                interceptors.stream().<Around<WorkflowContext>>map(i -> i::workflow).toList());
    }

    static Within<TaskContext> tasks(List<Interceptor> interceptors) {
        return new Within<>(interceptors.stream().<Around<TaskContext>>map(i -> i::task).toList());
    }

    static Within<SharedActorContext> operations(List<Interceptor> interceptors) {
        return new Within<>(
                interceptors.stream().<Around<SharedActorContext>>map(i -> i::operation).toList());
    }

    /**
     * @param what the code, for messages
     */
    Object run(C ctx, Object input, Interceptor.Next<C> code, String what, Type takes, Type returns)
            throws Exception {
        if (arounds.isEmpty()) {
            return code.proceed(ctx, input);
        }
        Interceptor.Next<C> next =
                (inner, given) -> {
                    check("InvalidInput", "the input of " + what, given, takes);
                    return code.proceed(inner, given);
                };
        for (int i = arounds.size() - 1; i >= 0; i--) {
            Around<C> around = arounds.get(i);
            Interceptor.Next<C> inside = next;
            next = (inner, given) -> around.run(inner, given, inside);
        }
        Object result = next.proceed(ctx, input);
        check("InvalidResult", "the result of " + what, result, returns);
        return result;
    }

    private static void check(String error, String what, Object value, Type type) {
        if (value == null || type != null && raw(type).isInstance(value)) {
            return;
        }
        throw ApplicationException.nonRetryable(
                error,
                what
                        + ": an interceptor gave a "
                        + value.getClass().getTypeName()
                        + " where "
                        + (type == null ? "nothing" : "a " + type.getTypeName())
                        + " belongs");
    }

    /** The class of a type's values, which for a primitive are boxed. */
    private static Class<?> raw(Type type) {
        return switch (type) {
            case Class<?> c -> MethodType.methodType(c).wrap().returnType();
            case ParameterizedType p -> raw(p.getRawType());
            case GenericArrayType a -> raw(a.getGenericComponentType()).arrayType();
            default -> Object.class;
        };
    }
}
