package com.aether.database;

import org.jetbrains.annotations.Nullable;

import java.util.function.Function;

public final class BoolCol<R> extends Col<R, Boolean> {
    public BoolCol(
            String name, Function<R, Boolean> getter, @Nullable SqlCodec<Boolean> codec, String ddlType,
            boolean nullable, boolean key, boolean generated, boolean updatable, boolean version, String defaultSql
    ) {
        super(name, Boolean.class, getter, codec, ddlType, nullable, key, generated, updatable, version, defaultSql);
    }

    public SqlExpr<R> isTrue() {
        return eq(Boolean.TRUE);
    }

    public SqlExpr<R> isFalse() {
        return eq(Boolean.FALSE);
    }
}
