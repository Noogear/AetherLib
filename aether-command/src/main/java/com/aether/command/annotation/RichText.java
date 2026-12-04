package com.aether.command.annotation;

import com.aether.text.SafeProfile;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a {@link com.aether.text.SanitizedText} or {@link net.kyori.adventure.text.Component}
 * parameter as sanitized MiniMessage user input with tiered tag allow-lists, permission gating,
 * and raw/visible dual-length protection.
 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
public @interface RichText {
    SafeProfile profile() default SafeProfile.SAFE_USER;
    String colorPermission() default "";
    int minVisible() default 1;
    int maxVisible() default 64;
    int maxRaw() default 512;
    boolean greedy() default true;
}
