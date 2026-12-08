package com.aether.database;

import java.sql.SQLException;

public final class NamedSqlUpdate extends NamedSql<NamedSqlUpdate> {
    NamedSqlUpdate(SqlSession session, String template) { super(session, template); }
    @Override NamedSqlUpdate self() { return this; }

    public int execute() throws SQLException {
        var rendered = render();
        int rows;
        try (var lease = session.prepare(rendered.sql())) {
            rendered.bind(lease.statement(), session.codecs());
            rows = lease.statement().executeUpdate();
        }
        if (SqlSession.isDdl(rendered.sql())) {
            session.schemaChanged();
        }
        return rows;
    }
}
