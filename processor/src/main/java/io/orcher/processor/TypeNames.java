package io.orcher.processor;

import java.util.stream.Collectors;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.PrimitiveType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.WildcardType;
import javax.lang.model.util.Types;

/**
 * Writes types as source code. A type's own {@code toString} also writes its annotations, in places
 * where source code can't have them.
 */
final class TypeNames {
    private final Types types;

    TypeNames(Types types) {
        this.types = types;
    }

    /** The type as a type argument: a primitive one as its class. */
    String of(TypeMirror type) throws OrcherProcessor.Refused {
        return type.getKind().isPrimitive()
                ? types.boxedClass((PrimitiveType) type).getQualifiedName().toString()
                : name(type);
    }

    private String name(TypeMirror type) throws OrcherProcessor.Refused {
        if (type.getKind().isPrimitive()) {
            return type.getKind().name().toLowerCase(java.util.Locale.ROOT);
        }
        if (type.getKind() == TypeKind.ERROR) {
            // The compiler reports it.
            return type.toString();
        }
        if (type instanceof ArrayType array) {
            return name(array.getComponentType()) + "[]";
        }
        if (type instanceof WildcardType wildcard) {
            if (wildcard.getExtendsBound() != null) {
                return "? extends " + name(wildcard.getExtendsBound());
            }
            return wildcard.getSuperBound() == null
                    ? "?"
                    : "? super " + name(wildcard.getSuperBound());
        }
        if (type instanceof DeclaredType declared) {
            var element = (TypeElement) declared.asElement();
            var hidden = OrcherProcessor.hidden(element);
            if (hidden != null) {
                throw new OrcherProcessor.Refused(
                        hidden.getSimpleName()
                                + " can't be private: it is what a task or a workflow takes or"
                                + " returns",
                        hidden);
            }
            var names = new java.util.ArrayList<String>();
            for (TypeMirror argument : declared.getTypeArguments()) {
                names.add(name(argument));
            }
            return element.getQualifiedName()
                    + (names.isEmpty()
                            ? ""
                            : names.stream().collect(Collectors.joining(", ", "<", ">")));
        }
        throw new OrcherProcessor.Refused("a task or a workflow can't take or return " + type);
    }
}
