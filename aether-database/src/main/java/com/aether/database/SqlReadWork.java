package com.aether.database;

import java.sql.SQLException;

@FunctionalInterface
public interface SqlReadWork<T> {
    T apply(SqlReadSession session) throws SQLException;
}
