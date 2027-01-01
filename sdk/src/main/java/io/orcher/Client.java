package io.orcher;

import com.google.protobuf.InvalidProtocolBufferException;
import io.orcher.internal.Codec;
import io.orcher.internal.Connection;
import io.orcher.internal.CoreException;
import io.orcher.internal.Errors;
import io.orcher.internal.Registry;
import io.orcher.internal.Registry.WorkflowDefinition;
import io.orcher.internal.Times;
import io.orcher.internal.proto.client.ClientAnswer;
import io.orcher.internal.proto.client.ClientCall;
import io.orcher.internal.proto.client.DeleteNamespace;
import io.orcher.internal.proto.client.DeprecateNamespace;
import io.orcher.internal.proto.client.GetNamespace;
import io.orcher.internal.proto.client.IdReusePolicy;
import io.orcher.internal.proto.client.ListNamespaces;
import io.orcher.internal.proto.client.StartWorkflow;
import io.orcher.internal.proto.host.ConnectOptions;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/**
 * Starts workflows and works with them.
 *
 * <pre>{@code
 * try (var client = Client.builder().build()) {
 *     var handle = client.startWorkflow(Orders::confirmOrder, order,
 *             StartWorkflowOptions.taskQueue("orders").workflowId("order-1"));
 *     String receipt = handle.result();
 * }
 * }</pre>
 *
 * <p>Threads can share one, and one is enough for a program. An interrupted call throws a {@link
 * ClientException} with {@link ErrorCode#INTERRUPTED}, and the thread stays interrupted.
 */
@SuppressWarnings("overloads") // only a lambda is ambiguous, and those are refused
public final class Client implements AutoCloseable {
    final Codec codec;
    final Registry registry = Registry.load();
    private final Connection connection;

    private Client(Builder builder) {
        codec = new Codec(builder.jsonMapper);
        try {
            connection = new Connection(builder.connection());
        } catch (CoreException e) {
            throw Errors.of(e);
        }
    }

    /** A client of the engine at {@code serverUrl}. It connects on its first call. */
    public static Client connect(String serverUrl) {
        return builder().serverUrl(serverUrl).build();
    }

    /** Sets up a client. */
    public static Builder builder() {
        return new Builder();
    }

    /** Says where the engine is, and how to reach it. */
    public static final class Builder {
        private final Environment environment;
        private final ConnectOptions.Builder options = ConnectOptions.newBuilder();
        private JsonMapper jsonMapper = Codec.DEFAULT_MAPPER;
        private Encryption encryption;
        private Compression compression = Compression.NONE;
        private boolean noApiKey;

        private Builder() {
            this(Environment.OF_THE_PROCESS);
        }

        Builder(Environment environment) {
            this.environment = environment;
        }

        /**
         * Where the engine is. The default is the environment variable {@code ORCHER_SERVER_URL},
         * or else http://localhost:50051.
         */
        public Builder serverUrl(String url) {
            options.setUrl(url);
            return this;
        }

        /**
         * The namespace the client works in. The default is the environment variable {@code
         * ORCHER_NAMESPACE}, or else "default".
         */
        public Builder namespace(String namespace) {
            options.setNamespace(namespace);
            return this;
        }

        /**
         * Sent with every call. The default is the environment variable {@code ORCHER_API_KEY}, or
         * else none.
         */
        public Builder apiKey(String key) {
            options.setApiKey(key);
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
            options.setOrganizationId(id);
            return this;
        }

        /** TLS beyond what an https URL gives by itself. */
        public Builder tls(TlsConfig config) {
            options.setTls(encoded(config));
            return this;
        }

        /** How long to wait for a connection. */
        public Builder connectionTimeout(Duration timeout) {
            options.setConnectTimeout(Times.of(Checks.aboveZero(timeout)));
            return this;
        }

        /** Encrypts values, with the same key as the workers. */
        public Builder encryption(Encryption encryption) {
            this.encryption = encryption;
            return this;
        }

        /** Compresses values, in the same way as the workers. The default is not to. */
        public Builder compression(Compression compression) {
            this.compression = compression;
            return this;
        }

        /** Reads and writes values, in the same way as the workers' does. */
        public Builder jsonMapper(JsonMapper mapper) {
            jsonMapper = mapper;
            return this;
        }

        ConnectOptions connection() {
            return environment.complete(options, noApiKey);
        }

        /** Makes the client. It connects on its first call. */
        public Client build() {
            if (encryption != null || compression != Compression.NONE) {
                options.setPayloadSeal(Encryption.seal(encryption, compression));
            }
            return new Client(this);
        }
    }

    static io.orcher.internal.proto.host.Tls encoded(TlsConfig config) {
        return io.orcher.internal.proto.host.Tls.newBuilder()
                .setCaCert(com.google.protobuf.ByteString.copyFrom(config.caCert))
                .setClientCert(com.google.protobuf.ByteString.copyFrom(config.clientCert))
                .setClientKey(com.google.protobuf.ByteString.copyFrom(config.clientKey))
                .setDomainName(config.domainName)
                .build();
    }

    /** Makes a call, for at most {@code timeout} if there is one. */
    ClientAnswer call(String workflowId, ClientCall.Builder call, Duration timeout) {
        if (timeout != null) {
            call.setTimeout(Times.of(timeout));
        }
        ClientAnswer answer;
        try {
            answer = connection.call(call.build());
        } catch (CoreException e) {
            throw Errors.of(e);
        } catch (InterruptedException e) {
            throw Errors.interrupted();
        } catch (InvalidProtocolBufferException e) {
            throw new OrcherException("the engine's answer can't be read", e);
        }
        if (answer.hasError()) {
            throw Errors.of(answer.getError(), workflowId);
        }
        return answer;
    }

    /** Starts a workflow, and doesn't wait for it. */
    public <I, O> WorkflowHandle<O> startWorkflow(
            WorkflowRef.Function<I, O> workflow, I input, StartWorkflowOptions options) {
        return start(workflow, input, options);
    }

    /** Starts a workflow that returns nothing. */
    public <I> WorkflowHandle<Void> startWorkflow(
            WorkflowRef.Action<I> workflow, I input, StartWorkflowOptions options) {
        return start(workflow, input, options);
    }

    /** Starts a workflow that takes nothing. */
    public <O> WorkflowHandle<O> startWorkflow(
            WorkflowRef.NoInputFunction<O> workflow, StartWorkflowOptions options) {
        return start(workflow, null, options);
    }

    /** Starts a workflow that takes and returns nothing. */
    public WorkflowHandle<Void> startWorkflow(
            WorkflowRef.NoInputAction workflow, StartWorkflowOptions options) {
        return start(workflow, null, options);
    }

    /** Starts a workflow that another program runs. */
    public <T, I, O> WorkflowHandle<O> startWorkflow(
            WorkflowRef.Method<T, I, O> workflow, I input, StartWorkflowOptions options) {
        return start(workflow, input, options);
    }

    /** Starts a workflow that another program runs and that returns nothing. */
    public <T, I> WorkflowHandle<Void> startWorkflow(
            WorkflowRef.ActionMethod<T, I> workflow, I input, StartWorkflowOptions options) {
        return start(workflow, input, options);
    }

    /** Starts a workflow that another program runs and that takes nothing. */
    public <T, O> WorkflowHandle<O> startWorkflow(
            WorkflowRef.NoInputMethod<T, O> workflow, StartWorkflowOptions options) {
        return start(workflow, null, options);
    }

    /** Starts a workflow that another program runs and that takes and returns nothing. */
    public <T> WorkflowHandle<Void> startWorkflow(
            WorkflowRef.NoInputActionMethod<T> workflow, StartWorkflowOptions options) {
        return start(workflow, null, options);
    }

    private <O> WorkflowHandle<O> start(
            WorkflowRef workflow, Object input, StartWorkflowOptions options) {
        WorkflowDefinition definition = registry.workflow(workflow);
        String id = options.workflowId == null ? UUID.randomUUID().toString() : options.workflowId;
        var start =
                StartWorkflow.newBuilder()
                        .setWorkflowId(id)
                        .setWorkflowType(definition.name)
                        .setTaskQueue(options.taskQueue)
                        .setInput(
                                codec.encode(
                                        input, "the input of workflow \"" + definition.name + "\""))
                        .setCronSchedule(options.cronSchedule)
                        .setIdReusePolicy(
                                IdReusePolicy.valueOf(
                                        "ID_REUSE_POLICY_" + options.idReusePolicy.name()))
                        .setPriority(options.priority);
        if (options.executionTimeout != null) {
            start.setExecutionTimeout(Times.of(options.executionTimeout));
        }
        if (options.runTimeout != null) {
            start.setRunTimeout(Times.of(options.runTimeout));
        }
        if (options.taskTimeout != null) {
            start.setTaskTimeout(Times.of(options.taskTimeout));
        }
        if (options.retryPolicy != null) {
            RetryPolicy policy = options.retryPolicy;
            start.setRetryPolicy(
                    io.orcher.internal.proto.client.RetryPolicy.newBuilder()
                            .setMaxAttempts(Math.max(policy.maxAttempts(), 0)) // 0 is no limit
                            .setInitialInterval(Times.of(policy.initialInterval()))
                            .setMaxInterval(Times.of(policy.maxInterval()))
                            .setBackoffCoefficient(policy.backoffCoefficient())
                            .addAllNonRetryableErrors(policy.nonRetryableErrorTypes()));
        }
        var started =
                call(id, ClientCall.newBuilder().setStartWorkflow(start), null)
                        .getStarted()
                        .getWorkflow();
        return new WorkflowHandle<>(
                this, started.getWorkflowId(), started.getRunId(), definition.output());
    }

    /**
     * A handle on a workflow that was started before, or elsewhere. It makes no call, so it doesn't
     * say whether the workflow exists.
     *
     * @param type what the workflow returns, or {@code Void.class}
     */
    public <O> WorkflowHandle<O> getWorkflowHandle(Class<O> type, String workflowId) {
        return new WorkflowHandle<>(this, workflowId, "", type);
    }

    /** {@link #getWorkflowHandle(Class, String)} for a type with arguments. */
    public <O> WorkflowHandle<O> getWorkflowHandle(TypeOf<O> type, String workflowId) {
        return new WorkflowHandle<>(this, workflowId, "", type.type());
    }

    /** Lists the namespace's workflows: the first page of all of them. */
    public WorkflowPage listWorkflows() {
        return listWorkflows(ListWorkflowsOptions.defaults());
    }

    /** Lists the namespace's workflows, a page at a time. */
    public WorkflowPage listWorkflows(ListWorkflowsOptions options) {
        return page(ClientCall.newBuilder().setListWorkflows(options.call));
    }

    /** {@link #searchWorkflows(String, SearchWorkflowsOptions)} for the first page. */
    public WorkflowPage searchWorkflows(String query) {
        return searchWorkflows(query, SearchWorkflowsOptions.defaults());
    }

    /**
     * Lists the workflows that a query matches, in the engine's search syntax, a page at a time.
     */
    public WorkflowPage searchWorkflows(String query, SearchWorkflowsOptions options) {
        return page(
                ClientCall.newBuilder()
                        .setSearchWorkflows(options.call.toBuilder().setQuery(query)));
    }

    private WorkflowPage page(ClientCall.Builder call) {
        return new WorkflowPage(call("", call, null).getPage());
    }

    /** {@link #createNamespace(String, int, CreateNamespaceOptions)} with only what it needs. */
    public Namespace createNamespace(String name, int retentionDays) {
        return createNamespace(name, retentionDays, CreateNamespaceOptions.defaults());
    }

    /**
     * Creates a namespace. It must exist before workflows can be started in it.
     *
     * @param retentionDays how many days a finished workflow's history is kept, or 0 for the
     *     engine's own period
     */
    public Namespace createNamespace(
            String name, int retentionDays, CreateNamespaceOptions options) {
        Checks.atLeast("retentionDays", retentionDays, 0);
        var call = options.call.toBuilder().setName(name);
        if (retentionDays > 0) {
            call.setRetentionDays(retentionDays);
        }
        return namespace(ClientCall.newBuilder().setCreateNamespace(call));
    }

    public Namespace getNamespace(String name) {
        return namespace(
                ClientCall.newBuilder().setGetNamespace(GetNamespace.newBuilder().setName(name)));
    }

    /** Lists the first 100 namespaces. */
    public List<Namespace> listNamespaces() {
        return listNamespaces(100, 0);
    }

    /** Lists at most {@code pageSize} namespaces, from the one at {@code offset}. */
    public List<Namespace> listNamespaces(int pageSize, int offset) {
        var list =
                ListNamespaces.newBuilder()
                        .setPageSize(Checks.atLeast("pageSize", pageSize, 1))
                        .setPageOffset(Checks.notNegative("offset", offset));
        return call("", ClientCall.newBuilder().setListNamespaces(list), null)
                .getNamespaces()
                .getNamespacesList()
                .stream()
                .map(Namespace::new)
                .toList();
    }

    /** Changes a namespace. */
    public Namespace updateNamespace(String name, UpdateNamespaceOptions options) {
        return namespace(
                ClientCall.newBuilder().setUpdateNamespace(options.call.toBuilder().setName(name)));
    }

    /** Deprecates a namespace, so that no new workflows can be started in it. */
    public void deprecateNamespace(String name) {
        var deprecate = DeprecateNamespace.newBuilder().setName(name);
        call("", ClientCall.newBuilder().setDeprecateNamespace(deprecate), null);
    }

    /** Deletes a namespace. The engine keeps it, marked as deleted. */
    public void deleteNamespace(String name) {
        var delete = DeleteNamespace.newBuilder().setName(name);
        call("", ClientCall.newBuilder().setDeleteNamespace(delete), null);
    }

    private Namespace namespace(ClientCall.Builder call) {
        return new Namespace(call("", call, null).getNamespace());
    }

    /**
     * The actor of a kind that has this key.
     *
     * <pre>{@code
     * int items = client.actor(ShoppingCart.class, "user-42").invoke(ShoppingCart::addItem, item);
     * }</pre>
     *
     * @param type a class or an interface marked {@link Actor}
     */
    public <T> ActorRef<T> actor(Class<T> type, String key) {
        return new ActorRef<>(this, registry.actor(type).name, key, null);
    }

    /** Ends the client's connection, once the calls that are running have ended. */
    @Override
    public void close() {
        connection.close();
    }
}
