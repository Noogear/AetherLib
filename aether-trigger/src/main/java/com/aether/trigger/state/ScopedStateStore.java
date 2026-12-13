package com.aether.trigger.state;

import com.aether.database.AetherDatabase;
import com.aether.database.TableRepo;
import com.aether.database.WriteBehindSqlStore;
import com.aether.text.placeholder.registry.CachePolicy;
import com.aether.text.placeholder.registry.CompiledExpansion;
import com.aether.trigger.scope.ScopeRegistry;
import com.aether.trigger.scope.ScopeType;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public final class ScopedStateStore implements AutoCloseable {
    public static final String SERVER_SCOPE_KEY = ScopeRegistry.SERVER_SCOPE_KEY;

    public enum Kind { FLAG, NUMBER, STRING }

    private static final String DELETE_SCOPE_SQL = """
            DELETE FROM {{aether_state_kv}} WHERE scope_type=:type AND scope_id=:id
            """;

    public static Object parseScopeKey(ScopeType type, String raw) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(raw, "raw");
        return switch (type) {
            case PLAYER -> UUID.fromString(raw);
            case SERVER -> {
                if (!SERVER_SCOPE_KEY.equals(raw)) {
                    throw new IllegalArgumentException("Server scope key must be global");
                }
                yield SERVER_SCOPE_KEY;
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

    public static Object normalizeScopeKey(ScopeType type, Object scopeKey) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(scopeKey, "scopeKey");
        return switch (type) {
            case PLAYER -> {
                if (scopeKey instanceof UUID uuid) yield uuid;
                if (scopeKey instanceof String s) yield UUID.fromString(s);
                throw new IllegalArgumentException("Player scope key must be a UUID");
            }
            case SERVER -> {
                if (SERVER_SCOPE_KEY.equals(scopeKey)) yield SERVER_SCOPE_KEY;
                throw new IllegalArgumentException("Server scope key must be global");
            }
            case ISLAND, TEAM -> {
                if (scopeKey instanceof UUID uuid) yield uuid;
                if (scopeKey instanceof String s) yield parseScopeKey(type, s);
                throw new IllegalArgumentException("Scope key must be a UUID or String");
            }
        };
    }

    public static String formatScopeKey(Object scopeKey) {
        return Objects.requireNonNull(scopeKey, "scopeKey").toString();
    }

    private static @Nullable UUID tryParseCanonicalUuid(String raw) {
        if (raw.length() != 36
                || raw.charAt(8) != '-' || raw.charAt(13) != '-'
                || raw.charAt(18) != '-' || raw.charAt(23) != '-') {
            return null;
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    static String normalizeKey(String key) {
        Objects.requireNonNull(key, "key");
        int len = key.length();
        if (len == 0 || len > 96) {
            throw new IllegalArgumentException("Invalid scoped state key");
        }
        boolean hasUpper = false;
        for (int i = 0; i < len; i++) {
            char c = key.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '.' || c == ':' || c == '/' || c == '-') {
                continue;
            }
            if (c >= 'A' && c <= 'Z') {
                hasUpper = true;
                continue;
            }
            throw new IllegalArgumentException("Invalid scoped state key");
        }
        return hasUpper ? key.toLowerCase(Locale.ROOT) : key;
    }

    private static boolean isValidKey(String key) {
        int len = key.length();
        if (len == 0 || len > 96) return false;
        for (int i = 0; i < len; i++) {
            char c = key.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '.' || c == ':' || c == '/' || c == '-')) {
                return false;
            }
        }
        return true;
    }

    public record Address(ScopeType type, Object scopeKey, String key) {
        public Address {
            scopeKey = normalizeScopeKey(type, scopeKey);
            key = normalizeKey(key);
        }
    }

    public record Value(Kind kind, double number, @Nullable String text, long expiresAt, long updatedAt) {
        public String display() {
            return switch (kind) {
                case FLAG -> number != 0 ? "true" : "false";
                case NUMBER -> Double.toString(number);
                case STRING -> text;
            };
        }

        private boolean expired(long now) {
            return expiresAt != 0 && now >= expiresAt;
        }
    }

    private record ScopeKey(ScopeType type, Object scopeKey) {}

    private record PendingMutation(Address address, @Nullable Value value, long seq) {}

    private final AetherDatabase database;
    private final TableRepo<StateKvRow, StateKvRowTable.Key> repo;
    private final Clock clock;
    private final ConcurrentHashMap<Address, Value> entries = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Address, Value> expiring = new ConcurrentHashMap<>();
    private final Set<ScopeKey> loadedScopes = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<ScopeKey, AtomicLong> scopeEpochs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ScopeKey, Long> pendingEvictions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ScopeKey, Long> pendingScopeDeletes = new ConcurrentHashMap<>();
    private final AtomicLong mutationSeq = new AtomicLong();
    private final Object loadLock = new Object();
    private final Object writeLock = new Object();
    private final Object flushLock = new Object();
    private final WriteBehindSqlStore<Address, PendingMutation> writeStore;
    private volatile Map<ScopeKey, Long> activeFlushScopeDeletes = Map.of();
    private volatile boolean closed;

    public ScopedStateStore(AetherDatabase database, Clock clock) throws SQLException {
        this.database = database;
        this.clock = clock;
        StateTables.migrate(database);
        this.repo = database.repo(StateKvRowTable.INSTANCE);
        this.writeStore = new WriteBehindSqlStore<>(
                16_384,
                addr -> CompletableFuture.completedFuture(null),
                this::persistMutationBatch
        );
    }

    private CompletableFuture<Void> persistMutationBatch(Collection<PendingMutation> batch) {
        try {
            persistBatchSync(batch, activeFlushScopeDeletes);
            return CompletableFuture.completedFuture(null);
        } catch (SQLException ex) {
            return CompletableFuture.failedFuture(ex);
        }
    }

    private void persistBatchSync(Collection<PendingMutation> batch, Map<ScopeKey, Long> scopeDeletes) throws SQLException {
        List<StateKvRow> upserts = new ArrayList<>(batch.size());
        List<StateKvRowTable.Key> deletes = new ArrayList<>();
        for (PendingMutation mut : batch) {
            Address addr = mut.address();
            Long delSeq = scopeDeletes.get(new ScopeKey(addr.type(), addr.scopeKey()));
            if (delSeq != null && mut.seq() <= delSeq) {
                continue;
            }
            String typeName = addr.type().name();
            String scopeId = formatScopeKey(addr.scopeKey());
            Value val = mut.value();
            if (val == null) {
                deletes.add(new StateKvRowTable.Key(typeName, scopeId, addr.key()));
            } else {
                upserts.add(new StateKvRow(typeName, scopeId, addr.key(),
                        val.kind().name(), val.number(), val.text(), val.expiresAt(), val.updatedAt()));
            }
        }
        long now = clock.millis();
        database.transaction(session -> {
            for (ScopeKey del : scopeDeletes.keySet()) {
                session.exec(DELETE_SCOPE_SQL)
                        .bind("type", del.type().name())
                        .bind("id", formatScopeKey(del.scopeKey()))
                        .execute();
            }
            var bound = session.repo(StateKvRowTable.INSTANCE);
            if (!upserts.isEmpty()) {
                bound.upsertBatch(upserts);
            }
            if (!deletes.isEmpty()) {
                bound.deleteBatchByIds(deletes);
            }
            session.exec("DELETE FROM {{aether_state_kv}} WHERE expires_at>0 AND expires_at<=:now")
                    .bind("now", now).execute();
            return null;
        });
    }

    private void touch(ScopeKey scope) {
        AtomicLong epoch = scopeEpochs.get(scope);
        if (epoch == null) {
            epoch = scopeEpochs.computeIfAbsent(scope, _ -> new AtomicLong());
        }
        epoch.incrementAndGet();
        if (!pendingEvictions.isEmpty()) {
            pendingEvictions.remove(scope);
        }
    }

    private void ensureLoaded(ScopeKey scope) {
        touch(scope);
        if (loadedScopes.contains(scope)) return;
        loadLocked(scope);
    }

    private void loadLocked(ScopeKey scope) {
        synchronized (loadLock) {
            touch(scope);
            if (loadedScopes.contains(scope)) return;
            String serializedId = formatScopeKey(scope.scopeKey());
            Object canonicalKey = scope.scopeKey();
            try {
                List<StateKvRow> rows = database.read(session -> session.sql("""
                                SELECT scope_type, scope_id, state_key, value_type, num_val, str_val, expires_at, updated_at
                                FROM {{aether_state_kv}}
                                WHERE scope_type=:type AND scope_id=:id AND (expires_at=0 OR expires_at>:now)
                                """)
                        .bind("type", scope.type().name())
                        .bind("id", serializedId)
                        .bind("now", clock.millis())
                        .list(StateKvRowTable.INSTANCE));
                for (StateKvRow row : rows) {
                    var address = new Address(scope.type(), canonicalKey, row.stateKey());
                    var loaded = new Value(Kind.valueOf(row.valueType()), row.numVal(),
                            row.strVal(), row.expiresAt(), row.updatedAt());
                    if (entries.putIfAbsent(address, loaded) == null && loaded.expiresAt() != 0) {
                        expiring.put(address, loaded);
                    }
                }
            } catch (SQLException error) {
                throw new IllegalStateException("Failed to load scoped state for " + scope, error);
            }
            loadedScopes.add(scope);
        }
    }

    public void evictScope(ScopeType type, Object scopeKey) {
        var scope = new ScopeKey(type, normalizeScopeKey(type, scopeKey));
        synchronized (loadLock) {
            if (!loadedScopes.contains(scope)) return;
            long epoch = scopeEpochs.computeIfAbsent(scope, _ -> new AtomicLong()).get();
            pendingEvictions.put(scope, epoch);
        }
    }

    public boolean isScopeLoaded(ScopeType type, Object scopeKey) {
        return loadedScopes.contains(new ScopeKey(type, normalizeScopeKey(type, scopeKey)));
    }

    public @Nullable Value get(Address address) {
        var scope = new ScopeKey(address.type(), address.scopeKey());
        ensureLoaded(scope);
        Value value = entries.get(address);
        if (value == null && !loadedScopes.contains(scope)) {
            synchronized (loadLock) {
                if (!loadedScopes.contains(scope)) {
                    loadLocked(scope);
                } else {
                    touch(scope);
                }
                value = entries.get(address);
            }
        }
        if (value != null && value.expired(clock.millis())) {
            entries.remove(address, value);
            expiring.remove(address, value);
            return null;
        }
        return value;
    }

    public double getNumber(Address address) {
        Value value = get(address);
        return value != null && value.kind() == Kind.NUMBER ? value.number() : Double.NaN;
    }

    public @Nullable Boolean getFlag(Address address) {
        Value value = get(address);
        return value != null && value.kind() == Kind.FLAG ? (value.number() != 0 ? Boolean.TRUE : Boolean.FALSE) : null;
    }

    public Value set(Address address, Kind kind, String text, long ttlMillis) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(text, "text");
        double number = switch (kind) {
            case FLAG -> {
                if (text.equalsIgnoreCase("true")) yield 1;
                if (text.equalsIgnoreCase("false")) yield 0;
                throw new IllegalArgumentException("A flag must be true or false");
            }
            case NUMBER -> Double.parseDouble(text);
            case STRING -> 0;
        };
        return put(address, kind, number, kind == Kind.STRING ? text : null, ttlMillis);
    }

    public Value add(Address address, double delta, long ttlMillis) {
        synchronized (writeLock) {
            Value current = get(address);
            if (current != null && current.kind() != Kind.NUMBER) {
                throw new IllegalArgumentException("Stored value is not numeric");
            }
            return putLocked(address, Kind.NUMBER, (current == null ? 0 : current.number()) + delta, null, ttlMillis);
        }
    }

    private Value put(Address address, Kind kind, double number, @Nullable String text, long ttlMillis) {
        synchronized (writeLock) {
            return putLocked(address, kind, number, text, ttlMillis);
        }
    }

    private Value putLocked(Address address, Kind kind, double number, @Nullable String text, long ttlMillis) {
        ensureOpen();
        Objects.requireNonNull(address, "address");
        ensureLoaded(new ScopeKey(address.type(), address.scopeKey()));
        if (ttlMillis < 0 || !Double.isFinite(number) || text != null && text.length() > 4096) {
            throw new IllegalArgumentException("Invalid scoped state value or TTL");
        }
        long now = clock.millis();
        var value = new Value(kind, number, text, ttlMillis == 0 ? 0 : Math.addExact(now, ttlMillis), now);
        long seq = mutationSeq.incrementAndGet();
        cache(address, value);
        writeStore.putDirty(address, new PendingMutation(address, value, seq));
        return value;
    }

    private void cache(Address address, Value value) {
        entries.put(address, value);
        if (value.expiresAt() == 0) expiring.remove(address);
        else expiring.put(address, value);
    }

    public void clear(Address address) {
        synchronized (writeLock) {
            ensureOpen();
            Objects.requireNonNull(address, "address");
            ensureLoaded(new ScopeKey(address.type(), address.scopeKey()));
            long seq = mutationSeq.incrementAndGet();
            entries.remove(address);
            expiring.remove(address);
            writeStore.putDirty(address, new PendingMutation(address, null, seq));
        }
    }

    public boolean clearIfKind(Address address, Kind expectedKind) {
        synchronized (writeLock) {
            Value current = get(address);
            if (current == null || current.kind() != expectedKind) return false;
            clear(address);
            return true;
        }
    }

    public boolean clearUnlessKind(Address address, Kind excludedKind) {
        synchronized (writeLock) {
            Value current = get(address);
            if (current == null || current.kind() == excludedKind) return false;
            clear(address);
            return true;
        }
    }

    public long clearScopeInMemory(ScopeType type, Object scopeKey) {
        var scope = new ScopeKey(type, normalizeScopeKey(type, scopeKey));
        synchronized (writeLock) {
            ensureOpen();
            long seq = mutationSeq.incrementAndGet();
            pendingScopeDeletes.put(scope, seq);
            removeMemoryEntries(scope);
            pendingEvictions.remove(scope);
            touch(scope);
            loadedScopes.add(scope);
            return seq;
        }
    }

    public void deleteScopeFromStorage(ScopeType type, Object scopeKey, long deleteSeq) throws SQLException {
        var scope = new ScopeKey(type, normalizeScopeKey(type, scopeKey));
        synchronized (flushLock) {
            Long recorded = pendingScopeDeletes.get(scope);
            if (recorded == null || recorded > deleteSeq) {
                return;
            }
            Map<ScopeKey, Long> singleDelete = Map.of(scope, deleteSeq);
            if (writeStore.hasDirty()) {
                activeFlushScopeDeletes = singleDelete;
                try {
                    unwrapFlush(writeStore.flushDirtyAsync());
                } finally {
                    activeFlushScopeDeletes = Map.of();
                }
            } else {
                database.transaction(session -> session.exec(DELETE_SCOPE_SQL)
                        .bind("type", scope.type().name())
                        .bind("id", formatScopeKey(scope.scopeKey()))
                        .execute());
            }
            pendingScopeDeletes.remove(scope, deleteSeq);
            synchronized (loadLock) {
                if (!pendingScopeDeletes.containsKey(scope) && !hasAnyEntry(scope)) {
                    loadedScopes.remove(scope);
                    scopeEpochs.remove(scope);
                }
            }
        }
    }

    public void deleteScope(ScopeType type, Object scopeKey) throws SQLException {
        long seq = clearScopeInMemory(type, scopeKey);
        deleteScopeFromStorage(type, scopeKey, seq);
    }

    private void removeMemoryEntries(ScopeKey scope) {
        for (Address address : entries.keySet()) {
            if (address.type() == scope.type() && address.scopeKey().equals(scope.scopeKey())) {
                entries.remove(address);
                expiring.remove(address);
            }
        }
    }

    private boolean hasAnyEntry(ScopeKey scope) {
        for (Address address : entries.keySet()) {
            if (address.type() == scope.type() && address.scopeKey().equals(scope.scopeKey())) {
                return true;
            }
        }
        return false;
    }

    public CompiledExpansion.Module bindPlaceholders(CompiledExpansion expansion) {
        return bindPlaceholders(expansion, null);
    }

    public CompiledExpansion.Module bindPlaceholders(CompiledExpansion expansion, @Nullable ScopeRegistry scopes) {
        return expansion.module("", "aether-trigger")
                .pattern("state_{key}", CachePolicy.none(), (context, args) -> {
                    var value = placeholder(context.player(), args.stringAt(0), scopes);
                    return value == null ? "" : value.display();
                })
                .register();
    }

    private @Nullable Value placeholder(@Nullable org.bukkit.OfflinePlayer player, @Nullable String rawKey,
                                        @Nullable ScopeRegistry scopes) {
        if (rawKey == null) return null;
        String key = rawKey.toLowerCase(Locale.ROOT);
        int separator = key.indexOf(':');
        if (separator > 0) {
            String prefix = key.substring(0, separator);
            String name = key.substring(separator + 1);
            ScopeType explicit = switch (prefix) {
                case "server" -> ScopeType.SERVER;
                case "player" -> ScopeType.PLAYER;
                case "island" -> ScopeType.ISLAND;
                case "team" -> ScopeType.TEAM;
                default -> null;
            };
            if (explicit != null) {
                if (!isValidKey(name)) return null;
                Object scopeKey = switch (explicit) {
                    case SERVER -> SERVER_SCOPE_KEY;
                    case PLAYER -> player == null ? null : player.getUniqueId();
                    case ISLAND, TEAM -> scopes == null || player == null
                            ? null : scopes.resolveScopeKey(explicit, player.getUniqueId());
                };
                return scopeKey == null ? null : get(new Address(explicit, scopeKey, name));
            }
        }
        if (!isValidKey(key)) return null;
        Value value = player == null ? null : get(new Address(ScopeType.PLAYER, player.getUniqueId(), key));
        return value != null ? value : get(new Address(ScopeType.SERVER, SERVER_SCOPE_KEY, key));
    }

    public void flush() throws SQLException {
        synchronized (flushLock) {
            var scopeDeletes = Map.copyOf(pendingScopeDeletes);
            var evictions = Map.copyOf(pendingEvictions);
            long now = clock.millis();
            expiring.forEach((address, value) -> {
                if (value.expired(now)) {
                    entries.remove(address, value);
                    expiring.remove(address, value);
                }
            });
            if (writeStore.hasDirty()) {
                activeFlushScopeDeletes = scopeDeletes;
                try {
                    unwrapFlush(writeStore.flushDirtyAsync());
                } finally {
                    activeFlushScopeDeletes = Map.of();
                }
            } else {
                persistBatchSync(List.of(), scopeDeletes);
            }
            for (var del : scopeDeletes.entrySet()) {
                pendingScopeDeletes.remove(del.getKey(), del.getValue());
                synchronized (loadLock) {
                    if (!pendingScopeDeletes.containsKey(del.getKey()) && !hasAnyEntry(del.getKey())) {
                        loadedScopes.remove(del.getKey());
                        scopeEpochs.remove(del.getKey());
                    }
                }
            }
            if (!evictions.isEmpty()) {
                synchronized (loadLock) {
                    for (var entry : evictions.entrySet()) {
                        var scope = entry.getKey();
                        if (!loadedScopes.contains(scope)) {
                            pendingEvictions.remove(scope, entry.getValue());
                            continue;
                        }
                        var epoch = scopeEpochs.get(scope);
                        if (epoch != null && epoch.get() == entry.getValue()
                                && pendingEvictions.remove(scope, entry.getValue())) {
                            loadedScopes.remove(scope);
                            removeMemoryEntries(scope);
                        }
                    }
                }
            }
        }
    }

    private static void unwrapFlush(CompletableFuture<Integer> future) throws SQLException {
        try {
            future.join();
        } catch (CompletionException ex) {
            Throwable cause = ex.getCause();
            while (cause instanceof CompletionException nested && nested.getCause() != null) {
                cause = nested.getCause();
            }
            if (cause instanceof SQLException sql) throw sql;
            if (cause instanceof RuntimeException runtime) throw runtime;
            throw new SQLException("Scoped state flush failed", cause);
        }
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("Scoped state store is closed");
    }

    @Override
    public void close() throws SQLException {
        synchronized (writeLock) {
            closed = true;
        }
        flush();
    }
}
