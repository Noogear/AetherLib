package com.aether.database;

import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.util.function.Function;

public final class InstantCol<R> extends Col<R, Instant> {
    public InstantCol(
            String name, Function<R, Instant> getter, @Nullable SqlCodec<Instant> codec, String ddlType,
            boolean nullable, boolean key, boolean generated, boolean updatable, boolean version, String defaultSql
    ) {
        super(name, Instant.class, getter, codec, ddlType, nullable, key, generated, updatable, version, defaultSql);
    }
}
