package com.aether.database;

import org.jetbrains.annotations.Nullable;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public interface TableMeta<R extends Record, ID> {
    Pattern IDENTIFIER = Pattern.compile("[a-zA-Z_][a-zA-Z0-9_]*");

    String name();
    List<Col<R, ?>> columns();
    R readRow(ResultSet rows, int offset, SqlCodecRegistry codecs) throws SQLException;
    void bindId(PreparedStatement statement, int offset, ID id, SqlCodecRegistry codecs) throws SQLException;

    default String allColumnsSql() {
        return columns().stream().map(Col::name).collect(Collectors.joining(", "));
    }

    default String insertColumnsSql() {
        return columns().stream().filter(c -> !c.generated()).map(Col::name).collect(Collectors.joining(", "));
    }

    default int bindInsert(PreparedStatement statement, int offset, R row, SqlCodecRegistry codecs) throws SQLException {
        for (Col<R, ?> column : columns()) {
            if (!column.generated()) {
                bindGeneric(statement, ++offset, column, row, codecs);
            }
        }
        return offset;
    }

    default void bindOptimisticUpdate(PreparedStatement statement, R before, R after, SqlCodecRegistry codecs) throws SQLException {
        int offset = 0;
        Col<R, ?> versionCol = null;
        for (Col<R, ?> column : columns()) {
            if (!column.generated() && !column.key() && column.updatable()) {
                bindGeneric(statement, ++offset, column, after, codecs);
            }
            if (column.version()) {
                versionCol = column;
            }
        }
        for (Col<R, ?> column : columns()) {
            if (column.key()) {
                bindGeneric(statement, ++offset, column, before, codecs);
            }
        }
        if (versionCol != null) {
            bindGeneric(statement, ++offset, versionCol, before, codecs);
        }
    }

    private static <R, T> void bindGeneric(
            PreparedStatement statement, int index, Col<R, T> column, R row, SqlCodecRegistry codecs
    ) throws SQLException {
        column.bind(statement, index, column.getter().apply(row), codecs);
    }

    default boolean withoutRowId() { return false; }
    default String charset() { return "utf8mb4"; }
    default List<List<String>> uniqueKeys() { return List.of(); }
    default List<IndexDef> indexes() { return List.of(); }
    default List<ForeignKeyDef> foreignKeys() { return List.of(); }

    static String identifier(String name) {
        if (!IDENTIFIER.matcher(name).matches()) {
            throw new IllegalArgumentException("Invalid SQL identifier: " + name);
        }
        return name;
    }

    default String createSql(AetherDatabase db) {
        return renderCreateTable(db.dialect(), db.tablePrefix(), db.uuidMode(), db.codecs());
    }

    default String renderCreateTable(SqlDialect dialect, String prefix, UuidStorageMode uuidMode) {
        return renderCreateTable(dialect, prefix, uuidMode, null);
    }

    default String renderCreateTable(
            SqlDialect dialect, String prefix, UuidStorageMode uuidMode, @Nullable SqlCodecRegistry codecs
    ) {
        String safePrefix = prefix == null ? "" : prefix;
        List<String> definitions = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        boolean generated = false;
        for (var column : columns()) {
            definitions.add(column.definition(dialect, uuidMode, codecs));
            if (column.key()) {
                keys.add(column.name());
            }
            generated |= column.generated();
        }
        if (!generated) {
            definitions.add("PRIMARY KEY (" + String.join(", ", keys) + ")");
        }
        for (var key : uniqueKeys()) {
            definitions.add("UNIQUE (" + String.join(", ", key) + ")");
        }
        for (var foreign : foreignKeys()) {
            definitions.add("FOREIGN KEY (" + foreign.column() + ") REFERENCES " + safePrefix + foreign.table()
                    + " (" + foreign.targetColumn() + ") ON DELETE " + foreign.onDelete()
                    + " ON UPDATE " + foreign.onUpdate());
        }
        String suffix = switch (dialect) {
            case SQLITE -> withoutRowId() ? " WITHOUT ROWID" : "";
            case MYSQL, MARIADB -> " DEFAULT CHARACTER SET " + identifier(charset());
            case POSTGRESQL -> "";
        };
        return "CREATE TABLE IF NOT EXISTS " + safePrefix + identifier(name()) + " ("
                + String.join(", ", definitions) + ")" + suffix;
    }

    default List<String> renderCreateIndexes(SqlDialect dialect, String prefix) {
        if (indexes().isEmpty()) {
            return List.of();
        }
        String table = (prefix == null ? "" : prefix) + identifier(name());
        String conditional = dialect == SqlDialect.MYSQL ? "" : "IF NOT EXISTS ";
        List<String> out = new ArrayList<>(indexes().size());
        for (IndexDef index : indexes()) {
            out.add("CREATE " + (index.unique() ? "UNIQUE " : "") + "INDEX " + conditional
                    + "idx_" + table + "_" + index.name() + " ON " + table + " ("
                    + String.join(", ", index.columns()) + ")");
        }
        return List.copyOf(out);
    }

    record IndexDef(String name, boolean unique, List<String> columns) {}
    record ForeignKeyDef(String column, String table, String targetColumn, String onDelete, String onUpdate) {}
}
