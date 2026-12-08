package com.aether.database;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

public interface SqlCodec<T> {
    String sqlType(SqlDialect dialect, UuidStorageMode uuidMode);
    void write(PreparedStatement statement, int index, T value) throws SQLException;
    T read(ResultSet rows, int index) throws SQLException;
}
