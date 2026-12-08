package com.aether.database;

import java.sql.SQLException;
import java.util.Objects;

/**
 * Single versioned DDL schema migration step operating on a transactional {@link SqlWriteSession}.
 */
public interface SchemaMigration {

    /**
     * Target monotonically increasing version number (&ge; 1).
     */
    int version();

    void apply(SqlWriteSession session) throws SQLException;

    static SchemaMigration of(int version, SqlWriteConsumer work) {
        if (version < 1) {
            throw new IllegalArgumentException("Migration version must be positive");
        }
        Objects.requireNonNull(work, "work");
        return new SchemaMigration() {
            @Override public int version() { return version; }

            @Override public void apply(SqlWriteSession session) throws SQLException {
                work.accept(session);
            }
        };
    }
}
