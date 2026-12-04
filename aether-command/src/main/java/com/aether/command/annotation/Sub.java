package com.aether.command.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares a subcommand (or root handler when {@code value = ""}) on a method.
 *
 * <p>{@link #value()} accepts compact route syntax such as {@code "reload"}, {@code "menu|panel"},
 * {@code "housekeeping run"}, or {@code "give <targets> <job> [level] [amount]"}. When no explicit
 * argument placeholders are given in {@code value}, method parameters (via {@code -parameters} or
 * {@link Arg}) are appended automatically in declaration order.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Sub {
    boolean hidden() default false;
    String value() default "";
    String[] aliases() default {};
    String desc() default "";
    String category() default "general";
    String usage() default "";
}
