package com.aether.command.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface ExecThread {
    enum Policy {
        /** Execute inline on the Brigadier callback thread (zero scheduling overhead). */
        CALLER,
        /** Dispatch onto the player's Folia entity scheduler (falls back to global for console). */
        ENTITY,
        /** Dispatch onto Paper/Folia's GlobalRegionScheduler. */
        GLOBAL,
        /** Dispatch onto Paper/Folia's AsyncScheduler. */
        ASYNC
    }

    Policy value() default Policy.CALLER;
}
