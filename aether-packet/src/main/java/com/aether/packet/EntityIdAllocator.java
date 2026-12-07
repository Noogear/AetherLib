package com.aether.packet;

import java.util.concurrent.atomic.AtomicInteger;

/** Shared virtual IDs in a negative range reserved away from vanilla's entity IDs. */
public final class EntityIdAllocator {

    public static final int DEFAULT_MIN_ID = -1_900_000_000;
    public static final int DEFAULT_MAX_ID = -1_500_000_000;

    private static final AtomicInteger SHARED_COUNTER = new AtomicInteger(DEFAULT_MIN_ID);

    private final int minId;
    private final int maxId;
    private final AtomicInteger counter;

    public EntityIdAllocator() {
        this.minId = DEFAULT_MIN_ID;
        this.maxId = DEFAULT_MAX_ID;
        this.counter = SHARED_COUNTER;
    }

    public EntityIdAllocator(int minId, int maxId) {
        if (minId >= maxId) {
            throw new IllegalArgumentException("minId must be < maxId");
        }
        this.minId = minId;
        this.maxId = maxId;
        this.counter = new AtomicInteger(minId);
    }

    public int nextEntityId() {
        return counter.getAndUpdate(current -> current >= maxId ? minId : current + 1);
    }
}
