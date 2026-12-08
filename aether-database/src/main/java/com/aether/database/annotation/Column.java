package com.aether.database.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Retention(RetentionPolicy.CLASS)
@Target(ElementType.RECORD_COMPONENT)
public @interface Column {
    String value() default "";
    int length() default 255;
    String defaultSql() default "";
    BlobSize blob() default BlobSize.NORMAL;
    TextSize text() default TextSize.VARCHAR;
    EnumMode enumMode() default EnumMode.NAME;
    boolean updatable() default true;
}
