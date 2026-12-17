package com.aether.trigger.state;

import com.aether.database.AetherDatabase;
import com.aether.database.WriteBehindSqlStore;
import com.aether.text.placeholder.registry.CachePolicy;
import com.aether.text.placeholder.registry.CompiledExpansion;
import com.aether.trigger.scope.ScopeRegistry;
import com.aether.trigger.scope.ScopeType;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.time.Clock;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public final class ScopedStateStore implements AutoCloseable {
    public static final String SERVER_SCOPE_KEY = ScopeRegistry.SERVER_SCOPE_KEY;

    public enum Kind { FLAG, NUMBER, STRING }

    public static Object parseScopeKey(ScopeType type, String raw) { return ScopedStateSqlRepo.parseScopeKey(type, raw); }
    public static Object normalizeScopeKey(ScopeType type, Object scopeKey) { return ScopedStateSqlRepo.normalizeScopeKey(type, scopeKey); }
    public static String formatScopeKey(Object scopeKey) { return ScopedStateSqlRepo.formatScopeKey(scopeKey); }
    static String normalizeKey(String key) { return ScopedStateSqlRepo.normalizeKey(key); }

    public record Address(ScopeType type, Object scopeKey, String key) {
        public Address {
            scopeKey = ScopedStateSqlRepo.normalizeScopeKey(type, scopeKey);
            key = ScopedStateSqlRepo.normalizeKey(key);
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

    record ScopeKey(ScopeType type, Object scopeKey) {}
    record PendingMutation(Address address, @Nullable Value value, long seq) {}

    private static final Map<String, ScopeType> EXPLICIT_SCOPES = Map.of(
            "server", ScopeType.SERVER, "player", ScopeType.PLAYER,
            "island", ScopeType.ISLAND, "team", ScopeType.TEAM);

    private final ScopedStateSqlRepo sqlRepo;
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
        this.sqlRepo = new ScopedStateSqlRepo(database);
        this.clock = clock;
        this.writeStore = new WriteBehindSqlStore<>(
                16_384,
                _ -> CompletableFuture.completedFuture(null),
                this::persistMutationBatch
        );
    }

    private CompletableFuture<Void> persistMutationBatch(Collection<PendingMutation> batch) {
        try {
            sqlRepo.persistBatch(batch, activeFlushScopeDeletes, clock.millis());
            return CompletableFuture.completedFuture(null);
        } catch (SQLException ex) {
            return CompletableFuture.failedFuture(ex);
        }
    }

    private void touch(ScopeKey scope) {
        AtomicLong epoch = scopeEpochs.get(scope);
        if (epoch == null) epoch = scopeEpochs.computeIfAbsent(scope, _ -> new AtomicLong());
        epoch.incrementAndGet();
        if (!pendingEvictions.isEmpty()) pendingEvictions.remove(scope);
    }

    private void ensureLoaded(ScopeKey scope) {
        touch(scope);
        if (!loadedScopes.contains(scope)) loadLocked(scope);
    }

    private void loadLocked(ScopeKey scope) {
        synchronized (loadLock) {
            touch(scope);
            if (loadedScopes.contains(scope)) return;
            try {
                for (StateKvRow row : sqlRepo.loadScope(scope.type(), scope.scopeKey(), clock.millis())) {
                    var address = new Address(scope.type(), scope.scopeKey(), row.stateKey());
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
                if (!loadedScopes.contains(scope)) loadLocked(scope);
                else touch(scope);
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
        synchronized (writeLock) {
            return putLocked(address, kind, number, kind == Kind.STRING ? text : null, ttlMillis);
        }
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

    private Value putLocked(Address address, Kind kind, double number, @Nullable String text, long ttlMillis) {
        ensureOpen();
        Objects.requireNonNull(address, "address");
        ensureLoaded(new ScopeKey(address.type(), address.scopeKey()));
        if (ttlMillis < 0 || !Double.isFinite(number) || (text != null && text.length() > 4096)) {
            throw new IllegalArgumentException("Invalid scoped state value or TTL");
        }
        long now = clock.millis();
        var value = new Value(kind, number, text, ttlMillis == 0 ? 0 : Math.addExact(now, ttlMillis), now);
        long seq = mutationSeq.incrementAndGet();
        entries.put(address, value);
        if (value.expiresAt() == 0) expiring.remove(address);
        else expiring.put(address, value);
        writeStore.putDirty(address, new PendingMutation(address, value, seq));
        return value;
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
            if (recorded == null || recorded > deleteSeq) return;
            if (writeStore.hasDirty()) {
                activeFlushScopeDeletes = Map.of(scope, deleteSeq);
                try { unwrapFlush(writeStore.flushDirtyAsync()); }
                finally { activeFlushScopeDeletes = Map.of(); }
            } else {
                sqlRepo.deleteScope(scope.type(), scope.scopeKey());
            }
            pendingScopeDeletes.remove(scope, deleteSeq);
            cleanupEmptyScope(scope);
        }
    }

    public void deleteScope(ScopeType type, Object scopeKey) throws SQLException {
        long seq = clearScopeInMemory(type, scopeKey);
        deleteScopeFromStorage(type, scopeKey, seq);
    }

    private void cleanupEmptyScope(ScopeKey scope) {
        synchronized (loadLock) {
            if (!pendingScopeDeletes.containsKey(scope) && !hasAnyEntry(scope)) {
                loadedScopes.remove(scope);
                scopeEpochs.remove(scope);
            }
        }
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
            if (address.type() == scope.type() && address.scopeKey().equals(scope.scopeKey())) return true;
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
            ScopeType explicit = EXPLICIT_SCOPES.get(key.substring(0, separator));
            String name = key.substring(separator + 1);
            if (explicit != null) {
                if (!ScopedStateSqlRepo.isValidKey(name)) return null;
                Object scopeKey = switch (explicit) {
                    case SERVER -> SERVER_SCOPE_KEY;
                    case PLAYER -> player == null ? null : player.getUniqueId();
                    case ISLAND, TEAM -> scopes == null || player == null ? null : scopes.resolveScopeKey(explicit, player.getUniqueId());
                };
                return scopeKey == null ? null : get(new Address(explicit, scopeKey, name));
            }
        }
        if (!ScopedStateSqlRepo.isValidKey(key)) return null;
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
                try { unwrapFlush(writeStore.flushDirtyAsync()); }
                finally { activeFlushScopeDeletes = Map.of(); }
            } else {
                sqlRepo.persistBatch(List.of(), scopeDeletes, now);
            }
            for (var del : scopeDeletes.entrySet()) {
                pendingScopeDeletes.remove(del.getKey(), del.getValue());
                cleanupEmptyScope(del.getKey());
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
            while (cause instanceof CompletionException nested && nested.getCause() != null) cause = nested.getCause();
            if (cause instanceof SQLException sql) throw sql;
            if (cause instanceof RuntimeException runtime) throw runtime;
            throw new SQLException("Scoped state flush failed", cause);
        }
    }

    private void ensureOpen() { if (closed) throw new IllegalStateException("Scoped state store is closed"); }

    @Override
    public void close() throws SQLException {
        synchronized (writeLock) { closed = true; }
        flush();
    }
}
