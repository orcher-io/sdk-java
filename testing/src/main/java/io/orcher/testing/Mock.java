package io.orcher.testing;

import com.google.protobuf.ByteString;
import io.orcher.ApplicationException;
import io.orcher.internal.Codec;
import io.orcher.internal.Failures;
import io.orcher.internal.Registry.Definition;
import io.orcher.internal.proto.kernel.End;
import io.orcher.internal.proto.kernel.Outcome;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Says what a task or a child workflow answers with, in place of its code, and sees its calls. The
 * last answer given holds.
 *
 * <pre>{@code
 * var charge = env.mockTask(Orders::charge).returns("receipt-1");
 * ...
 * assertEquals(1, charge.callCount());
 * }</pre>
 *
 * @param <I> what it takes
 * @param <O> what it returns
 */
public final class Mock<I, O> {
    /** Answers a call. */
    @FunctionalInterface
    public interface Answer<I, O> {
        O answer(I input) throws Exception;
    }

    private final Codec codec;
    private final Definition definition;
    private final String what;
    private final List<ByteString> calls = new ArrayList<>();
    private Answer<I, O> answer;
    private Duration delay = Duration.ZERO;

    Mock(Codec codec, Definition definition, String what) {
        this.codec = codec;
        this.definition = definition;
        this.what = what + " \"" + definition.name + "\"";
    }

    /** Has each answer come this much later on the environment's clock. */
    public Mock<I, O> after(Duration delay) {
        this.delay = delay;
        return this;
    }

    /** Answers every call with {@code value}. */
    public Mock<I, O> returns(O value) {
        return withFn(input -> value);
    }

    /** Answers each call with the next of {@code values}. A call after the last fails. */
    @SafeVarargs
    public final Mock<I, O> returnsSequence(O... values) {
        var all = new ArrayList<O>();
        for (O value : values) {
            all.add(value);
        }
        int[] next = {0};
        return withFn(
                input -> {
                    if (next[0] == all.size()) {
                        throw ApplicationException.nonRetryable(
                                "MockExhausted",
                                "the mock of "
                                        + what
                                        + " has "
                                        + all.size()
                                        + " values and was called again");
                    }
                    return all.get(next[0]++);
                });
    }

    /** Fails every call with {@code thrown}. */
    public Mock<I, O> failsWith(Exception thrown) {
        return withFn(
                input -> {
                    throw thrown;
                });
    }

    /** Answers each call with what {@code answer} returns or throws. */
    public Mock<I, O> withFn(Answer<I, O> answer) {
        this.answer = answer;
        return this;
    }

    /** How many times it was called, each retry included. */
    public int callCount() {
        return calls.size();
    }

    /** The input of each call, in order. */
    public List<I> calls() {
        var inputs = new ArrayList<I>();
        calls.forEach(data -> inputs.add(input(data)));
        return inputs;
    }

    @SuppressWarnings("unchecked") // the processor took both types from one method
    private I input(ByteString data) {
        return (I) codec.decode(data, definition.input(), "the input of " + what);
    }

    boolean hasAnswer() {
        return answer != null;
    }

    Duration delay() {
        return delay;
    }

    /** Records a call and says what comes of it, or null when no answer was given. */
    Outcome call(ByteString data) {
        calls.add(data);
        if (answer == null) {
            return null;
        }
        try {
            Object result = answer.answer(input(data));
            return Outcome.newBuilder()
                    .setEnd(End.END_COMPLETED)
                    .setValue(Codec.payload(codec.encode(result, "the result of " + what)))
                    .build();
        } catch (Exception e) {
            return Outcome.newBuilder().setEnd(End.END_FAILED).setFailure(Failures.of(e)).build();
        }
    }
}
