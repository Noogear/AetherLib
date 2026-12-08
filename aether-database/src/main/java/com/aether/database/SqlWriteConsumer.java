package com.aether.database;

import java.sql.SQLException;

@FunctionalInterface
public interface SqlWriteConsumer {
    void accept(SqlWriteSession session) throws SQLException;
}
