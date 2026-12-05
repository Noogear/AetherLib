package com.aether.command.annotation;

import org.bukkit.permissions.PermissionDefault;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
public @interface Perm {
    String[] value();
    PermissionDefault def() default PermissionDefault.OP;
    String[] bundles() default {};
    boolean hideWithoutPerm() default true;
    String description() default "";
}
