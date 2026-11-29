package com.aether.database;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * Single versioned DDL schema migration step.
 */
public interface SchemaMigration {

    /**
     * Target monotonically increasing version number (&ge; 1).
     */
    int version();

    void apply(Connection connection, SqlDialect dialect, String tablePrefix) throws SQLException;
}
