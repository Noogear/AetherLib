package com.aether.database;

import org.jetbrains.annotations.Nullable;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.Objects;
import java.util.function.Function;

public class Col<R, T> {
    private final String name;
    private final Class<?> type;
    private final Function<R, T> getter;
    private final @Nullable SqlCodec<T> codec;
    private final String ddlType;
    private final boolean nullable;
    private final boolean key;
    private final boolean generated;
    private final boolean updatable;
    private final boolean version;
    private final String defaultSql;

    public Col(
            String name, Class<?> type, Function<R, T> getter, @Nullable SqlCodec<T> codec, String ddlType,
            boolean nullable, boolean key, boolean generated, boolean updatable, boolean version, String defaultSql
    ) {
        this.name = TableMeta.identifier(name);
        this.type = Objects.requireNonNull(type);
        this.getter = Objects.requireNonNull(getter);
        this.codec = codec;
        this.ddlType = ddlType == null ? "" : ddlType;
        this.nullable = nullable;
        this.key = key;
        this.generated = generated;
        this.updatable = updatable;
        this.version = version;
        this.defaultSql = defaultSql == null ? "" : defaultSql;
    }

    public String name() { return name; }
    public Class<?> type() { return type; }
    public Function<R, T> getter() { return getter; }
    public @Nullable SqlCodec<T> codec() { return codec; }
    public String ddlType() { return ddlType; }
    public boolean nullable() { return nullable; }
    public boolean key() { return key; }
    public boolean generated() { return generated; }
    public boolean updatable() { return updatable; }
    public boolean version() { return version; }
    public String defaultSql() { return defaultSql; }

    String definition(AetherDatabase db) {
        return definition(db.dialect(), db.uuidMode(), db.codecs());
    }

    String definition(SqlDialect dialect, UuidStorageMode uuidMode, @Nullable SqlCodecRegistry registry) {
        if (generated) {
            return name + " " + dialect.autoIncrementPrimaryKey();
        }
        String ddl = switch (ddlType) {
            case "" -> {
                if (codec != null) {
                    yield codec.sqlType(dialect, uuidMode);
                }
                if (registry != null) {
                    yield registry.get(type).sqlType(dialect, uuidMode);
                }
                yield SqlCodecRegistry.builtinSqlType(type, dialect, uuidMode);
            }
            case "TEXT" -> dialect.textType();
            case "LONG_TEXT" -> dialect.longTextType();
            case "LONG_BLOB" -> dialect.longBlobType();
            default -> ddlType.startsWith("VARCHAR(") && dialect == SqlDialect.SQLITE ? "TEXT" : ddlType;
        };
        String normalizedDefault = normalizeDefault(dialect);
        return name + " " + ddl + (nullable ? "" : " NOT NULL")
                + (normalizedDefault.isEmpty() ? "" : " DEFAULT " + normalizedDefault);
    }

    private String normalizeDefault(SqlDialect dialect) {
        if (defaultSql.isEmpty()) {
            return "";
        }
        if (type == Boolean.class) {
            if ("0".equals(defaultSql) || "false".equalsIgnoreCase(defaultSql)) {
                return dialect == SqlDialect.POSTGRESQL ? "FALSE" : "0";
            }
            if ("1".equals(defaultSql) || "true".equalsIgnoreCase(defaultSql)) {
                return dialect == SqlDialect.POSTGRESQL ? "TRUE" : "1";
            }
        }
        return defaultSql;
    }

    @SuppressWarnings("unchecked")
    private SqlCodec<T> resolveCodec(SqlCodecRegistry registry) {
        return codec == null ? (SqlCodec<T>) registry.get(type) : codec;
    }

    public void bind(PreparedStatement ps, int index, @Nullable T value, SqlCodecRegistry registry) throws SQLException {
        resolveCodec(registry).write(ps, index, value);
    }

    public @Nullable T read(ResultSet rows, int index, SqlCodecRegistry registry) throws SQLException {
        return resolveCodec(registry).read(rows, index);
    }

    public SqlExpr<R> eq(@Nullable T value) { return value == null ? isNull() : SqlExpr.parameter(this, "=", value); }
    public SqlExpr<R> ne(@Nullable T value) { return value == null ? isNotNull() : SqlExpr.parameter(this, "<>", value); }
    public SqlExpr<R> lt(T value) { return SqlExpr.parameter(this, "<", value); }
    public SqlExpr<R> lte(T value) { return SqlExpr.parameter(this, "<=", value); }
    public SqlExpr<R> gt(T value) { return SqlExpr.parameter(this, ">", value); }
    public SqlExpr<R> gte(T value) { return SqlExpr.parameter(this, ">=", value); }
    public SqlExpr<R> between(T low, T high) { return gte(low).and(lte(high)); }
    public SqlExpr<R> in(Collection<T> values) { return SqlExpr.membership(this, values, false); }
    public SqlExpr<R> notIn(Collection<T> values) { return SqlExpr.membership(this, values, true); }
    public SqlExpr<R> isNull() { return SqlExpr.raw(name + " IS NULL"); }
    public SqlExpr<R> isNotNull() { return SqlExpr.raw(name + " IS NOT NULL"); }

    public <E> BatchPred<R, E> eqOf(Function<E, T> extractor) { return BatchPred.compare(this, "=", extractor); }
    public <E> BatchPred<R, E> neOf(Function<E, T> extractor) { return BatchPred.compare(this, "<>", extractor); }
    public <E> BatchPred<R, E> ltOf(Function<E, T> extractor) { return BatchPred.compare(this, "<", extractor); }
    public <E> BatchPred<R, E> lteOf(Function<E, T> extractor) { return BatchPred.compare(this, "<=", extractor); }
    public <E> BatchPred<R, E> gtOf(Function<E, T> extractor) { return BatchPred.compare(this, ">", extractor); }
    public <E> BatchPred<R, E> gteOf(Function<E, T> extractor) { return BatchPred.compare(this, ">=", extractor); }

    @Override
    public String toString() {
        return name;
    }
}
