package com.aether.database;

import org.jetbrains.annotations.Nullable;

import java.util.function.Function;

public final class NumericCol<R, N extends Number> extends Col<R, N> {
    public NumericCol(
            String name, Class<N> type, Function<R, N> getter, @Nullable SqlCodec<N> codec, String ddlType,
            boolean nullable, boolean key, boolean generated, boolean updatable, boolean version, String defaultSql
    ) {
        super(name, type, getter, codec, ddlType, nullable, key, generated, updatable, version, defaultSql);
    }
}
