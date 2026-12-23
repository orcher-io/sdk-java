package io.orcher.processor;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.ModuleElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.tools.Diagnostic;
import javax.tools.StandardLocation;

/**
 * Checks the methods marked {@code @Task}, {@code @Workflow}, {@code @Query} and {@code @Update},
 * and writes a class for each class that has some, which registers them. Workers and clients find
 * those with ServiceLoader, so nothing is scanned when a program starts.
 */
@SupportedAnnotationTypes({
    "io.orcher.Task",
    "io.orcher.Workflow",
    "io.orcher.Query",
    "io.orcher.Update"
})
public final class OrcherProcessor extends AbstractProcessor {
    /** What a method can be. */
    private enum Kind {
        TASK("Task", "TaskContext"),
        WORKFLOW("Workflow", "WorkflowContext"),
        QUERY("Query", "WorkflowContext"),
        UPDATE("Update", "WorkflowContext");

        final String annotation;
        final String context;

        Kind(String annotation, String context) {
            this.annotation = annotation;
            this.context = context;
        }
    }

    private static final String DEFINITIONS = "io.orcher.Definitions";

    /** The classes written so far, by name, with the class each is for. */
    private final Map<String, TypeElement> written = new TreeMap<>();

    /** The method that has each name and runs in this program. */
    private final Map<String, ExecutableElement> named = new HashMap<>();

    private boolean failed;

    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latest();
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
        Map<TypeElement, List<ExecutableElement>> methods = new LinkedHashMap<>();
        for (TypeElement annotation : annotations) {
            for (ExecutableElement method :
                    ElementFilter.methodsIn(round.getElementsAnnotatedWith(annotation))) {
                List<ExecutableElement> others =
                        methods.computeIfAbsent(
                                (TypeElement) method.getEnclosingElement(), c -> new ArrayList<>());
                if (!others.contains(method)) {
                    others.add(method);
                }
            }
        }
        methods.forEach(this::write);
        if (round.processingOver() && !failed && !written.isEmpty()) {
            writeServices();
        }
        return false;
    }

    private void error(Element at, String message) {
        failed = true;
        processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, message, at);
    }

    private void write(TypeElement owner, List<ExecutableElement> methods) {
        if (!owner.getTypeParameters().isEmpty()) {
            error(owner, "a class with tasks or workflows can't have type parameters");
            return;
        }
        Element hidden = hidden(owner);
        if (hidden != null) {
            error(
                    hidden,
                    hidden.getSimpleName()
                            + " can't be private, or the worker couldn't call the tasks and"
                            + " workflows in it");
            return;
        }
        var body = new StringBuilder();
        for (ExecutableElement method : methods) {
            try {
                body.append(definition(owner, method));
            } catch (Refused e) {
                error(e.at == null ? method : e.at, e.getMessage());
            }
        }
        if (failed) {
            return;
        }

        String packageName =
                processingEnv.getElementUtils().getPackageOf(owner).getQualifiedName().toString();
        String binaryName = processingEnv.getElementUtils().getBinaryName(owner).toString();
        String simpleName =
                binaryName
                                .substring(packageName.isEmpty() ? 0 : packageName.length() + 1)
                                .replace('$', '_')
                        + "Definitions";
        String name = packageName.isEmpty() ? simpleName : packageName + "." + simpleName;
        String source =
                (packageName.isEmpty() ? "" : "package " + packageName + ";\n\n")
                        + "/** Registers what "
                        + owner.getSimpleName()
                        + " defines. Written by the ORCHER annotation processor. */\n"
                        + "@SuppressWarnings({\"cast\", \"deprecation\", \"rawtypes\","
                        + " \"removal\", \"unchecked\"})\n"
                        + "public final class "
                        + simpleName
                        + " implements io.orcher.Definitions {\n"
                        + "    @Override\n"
                        + "    public void define(io.orcher.Definitions.Registry registry) {\n"
                        + body
                        + "    }\n}\n";
        try (var writer = processingEnv.getFiler().createSourceFile(name, owner).openWriter()) {
            writer.write(source);
        } catch (IOException e) {
            error(owner, "could not write " + name + ": " + e.getMessage());
            return;
        }
        written.put(name, owner);
    }

    /** The statement that registers a method. */
    private String definition(TypeElement owner, ExecutableElement method) throws Refused {
        Kind kind = null;
        AnnotationMirror annotation = null;
        for (Kind possible : Kind.values()) {
            AnnotationMirror found = Annotations.of(method, "io.orcher." + possible.annotation);
            if (found != null && kind != null) {
                throw new Refused(
                        "a method can't be both @"
                                + kind.annotation
                                + " and @"
                                + possible.annotation);
            }
            if (found != null) {
                kind = possible;
                annotation = found;
            }
        }
        boolean isTask = kind == Kind.TASK;
        String what = "@" + kind.annotation;
        String a = kind == Kind.UPDATE ? "an " : "a ";
        boolean isAsked = kind == Kind.QUERY || kind == Kind.UPDATE;

        var parameters = method.getParameters();
        if (parameters.isEmpty()
                || parameters.size() > 2
                || !isClass(parameters.get(0).asType(), "io.orcher." + kind.context)) {
            throw new Refused(
                    a
                            + what
                            + " method takes a "
                            + kind.context
                            + " and at most one "
                            + (isAsked ? "argument" : "input")
                            + ". Put several values in a record");
        }
        if (!method.getTypeParameters().isEmpty()) {
            throw new Refused(a + what + " method can't have type parameters");
        }
        var modifiers = method.getModifiers();
        if (modifiers.contains(Modifier.PRIVATE)) {
            throw new Refused(a + what + " method can't be private: the worker calls it");
        }
        for (ExecutableElement other : ElementFilter.methodsIn(owner.getEnclosedElements())) {
            if (other != method && other.getSimpleName().equals(method.getSimpleName())) {
                throw new Refused(
                        a
                                + what
                                + " method can't be overloaded: "
                                + method.getSimpleName()
                                + " wouldn't say which one is meant");
            }
        }
        boolean isStatic = modifiers.contains(Modifier.STATIC);
        // Run by another program, which this one only calls.
        boolean elsewhere =
                owner.getKind() == ElementKind.INTERFACE && modifiers.contains(Modifier.ABSTRACT);
        if (!isStatic && !elsewhere) {
            if (!isTask) {
                throw new Refused(
                        a
                                + what
                                + " method must be static: it is replayed, so it can't use an"
                                + " object's fields"
                                + (isAsked
                                        ? ". To answer from a workflow's own variables, declare it"
                                                + " in an interface and register a handler"
                                        : ""));
            }
            if (modifiers.contains(Modifier.ABSTRACT)) {
                throw new Refused(
                        "an abstract @Task method belongs in an interface, for a task that another"
                                + " program runs");
            }
        }

        String name = Annotations.string(annotation, "name");
        if (name == null) {
            name = method.getSimpleName().toString();
        } else if (name.isBlank()) {
            throw new Refused("the name is empty");
        }
        if (!elsewhere) {
            var other = named.putIfAbsent(what + name, method);
            if (other != null) {
                throw new Refused(
                        "\""
                                + name
                                + "\" is already the name of "
                                + other.getEnclosingElement()
                                + "."
                                + other.getSimpleName());
            }
        }

        var types = new TypeNames(processingEnv.getTypeUtils());
        TypeMirror input = parameters.size() == 2 ? parameters.get(1).asType() : null;
        TypeMirror output = method.getReturnType();
        boolean returns = output.getKind() != TypeKind.VOID;
        if (kind == Kind.QUERY && !returns) {
            throw new Refused("a @Query method returns the answer");
        }
        String ownerName = owner.getQualifiedName().toString();
        String code = "null";
        if (!elsewhere) {
            String call =
                    (isStatic ? ownerName : "((" + ownerName + ") instance)")
                            + "."
                            + method.getSimpleName()
                            + "(ctx"
                            + (input == null ? "" : ", (" + types.of(input) + ") input")
                            + ")";
            code =
                    (isTask ? "(instance, ctx, input) -> " : "(ctx, input) -> ")
                            + (returns ? call : "{ " + call + "; return null; }");
        }
        String statement =
                "        registry."
                        + kind.annotation.toLowerCase(Locale.ROOT)
                        + "("
                        + Annotations.literal(name)
                        + ", "
                        + ownerName
                        + ".class, \""
                        + method.getSimpleName()
                        + "\",\n                "
                        + (input == null ? "null" : token(types.of(input)))
                        + ", "
                        + (returns ? token(types.of(output)) : "null")
                        + ",\n                "
                        + code
                        + ")";
        if (isTask) {
            if (!isStatic) {
                statement += "\n                .onInstance()";
            }
            statement += TaskOptions.of(annotation);
        }
        return statement + ";\n";
    }

    private static boolean isClass(TypeMirror type, String name) {
        return type instanceof DeclaredType declared
                && ((TypeElement) declared.asElement()).getQualifiedName().contentEquals(name);
    }

    private static String token(String type) {
        return "new io.orcher.TypeOf<" + type + ">() {}";
    }

    /** The private class that hides a class from the rest of its package, or null. */
    static Element hidden(Element type) {
        for (Element e = type;
                e.getKind().isClass() || e.getKind().isInterface();
                e = e.getEnclosingElement()) {
            if (e.getModifiers().contains(Modifier.PRIVATE)) {
                return e;
            }
        }
        return null;
    }

    private void writeServices() {
        for (var entry : written.entrySet()) {
            // A named module says itself what it provides: Java ignores the file there.
            ModuleElement module = processingEnv.getElementUtils().getModuleOf(entry.getValue());
            if (module != null && !module.isUnnamed() && !provides(module, entry.getKey())) {
                error(
                        module,
                        "add this to module-info.java, or the worker won't find what "
                                + entry.getValue().getSimpleName()
                                + " defines: provides "
                                + DEFINITIONS
                                + " with "
                                + entry.getKey()
                                + ";");
            }
        }
        if (failed) {
            return;
        }
        try (var writer =
                processingEnv
                        .getFiler()
                        .createResource(
                                StandardLocation.CLASS_OUTPUT,
                                "",
                                "META-INF/services/" + DEFINITIONS,
                                written.values().toArray(Element[]::new))
                        .openWriter()) {
            for (String name : written.keySet()) {
                writer.write(name + "\n");
            }
        } catch (IOException e) {
            processingEnv
                    .getMessager()
                    .printMessage(
                            Diagnostic.Kind.ERROR,
                            "could not write META-INF/services/"
                                    + DEFINITIONS
                                    + ": "
                                    + e.getMessage());
        }
    }

    private static boolean provides(ModuleElement module, String name) {
        for (var provided : ElementFilter.providesIn(module.getDirectives())) {
            if (provided.getService().getQualifiedName().contentEquals(DEFINITIONS)) {
                for (TypeElement implementation : provided.getImplementations()) {
                    if (implementation.getQualifiedName().contentEquals(name)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** A definition that can't be registered, and why. */
    static final class Refused extends Exception {
        private static final long serialVersionUID = 1L;

        /** Where the mistake is, when it is not at the method. */
        final transient Element at;

        Refused(String message) {
            this(message, null);
        }

        Refused(String message, Element at) {
            super(message);
            this.at = at;
        }
    }
}
