package com.aether.database;

import org.jetbrains.annotations.Nullable;

import java.util.function.Function;

public final class StringCol<R> extends Col<R, String> {
    public StringCol(
            String name, Function<R, String> getter, @Nullable SqlCodec<String> codec, String ddlType,
            boolean nullable, boolean key, boolean generated, boolean updatable, boolean version, String defaultSql
    ) {
        super(name, String.class, getter, codec, ddlType, nullable, key, generated, updatable, version, defaultSql);
    }

    public SqlExpr<R> like(String pattern) {
        return SqlExpr.parameter(this, "LIKE", pattern);
    }

    public SqlExpr<R> startsWith(String prefix) {
        return SqlExpr.likeEscaped(this, escapeLike(prefix) + "%");
    }

    public SqlExpr<R> endsWith(String suffix) {
        return SqlExpr.likeEscaped(this, "%" + escapeLike(suffix));
    }

    public SqlExpr<R> contains(String part) {
        return SqlExpr.likeEscaped(this, "%" + escapeLike(part) + "%");
    }

    private static String escapeLike(String raw) {
        StringBuilder sb = new StringBuilder(raw.length() + 4);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '!' || c == '%' || c == '_') {
                sb.append('!');
            }
            sb.append(c);
        }
        return sb.toString();
    }
}
