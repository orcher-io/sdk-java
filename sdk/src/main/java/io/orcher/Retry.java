package io.orcher;

import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** How a {@link Task} is retried. {@link RetryPolicy} says the same for one call. */
@Documented
@Retention(RetentionPolicy.CLASS)
@Target({})
public @interface Retry {
    /** Counts the first attempt too. {@link RetryPolicy#UNLIMITED} is no limit. */
    int maxAttempts() default 3;

    /** The wait before the first retry. */
    String initialInterval() default "1s";

    /** The longest wait between retries. */
    String maxInterval() default "1m";

    /** Multiplies the wait after each retry. */
    double backoffCoefficient() default 2;

    /** The types of {@link ApplicationException} that are never retried. */
    String[] nonRetryableErrorTypes() default {};
}
