package com.aether.packet;

import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.UnsafeValues;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lock-free virtual entity ID allocator avoiding collisions across plugins and server entities.
 * <p>
 * The default allocator delegates to Paper's server-wide {@link UnsafeValues#nextEntityId()}
 * when running on a live server so multiple plugins (even with relocated shades) never collide
 * with each other or real entities. Headless/unit-test environments fall back to a shared
 * high-range atomic counter.
 */
public final class EntityIdAllocator {

    public static final int DEFAULT_MIN_ID = 1_500_000_000;
    public static final int DEFAULT_MAX_ID = 1_900_000_000;

    private static final AtomicInteger SHARED_FALLBACK_COUNTER = new AtomicInteger(DEFAULT_MIN_ID);

    private final boolean useServerAllocator;
    private final int minId;
    private final int maxId;
    private final AtomicInteger counter;

    public EntityIdAllocator() {
        this.useServerAllocator = true;
        this.minId = DEFAULT_MIN_ID;
        this.maxId = DEFAULT_MAX_ID;
        this.counter = SHARED_FALLBACK_COUNTER;
    }

    public EntityIdAllocator(int minId, int maxId) {
        if (minId >= maxId) {
            throw new IllegalArgumentException("minId must be < maxId");
        }
        this.useServerAllocator = false;
        this.minId = minId;
        this.maxId = maxId;
        this.counter = new AtomicInteger(minId);
    }

    public int nextEntityId() {
        if (useServerAllocator) {
            Server server = Bukkit.getServer();
            if (server != null) {
                @SuppressWarnings("deprecation")
                UnsafeValues unsafe = server.getUnsafe();
                if (unsafe != null) {
                    return unsafe.nextEntityId();
                }
            }
        }
        return counter.getAndUpdate(current -> current >= maxId ? minId : current + 1);
    }
}
