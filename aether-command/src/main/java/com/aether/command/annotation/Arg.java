package com.aether.command.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Configures a command parameter's Brigadier name, optionality, default value,
 * numeric bounds (enforced client-side by Brigadier), string parsing mode, or named suggester key.
 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
public @interface Arg {
    String UNSET = "\u0000__UNSET__";

    String value() default "";
    String def() default UNSET;
    double min() default Double.NEGATIVE_INFINITY;
    double max() default Double.POSITIVE_INFINITY;
    boolean optional() default false;
    boolean greedy() default false;
    boolean quoted() default false;
    String suggest() default "";
}
