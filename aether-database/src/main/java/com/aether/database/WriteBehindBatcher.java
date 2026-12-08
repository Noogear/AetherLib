package com.aether.database;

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
        Map<K, V> drained = new LinkedHashMap<>();
        int limit = maxBatchSize > 0 ? maxBatchSize : Integer.MAX_VALUE;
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

    public synchronized int flushBatched(int chunkSize, Consumer<List<V>> writer) {
        if (chunkSize < 1) {
            throw new IllegalArgumentException("Chunk size must be positive");
        }
        int remaining = pending.size();
        int flushed = 0;
        while (remaining > 0) {
            int count = flush(Math.min(remaining, chunkSize), batch -> writer.accept(List.copyOf(batch.values())));
            if (count == 0) {
                break;
            }
            flushed += count;
            remaining -= count;
        }
        return flushed;
    }

    public void clear() {
        pending.clear();
    }
}
