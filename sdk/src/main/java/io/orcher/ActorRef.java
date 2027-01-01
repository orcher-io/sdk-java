package io.orcher;

import com.google.protobuf.ByteString;
import io.orcher.internal.Errors;
import io.orcher.internal.Registry.OperationDefinition;
import io.orcher.internal.Times;
import io.orcher.internal.proto.client.ClientCall;
import io.orcher.internal.proto.client.ClientError;
import io.orcher.internal.proto.client.InvokeActor;
import io.orcher.internal.proto.client.ReadStream;
import java.time.Duration;

/**
 * One actor, for a client to call. An actor needs no creating: it has no state until an operation
 * gives it some.
 *
 * @param <T> the actor's class or interface
 */
@SuppressWarnings("overloads") // only a lambda is ambiguous, and those are refused
public final class ActorRef<T> {
    private final Client client;
    private final String actorName;
    private final String key;
    private final Duration timeout;

    ActorRef(Client client, String actorName, String key, Duration timeout) {
        this.client = client;
        this.actorName = actorName;
        this.key = key;
        this.timeout = timeout;
    }

    public String key() {
        return key;
    }

    /**
     * The same actor, whose operations may take this long. The default is the engine's. One that
     * takes longer throws a {@link ClientException} with {@link ErrorCode#TIMEOUT}.
     */
    public ActorRef<T> timeout(Duration timeout) {
        return new ActorRef<>(client, actorName, key, Checks.aboveZero(timeout));
    }

    /**
     * Runs an operation on the actor, and returns its result.
     *
     * @throws ActorOperationFailedException when the operation failed
     */
    public <I, O> O invoke(OperationRef.Method<T, I, O> operation, I input) {
        return call(operation, input);
    }

    /** Runs an operation that returns nothing, and waits until it has. */
    public <I> void invoke(OperationRef.ActionMethod<T, I> operation, I input) {
        call(operation, input);
    }

    /** Runs an operation that takes nothing. */
    public <O> O invoke(OperationRef.NoInputMethod<T, O> operation) {
        return call(operation, null);
    }

    /** Runs an operation that takes and returns nothing, and waits until it has. */
    public void invoke(OperationRef.NoInputActionMethod<T> operation) {
        call(operation, null);
    }

    @SuppressWarnings("unchecked") // the processor took both types from one method
    private <O> O call(OperationRef operation, Object input) {
        OperationDefinition definition = client.registry.operation(operation);
        String what = "operation \"" + definition.name + "\" of actor \"" + actorName + "\"";
        var invoke =
                InvokeActor.newBuilder()
                        .setActorName(actorName)
                        .setKey(key)
                        .setOperation(definition.name)
                        .setPayload(client.codec.encode(input, "the input of " + what));
        if (timeout != null) {
            invoke.setOperationTimeout(Times.of(timeout));
        }
        ByteString value =
                client.call(
                                ClientCall.newBuilder().setInvokeActor(invoke),
                                timeout,
                                error -> failure(error, definition.name))
                        .getValue();
        return (O) client.codec.decode(value, definition.output(), "the result of " + what);
    }

    private ClientException failure(ClientError error, String operation) {
        if (error.getCode()
                == io.orcher.internal.proto.client.ErrorCode.ERROR_CODE_ACTOR_OPERATION_FAILED) {
            return new ActorOperationFailedException(
                    actorName, key, operation, error.getMessage(), error.getErrorType());
        }
        ClientException failed = Errors.of(error, "");
        // The core says that an operation was cancelled as it does for a workflow.
        return failed instanceof WorkflowException
                ? new ClientException(failed.code(), error.getMessage(), false)
                : failed;
    }

    /**
     * Reads a stream that the actor's operations write, from its start. It goes on across
     * operations, so it never ends.
     */
    public StreamReader stream(String name) {
        return operationStream(name, "");
    }

    /**
     * Reads what one operation writes to a stream, and ends when the operation has.
     *
     * @param operationId {@link StreamChunk#operationId}
     */
    public StreamReader operationStream(String name, String operationId) {
        return new StreamReader(
                client,
                name,
                ReadStream.newBuilder()
                        .setActor(
                                io.orcher.internal.proto.client.ActorRef.newBuilder()
                                        .setActorName(actorName)
                                        .setKey(key)
                                        .setOperationId(operationId)));
    }
}
