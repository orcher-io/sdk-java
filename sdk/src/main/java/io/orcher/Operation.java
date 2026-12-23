package io.orcher;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * An instance method of an {@link Actor} class that works on one actor. It takes an {@link
 * ActorContext}, or a {@link SharedActorContext} when it is shared, and at most one input.
 */
@Documented
@Retention(RetentionPolicy.CLASS)
@Target(ElementType.METHOD)
public @interface Operation {
    /** What the engine knows the operation by. The default is the method's name. */
    String name() default "";

    /** Whether others may run on the same actor meanwhile. */
    Mode mode() default Mode.EXCLUSIVE;

    /** How an operation runs beside others with the same key. */
    enum Mode {
        /** It runs alone, so it can read the actor's state and then change it. */
        EXCLUSIVE,
        /** It only reads the state, and runs at the same time as others like it. */
        SHARED
    }
}
