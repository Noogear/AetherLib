package com.aether.database;

import java.sql.SQLException;
import java.util.Collection;

public interface WriteRepo<R extends Record, ID> extends ReadRepo<R, ID> {
    int insert(R row) throws SQLException;
    long insertReturningId(R row) throws SQLException;
    int insertIgnore(R row) throws SQLException;
    int upsert(R row) throws SQLException;
    void insertBatch(Collection<R> rows) throws SQLException;
    void insertBatch(Collection<R> rows, int batchSize) throws SQLException;
    void upsertBatch(Collection<R> rows) throws SQLException;
    void upsertBatch(Collection<R> rows, int batchSize) throws SQLException;
    void insertIgnoreBatch(Collection<R> rows) throws SQLException;
    void insertIgnoreBatch(Collection<R> rows, int batchSize) throws SQLException;
    boolean updateOptimistic(R before, R after) throws SQLException;
    int deleteById(ID id) throws SQLException;
    void deleteBatchByIds(Collection<ID> ids) throws SQLException;
    void deleteBatchByIds(Collection<ID> ids, int batchSize) throws SQLException;
}
