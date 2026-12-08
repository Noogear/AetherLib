package com.aether.database;

import java.sql.SQLException;

public interface SqlWriteSession extends SqlReadSession {
    @Override
    <R extends Record, ID> WriteRepo<R, ID> repo(TableMeta<R, ID> table);
    <R extends Record> UpdateQuery<R> update(TableMeta<R, ?> table);
    <R extends Record> DeleteQuery<R> delete(TableMeta<R, ?> table);
    NamedSqlUpdate exec(String template);
    void ensureTables(TableMeta<?, ?>... tables) throws SQLException;
    void ensureColumn(TableMeta<?, ?> table, Col<?, ?> column) throws SQLException;
    void ensureIndexes(TableMeta<?, ?> table) throws SQLException;
}
