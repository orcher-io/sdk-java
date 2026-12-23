package io.orcher.processor;

import java.util.List;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;

/** Reads what annotations say. Only what is written is found, not a default. */
final class Annotations {
    private Annotations() {}

    static AnnotationMirror of(Element element, String name) {
        for (AnnotationMirror annotation : element.getAnnotationMirrors()) {
            if (((TypeElement) annotation.getAnnotationType().asElement())
                    .getQualifiedName()
                    .contentEquals(name)) {
                return annotation;
            }
        }
        return null;
    }

    /** What is written for one of its elements, or null. */
    static Object value(AnnotationMirror annotation, String element) {
        for (var entry : annotation.getElementValues().entrySet()) {
            if (entry.getKey().getSimpleName().contentEquals(element)) {
                return entry.getValue().getValue();
            }
        }
        return null;
    }

    static String string(AnnotationMirror annotation, String element) {
        return (String) value(annotation, element);
    }

    static List<String> strings(AnnotationMirror annotation, String element) {
        return value(annotation, element) instanceof List<?> values
                ? values.stream().map(v -> (String) ((AnnotationValue) v).getValue()).toList()
                : List.of();
    }

    /** The text as a literal in source code. */
    static String literal(String text) {
        var literal = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            if (c == '"' || c == '\\') {
                literal.append('\\').append(c);
            } else if (c < ' ') {
                // Not \\u: the compiler reads that before it reads the literal.
                literal.append(String.format("\\%03o", (int) c));
            } else if (c > '~') {
                literal.append(String.format("\\u%04x", (int) c));
            } else {
                literal.append(c);
            }
        }
        return literal.append('"').toString();
    }
}
