package com.aether.trigger.state;

import com.aether.database.AetherDatabase;
import com.aether.database.SchemaMigration;
import com.aether.database.SchemaMigrator;
import com.aether.trigger.scope.ScopeType;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * SQL persistence layer and key/scope normalization helpers extracted from {@link ScopedStateStore}.
 */
final class ScopedStateSqlRepo {

    private static final String DELETE_SCOPE_SQL = """
            DELETE FROM {{aether_state_kv}} WHERE scope_type=:type AND scope_id=:id
            """;

    private static final String SELECT_SCOPE_SQL = """
            SELECT scope_type, scope_id, state_key, value_type, num_val, str_val, expires_at, updated_at
            FROM {{aether_state_kv}}
            WHERE scope_type=:type AND scope_id=:id AND (expires_at=0 OR expires_at>:now)
            """;

    private final AetherDatabase database;

    ScopedStateSqlRepo(AetherDatabase database) throws SQLException {
        this.database = Objects.requireNonNull(database, "database");
        SchemaMigrator.migrate(database, "trigger", List.of(
                SchemaMigration.of(1, tx -> tx.ensureTables(StateKvRowTable.INSTANCE))
        ));
    }

    List<StateKvRow> loadScope(ScopeType type, Object scopeKey, long nowMillis) throws SQLException {
        return database.read(session -> session.sql(SELECT_SCOPE_SQL)
                .bind("type", type.name())
                .bind("id", formatScopeKey(scopeKey))
                .bind("now", nowMillis)
                .list(StateKvRowTable.INSTANCE));
    }

    void deleteScope(ScopeType type, Object scopeKey) throws SQLException {
        database.transaction(session -> session.exec(DELETE_SCOPE_SQL)
                .bind("type", type.name())
                .bind("id", formatScopeKey(scopeKey))
                .execute());
    }

    void persistBatch(
            Collection<ScopedStateStore.PendingMutation> batch,
            Map<ScopedStateStore.ScopeKey, Long> scopeDeletes,
            long nowMillis
    ) throws SQLException {
        List<StateKvRow> upserts = new ArrayList<>(batch.size());
        List<StateKvRowTable.Key> deletes = new ArrayList<>();
        for (var mut : batch) {
            var addr = mut.address();
            Long delSeq = scopeDeletes.get(new ScopedStateStore.ScopeKey(addr.type(), addr.scopeKey()));
            if (delSeq != null && mut.seq() <= delSeq) continue;
            String typeName = addr.type().name();
            String scopeId = formatScopeKey(addr.scopeKey());
            var val = mut.value();
            if (val == null) {
                deletes.add(new StateKvRowTable.Key(typeName, scopeId, addr.key()));
            } else {
                upserts.add(new StateKvRow(typeName, scopeId, addr.key(),
                        val.kind().name(), val.number(), val.text(), val.expiresAt(), val.updatedAt()));
            }
        }
        database.transaction(session -> {
            for (var del : scopeDeletes.keySet()) {
                session.exec(DELETE_SCOPE_SQL)
                        .bind("type", del.type().name())
                        .bind("id", formatScopeKey(del.scopeKey()))
                        .execute();
            }
            var bound = session.repo(StateKvRowTable.INSTANCE);
            if (!upserts.isEmpty()) bound.upsertBatch(upserts);
            if (!deletes.isEmpty()) bound.deleteBatchByIds(deletes);
            session.exec("DELETE FROM {{aether_state_kv}} WHERE expires_at>0 AND expires_at<=:now")
                    .bind("now", nowMillis).execute();
            return null;
        });
    }

    static Object parseScopeKey(ScopeType type, String raw) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(raw, "raw");
        return switch (type) {
            case PLAYER -> UUID.fromString(raw);
            case SERVER -> {
                if (!ScopedStateStore.SERVER_SCOPE_KEY.equals(raw)) {
                    throw new IllegalArgumentException("Server scope key must be global");
                }
                yield ScopedStateStore.SERVER_SCOPE_KEY;
            }
            case ISLAND, TEAM -> {
                if (raw.isBlank() || raw.length() > 64) {
                    throw new IllegalArgumentException("Invalid scoped state scope key");
                }
                UUID parsed = tryParseCanonicalUuid(raw);
                yield parsed != null ? parsed : raw;
            }
        };
    }

    static Object normalizeScopeKey(ScopeType type, Object scopeKey) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(scopeKey, "scopeKey");
        return switch (type) {
            case PLAYER -> {
                if (scopeKey instanceof UUID uuid) yield uuid;
                if (scopeKey instanceof String s) yield UUID.fromString(s);
                throw new IllegalArgumentException("Player scope key must be a UUID");
            }
            case SERVER -> {
                if (ScopedStateStore.SERVER_SCOPE_KEY.equals(scopeKey)) yield ScopedStateStore.SERVER_SCOPE_KEY;
                throw new IllegalArgumentException("Server scope key must be global");
            }
            case ISLAND, TEAM -> {
                if (scopeKey instanceof UUID uuid) yield uuid;
                if (scopeKey instanceof String s) yield parseScopeKey(type, s);
                throw new IllegalArgumentException("Scope key must be a UUID or String");
            }
        };
    }

    static String formatScopeKey(Object scopeKey) {
        return Objects.requireNonNull(scopeKey, "scopeKey").toString();
    }

    static String normalizeKey(String key) {
        Objects.requireNonNull(key, "key");
        int len = key.length();
        if (len == 0 || len > 96) throw new IllegalArgumentException("Invalid scoped state key");
        boolean hasUpper = false;
        for (int i = 0; i < len; i++) {
            char c = key.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '.' || c == ':' || c == '/' || c == '-') continue;
            if (c >= 'A' && c <= 'Z') { hasUpper = true; continue; }
            throw new IllegalArgumentException("Invalid scoped state key");
        }
        return hasUpper ? key.toLowerCase(Locale.ROOT) : key;
    }

    static boolean isValidKey(String key) {
        int len = key.length();
        if (len == 0 || len > 96) return false;
        for (int i = 0; i < len; i++) {
            char c = key.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '.' || c == ':' || c == '/' || c == '-')) return false;
        }
        return true;
    }

    private static @Nullable UUID tryParseCanonicalUuid(String raw) {
        if (raw.length() != 36 || raw.charAt(8) != '-' || raw.charAt(13) != '-'
                || raw.charAt(18) != '-' || raw.charAt(23) != '-') return null;
        try { return UUID.fromString(raw); }
        catch (IllegalArgumentException invalid) { return null; }
    }
}
