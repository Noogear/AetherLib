package com.aether.database;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

/**
 * Reusable virtual-thread-safe write-behind SQL store providing:
 * <ul>
 *   <li>Async preloading (eliminates main/region-thread synchronous JDBC SELECTs).</li>
 *   <li>Per-key striped {@link ReentrantLock} (zero virtual-thread carrier pinning).</li>
 *   <li>Dirty-pin protection so uncommitted entries are never evicted back to stale SQL rows.</li>
 *   <li>Atomic batch flush with failure requeue.</li>
 * </ul>
 */
public final class WriteBehindSqlStore<K, V> {

    private static final int STRIPE_COUNT = 64;

    private final Cache<K, V> cache;
    private final ConcurrentHashMap<K, V> dirtyPins = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<K, CompletableFuture<V>> inflightLoads = new ConcurrentHashMap<>();
    private final ReentrantLock[] stripes = new ReentrantLock[STRIPE_COUNT];
    private final Function<K, CompletableFuture<V>> loader;
    private final Function<Collection<V>, CompletableFuture<Void>> batchSaver;

    public WriteBehindSqlStore(
            int maxEntries,
            Function<K, CompletableFuture<V>> loader,
            Function<Collection<V>, CompletableFuture<Void>> batchSaver
    ) {
        this.cache = Caffeine.newBuilder().maximumSize(Math.max(128, maxEntries)).build();
        this.loader = Objects.requireNonNull(loader, "loader");
        this.batchSaver = Objects.requireNonNull(batchSaver, "batchSaver");
        for (int i = 0; i < STRIPE_COUNT; i++) {
            stripes[i] = new ReentrantLock();
        }
    }

    private ReentrantLock stripeFor(K key) {
        return stripes[Math.floorMod(key.hashCode(), STRIPE_COUNT)];
    }

    /** Non-blocking hot read: checks dirty pin first, then bounded cache. Never blocks on JDBC. */
    public @Nullable V peek(K key) {
        Objects.requireNonNull(key, "key");
        V dirty = dirtyPins.get(key);
        if (dirty != null) return dirty;
        return cache.getIfPresent(key);
    }

    /** Asynchronous single-flight preload coalescing concurrent cold reads for the same key. */
    public CompletableFuture<V> preloadAsync(K key) {
        Objects.requireNonNull(key, "key");
        V existing = peek(key);
        if (existing != null) {
            return CompletableFuture.completedFuture(existing);
        }
        CompletableFuture<V> promise = new CompletableFuture<>();
        CompletableFuture<V> raced = inflightLoads.putIfAbsent(key, promise);
        if (raced != null) {
            return raced;
        }
        try {
            loader.apply(key).whenComplete((val, err) -> {
                try {
                    if (err == null && val != null) {
                        ReentrantLock lock = stripeFor(key);
                        lock.lock();
                        try {
                            if (!dirtyPins.containsKey(key)) {
                                cache.put(key, val);
                            }
                        } finally {
                            lock.unlock();
                        }
                        promise.complete(val);
                    } else if (err != null) {
                        promise.completeExceptionally(err);
                    } else {
                        promise.complete(null);
                    }
                } finally {
                    inflightLoads.remove(key, promise);
                }
            });
        } catch (Throwable ex) {
            inflightLoads.remove(key, promise);
            promise.completeExceptionally(ex);
        }
        return promise;
    }

    /** Updates memory and pins entry as dirty until batch commit succeeds. */
    public void putDirty(K key, V value) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
        ReentrantLock lock = stripeFor(key);
        lock.lock();
        try {
            dirtyPins.put(key, value);
            cache.put(key, value);
        } finally {
            lock.unlock();
        }
    }

    public boolean hasDirty() {
        return !dirtyPins.isEmpty();
    }

    public int dirtyCount() {
        return dirtyPins.size();
    }

    public long estimatedCachedSize() {
        return cache.estimatedSize();
    }

    /** Flushes all dirty pinned entries in a batch; preserves/requeues entries on failure or concurrent update. */
    public CompletableFuture<Integer> flushDirtyAsync() {
        if (dirtyPins.isEmpty()) {
            return CompletableFuture.completedFuture(0);
        }
        Map<K, V> snapshot = new LinkedHashMap<>();
        for (Map.Entry<K, V> entry : dirtyPins.entrySet()) {
            snapshot.put(entry.getKey(), entry.getValue());
        }
        if (snapshot.isEmpty()) {
            return CompletableFuture.completedFuture(0);
        }
        return batchSaver.apply(snapshot.values()).handle((ignored, err) -> {
            if (err != null) {
                // Keep dirtyPins intact so the next flush retries safely.
                throw new java.util.concurrent.CompletionException(err);
            }
            for (Map.Entry<K, V> entry : snapshot.entrySet()) {
                ReentrantLock lock = stripeFor(entry.getKey());
                lock.lock();
                try {
                    dirtyPins.remove(entry.getKey(), entry.getValue());
                } finally {
                    lock.unlock();
                }
            }
            return snapshot.size();
        });
    }

    public void evictClean(K key) {
        Objects.requireNonNull(key, "key");
        ReentrantLock lock = stripeFor(key);
        lock.lock();
        try {
            if (!dirtyPins.containsKey(key)) {
                cache.invalidate(key);
            }
        } finally {
            lock.unlock();
        }
    }

    public CompletableFuture<Integer> flushAndEvictAsync(K key, Executor fallbackExecutor) {
        Objects.requireNonNull(key, "key");
        V dirty = dirtyPins.get(key);
        if (dirty == null) {
            evictClean(key);
            return CompletableFuture.completedFuture(0);
        }
        return batchSaver.apply(java.util.List.of(dirty)).handleAsync((_, err) -> {
            if (err != null) {
                throw new java.util.concurrent.CompletionException(err);
            }
            ReentrantLock lock = stripeFor(key);
            lock.lock();
            try {
                if (dirtyPins.remove(key, dirty)) {
                    cache.invalidate(key);
                }
            } finally {
                lock.unlock();
            }
            return 1;
        }, fallbackExecutor);
    }
}
