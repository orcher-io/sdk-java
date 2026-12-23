package io.orcher;

/**
 * Adds to what a worker runs, such as the tasks through which a workflow uses an AI framework. Give
 * it to a worker with {@link Worker.Builder#plugin}.
 *
 * <p>A plugin's library declares its tasks in an interface, for workflows to call, and the plugin
 * gives a worker the code:
 *
 * <pre>{@code
 * public interface Ai {
 *     @Task(name = "ai.generate")
 *     Answer generate(TaskContext ctx, Prompt prompt);
 * }
 *
 * public final class Models implements Plugin {
 *     public String name() {
 *         return "ai";
 *     }
 *
 *     public void setup(PluginSetup setup) {
 *         setup.task(Ai::generate, this::generate).timeout(timeout);
 *     }
 * }
 * }</pre>
 *
 * <p>So the plugin holds its own settings, and two workers in one program can have it with
 * different ones.
 */
public interface Plugin {
    /** The plugin's name. A worker has one plugin of each name. */
    String name();

    /** Adds what the plugin has to a worker. */
    void setup(PluginSetup setup);
}
