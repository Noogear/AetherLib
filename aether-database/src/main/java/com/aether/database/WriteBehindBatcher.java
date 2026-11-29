package com.aether.database;

import java.util.LinkedHashMap;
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
    public int flush(int maxBatchSize, Consumer<Map<K, V>> batchWriter) {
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
        batchWriter.accept(drained);
        return drained.size();
    }

    public int flushAll(Consumer<Map<K, V>> batchWriter) {
        return flush(0, batchWriter);
    }

    public void clear() {
        pending.clear();
    }
}
