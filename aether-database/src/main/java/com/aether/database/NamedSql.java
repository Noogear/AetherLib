package com.aether.database;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

abstract class NamedSql<Q extends NamedSql<Q>> {
    private static final Cache<String, List<Token>> TEMPLATES = Caffeine.newBuilder().maximumSize(512).build();

    final SqlSession session;
    private final List<Token> template;
    private final Map<String, SqlExpr.Binding> parameters = new HashMap<>();
    private final Map<String, TableMeta<?, ?>> tables = new HashMap<>();
    private final Map<String, RecordBinding> records = new HashMap<>();

    NamedSql(SqlSession session, String template) {
        this.session = session;
        this.template = TEMPLATES.get(template, NamedSql::parse);
    }

    abstract Q self();

    public Q table(String alias, TableMeta<?, ?> metadata) {
        tables.put(alias, metadata);
        return self();
    }

    public Q bind(String name, Object value) {
        parameters.put(name, (ps, offset, codecs) -> {
            codecs.writeValue(ps, offset + 1, value);
            return offset + 1;
        });
        return self();
    }

    public <R, T> Q bind(String name, Col<R, T> column, T value) {
        parameters.put(name, SqlExpr.binding(column, value));
        return self();
    }

    public <R extends Record> Q bindRecord(String name, R row, TableMeta<R, ?> table) {
        int count = (int) table.columns().stream().filter(c -> !c.generated()).count();
        records.put(name, new RecordBinding(count, (ps, offset, codecs) -> table.bindInsert(ps, offset, row, codecs)));
        return self();
    }

    Rendered render() {
        var sql = new StringBuilder();
        List<SqlExpr.Binding> bindings = new ArrayList<>();
        for (Token token : template) {
            switch (token.kind()) {
                case TEXT -> sql.append(token.value());
                case PARAMETER -> {
                    var bind = parameters.get(token.value());
                    if (bind == null) {
                        throw new IllegalArgumentException("Missing SQL parameter: " + token.value());
                    }
                    sql.append('?');
                    bindings.add(bind);
                }
                case TABLE -> {
                    String name = token.value();
                    if (name.equals("*")) {
                        if (tables.size() != 1) {
                            throw new IllegalArgumentException("{{*}} requires exactly one table mapping");
                        }
                        var table = tables.values().iterator().next();
                        sql.append(table.insertColumnsSql());
                    } else if (name.endsWith(".*") && !name.startsWith(":")) {
                        String alias = name.substring(0, name.length() - 2);
                        var table = tables.get(alias);
                        if (table == null) {
                            throw new IllegalArgumentException("Missing table alias for wildcard: " + alias);
                        }
                        sql.append(table.insertColumnsSql());
                    } else if (name.startsWith(":") && name.endsWith(".*")) {
                        var record = records.get(name.substring(1, name.length() - 2));
                        if (record == null) {
                            throw new IllegalArgumentException("Missing SQL record: " + name);
                        }
                        sql.append(String.join(", ", Collections.nCopies(record.columnCount(), "?")));
                        bindings.add(record.binding());
                    } else {
                        var table = tables.get(name);
                        sql.append(session.table(table == null ? name : table.name()));
                    }
                }
            }
        }
        return new Rendered(sql.toString(), bindings);
    }

    private static List<Token> parse(String sql) {
        List<Token> tokens = new ArrayList<>();
        int start = 0;
        int i = 0;
        while (i < sql.length()) {
            char c = sql.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                i++;
                while (i < sql.length()) {
                    if (sql.charAt(i++) == c) {
                        if (i == sql.length() || sql.charAt(i) != c) {
                            break;
                        }
                        i++;
                    }
                }
            } else if (sql.startsWith("::", i)) {
                i += 2;
            } else if (sql.startsWith("--", i) || sql.startsWith("/*", i)) {
                boolean block = sql.charAt(i) == '/';
                int end = sql.indexOf(block ? "*/" : "\n", i + 2);
                i = end < 0 ? sql.length() : end + (block ? 2 : 1);
            } else if (sql.startsWith("{{", i)) {
                int end = sql.indexOf("}}", i + 2);
                if (end < 0) {
                    throw new IllegalArgumentException("Unclosed SQL template token");
                }
                tokens.add(new Token(Kind.TEXT, sql.substring(start, i)));
                tokens.add(new Token(Kind.TABLE, sql.substring(i + 2, end)));
                i = start = end + 2;
            } else if (c == ':' && i + 1 < sql.length() && Character.isJavaIdentifierStart(sql.charAt(i + 1))) {
                int end = i + 2;
                while (end < sql.length() && Character.isJavaIdentifierPart(sql.charAt(end))) {
                    end++;
                }
                tokens.add(new Token(Kind.TEXT, sql.substring(start, i)));
                tokens.add(new Token(Kind.PARAMETER, sql.substring(i + 1, end)));
                i = start = end;
            } else {
                i++;
            }
        }
        tokens.add(new Token(Kind.TEXT, sql.substring(start)));
        return List.copyOf(tokens);
    }

    private record RecordBinding(int columnCount, SqlExpr.Binding binding) {}

    record Rendered(String sql, List<SqlExpr.Binding> bindings) {
        void bind(PreparedStatement ps, SqlCodecRegistry codecs) throws SQLException {
            int offset = 0;
            for (var binding : bindings) {
                offset = binding.bind(ps, offset, codecs);
            }
        }
    }

    private enum Kind { TEXT, TABLE, PARAMETER }
    private record Token(Kind kind, String value) {}
}
