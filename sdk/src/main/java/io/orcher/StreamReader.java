package io.orcher;

import io.orcher.internal.Times;
import io.orcher.internal.proto.client.ClientCall;
import io.orcher.internal.proto.client.ReadStream;
import io.orcher.internal.proto.client.StreamChunks;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Queue;

/**
 * Reads one stream while it is written.
 *
 * <pre>{@code
 * for (StreamChunk chunk : handle.stream("tokens")) {
 *     System.out.print(chunk.value(String.class));
 * }
 * }</pre>
 *
 * <p>A run's stream ends when the run has, and one operation's when the operation has. The stream
 * of a whole actor never ends. A loop over it waits for each value, and goes on from where the
 * reader is.
 *
 * <p>One thread uses it at a time.
 */
public final class StreamReader implements Iterable<StreamChunk> {
    /** The longest the engine lets one read wait. */
    private static final Duration MAX_WAIT = Duration.ofMinutes(5);

    private final Client client;
    private final ReadStream.Builder request;
    private boolean oneRun;
    private long next;
    private long first;
    private Duration wait = Duration.ofMinutes(1);
    private final Queue<StreamChunk> buffered = new ArrayDeque<>();
    private boolean closed;

    /**
     * @param request says whose stream it is
     */
    StreamReader(Client client, String name, ReadStream.Builder request) {
        if (name.isBlank()) {
            throw new IllegalArgumentException("a stream needs a name");
        }
        this.client = client;
        this.request = request.setStream(name);
    }

    /** Starts reading at {@code offset} and not at 0, such as where an earlier reader stopped. */
    public StreamReader fromOffset(long offset) {
        if (offset < 0) {
            throw new IllegalArgumentException("an offset is 0 or more, got " + offset);
        }
        next = offset;
        return this;
    }

    /**
     * How long one request to the engine waits for a new value before the reader asks again. The
     * default is a minute, and the most is five.
     */
    public StreamReader waitTime(Duration time) {
        Checks.aboveZero(time);
        wait = time.compareTo(MAX_WAIT) > 0 ? MAX_WAIT : time;
        return this;
    }

    /**
     * Ends the stream with the run it reads first. By default a reader goes on with the run that
     * continues it, when it is restarted or retried. It changes nothing for an actor's stream.
     */
    public StreamReader thisRunOnly() {
        oneRun = true;
        return this;
    }

    /** Where the reader reads next. Keep it to go on from there later with {@link #fromOffset}. */
    public long nextOffset() {
        return buffered.isEmpty() ? next : buffered.peek().offset();
    }

    /** The lowest offset the engine still held at the last read. What came before was trimmed. */
    public long firstAvailableOffset() {
        return first;
    }

    /** Waits for the next value. It is empty once the stream has ended. */
    public Optional<StreamChunk> next() {
        return next(null, 0);
    }

    /**
     * {@link #next()} for at most {@code timeout}, after which it throws a {@link ClientException}
     * with {@link ErrorCode#TIMEOUT}.
     */
    public Optional<StreamChunk> next(Duration timeout) {
        return next(Checks.aboveZero(timeout), System.nanoTime());
    }

    private Optional<StreamChunk> next(Duration timeout, long since) {
        while (buffered.isEmpty()) {
            if (closed) {
                return Optional.empty();
            }
            Duration left = null;
            if (timeout != null) {
                left = timeout.minusNanos(System.nanoTime() - since);
                if (left.isNegative() || left.isZero()) {
                    throw new ClientException(
                            ErrorCode.TIMEOUT, "no value was written in " + timeout, true);
                }
            }
            read(left);
        }
        return Optional.of(buffered.remove());
    }

    /** Asks the engine once for what comes next. */
    private void read(Duration timeout) {
        Duration longest = timeout != null && timeout.compareTo(wait) < 0 ? timeout : wait;
        take(
                client.call(
                                request.getWorkflow().getWorkflowId(),
                                ClientCall.newBuilder()
                                        .setReadStream(
                                                request.setOffset(next).setWait(Times.of(longest))),
                                timeout)
                        .getStreamChunks());
    }

    /** Keeps what one read got. */
    void take(StreamChunks read) {
        next = read.getNextOffset();
        first = read.getFirstAvailableOffset();
        read.getChunksList()
                .forEach(
                        chunk ->
                                buffered.add(
                                        new StreamChunk(client.codec, chunk, read.getRunId())));
        if (read.getChunksCount() > 0 || !read.getClosed()) {
            return;
        }
        // The run ended and all of it was read.
        String successor = read.getSuccessorRunId();
        if (request.hasWorkflow() && !oneRun && !successor.isEmpty()) {
            request.getWorkflowBuilder().setRunId(successor);
            next = 0;
        } else {
            closed = true;
        }
    }

    /** Every value from where the reader is, as they are written, until the stream ends. */
    @Override
    public Iterator<StreamChunk> iterator() {
        return new Iterator<>() {
            private StreamChunk waiting;

            @Override
            public boolean hasNext() {
                if (waiting == null) {
                    waiting = StreamReader.this.next().orElse(null);
                }
                return waiting != null;
            }

            @Override
            public StreamChunk next() {
                if (!hasNext()) {
                    throw new NoSuchElementException("the stream has ended");
                }
                StreamChunk chunk = waiting;
                waiting = null;
                return chunk;
            }
        };
    }
}
