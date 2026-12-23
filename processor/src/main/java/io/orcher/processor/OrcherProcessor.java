package io.orcher.processor;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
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
import javax.lang.model.element.NestingKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.tools.Diagnostic;
import javax.tools.StandardLocation;

/**
 * Checks what is marked {@code @Task}, {@code @Workflow}, {@code @Query}, {@code @Update} and
 * {@code @Actor}, and writes a class for each class that has some, which registers them. Workers
 * and clients find those with ServiceLoader, so nothing is scanned when a program starts.
 */
@SupportedAnnotationTypes({
    "io.orcher.Task",
    "io.orcher.Workflow",
    "io.orcher.Query",
    "io.orcher.Update",
    "io.orcher.Actor",
    "io.orcher.Operation"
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

    private static final String ACTOR = "io.orcher.Actor";
    private static final String OPERATION = "io.orcher.Operation";
    private static final String DEFINITIONS = "io.orcher.Definitions";

    /** The classes written so far, by name, with the class each is for. */
    private final Map<String, TypeElement> written = new TreeMap<>();

    /** What has each name and runs in this program. */
    private final Map<String, Element> named = new HashMap<>();

    private boolean failed;

    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latest();
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
        Map<TypeElement, List<ExecutableElement>> methods = new LinkedHashMap<>();
        for (TypeElement annotation : annotations) {
            for (TypeElement actor :
                    ElementFilter.typesIn(round.getElementsAnnotatedWith(annotation))) {
                methods.computeIfAbsent(actor, c -> new ArrayList<>());
            }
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
        var operations = new ArrayList<ExecutableElement>();
        for (ExecutableElement method : methods) {
            try {
                if (Annotations.of(method, OPERATION) == null) {
                    body.append(definition(owner, method));
                } else {
                    operations.add(method);
                }
            } catch (Refused e) {
                error(e.at == null ? method : e.at, e.getMessage());
            }
        }
        AnnotationMirror actor = Annotations.of(owner, ACTOR);
        if (actor != null) {
            try {
                body.append(actor(owner, actor, operations));
            } catch (Refused e) {
                error(e.at == null ? owner : e.at, e.getMessage());
            }
        } else if (!operations.isEmpty()) {
            error(operations.get(0), "an @Operation method belongs in a class marked @Actor");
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

        checkCallable(owner, method, a + what, kind.context, isAsked ? "argument" : "input");
        var modifiers = method.getModifiers();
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

        if (kind == Kind.QUERY && method.getReturnType().getKind() == TypeKind.VOID) {
            throw new Refused("a @Query method returns the answer");
        }
        String name = name(annotation, method);
        if (!elsewhere) {
            claim(what, name, method);
        }
        String ownerName = owner.getQualifiedName().toString();
        String code = "null";
        if (!elsewhere) {
            code =
                    (isTask ? "(instance, ctx, input) -> " : "(ctx, input) -> ")
                            + call(isStatic ? ownerName : "((" + ownerName + ") instance)", method);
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
                        + signature(method)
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

    /** Checks what every method that the SDK calls must be. */
    private static void checkCallable(
            TypeElement owner, ExecutableElement method, String what, String context, String input)
            throws Refused {
        var parameters = method.getParameters();
        if (parameters.isEmpty()
                || parameters.size() > 2
                || !isClass(parameters.get(0).asType(), "io.orcher." + context)) {
            throw new Refused(
                    what
                            + " method takes a "
                            + context
                            + " and at most one "
                            + input
                            + ". Put several values in a record");
        }
        if (!method.getTypeParameters().isEmpty()) {
            throw new Refused(what + " method can't have type parameters");
        }
        if (method.getModifiers().contains(Modifier.PRIVATE)) {
            throw new Refused(what + " method can't be private: the worker calls it");
        }
        for (ExecutableElement other : ElementFilter.methodsIn(owner.getEnclosedElements())) {
            if (other != method && other.getSimpleName().equals(method.getSimpleName())) {
                throw new Refused(
                        what
                                + " method can't be overloaded: "
                                + method.getSimpleName()
                                + " wouldn't say which one is meant");
            }
        }
    }

    /** The statement that registers an actor and its operations. */
    private String actor(
            TypeElement owner, AnnotationMirror annotation, List<ExecutableElement> operations)
            throws Refused {
        boolean elsewhere = owner.getKind() == ElementKind.INTERFACE;
        if (!elsewhere
                && (owner.getKind() != ElementKind.CLASS && owner.getKind() != ElementKind.RECORD
                        || owner.getModifiers().contains(Modifier.ABSTRACT))) {
            throw new Refused(
                    "an @Actor is a class that is not abstract, or an interface for an actor that"
                            + " another program runs");
        }
        if (operations.isEmpty()) {
            throw new Refused("the actor has no @Operation method");
        }
        String name = name(annotation, owner);
        if (!elsewhere) {
            claim("@Actor", name, owner);
        }
        String ownerName = owner.getQualifiedName().toString();
        var statement =
                new StringBuilder("        registry.actor(")
                        .append(Annotations.literal(name))
                        .append(", ")
                        .append(ownerName)
                        .append(".class, ")
                        .append(isMadeWithoutArguments(owner) ? ownerName + "::new" : "null")
                        .append(")");
        var names = new HashSet<String>();
        for (ExecutableElement method : operations) {
            AnnotationMirror operation = Annotations.of(method, OPERATION);
            // An enum's constant is read as an element, whose name this is.
            boolean shared =
                    Annotations.value(operation, "mode") instanceof Element mode
                            && mode.getSimpleName().contentEquals("SHARED");
            String context = shared ? "SharedActorContext" : "ActorContext";
            var parameters = method.getParameters();
            if (!shared
                    && !parameters.isEmpty()
                    && isClass(parameters.get(0).asType(), "io.orcher.SharedActorContext")) {
                throw new Refused(
                        "an operation with a SharedActorContext is marked @Operation(mode ="
                                + " Operation.Mode.SHARED)",
                        method);
            }
            checkCallable(
                    owner, method, (shared ? "a shared" : "an") + " @Operation", context, "input");
            if (method.getModifiers().contains(Modifier.STATIC)
                    || elsewhere != method.getModifiers().contains(Modifier.ABSTRACT)) {
                throw new Refused(
                        elsewhere
                                ? "an @Operation of an interface is abstract"
                                : "an @Operation method is an instance method",
                        method);
            }
            String operationName = name(operation, method);
            if (!names.add(operationName)) {
                throw new Refused(
                        "the actor has another operation \"" + operationName + "\"", method);
            }
            statement
                    .append("\n                .operation(")
                    .append(Annotations.literal(operationName))
                    .append(", \"")
                    .append(method.getSimpleName())
                    .append("\", ")
                    .append(shared)
                    .append(",\n                        ")
                    .append(signature(method))
                    .append(",\n                        ")
                    .append(
                            elsewhere
                                    ? "null"
                                    : "(actor, ctx, input) -> "
                                            + call("((" + ownerName + ") actor)", method))
                    .append(")");
        }
        return statement.append(";\n").toString();
    }

    /** Whether it has a constructor that the worker can call. */
    private static boolean isMadeWithoutArguments(TypeElement owner) {
        if (owner.getKind() == ElementKind.INTERFACE
                || owner.getNestingKind() == NestingKind.MEMBER
                        && !owner.getModifiers().contains(Modifier.STATIC)
                        && owner.getKind() == ElementKind.CLASS
                        && owner.getEnclosingElement().getKind().isClass()) {
            return false;
        }
        return ElementFilter.constructorsIn(owner.getEnclosedElements()).stream()
                .anyMatch(
                        c ->
                                c.getParameters().isEmpty()
                                        && c.getThrownTypes().isEmpty()
                                        && !c.getModifiers().contains(Modifier.PRIVATE));
    }

    /** The name an annotation gives, or that of what it is on. */
    private static String name(AnnotationMirror annotation, Element on) throws Refused {
        String name = Annotations.string(annotation, "name");
        if (name == null) {
            return on.getSimpleName().toString();
        }
        if (name.isBlank()) {
            throw new Refused("the name is empty", on);
        }
        return name;
    }

    /** Takes a name for what runs in this program. */
    private void claim(String what, String name, Element by) throws Refused {
        Element other = named.putIfAbsent(what + name, by);
        if (other != null) {
            throw new Refused(
                    "\""
                            + name
                            + "\" is already the name of "
                            + (other instanceof TypeElement
                                    ? other
                                    : other.getEnclosingElement() + "." + other.getSimpleName()),
                    by);
        }
    }

    /** What a method takes and returns, as two arguments. */
    private String signature(ExecutableElement method) throws Refused {
        var types = new TypeNames(processingEnv.getTypeUtils());
        var parameters = method.getParameters();
        TypeMirror output = method.getReturnType();
        return (parameters.size() < 2 ? "null" : token(types.of(parameters.get(1).asType())))
                + ", "
                + (output.getKind() == TypeKind.VOID ? "null" : token(types.of(output)));
    }

    /** The body of a lambda that calls a method on {@code receiver} and returns what it did. */
    private String call(String receiver, ExecutableElement method) throws Refused {
        var types = new TypeNames(processingEnv.getTypeUtils());
        var parameters = method.getParameters();
        String call =
                receiver
                        + "."
                        + method.getSimpleName()
                        + "(ctx"
                        + (parameters.size() < 2
                                ? ""
                                : ", (" + types.of(parameters.get(1).asType()) + ") input")
                        + ")";
        return method.getReturnType().getKind() == TypeKind.VOID
                ? "{ " + call + "; return null; }"
                : call;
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
