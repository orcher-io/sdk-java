package io.orcher;

import com.google.protobuf.InvalidProtocolBufferException;
import io.orcher.internal.ActorsRunner;
import io.orcher.internal.Codec;
import io.orcher.internal.CoreException;
import io.orcher.internal.Errors;
import io.orcher.internal.Host;
import io.orcher.internal.Registry;
import io.orcher.internal.Registry.ActorDefinition;
import io.orcher.internal.Registry.Definition;
import io.orcher.internal.Registry.HandlerDefinition;
import io.orcher.internal.Registry.OperationDefinition;
import io.orcher.internal.Registry.TaskDefinition;
import io.orcher.internal.Registry.WorkflowDefinition;
import io.orcher.internal.TaskRunner;
import io.orcher.internal.Times;
import io.orcher.internal.WorkflowRunner;
import io.orcher.internal.proto.host.ActorHandler;
import io.orcher.internal.proto.host.ActorMode;
import io.orcher.internal.proto.host.ConnectOptions;
import io.orcher.internal.proto.host.HostOptions;
import io.orcher.internal.proto.kernel.StepIdScheme;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Phaser;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs the program's workflows and tasks.
 *
 * <pre>{@code
 * var worker = Worker.builder()
 *         .taskQueue("orders")
 *         .build();
 * worker.registerTaskInstance(new Payments(database));
 * worker.run();
 * }</pre>
 *
 * <p>It runs every workflow and task the program defines, without being told of them.
 */
public final class Worker {
    private static final System.Logger LOG = System.getLogger("io.orcher.Worker");

    private static final String SDK_NAME = "java";
    private static final String SDK_VERSION = sdkVersion();

    /**
     * What this SDK's workflow code can do: handle a request to cancel, and mark a failure
     * non-retryable only when the code raised it so.
     */
    private static final int PROTOCOL_VERSION = 2;

    /** The build writes the version it packages into this file. */
    private static String sdkVersion() {
        try (var file = Worker.class.getResourceAsStream("version.txt")) {
            return new String(file.readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** How long a stopping worker waits for the tasks it has interrupted. */
    private static final long SETTLE_SECONDS = 5;

    final HostOptions options;
    private final Registry registry;
    private final List<WorkflowDefinition> workflows;
    private final List<TaskDefinition> tasks;
    private final List<TaskDefinition> pluginTasks;
    private final List<Interceptor> interceptors;
    private final List<ActorDefinition> actors;
    private final List<HandlerDefinition> queries;
    private final List<HandlerDefinition> updates;
    private final Codec codec;

    private final List<Object> instances = new ArrayList<>();
    private final WireReader wire = new WireReader();
    private boolean running;
    private final CountDownLatch stopping = new CountDownLatch(1);
    private final CountDownLatch stopped = new CountDownLatch(1);

    private Worker(
            HostOptions options,
            Registry registry,
            List<WorkflowDefinition> workflows,
            List<TaskDefinition> tasks,
            List<TaskDefinition> pluginTasks,
            List<ActorDefinition> actors,
            List<HandlerDefinition> queries,
            List<HandlerDefinition> updates,
            List<Interceptor> interceptors,
            Codec codec) {
        this.options = options;
        this.registry = registry;
        this.workflows = workflows;
        this.tasks = tasks;
        this.pluginTasks = pluginTasks;
        this.interceptors = interceptors;
        this.actors = actors;
        this.queries = queries;
        this.updates = updates;
        this.codec = codec;
    }

    /** Sets up a worker. */
    public static Builder builder() {
        return new Builder();
    }

    /** Says what a worker runs, where and how. */
    public static final class Builder {
        private final Environment environment;
        private final ConnectOptions.Builder connection = ConnectOptions.newBuilder();
        private final HostOptions.Builder options =
                HostOptions.newBuilder()
                        .setMaxConcurrentWorkflows(100)
                        .setMaxConcurrentTasks(100)
                        .setMaxConcurrentActorOperations(100)
                        .setActorPollers(4)
                        .setMaxSessions(10)
                        .setWorkflowPollers(4)
                        .setTaskPollers(4)
                        .setTransport(io.orcher.internal.proto.host.Transport.TRANSPORT_STREAM)
                        .setShutdownGrace(Times.of(Duration.ofSeconds(30)));
        private final Set<Class<?>> only = new HashSet<>();
        private final Registry registry = Registry.load();

        /** One of the two. */
        private record Added(Plugin plugin, Interceptor interceptor) {}

        /** Plugins and interceptors, in the order they were added. */
        private final List<Added> additions = new ArrayList<>();

        private JsonMapper jsonMapper = Codec.DEFAULT_MAPPER;
        private Encryption encryption;
        private Compression compression = Compression.NONE;
        private boolean noApiKey;

        /** Null when the code does not say. */
        private Integer maxLiveRuns;

        private Builder() {
            this(Environment.OF_THE_PROCESS);
        }

        Builder(Environment environment) {
            this.environment = environment;
            options.setVersionId(environment.get("ORCHER_VERSION_ID"));
        }

        /**
         * Where the engine is. The default is the environment variable {@code ORCHER_SERVER_URL},
         * or else http://localhost:50051.
         */
        public Builder serverUrl(String url) {
            connection.setUrl(url);
            return this;
        }

        /**
         * The namespace the worker serves. The default is the environment variable {@code
         * ORCHER_NAMESPACE}, or else "default".
         */
        public Builder namespace(String namespace) {
            connection.setNamespace(namespace);
            return this;
        }

        /** The queue the worker takes its work from. It is required. */
        public Builder taskQueue(String queue) {
            options.setTaskQueue(queue);
            return this;
        }

        /**
         * Sent with every call to the engine. The default is the environment variable {@code
         * ORCHER_API_KEY}, or else none.
         */
        public Builder apiKey(String key) {
            connection.setApiKey(key);
            // An empty key gives none, so it doesn't undo noApiKey().
            noApiKey &= key.isBlank();
            return this;
        }

        /** Sends no API key, also when {@code ORCHER_API_KEY} is set. */
        public Builder noApiKey() {
            noApiKey = true;
            return this;
        }

        /** Names the organization, for an engine that serves several. */
        public Builder organizationId(String id) {
            connection.setOrganizationId(id);
            return this;
        }

        /** TLS beyond what an https URL gives by itself. */
        public Builder tls(TlsConfig config) {
            connection.setTls(Client.encoded(config));
            return this;
        }

        /**
         * The worker's name as the engine shows it. The default is made from the host's name and
         * the process id.
         */
        public Builder identity(String identity) {
            options.setIdentity(identity);
            return this;
        }

        /**
         * The release this code belongs to. The default is the environment's {@code
         * ORCHER_VERSION_ID}.
         */
        public Builder versionId(String id) {
            options.setVersionId(id);
            return this;
        }

        /**
         * How many workflows the worker runs at once. The default is 100. A workflow that waits is
         * not running.
         */
        public Builder maxConcurrentWorkflows(int n) {
            options.setMaxConcurrentWorkflows(Checks.atLeast("maxConcurrentWorkflows", n, 1));
            return this;
        }

        /** How many tasks the worker runs at once. The default is 100. */
        public Builder maxConcurrentTasks(int n) {
            options.setMaxConcurrentTasks(Checks.atLeast("maxConcurrentTasks", n, 1));
            return this;
        }

        /** How many operations on actors the worker runs at once. The default is 100. */
        public Builder maxConcurrentActorOperations(int n) {
            options.setMaxConcurrentActorOperations(
                    Checks.atLeast("maxConcurrentActorOperations", n, 1));
            return this;
        }

        /** How many sessions the worker holds at once. The default is 10. */
        public Builder maxSessions(int n) {
            options.setMaxSessions(Checks.atLeast("maxSessions", n, 1));
            return this;
        }

        /** How the worker gets its work. The default is {@link Transport#STREAM}. */
        public Builder transport(Transport transport) {
            options.setTransport(
                    switch (transport) {
                        case POLL -> io.orcher.internal.proto.host.Transport.TRANSPORT_POLL;
                        case STREAM -> io.orcher.internal.proto.host.Transport.TRANSPORT_STREAM;
                    });
            return this;
        }

        /** How many requests for operations on actors are open at once. The default is 4. */
        public Builder actorPollerCount(int n) {
            options.setActorPollers(Checks.atLeast("actorPollerCount", n, 1));
            return this;
        }

        /** How many requests for workflows are open at once. The default is 4. */
        public Builder workflowPollerCount(int n) {
            options.setWorkflowPollers(Checks.atLeast("workflowPollerCount", n, 1));
            return this;
        }

        /** How many requests for tasks are open at once. The default is 4. */
        public Builder taskPollerCount(int n) {
            options.setTaskPollers(Checks.atLeast("taskPollerCount", n, 1));
            return this;
        }

        /**
         * How many workflow runs keep their code in memory while they wait, so that it goes on from
         * there and is not replayed from the start. It saves work for long runs, at the cost of
         * what the code holds in memory. The default is the environment variable {@code
         * ORCHER_MAX_LIVE_RUNS}, or else 0.
         */
        public Builder maxLiveRuns(int n) {
            maxLiveRuns = Checks.atLeast("maxLiveRuns", n, 0);
            return this;
        }

        /** How long a stopping worker lets running work finish. The default is 30 seconds. */
        public Builder shutdownGraceTime(Duration time) {
            if (time.isNegative()) {
                throw new IllegalArgumentException(
                        "shutdownGraceTime must not be negative, got " + time);
            }
            options.setShutdownGrace(Times.of(time));
            return this;
        }

        /** Encrypts values, with the same key as the clients. */
        public Builder encryption(Encryption encryption) {
            this.encryption = encryption;
            return this;
        }

        /** Compresses values, in the same way as the clients. The default is not to. */
        public Builder compression(Compression compression) {
            this.compression = compression;
            return this;
        }

        /** Reads and writes values, in the same way as the clients' does. */
        public Builder jsonMapper(JsonMapper mapper) {
            jsonMapper = mapper;
            return this;
        }

        /**
         * Limits the worker to what these classes define, for a program that runs several workers.
         */
        public Builder definitions(Class<?>... classes) {
            only.addAll(List.of(classes));
            return this;
        }

        /**
         * Adds a plugin. Plugins are added in the order of these calls, so an earlier one's
         * interceptors wrap those of a later one.
         */
        public Builder plugin(Plugin plugin) {
            additions.add(new Added(plugin, null));
            return this;
        }

        /**
         * Wraps everything the worker runs. It can be called several times: the first interceptor
         * added is outermost, and those of plugins are added where {@link #plugin} is called.
         */
        public Builder interceptor(Interceptor interceptor) {
            additions.add(new Added(null, interceptor));
            return this;
        }

        private void addPlugins(
                List<TaskDefinition> tasks, List<Interceptor> interceptors, List<String> problems) {
            var names = new HashSet<String>();
            for (Added added : additions) {
                if (added.plugin == null) {
                    interceptors.add(added.interceptor);
                    continue;
                }
                String name = added.plugin.name();
                if (!names.add(name)) {
                    problems.add("plugin \"" + name + "\" was added twice");
                    continue;
                }
                var setup = new PluginSetup(registry);
                added.plugin.setup(setup);
                tasks.addAll(setup.tasks);
                interceptors.addAll(setup.interceptors);
            }
        }

        /**
         * Makes the worker.
         *
         * @throws IllegalStateException when the settings or the definitions are not valid. Its
         *     message says everything that is wrong with them
         */
        public Worker build() {
            var problems = new ArrayList<String>();
            if (encryption != null || compression != Compression.NONE) {
                connection.setPayloadSeal(Encryption.seal(encryption, compression));
            }
            var pluginTasks = new ArrayList<TaskDefinition>();
            var interceptors = new ArrayList<Interceptor>();
            addPlugins(pluginTasks, interceptors, problems);
            options.setMaxLiveRuns(
                    maxLiveRuns != null ? maxLiveRuns : environment.maxLiveRuns(problems));
            if (options.getTaskQueue().isEmpty()) {
                problems.add("it needs a taskQueue");
            }
            List<WorkflowDefinition> workflows = chosen("workflow", registry.workflows(), problems);
            List<TaskDefinition> tasks = chosen("task", registry.tasks(), problems);
            for (TaskDefinition task : pluginTasks) {
                if (tasks.stream().anyMatch(d -> d.name.equals(task.name))) {
                    problems.add("task \"" + task.name + "\" is run twice, once by a plugin");
                }
                tasks.add(task);
            }
            List<HandlerDefinition> queries = chosen("query", registry.queries(), problems);
            List<HandlerDefinition> updates = chosen("update", registry.updates(), problems);
            var actors = new ArrayList<ActorDefinition>();
            for (ActorDefinition actor : registry.actors()) {
                if (!actor.runsHere() || !only.isEmpty() && !only.contains(actor.owner)) {
                    continue;
                }
                for (ActorDefinition other : actors) {
                    if (other.name.equals(actor.name)) {
                        problems.add(
                                "actor \""
                                        + actor.name
                                        + "\" is defined twice, by "
                                        + other.owner.getName()
                                        + " and by "
                                        + actor.owner.getName());
                    }
                }
                actors.add(actor);
            }
            if (registry.isEmpty()) {
                problems.add("the program defines no workflow, task or actor. " + Registry.SETUP);
            } else if (workflows.isEmpty() && tasks.isEmpty() && actors.isEmpty()) {
                problems.add("there is nothing to run: other programs run all that is defined");
            }
            for (Class<?> type : only) {
                if (Stream.of(workflows, tasks, queries, updates)
                                .flatMap(List::stream)
                                .noneMatch(d -> d.owner == type)
                        && actors.stream().noneMatch(d -> d.owner == type)) {
                    problems.add(type.getName() + " defines nothing this program runs");
                }
            }
            if (!problems.isEmpty()) {
                throw new IllegalStateException(
                        "the worker can't start: " + String.join("; ", problems));
            }
            var complete =
                    options.clone()
                            .setConnection(environment.complete(connection, noApiKey))
                            .setSdkName(SDK_NAME)
                            .setSdkVersion(SDK_VERSION)
                            .setProtocolVersion(PROTOCOL_VERSION)
                            .addStepIds(StepIdScheme.STEP_ID_SCHEME_KERNEL)
                            .setKernelHoldsLiveRuns(options.getMaxLiveRuns() > 0)
                            .setVerifyActivations(true);
            workflows.forEach(d -> complete.addWorkflowTypes(d.name));
            tasks.forEach(d -> complete.addTaskTypes(d.name));
            for (ActorDefinition actor : actors) {
                for (OperationDefinition operation : actor.operations()) {
                    complete.addActorHandlers(
                            ActorHandler.newBuilder()
                                    .setActorName(actor.name)
                                    .setOperation(operation.name)
                                    .setMode(
                                            operation.shared
                                                    ? ActorMode.ACTOR_MODE_SHARED
                                                    : ActorMode.ACTOR_MODE_EXCLUSIVE));
                }
            }
            return new Worker(
                    complete.build(),
                    registry,
                    workflows,
                    tasks,
                    pluginTasks,
                    actors,
                    queries,
                    updates,
                    interceptors,
                    new Codec(jsonMapper));
        }

        /** The definitions the worker runs. */
        private <D extends Definition> List<D> chosen(
                String what, List<D> defined, List<String> problems) {
            var chosen = new ArrayList<D>();
            Map<String, D> byName = new HashMap<>();
            for (D definition : defined) {
                if (!definition.runsHere() || !only.isEmpty() && !only.contains(definition.owner)) {
                    continue;
                }
                D other = byName.putIfAbsent(definition.name, definition);
                if (other != null) {
                    problems.add(
                            what
                                    + " \""
                                    + definition.name
                                    + "\" is defined twice, by "
                                    + other.site()
                                    + " and by "
                                    + definition.site());
                }
                chosen.add(definition);
            }
            return chosen;
        }
    }

    /**
     * Gives the worker the object to run a class's tasks on, those that are instance methods. It is
     * called before {@link #run}. The tasks run at the same time, so the object must allow that.
     */
    public synchronized void registerTaskInstance(Object instance) {
        register(
                "registerTaskInstance",
                instance,
                tasks.stream().anyMatch(d -> d.isOnInstance() && d.owner.isInstance(instance)),
                "no task of this worker is an instance method of ");
    }

    /**
     * Gives the worker the object to run an {@link Actor} class's operations on, for one that the
     * worker can't make itself. It is called before {@link #run}. Operations on different actors
     * run on it at the same time, so it must allow that.
     */
    public synchronized void registerActorInstance(Object instance) {
        register(
                "registerActorInstance",
                instance,
                actors.stream().anyMatch(d -> d.owner.isInstance(instance)),
                "this worker runs no actor of ");
    }

    private void register(String method, Object instance, boolean isUsed, String unused) {
        if (running) {
            throw new IllegalStateException(method + " was called after run");
        }
        for (Object other : instances) {
            if (other.getClass() == instance.getClass()) {
                throw new IllegalStateException(
                        "the worker already has a " + instance.getClass().getName());
            }
        }
        if (!isUsed) {
            throw new IllegalArgumentException(unused + instance.getClass().getName());
        }
        instances.add(instance);
    }

    /** The object that each actor's operations run on. */
    private Map<String, Object> actorInstances() {
        var found = new HashMap<String, Object>();
        for (ActorDefinition actor : actors) {
            Object given =
                    instances.stream().filter(actor.owner::isInstance).findFirst().orElse(null);
            if (given == null && actor.create == null) {
                throw new IllegalStateException(
                        "the worker can't start: it can't make the object of actor \""
                                + actor.name
                                + "\", which has no constructor without parameters; give it a "
                                + actor.owner.getName()
                                + " with registerActorInstance");
            }
            found.put(actor.name, given == null ? actor.create.get() : given);
        }
        return found;
    }

    /** The object that each task that is an instance method runs on. */
    private Map<String, Object> receivers() {
        var receivers = new HashMap<String, Object>();
        var missing = new ArrayList<String>();
        for (TaskDefinition task : tasks) {
            if (!task.isOnInstance()) {
                continue;
            }
            instances.stream()
                    .filter(task.owner::isInstance)
                    .findFirst()
                    .ifPresentOrElse(
                            instance -> receivers.put(task.name, instance),
                            () ->
                                    missing.add(
                                            "task \""
                                                    + task.name
                                                    + "\" is an instance method of "
                                                    + task.owner.getName()
                                                    + "; give the worker one with"
                                                    + " registerTaskInstance"));
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException(
                    "the worker can't start: " + String.join("; ", missing));
        }
        return receivers;
    }

    /**
     * Takes work and runs it until {@link #shutdown} is called, the thread is interrupted or the
     * program is told to stop. Then it takes no more, lets what is running finish within the grace
     * time, and returns.
     *
     * @throws ClientException when the worker can't start
     */
    public void run() {
        Map<String, Object> receivers;
        Map<String, Object> actorInstances;
        synchronized (this) {
            if (running) {
                throw new IllegalStateException("the worker was already run; build another");
            }
            receivers = receivers();
            actorInstances = actorInstances();
            running = true;
        }
        // The program ends once its hooks have, so this one waits for the work.
        Thread hook = new Thread(this::shutdown, "orcher-worker-shutdown");
        boolean interrupted = false;
        try {
            try {
                Runtime.getRuntime().addShutdownHook(hook);
            } catch (IllegalStateException e) {
                return; // it is ending already
            }
            Host host = new Host(options);
            wire.start(host::wireMetrics);
            interrupted = work(host, receivers, actorInstances);
        } catch (CoreException e) {
            throw Errors.of(e);
        } catch (InterruptedException e) {
            interrupted = true;
        } finally {
            stopped.countDown();
            try {
                Runtime.getRuntime().removeShutdownHook(hook);
            } catch (IllegalStateException e) {
                // The program is ending, and the hook has seen that the worker stopped.
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Runs what the host hands out until the worker is to stop. Returns whether interrupted. */
    private boolean work(
            Host host, Map<String, Object> receivers, Map<String, Object> actorInstances)
            throws CoreException {
        LOG.log(
                System.Logger.Level.INFO,
                "worker started on task queue \"{0}\", workflows {1}, tasks {2}, actors {3}",
                options.getTaskQueue(),
                options.getWorkflowTypesList(),
                options.getTaskTypesList(),
                actors.stream().map(d -> d.name).toList());
        var workflowRunner =
                new WorkflowRunner(
                        workflows,
                        queries,
                        updates,
                        registry,
                        pluginTasks,
                        codec,
                        interceptors,
                        progress -> {
                            try {
                                host.checkpoint(progress);
                            } catch (CoreException e) {
                                // It is recorded with the activation's answer all the same.
                                LOG.log(
                                        System.Logger.Level.DEBUG,
                                        "a step's value was not recorded early",
                                        Errors.of(e));
                            }
                        });
        var taskRunner = new TaskRunner(tasks, receivers, codec, interceptors, host);
        var actorsRunner = new ActorsRunner(actors, actorInstances, codec, interceptors, host);

        // Each has a party for everything it has started, and one for this thread.
        var pulls = new Phaser(1);
        var handlers = new Phaser(1);
        if (!workflows.isEmpty()) {
            pull(
                    "workflow",
                    pulls,
                    handlers,
                    options.getMaxConcurrentWorkflows(),
                    host::nextActivation,
                    activation -> host.completeActivation(workflowRunner.answer(activation)));
        }
        if (!tasks.isEmpty()) {
            pull(
                    "task",
                    pulls,
                    handlers,
                    options.getMaxConcurrentTasks(),
                    host::nextTask,
                    task -> host.completeTask(taskRunner.run(task)));
        }
        if (!actors.isEmpty()) {
            pull(
                    "operation",
                    pulls,
                    handlers,
                    options.getMaxConcurrentActorOperations(),
                    host::nextActorOperation,
                    operation -> host.completeActorOperation(actorsRunner.run(operation)));
        }

        boolean interrupted = false;
        try {
            stopping.await();
        } catch (InterruptedException e) {
            interrupted = true;
        }
        LOG.log(System.Logger.Level.INFO, "worker stopping");
        CoreException failed = null;
        while (true) {
            try {
                host.shutdown();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            } catch (CoreException e) {
                failed = e;
                break;
            }
        }
        pulls.arriveAndAwaitAdvance();
        taskRunner.stopAll();
        actorsRunner.stopAll();
        // Whatever still runs may use the host, which is freed after its last call.
        handlers.arriveAndDeregister();
        try {
            if (!handlers.isTerminated()) {
                handlers.awaitAdvanceInterruptibly(
                        handlers.getPhase(), SETTLE_SECONDS, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            interrupted = true;
        } catch (TimeoutException e) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "the worker stopped while tasks were still running; they do not end when"
                            + " their thread is interrupted");
        }
        workflowRunner.dropAll();
        wire.stop();
        host.free();
        if (failed != null) {
            throw failed;
        }
        LOG.log(System.Logger.Level.INFO, "worker stopped");
        return interrupted;
    }

    @FunctionalInterface
    private interface Next<W> {
        /** The next piece of work, or null once there is no more. */
        W take() throws CoreException, InterruptedException, InvalidProtocolBufferException;
    }

    @FunctionalInterface
    private interface Handling<W> {
        void handle(W work) throws CoreException, InterruptedException;
    }

    /** Takes work, as much at once as {@code limit}, and handles each piece on its own thread. */
    private static <W> void pull(
            String what,
            Phaser pulls,
            Phaser handlers,
            int limit,
            Next<W> next,
            Handling<W> handler) {
        var slots = new Semaphore(limit);
        pulls.register();
        Thread.ofVirtual()
                .name("orcher-" + what + "-pull")
                .start(
                        () -> {
                            try {
                                while (true) {
                                    slots.acquire();
                                    W work;
                                    try {
                                        work = next.take();
                                    } catch (CoreException | InvalidProtocolBufferException e) {
                                        LOG.log(
                                                System.Logger.Level.ERROR,
                                                "taking a " + what + " failed",
                                                e instanceof CoreException refused
                                                        ? Errors.of(refused)
                                                        : e);
                                        slots.release();
                                        Thread.sleep(1_000);
                                        continue;
                                    }
                                    if (work == null) {
                                        return;
                                    }
                                    handlers.register();
                                    Thread.ofVirtual()
                                            .name("orcher-" + what)
                                            .start(
                                                    () -> {
                                                        try {
                                                            handler.handle(work);
                                                        } catch (CoreException e) {
                                                            LOG.log(
                                                                    System.Logger.Level.ERROR,
                                                                    "handing a "
                                                                            + what
                                                                            + " back failed",
                                                                    Errors.of(e));
                                                        } catch (InterruptedException e) {
                                                            Thread.currentThread().interrupt();
                                                        } catch (Throwable e) {
                                                            LOG.log(
                                                                    System.Logger.Level.ERROR,
                                                                    "running a " + what + " failed",
                                                                    e);
                                                        } finally {
                                                            slots.release();
                                                            handlers.arriveAndDeregister();
                                                        }
                                                    });
                                }
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            } finally {
                                pulls.arriveAndDeregister();
                            }
                        });
    }

    /**
     * What the worker measured of its calls to the engine, by method, and of the work it ran. Empty
     * until {@link #run} has started the worker. Once the worker has stopped, it stays as it was at
     * the end.
     */
    public Optional<WireMetrics> wireMetrics() {
        return wire.metrics();
    }

    /**
     * Stops the worker, and waits until it has stopped. Called before {@link #run}, it makes that
     * return at once.
     */
    public void shutdown() {
        stopping.countDown();
        synchronized (this) {
            if (!running) {
                return;
            }
        }
        try {
            stopped.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
