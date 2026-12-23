package io.orcher.internal;

import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.OutputStream;
import java.io.Serializable;
import java.io.UncheckedIOException;
import java.lang.invoke.SerializedLambda;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Reads which method a method reference names.
 *
 * <p>A serializable method reference says so when it is written out. It is written to nowhere, by
 * Java's own stream, which may read it in any module.
 */
final class MethodRefs {
    private MethodRefs() {}

    /**
     * A method, by its name in its class.
     *
     * @param owner the class's binary name
     */
    record Method(String owner, String name) {
        @Override
        public String toString() {
            return owner + "::" + name;
        }
    }

    /** What each reference names. A place in the code has a class of its own for its reference. */
    private static final ClassValue<AtomicReference<Method>> KNOWN =
            new ClassValue<>() {
                @Override
                protected AtomicReference<Method> computeValue(Class<?> type) {
                    return new AtomicReference<>();
                }
            };

    /**
     * The method that {@code reference} names.
     *
     * @throws IllegalArgumentException when it is a lambda, or names an object too
     */
    static Method of(Serializable reference) {
        AtomicReference<Method> known = KNOWN.get(reference.getClass());
        Method method = known.get();
        if (method == null) {
            method = read(reference);
            known.set(method);
        }
        return method;
    }

    private static Method read(Serializable reference) {
        var reader = new Reader();
        try (ObjectOutputStream out = reader.stream()) {
            out.writeObject(reference);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        SerializedLambda written = reader.written;
        if (written == null || written.getImplMethodName().startsWith("lambda$")) {
            throw new IllegalArgumentException(
                    "a lambda names no task or workflow; pass a method that is marked as one, such"
                            + " as Orders::sendConfirmation");
        }
        var method =
                new Method(written.getImplClass().replace('/', '.'), written.getImplMethodName());
        if (written.getCapturedArgCount() > 0) {
            String simple = method.owner.substring(method.owner.lastIndexOf('.') + 1);
            throw new IllegalArgumentException(
                    "name the class and not an object: "
                            + simple.replace('$', '.')
                            + "::"
                            + method.name
                            + ". The worker runs it on the object it was given with"
                            + " registerTaskInstance");
        }
        return method;
    }

    private static final class Reader {
        private SerializedLambda written;

        ObjectOutputStream stream() throws IOException {
            return new ObjectOutputStream(OutputStream.nullOutputStream()) {
                {
                    enableReplaceObject(true);
                }

                @Override
                protected Object replaceObject(Object object) {
                    if (written == null && object instanceof SerializedLambda lambda) {
                        written = lambda;
                        return null;
                    }
                    return object;
                }
            };
        }
    }
}
