package com.aether.database;

import java.sql.SQLException;

@FunctionalInterface
public interface SqlWriteWork<T> {
    T apply(SqlWriteSession session) throws SQLException;
}
