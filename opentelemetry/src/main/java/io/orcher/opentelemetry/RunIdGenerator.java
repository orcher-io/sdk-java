package io.orcher.opentelemetry;

import io.opentelemetry.sdk.trace.IdGenerator;

/**
 * What a tracer provider needs to give a workflow's span the id that its tasks have for their
 * parent. All other ids are random.
 *
 * <pre>{@code
 * SdkTracerProvider.builder().setIdGenerator(RunIdGenerator.create())
 * }</pre>
 *
 * @see TracingInterceptor
 */
public final class RunIdGenerator implements IdGenerator {
    private final IdGenerator random = IdGenerator.random();

    private RunIdGenerator() {}

    /** Makes one, for {@code SdkTracerProviderBuilder.setIdGenerator}. */
    public static RunIdGenerator create() {
        RunIds.generated = true;
        return new RunIdGenerator();
    }

    @Override
    public String generateTraceId() {
        RunIds next = RunIds.NEXT.get();
        return next == null ? random.generateTraceId() : next.trace();
    }

    @Override
    public String generateSpanId() {
        RunIds next = RunIds.NEXT.get();
        return next == null ? random.generateSpanId() : next.span();
    }
}
