package com.aether.database;

import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class SqlCodecRegistry {
    private final SqlDialect dialect;
    private final UuidStorageMode uuidMode;
    private final Map<Class<?>, SqlCodec<?>> codecs;

    SqlCodecRegistry(SqlDialect dialect, UuidStorageMode mode, Map<Class<?>, SqlCodec<?>> custom) {
        this.dialect = dialect;
        this.uuidMode = mode;
        Map<Class<?>, SqlCodec<?>> defaults = new HashMap<>();
        defaults.put(String.class, codec((d, m) -> d.varcharType(255), Types.VARCHAR, PreparedStatement::setString, ResultSet::getString));
        defaults.put(Long.class, codec((d, m) -> d.bigIntType(), Types.BIGINT, PreparedStatement::setLong, ResultSet::getLong));
        defaults.put(Integer.class, codec((d, m) -> d.intType(), Types.INTEGER, PreparedStatement::setInt, ResultSet::getInt));
        defaults.put(Double.class, codec((d, m) -> d.doubleType(), Types.DOUBLE, PreparedStatement::setDouble, ResultSet::getDouble));
        defaults.put(Float.class, codec((d, m) -> d.floatType(), Types.FLOAT, PreparedStatement::setFloat, ResultSet::getFloat));
        defaults.put(Boolean.class, codec((d, m) -> d.booleanType(), dialect == SqlDialect.POSTGRESQL ? Types.BOOLEAN : Types.INTEGER,
                (ps, i, v) -> writeBoolean(ps, i, v), this::readBooleanNullable));
        defaults.put(byte[].class, codec((d, m) -> d.blobType(), Types.BINARY, PreparedStatement::setBytes, ResultSet::getBytes));
        defaults.put(Instant.class, codec((d, m) -> d.bigIntType(), Types.BIGINT,
                (ps, i, v) -> ps.setLong(i, v.toEpochMilli()), this::readInstant));
        defaults.put(LocalDate.class, codec((d, m) -> d == SqlDialect.SQLITE ? "TEXT" : "CHAR(10)", Types.VARCHAR,
                (ps, i, v) -> ps.setString(i, v.toString()), this::readLocalDate));
        defaults.put(BigInteger.class, codec((d, m) -> d.varcharType(128), Types.VARCHAR,
                (ps, i, v) -> ps.setString(i, v.toString()), this::readBigInteger));
        defaults.put(BigDecimal.class, codec((d, m) -> d.varcharType(128), Types.VARCHAR,
                (ps, i, v) -> ps.setString(i, v.toPlainString()), this::readBigDecimal));
        defaults.put(UUID.class, uuidCodec(dialect, mode));
        defaults.putAll(custom);
        codecs = Map.copyOf(defaults);
    }

    public SqlDialect dialect() { return dialect; }
    public UuidStorageMode uuidMode() { return uuidMode; }

    @SuppressWarnings("unchecked")
    public <T> SqlCodec<T> get(Class<T> type) {
        SqlCodec<T> codec = (SqlCodec<T>) codecs.get(type);
        if (codec == null) {
            throw new IllegalArgumentException("No SQL codec registered for " + type.getTypeName());
        }
        return codec;
    }

    @SuppressWarnings("unchecked")
    public <T> @Nullable SqlCodec<T> find(Class<T> type) {
        return (SqlCodec<T>) codecs.get(type);
    }

    // --- Direct zero-lookup helpers invoked by APT-generated TableMeta classes ---

    public @Nullable UUID readUuid(ResultSet rs, int index) throws SQLException {
        if (dialect == SqlDialect.POSTGRESQL) {
            return rs.getObject(index, UUID.class);
        }
        if (uuidMode == UuidStorageMode.CHAR_36) {
            String raw = rs.getString(index);
            return raw == null ? null : UuidFastCodec.parse(raw);
        }
        byte[] bytes = rs.getBytes(index);
        return bytes == null ? null : UuidFastCodec.fromBytes(bytes);
    }

    public void writeUuid(PreparedStatement ps, int index, @Nullable UUID value) throws SQLException {
        if (dialect == SqlDialect.POSTGRESQL) {
            if (value == null) {
                ps.setNull(index, Types.OTHER);
            } else {
                ps.setObject(index, value);
            }
            return;
        }
        if (uuidMode == UuidStorageMode.CHAR_36) {
            if (value == null) {
                ps.setNull(index, Types.VARCHAR);
            } else {
                ps.setString(index, UuidFastCodec.format(value));
            }
            return;
        }
        if (value == null) {
            ps.setNull(index, Types.BINARY);
        } else {
            ps.setBytes(index, UuidFastCodec.toBytes(value));
        }
    }

    public boolean readBoolean(ResultSet rs, int index) throws SQLException {
        return dialect == SqlDialect.POSTGRESQL ? rs.getBoolean(index) : rs.getInt(index) != 0;
    }

    public @Nullable Boolean readBooleanNullable(ResultSet rs, int index) throws SQLException {
        boolean v = readBoolean(rs, index);
        return rs.wasNull() ? null : v;
    }

    public void writeBoolean(PreparedStatement ps, int index, boolean value) throws SQLException {
        if (dialect == SqlDialect.POSTGRESQL) {
            ps.setBoolean(index, value);
        } else {
            ps.setInt(index, value ? 1 : 0);
        }
    }

    public void writeBooleanNullable(PreparedStatement ps, int index, @Nullable Boolean value) throws SQLException {
        if (value == null) {
            ps.setNull(index, dialect == SqlDialect.POSTGRESQL ? Types.BOOLEAN : Types.INTEGER);
        } else {
            writeBoolean(ps, index, value);
        }
    }

    public Instant readInstantNotNull(ResultSet rs, int index) throws SQLException {
        return Instant.ofEpochMilli(rs.getLong(index));
    }

    public @Nullable Instant readInstant(ResultSet rs, int index) throws SQLException {
        long ms = rs.getLong(index);
        return rs.wasNull() ? null : Instant.ofEpochMilli(ms);
    }

    public void writeInstant(PreparedStatement ps, int index, @Nullable Instant value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, value.toEpochMilli());
        }
    }

    public @Nullable LocalDate readLocalDate(ResultSet rs, int index) throws SQLException {
        String value = rs.getString(index);
        return value == null ? null : LocalDate.parse(value);
    }

    public void writeLocalDate(PreparedStatement ps, int index, @Nullable LocalDate value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.VARCHAR);
        } else {
            ps.setString(index, value.toString());
        }
    }

    public @Nullable BigInteger readBigInteger(ResultSet rs, int index) throws SQLException {
        String value = rs.getString(index);
        return value == null ? null : new BigInteger(value);
    }

    public void writeBigInteger(PreparedStatement ps, int index, @Nullable BigInteger value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.VARCHAR);
        } else {
            ps.setString(index, value.toString());
        }
    }

    public @Nullable BigDecimal readBigDecimal(ResultSet rs, int index) throws SQLException {
        String value = rs.getString(index);
        return value == null ? null : new BigDecimal(value);
    }

    public void writeBigDecimal(PreparedStatement ps, int index, @Nullable BigDecimal value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.VARCHAR);
        } else {
            ps.setString(index, value.toPlainString());
        }
    }

    /**
     * Dialect- and codec-aware value binder for {@link NamedSql} and {@link SqlExpr#raw(String, Object...)}.
     */
    @SuppressWarnings("unchecked")
    public void writeValue(PreparedStatement ps, int index, @Nullable Object value) throws SQLException {
        switch (value) {
            case null -> ps.setNull(index, Types.NULL);
            case UUID u -> writeUuid(ps, index, u);
            case String s -> ps.setString(index, s);
            case Integer n -> ps.setInt(index, n);
            case Long n -> ps.setLong(index, n);
            case Double n -> ps.setDouble(index, n);
            case Float n -> ps.setFloat(index, n);
            case Boolean b -> writeBoolean(ps, index, b);
            case byte[] bytes -> ps.setBytes(index, bytes);
            case Instant inst -> ps.setLong(index, inst.toEpochMilli());
            case LocalDate d -> ps.setString(index, d.toString());
            case BigInteger bi -> ps.setString(index, bi.toString());
            case BigDecimal bd -> ps.setString(index, bd.toPlainString());
            case Enum<?> e -> ps.setString(index, e.name());
            default -> {
                SqlCodec<Object> custom = (SqlCodec<Object>) codecs.get(value.getClass());
                if (custom != null) {
                    custom.write(ps, index, value);
                } else {
                    ps.setObject(index, value);
                }
            }
        }
    }

    public static <E extends Enum<E>> SqlCodec<E> enumCodec(E[] values, boolean ordinal) {
        if (ordinal) {
            return codec((d, m) -> d.intType(), Types.INTEGER, (ps, i, v) -> ps.setInt(i, v.ordinal()), (rs, i) -> {
                int value = rs.getInt(i);
                if (rs.wasNull()) {
                    return null;
                }
                if (value < 0 || value >= values.length) {
                    throw new SQLException("Invalid ordinal: " + value);
                }
                return values[value];
            });
        }
        Map<String, E> names = new HashMap<>(values.length * 2);
        for (E value : values) {
            names.put(value.name(), value);
        }
        return codec((d, m) -> d.varcharType(128), Types.VARCHAR, (ps, i, v) -> ps.setString(i, v.name()), (rs, i) -> {
            String name = rs.getString(i);
            if (name == null) {
                return null;
            }
            E value = names.get(name);
            if (value == null) {
                throw new SQLException("Invalid enum value: " + name);
            }
            return value;
        });
    }

    static String builtinSqlType(Class<?> type, SqlDialect dialect, UuidStorageMode mode) {
        if (type == String.class) return dialect.varcharType(255);
        if (type == Long.class || type == long.class || type == Instant.class) return dialect.bigIntType();
        if (type == Integer.class || type == int.class) return dialect.intType();
        if (type == Double.class || type == double.class) return dialect.doubleType();
        if (type == Float.class || type == float.class) return dialect.floatType();
        if (type == Boolean.class || type == boolean.class) return dialect.booleanType();
        if (type == byte[].class) return dialect.blobType();
        if (type == UUID.class) return dialect.uuidType(mode);
        if (type == LocalDate.class) return dialect == SqlDialect.SQLITE ? "TEXT" : "CHAR(10)";
        if (type == BigInteger.class || type == BigDecimal.class) return dialect.varcharType(128);
        throw new IllegalArgumentException("No built-in SQL type for " + type.getTypeName());
    }

    private SqlCodec<UUID> uuidCodec(SqlDialect dialect, UuidStorageMode mode) {
        int jdbcType = dialect == SqlDialect.POSTGRESQL ? Types.OTHER
                : mode == UuidStorageMode.CHAR_36 ? Types.VARCHAR : Types.BINARY;
        return codec((d, m) -> d.uuidType(m), jdbcType, this::writeUuid, this::readUuid);
    }

    static <T> SqlCodec<T> codec(TypeResolver typeResolver, int jdbcType, Binder<T> binder, Reader<T> reader) {
        return new SqlCodec<>() {
            @Override
            public String sqlType(SqlDialect dialect, UuidStorageMode mode) {
                return typeResolver.resolve(dialect, mode);
            }

            @Override
            public void write(PreparedStatement statement, int index, T value) throws SQLException {
                if (value == null) {
                    statement.setNull(index, jdbcType);
                } else {
                    binder.bind(statement, index, value);
                }
            }

            @Override
            public T read(ResultSet rows, int index) throws SQLException {
                T value = reader.read(rows, index);
                return rows.wasNull() ? null : value;
            }
        };
    }

    @FunctionalInterface
    interface TypeResolver {
        String resolve(SqlDialect dialect, UuidStorageMode mode);
    }

    @FunctionalInterface
    interface Binder<T> {
        void bind(PreparedStatement statement, int index, T value) throws SQLException;
    }

    @FunctionalInterface
    interface Reader<T> {
        T read(ResultSet rows, int index) throws SQLException;
    }
}
