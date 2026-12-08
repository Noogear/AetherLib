package com.aether.database;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.function.Function;

public final class UuidCol<R> extends Col<R, UUID> {
    public UuidCol(
            String name, Function<R, UUID> getter, @Nullable SqlCodec<UUID> codec, String ddlType,
            boolean nullable, boolean key, boolean generated, boolean updatable, boolean version, String defaultSql
    ) {
        super(name, UUID.class, getter, codec, ddlType, nullable, key, generated, updatable, version, defaultSql);
    }
}
