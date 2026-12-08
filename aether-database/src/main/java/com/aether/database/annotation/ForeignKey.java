package com.aether.database.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Retention(RetentionPolicy.CLASS)
@Target(ElementType.RECORD_COMPONENT)
public @interface ForeignKey {
    Class<? extends Record> target();
    String column() default "";
    FkAction onDelete() default FkAction.NO_ACTION;
    FkAction onUpdate() default FkAction.NO_ACTION;
}
