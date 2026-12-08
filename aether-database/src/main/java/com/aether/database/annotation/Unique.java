package com.aether.database.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@java.lang.annotation.Repeatable(Unique.List.class)
@Retention(RetentionPolicy.CLASS)
@Target(ElementType.TYPE)
public @interface Unique {
    String[] value();

    @Retention(RetentionPolicy.CLASS)
    @Target(ElementType.TYPE)
    @interface List { Unique[] value(); }
}
