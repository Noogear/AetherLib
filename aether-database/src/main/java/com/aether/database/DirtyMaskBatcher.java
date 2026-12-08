package com.aether.database;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class DirtyMaskBatcher<K> {
    private final ConcurrentHashMap<K, Integer> pending = new ConcurrentHashMap<>();

    public void markDirty(K key, int mask) {
        if (mask != 0) {
            pending.merge(key, mask, (previous, added) -> previous | added);
        }
    }

    public int peekMask(K key) {
        return pending.getOrDefault(key, 0);
    }

    public int remove(K key) {
        Integer mask = pending.remove(key);
        return mask == null ? 0 : mask;
    }

    public boolean isDirty() {
        return !pending.isEmpty();
    }

    public int pendingCount() {
        return pending.size();
    }

    public Map<K, Integer> drain(int maxBatchSize) {
        Map<K, Integer> batch = new LinkedHashMap<>();
        for (K key : pending.keySet()) {
            if (batch.size() >= maxBatchSize) {
                break;
            }
            int mask = remove(key);
            if (mask != 0) {
                batch.put(key, mask);
            }
        }
        return batch;
    }

    public Map<K, Integer> drainAll() {
        return drain(Integer.MAX_VALUE);
    }

    public synchronized int drainAndApply(int maxBatchSize, java.util.function.Consumer<Map<K, Integer>> writer) {
        var batch = drain(maxBatchSize);
        if (batch.isEmpty()) {
            return 0;
        }
        try {
            writer.accept(batch);
        } catch (RuntimeException | Error failure) {
            batch.forEach(this::markDirty);
            throw failure;
        }
        return batch.size();
    }

    public void clear() {
        pending.clear();
    }
}
