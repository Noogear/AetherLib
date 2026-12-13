package com.aether.database;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class WriteBehindSqlStoreTest {

    @Test
    void pinsDirtyEntriesAcrossEvictionAndRetriesOnBatchFailure() {
        AtomicInteger loads = new AtomicInteger();
        AtomicBoolean failSave = new AtomicBoolean(true);
        List<String> saved = new ArrayList<>();

        var store = new WriteBehindSqlStore<String, String>(
                128,
                k -> {
                    loads.incrementAndGet();
                    return CompletableFuture.completedFuture("db:" + k);
                },
                batch -> {
                    if (failSave.get()) {
                        return CompletableFuture.failedFuture(new IllegalStateException("disk full"));
                    }
                    saved.addAll(batch);
                    return CompletableFuture.completedFuture(null);
                }
        );

        assertEquals("db:p1", store.preloadAsync("p1").join());
        assertEquals(1, loads.get());

        store.putDirty("p1", "mem:v2");
        store.evictClean("p1"); // Must NOT evict dirty entry!
        assertEquals("mem:v2", store.peek("p1"));
        assertTrue(store.hasDirty());

        // Failed flush preserves dirty pin
        assertThrows(Exception.class, () -> store.flushDirtyAsync().join());
        assertTrue(store.hasDirty());
        assertEquals("mem:v2", store.peek("p1"));

        // Retry succeeds and clears dirty pin
        failSave.set(false);
        assertEquals(1, store.flushDirtyAsync().join());
        assertFalse(store.hasDirty());
        assertEquals(List.of("mem:v2"), saved);
    }
}
