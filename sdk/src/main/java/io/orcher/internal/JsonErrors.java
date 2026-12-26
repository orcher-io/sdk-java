package io.orcher.internal;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.cfg.MapperConfig;
import tools.jackson.databind.exc.InvalidDefinitionException;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.introspect.BeanPropertyDefinition;
import tools.jackson.databind.json.JsonMapper;

/**
 * Says where a value doesn't fit its type, by types and field names alone.
 *
 * <p>Jackson's own messages repeat what they read. The engine keeps a failure's message as plain
 * text, also where values are encrypted, so theirs stays with the cause.
 */
final class JsonErrors {
    /** The most steps of a path to name. A value that holds itself has a thousand. */
    private static final int STEPS = 20;

    private JsonErrors() {}

    /** Why a value can't be read, to follow what says so; empty when there is no more to say. */
    static String reading(JacksonException e, JsonMapper mapper) {
        if (e instanceof StreamReadException) {
            return ": it is not JSON" + at(e, mapper.deserializationConfig(), false);
        }
        String place = at(e, mapper.deserializationConfig(), false);
        Class<?> wanted =
                e instanceof MismatchedInputException mismatch ? mismatch.getTargetType() : null;
        if (wanted == null) {
            return place.isEmpty() ? "" : ":" + place;
        }
        return ": no " + wanted.getTypeName() + place;
    }

    /** Why a value can't be written, in the same way. */
    static String writing(JacksonException e, JsonMapper mapper) {
        String place = at(e, mapper.serializationConfig(), true);
        // This one is about a type that can't be written, whatever its value.
        if (e instanceof InvalidDefinitionException) {
            return ": " + e.getOriginalMessage() + place;
        }
        return place.isEmpty() ? "" : ":" + place;
    }

    private static String at(JacksonException e, MapperConfig<?> config, boolean writing) {
        List<JacksonException.Reference> steps = e.getPath();
        var path = new StringBuilder();
        for (JacksonException.Reference step : steps.subList(0, Math.min(STEPS, steps.size()))) {
            String name = step.getPropertyName();
            if (name == null) {
                path.append('[').append(Math.max(step.getIndex(), 0)).append(']');
            } else if (declares(step.from(), name, config, writing)) {
                path.append(path.isEmpty() ? "" : ".").append(name);
            } else {
                path.append("[?]"); // the key of a map, say, which is part of the value
            }
        }
        if (steps.size() > STEPS) {
            path.append("...");
        }
        return path.isEmpty() ? "" : " at " + path;
    }

    /** Whether a name is a field of the type, rather than something the value brought. */
    private static boolean declares(
            Object holder, String name, MapperConfig<?> config, boolean writing) {
        if (holder == null) {
            return false;
        }
        Class<?> type = holder instanceof Class<?> itself ? itself : holder.getClass();
        if (Map.class.isAssignableFrom(type) || Collection.class.isAssignableFrom(type)) {
            return false;
        }
        try {
            var introspector = config.classIntrospectorInstance().forOperation(config);
            var java = config.constructType(type);
            var annotations = introspector.introspectClassAnnotations(java);
            BeanDescription found =
                    writing
                            ? introspector.introspectForSerialization(java, annotations)
                            : introspector.introspectForDeserialization(java, annotations);
            return found.findProperties().stream()
                    .map(BeanPropertyDefinition::getName)
                    .anyMatch(name::equals);
        } catch (RuntimeException e) {
            return false;
        }
    }
}
