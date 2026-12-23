package io.orcher;

import com.google.protobuf.ByteString;
import io.orcher.internal.Codec;
import io.orcher.internal.Times;
import io.orcher.internal.proto.client.StreamChunkRead;
import java.lang.reflect.Type;
import java.time.Instant;

/** One value read from a stream. */
public final class StreamChunk {
    private final Codec codec;
    private final StreamChunkRead chunk;
    private final String runId;

    StreamChunk(Codec codec, StreamChunkRead chunk, String runId) {
        this.codec = codec;
        this.chunk = chunk;
        this.runId = runId;
    }

    /** The value that was written. */
    public <T> T value(Class<T> type) {
        return read(type);
    }

    /** {@link #value(Class)} for a type with arguments. */
    public <T> T value(TypeOf<T> type) {
        return read(type.type());
    }

    @SuppressWarnings("unchecked") // it is read as the type the caller gave
    private <T> T read(Type type) {
        ByteString data = chunk.getData();
        return (T) codec.decode(data, type, "the value at offset " + offset() + " of a stream");
    }

    /** Where the value is in its stream, from 0. */
    public long offset() {
        return chunk.getOffset();
    }

    /**
     * The attempt of the task or operation that wrote it, from 1. It tells when a retried writer
     * started its output again.
     */
    public int attempt() {
        return chunk.getAttempt();
    }

    /** The task that wrote it, or empty for an actor's operation. */
    public String taskId() {
        return chunk.getTaskId();
    }

    /** The actor's operation that wrote it, or empty for a task. */
    public String operationId() {
        return chunk.getOperationId();
    }

    /** When the engine stored it. */
    public Instant writtenAt() {
        return Times.of(chunk.getWrittenAt());
    }

    /** The workflow run whose stream it is, or empty for an actor's. */
    public String runId() {
        return runId;
    }

    @Override
    public String toString() {
        return "StreamChunk[offset=" + offset() + ", data=" + chunk.getData().toStringUtf8() + "]";
    }
}
