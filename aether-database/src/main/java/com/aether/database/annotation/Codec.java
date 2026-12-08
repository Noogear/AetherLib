package com.aether.database.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Retention(RetentionPolicy.CLASS)
@Target(ElementType.RECORD_COMPONENT)
public @interface Codec {
    Class<? extends com.aether.database.SqlCodec<?>> value() default RegistryCodec.class;

    /** Sentinel marker indicating the column's codec should be resolved from {@link com.aether.database.SqlCodecRegistry}. */
    interface RegistryCodec extends com.aether.database.SqlCodec<Object> {}
}
