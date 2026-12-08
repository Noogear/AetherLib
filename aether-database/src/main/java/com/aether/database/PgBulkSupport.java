package com.aether.database;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Lazy PostgreSQL bulk ingestion helpers ({@code UNNEST} columnar array upsert/insert and
 * reflective {@code CopyManager.copyIn} unwrap). Zero compile-time dependency on
 * {@code org.postgresql.*} so SQLite/MySQL/MariaDB deployments never load pgjdbc classes.
 */
final class PgBulkSupport {

    static final int UNNEST_MIN_ROWS = 64;
    static final int UNNEST_MAX_CHUNK = 4_096;

    private PgBulkSupport() {}

    static final class UnnestPlan<R extends Record> {
        final String sql;
        final List<Col<R, ?>> columns;
        final String[] pgTypes;

        UnnestPlan(String sql, List<Col<R, ?>> columns, String[] pgTypes) {
            this.sql = sql;
            this.columns = columns;
            this.pgTypes = pgTypes;
        }

        void execute(SqlSession session, Collection<R> rows, int batchSize) throws SQLException {
            int chunkCap = Math.min(UNNEST_MAX_CHUNK, Math.max(UNNEST_MIN_ROWS, batchSize));
            int colCount = columns.size();
            Connection conn = session.rawConnection();
            Iterator<R> it = rows.iterator();
            int remaining = rows.size();
            try (var lease = session.prepare(sql)) {
                PreparedStatement ps = lease.statement();
                while (remaining > 0) {
                    int chunk = Math.min(remaining, chunkCap);
                    Object[][] cols = new Object[colCount][chunk];
                    for (int r = 0; r < chunk; r++) {
                        R row = it.next();
                        for (int c = 0; c < colCount; c++) {
                            cols[c][r] = adaptValue(columns.get(c), row);
                        }
                    }
                    Array[] sqlArrays = new Array[colCount];
                    try {
                        for (int c = 0; c < colCount; c++) {
                            Array arr = conn.createArrayOf(pgTypes[c], cols[c]);
                            sqlArrays[c] = arr;
                            ps.setArray(c + 1, arr);
                        }
                        ps.executeUpdate();
                    } finally {
                        for (Array arr : sqlArrays) {
                            if (arr != null) {
                                try {
                                    arr.free();
                                } catch (SQLException ignored) {
                                }
                            }
                        }
                    }
                    remaining -= chunk;
                }
            }
        }
    }

    /**
     * Builds a PostgreSQL {@code UNNEST(?::t1[], ?::t2[], ...)} plan when every insert column uses a
     * standard built-in type (no custom {@link SqlCodec} requiring raw {@link PreparedStatement} calls).
     * Returns {@code null} to fall back seamlessly to {@code reWriteBatchedInserts} JDBC batching.
     */
    static <R extends Record> @Nullable UnnestPlan<R> tryBuildUnnestPlan(
            String tableName,
            List<Col<R, ?>> inserts,
            List<String> keyNames,
            List<String> updateNames,
            int kind
    ) {
        if (inserts.isEmpty()) {
            return null;
        }
        String[] pgTypes = new String[inserts.size()];
        String[] unnestParams = new String[inserts.size()];
        for (int i = 0; i < inserts.size(); i++) {
            Col<R, ?> col = inserts.get(i);
            if (col.codec() != null) {
                return null;
            }
            String pgType = pgElementType(col.type());
            if (pgType == null) {
                return null;
            }
            pgTypes[i] = pgType;
            unnestParams[i] = "?::" + pgType + "[]";
        }
        String colSql = inserts.stream().map(Col::name).collect(Collectors.joining(", "));
        String sql = buildUnnestSql(tableName, colSql, unnestParams, keyNames, updateNames, kind);
        return new UnnestPlan<>(sql, inserts, pgTypes);
    }

    static String buildUnnestSql(
            String tableName,
            String insertColumnsSql,
            String[] unnestParams,
            List<String> keyNames,
            List<String> updateNames,
            int kind
    ) {
        String head = "INSERT INTO " + tableName + " (" + insertColumnsSql
                + ") SELECT * FROM UNNEST(" + String.join(", ", unnestParams) + ")";
        return switch (kind) {
            case 0 -> head;
            case 1 -> head + " ON CONFLICT(" + String.join(", ", keyNames) + ") DO NOTHING";
            default -> updateNames.isEmpty()
                    ? head + " ON CONFLICT(" + String.join(", ", keyNames) + ") DO NOTHING"
                    : head + " ON CONFLICT(" + String.join(", ", keyNames) + ") DO UPDATE SET "
                            + updateNames.stream().map(c -> c + " = excluded." + c).collect(Collectors.joining(", "));
        };
    }

    static @Nullable String pgElementType(Class<?> type) {
        if (type == String.class || type == LocalDate.class || type == BigInteger.class || type == BigDecimal.class) {
            return "text";
        }
        if (type == UUID.class) return "uuid";
        if (type == Long.class || type == long.class || type == Instant.class) return "int8";
        if (type == Integer.class || type == int.class) return "int4";
        if (type == Double.class || type == double.class) return "float8";
        if (type == Float.class || type == float.class) return "float4";
        if (type == Boolean.class || type == boolean.class) return "bool";
        if (type == byte[].class) return "bytea";
        return null;
    }

    private static <R> @Nullable Object adaptValue(Col<R, ?> col, R row) {
        Object val = col.getter().apply(row);
        if (val == null) return null;
        if (val instanceof Instant inst) return inst.toEpochMilli();
        if (val instanceof LocalDate d) return d.toString();
        if (val instanceof BigInteger bi) return bi.toString();
        if (val instanceof BigDecimal bd) return bd.toPlainString();
        return val;
    }

    /** Streams CSV rows directly into PostgreSQL via {@code CopyManager.copyIn(sql, Reader)}. */
    static long copyIn(Connection connection, String copySql, Reader reader) throws SQLException, IOException {
        return invokeCopy(connection, copySql, Reader.class, reader);
    }

    /** Streams raw COPY payload (CSV / TEXT / BINARY) into PostgreSQL via {@code CopyManager.copyIn(sql, InputStream)}. */
    static long copyIn(Connection connection, String copySql, InputStream stream) throws SQLException, IOException {
        return invokeCopy(connection, copySql, InputStream.class, stream);
    }

    private static long invokeCopy(Connection connection, String copySql, Class<?> argType, Object source)
            throws SQLException, IOException {
        try {
            ClassLoader cl = connection.getClass().getClassLoader();
            Class<?> pgConnClass = Class.forName("org.postgresql.PGConnection", false, cl);
            Object pgConn = connection.unwrap(pgConnClass);
            Method getCopyApi = pgConnClass.getMethod("getCopyAPI");
            Object copyManager = getCopyApi.invoke(pgConn);
            Method copyIn = copyManager.getClass().getMethod("copyIn", String.class, argType);
            return ((Number) copyIn.invoke(copyManager, copySql, source)).longValue();
        } catch (ClassNotFoundException ex) {
            throw new SQLException("PostgreSQL JDBC driver (org.postgresql.PGConnection) is not on the classpath", ex);
        } catch (InvocationTargetException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof SQLException sqlEx) throw sqlEx;
            if (cause instanceof IOException ioEx) throw ioEx;
            throw new SQLException("PostgreSQL COPY failed", cause);
        } catch (ReflectiveOperationException ex) {
            throw new SQLException("Unable to invoke PostgreSQL CopyManager.copyIn", ex);
        }
    }
}
