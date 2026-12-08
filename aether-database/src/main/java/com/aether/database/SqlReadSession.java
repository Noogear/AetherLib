package com.aether.database;

import java.sql.Connection;

public interface SqlReadSession {
    SqlDialect dialect();
    SqlCodecRegistry codecs();
    String table(String logicalName);
    Connection rawConnection();
    <R extends Record, ID> ReadRepo<R, ID> repo(TableMeta<R, ID> table);
    <R extends Record> SelectQuery<R> select(TableMeta<R, ?> table);
    <R extends Record, A> ProjectionSelect.One<R, A> select(Col<R, A> c1);
    <R extends Record, A, B> ProjectionSelect.Two<R, A, B> select(Col<R, A> c1, Col<R, B> c2);
    <R extends Record, A, B, C> ProjectionSelect.Three<R, A, B, C> select(Col<R, A> c1, Col<R, B> c2, Col<R, C> c3);
    NamedSqlQuery sql(String template);
}
