package com.aether.database;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Lock-free coalescing write-behind batcher for high-churn state mutations (e.g. dirty chunks,
 * entity stats, container states). Multiple updates to the same key between flushes overwrite each
 * other so only the latest snapshot hits SQL.
 *
 * @param <K> key type
 * @param <V> value/snapshot type
 */
public final class WriteBehindBatcher<K, V> {

    private final ConcurrentHashMap<K, V> pending = new ConcurrentHashMap<>();

    public void markDirty(K key, V latestValue) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(latestValue, "latestValue");
        pending.put(key, latestValue);
    }

    public boolean remove(K key) {
        return pending.remove(key) != null;
    }

    public synchronized Map<K, V> drainAll() {
        if (pending.isEmpty()) {
            return Map.of();
        }
        Map<K, V> drained = new LinkedHashMap<>(pending.size());
        for (K key : pending.keySet()) {
            V value = pending.remove(key);
            if (value != null) {
                drained.put(key, value);
            }
        }
        return drained;
    }

    public void restoreMissing(Map<K, V> entries) {
        if (entries != null && !entries.isEmpty()) {
            entries.forEach(pending::putIfAbsent);
        }
    }

    public boolean isDirty() {
        return !pending.isEmpty();
    }

    public int pendingCount() {
        return pending.size();
    }

    /**
     * Atomically drains up to {@code maxBatchSize} pending entries (or all entries if &le; 0)
     * and passes them to the batch writer.
     */
    public synchronized int flush(int maxBatchSize, Consumer<Map<K, V>> batchWriter) {
        Objects.requireNonNull(batchWriter, "batchWriter");
        if (pending.isEmpty()) {
            return 0;
        }
        int limit = maxBatchSize > 0 ? maxBatchSize : Integer.MAX_VALUE;
        Map<K, V> drained = LinkedHashMap.newLinkedHashMap(Math.min(pending.size(), limit));
        for (K key : pending.keySet()) {
            if (drained.size() >= limit) {
                break;
            }
            V value = pending.remove(key);
            if (value != null) {
                drained.put(key, value);
            }
        }
        if (drained.isEmpty()) {
            return 0;
        }
        try {
            batchWriter.accept(drained);
        } catch (RuntimeException | Error failure) {
            drained.forEach(pending::putIfAbsent);
            throw failure;
        }
        return drained.size();
    }

    public int flushAll(Consumer<Map<K, V>> batchWriter) {
        return flush(0, batchWriter);
    }

    /**
     * Drains pending values directly into unshared {@link ArrayList} chunks (avoiding intermediate
     * {@link LinkedHashMap} nodes and {@code List.copyOf} double-copying). Restores entries on error.
     */
    public synchronized int flushBatched(int chunkSize, Consumer<List<V>> writer) {
        if (chunkSize < 1) {
            throw new IllegalArgumentException("Chunk size must be positive");
        }
        Objects.requireNonNull(writer, "writer");
        int remaining = pending.size();
        if (remaining == 0) {
            return 0;
        }
        int flushed = 0;
        while (remaining > 0) {
            int limit = Math.min(remaining, chunkSize);
            ArrayList<K> keys = new ArrayList<>(limit);
            ArrayList<V> vals = new ArrayList<>(limit);
            for (K key : pending.keySet()) {
                if (vals.size() >= limit) {
                    break;
                }
                V value = pending.remove(key);
                if (value != null) {
                    keys.add(key);
                    vals.add(value);
                }
            }
            if (vals.isEmpty()) {
                break;
            }
            try {
                writer.accept(vals);
            } catch (RuntimeException | Error failure) {
                for (int i = 0; i < keys.size(); i++) {
                    pending.putIfAbsent(keys.get(i), vals.get(i));
                }
                throw failure;
            }
            flushed += vals.size();
            remaining -= vals.size();
        }
        return flushed;
    }

    public void clear() {
        pending.clear();
    }
}
