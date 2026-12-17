package com.aether.registry;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe, open-closed type registry supporting primary keys, multiple aliases,
 * priority-based overrides, owner-scoped bulk unregistration, and deterministic
 * {@link RegistrationHandle} cleanup.
 */
public class TypeRegistry<T> {

    public static final int DEFAULT_PRIORITY = 0;

    public record Entry<T>(
            String primaryKey,
            List<String> aliases,
            T value,
            String owner,
            int priority,
            long sequence
    ) {
        public Entry {
            primaryKey = normalizeKey(primaryKey);
            aliases = aliases == null ? List.of() : List.copyOf(aliases);
            value = Objects.requireNonNull(value, "value");
            owner = normalizeOwner(owner);
        }

        public List<String> allKeys() {
            if (aliases.isEmpty()) return List.of(primaryKey);
            List<String> out = new ArrayList<>(1 + aliases.size());
            out.add(primaryKey);
            out.addAll(aliases);
            return List.copyOf(out);
        }
    }

    private static final Comparator<Entry<?>> ENTRY_ORDER = Comparator
            .<Entry<?>>comparingInt(Entry::priority).reversed()
            .thenComparing(Comparator.comparingLong((Entry<?> e) -> e.sequence()).reversed());

    private final ConcurrentHashMap<String, List<Entry<T>>> byKey = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<Entry<T>>> byPrimary = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();

    public RegistrationHandle register(String primaryKey, T value) {
        return register(primaryKey, value, "aether", DEFAULT_PRIORITY, List.of());
    }

    public RegistrationHandle register(String primaryKey, T value, String... aliases) {
        return register(primaryKey, value, "aether", DEFAULT_PRIORITY, aliases == null ? List.of() : List.of(aliases));
    }

    public RegistrationHandle register(String primaryKey, T value, String owner, String... aliases) {
        return register(primaryKey, value, owner, DEFAULT_PRIORITY, aliases == null ? List.of() : List.of(aliases));
    }

    public RegistrationHandle register(
            String primaryKey,
            T value,
            String owner,
            int priority,
            Collection<String> aliases
    ) {
        String normPrimary = normalizeKey(primaryKey);
        Set<String> normAliases = new LinkedHashSet<>();
        if (aliases != null) {
            for (String alias : aliases) {
                if (alias != null && !alias.isBlank()) {
                    String norm = normalizeKey(alias);
                    if (!norm.equals(normPrimary)) {
                        normAliases.add(norm);
                    }
                }
            }
        }
        Entry<T> entry = new Entry<>(normPrimary, List.copyOf(normAliases), value, owner, priority, sequence.incrementAndGet());
        insertInto(byPrimary, normPrimary, entry);
        insertInto(byKey, normPrimary, entry);
        for (String alias : normAliases) {
            insertInto(byKey, alias, entry);
        }
        AtomicBoolean closed = new AtomicBoolean();
        return () -> {
            if (closed.compareAndSet(false, true)) {
                removeEntry(entry);
            }
        };
    }

    public Optional<T> find(@Nullable String key) {
        return findEntry(key).map(Entry::value);
    }

    public T get(String key) {
        return find(key).orElseThrow(() -> new NoSuchElementException("No registered type for key: " + key));
    }

    public Optional<Entry<T>> findEntry(@Nullable String key) {
        if (key == null || key.isBlank()) return Optional.empty();
        List<Entry<T>> bucket = byKey.get(normalizeKey(key));
        return (bucket == null || bucket.isEmpty()) ? Optional.empty() : Optional.of(bucket.getFirst());
    }

    public boolean contains(@Nullable String key) {
        if (key == null || key.isBlank()) return false;
        List<Entry<T>> bucket = byKey.get(normalizeKey(key));
        return bucket != null && !bucket.isEmpty();
    }

    public Set<String> primaryKeys() {
        List<String> sorted = new ArrayList<>(byPrimary.keySet());
        sorted.sort(String.CASE_INSENSITIVE_ORDER);
        return Set.copyOf(new LinkedHashSet<>(sorted));
    }

    public List<Entry<T>> entries() {
        List<Entry<T>> out = new ArrayList<>(byPrimary.size());
        for (List<Entry<T>> bucket : byPrimary.values()) {
            if (!bucket.isEmpty()) {
                out.add(bucket.getFirst());
            }
        }
        out.sort(Comparator.comparing(Entry::primaryKey));
        return List.copyOf(out);
    }

    public Collection<T> values() {
        List<Entry<T>> active = entries();
        List<T> out = new ArrayList<>(active.size());
        for (Entry<T> entry : active) {
            out.add(entry.value());
        }
        return List.copyOf(out);
    }

    public Map<String, T> asMap() {
        Map<String, T> out = new LinkedHashMap<>();
        for (Entry<T> entry : entries()) {
            out.put(entry.primaryKey(), entry.value());
        }
        return Map.copyOf(out);
    }

    public int size() {
        return byPrimary.size();
    }

    public boolean isEmpty() {
        return byPrimary.isEmpty();
    }

    /** Unregisters all entries belonging to {@code owner} and returns the count removed. */
    public int unregisterOwner(@Nullable String owner) {
        if (owner == null || owner.isBlank()) return 0;
        String target = normalizeOwner(owner);
        List<Entry<T>> toRemove = new ArrayList<>();
        for (List<Entry<T>> bucket : byPrimary.values()) {
            for (Entry<T> entry : bucket) {
                if (target.equals(entry.owner())) {
                    toRemove.add(entry);
                }
            }
        }
        for (Entry<T> entry : toRemove) {
            removeEntry(entry);
        }
        return toRemove.size();
    }

    /** Collects {@link SchemaDescriptor} maps for all active values implementing {@link SchemaDescriptor.Described}. */
    public List<Map<String, Object>> describeAll() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Entry<T> entry : entries()) {
            if (entry.value() instanceof SchemaDescriptor.Described described) {
                SchemaDescriptor schema = described.schema();
                if (schema != null) {
                    out.add(schema.toMap());
                }
            }
        }
        return List.copyOf(out);
    }

    public void clear() {
        byKey.clear();
        byPrimary.clear();
    }

    private void insertInto(ConcurrentHashMap<String, List<Entry<T>>> map, String key, Entry<T> entry) {
        map.compute(key, (_, existing) -> {
            List<Entry<T>> next = existing == null ? new ArrayList<>(2) : new ArrayList<>(existing.size() + 1);
            if (existing != null) next.addAll(existing);
            next.add(entry);
            next.sort(ENTRY_ORDER);
            return List.copyOf(next);
        });
    }

    private void removeEntry(Entry<T> target) {
        removeFrom(byPrimary, target.primaryKey(), target.sequence());
        removeFrom(byKey, target.primaryKey(), target.sequence());
        for (String alias : target.aliases()) {
            removeFrom(byKey, alias, target.sequence());
        }
    }

    private void removeFrom(ConcurrentHashMap<String, List<Entry<T>>> map, String key, long seq) {
        map.computeIfPresent(key, (_, existing) -> {
            List<Entry<T>> next = new ArrayList<>(existing.size());
            for (Entry<T> e : existing) {
                if (e.sequence() != seq) {
                    next.add(e);
                }
            }
            return next.isEmpty() ? null : List.copyOf(next);
        });
    }

    public static String normalizeKey(String key) {
        Objects.requireNonNull(key, "key");
        String trimmed = key.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Registry key must not be blank");
        }
        return trimmed;
    }

    private static String normalizeOwner(@Nullable String owner) {
        return (owner == null || owner.isBlank()) ? "aether" : owner.trim().toLowerCase(Locale.ROOT);
    }
}
