package com.aether.config.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a configuration section or property whose changes during {@code reload()} cannot take
 * effect dynamically without a full server restart. {@link com.aether.config.core.ConfigHandle#reload()}
 * automatically compares previous and reloaded snapshots and emits warnings when annotated values change.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.RECORD_COMPONENT, ElementType.FIELD, ElementType.TYPE})
public @interface RequiresRestart {

    /**
     * Optional human-readable reason appended to the reload warning.
     */
    String value() default "";
}
