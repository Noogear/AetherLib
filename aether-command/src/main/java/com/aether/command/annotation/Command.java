package com.aether.command.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares a root command container (supports {@code ${property}} placeholder interpolation for
 * config-driven names, aliases, and descriptions).
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface Command {
    String name();
    String[] aliases() default {};
    String desc() default "";
    String permission() default "";
    boolean autoHelp() default false;
    int helpPageSize() default 8;
}
