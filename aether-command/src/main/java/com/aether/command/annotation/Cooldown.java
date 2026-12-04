package com.aether.command.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Cooldown {
    /** Duration expression such as {@code "5s"}, {@code "2m"}, or {@code "${nickname.cooldown}"}. */
    String value();
    String bypass() default "";
    boolean perPlayer() default true;
}
