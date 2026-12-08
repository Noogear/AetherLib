package com.aether.database;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

public interface ReadRepo<R extends Record, ID> {
    Optional<R> findById(ID id) throws SQLException;
    List<R> findAll() throws SQLException;
    void findAll(Consumer<R> visitor) throws SQLException;
    boolean existsById(ID id) throws SQLException;
    long count() throws SQLException;
}
