package com.aether.runtime.spatial;

import com.aether.runtime.hub.AetherServiceHub;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.plugin.Plugin;

import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Lock-free read, 256-way striped index of currently loaded chunks maintained via Bukkit chunk
 * lifecycle events, allowing async worker shards to check chunk residency with zero locking,
 * zero boxing, and bounded O(chunks/256) write copies instead of whole-world set cloning.
 */
public final class LoadedChunkRegistry implements Listener, AutoCloseable {

    private static final int STRIPE_COUNT = 256;
    private static final int STRIPE_MASK = STRIPE_COUNT - 1;
    private static final long[] EMPTY = new long[0];

    private final ConcurrentHashMap<String, WorldChunks> worlds = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> normalizedNames = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<java.util.UUID, WorldChunks> worldsByUuid = new ConcurrentHashMap<>();
    private boolean listening;

    public static LoadedChunkRegistry sharedOrLocal(Plugin owner) {
        return AetherServiceHub.forPlugin(owner).engine(LoadedChunkRegistry.class, host -> {
            var registry = new LoadedChunkRegistry();
            registry.listening = true;
            host.getServer().getPluginManager().registerEvents(registry, host);
            registry.seedFromLoadedWorlds();
            return registry;
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        markLoaded(event.getWorld(), event.getChunk().getX(), event.getChunk().getZ());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
        markUnloaded(event.getWorld(), event.getChunk().getX(), event.getChunk().getZ());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldUnload(WorldUnloadEvent event) {
        worldsByUuid.remove(event.getWorld().getUID());
        removeWorld(event.getWorld().getName());
    }

    public void seedFromLoadedWorlds() {
        if (Bukkit.getServer() == null) {
            return;
        }
        for (World world : Bukkit.getWorlds()) {
            String key = normalize(world.getName());
            WorldChunks holder = worlds.computeIfAbsent(key, ignored -> new WorldChunks());
            worldsByUuid.put(world.getUID(), holder);
            Chunk[] loaded = world.getLoadedChunks();
            if (loaded.length == 0) {
                continue;
            }
            int[] counts = new int[STRIPE_COUNT];
            long[] chunkKeys = new long[loaded.length];
            int[] buckets = new int[loaded.length];
            for (int i = 0; i < loaded.length; i++) {
                long ck = Chunk.getChunkKey(loaded[i].getX(), loaded[i].getZ());
                int bucket = stripeIndex(ck);
                chunkKeys[i] = ck;
                buckets[i] = bucket;
                counts[bucket]++;
            }
            long[][] grouped = new long[STRIPE_COUNT][];
            int[] cursors = new int[STRIPE_COUNT];
            for (int b = 0; b < STRIPE_COUNT; b++) {
                if (counts[b] > 0) {
                    grouped[b] = new long[counts[b]];
                }
            }
            for (int i = 0; i < loaded.length; i++) {
                int b = buckets[i];
                grouped[b][cursors[b]++] = chunkKeys[i];
            }
            for (int b = 0; b < STRIPE_COUNT; b++) {
                long[] batch = grouped[b];
                if (batch != null) {
                    holder.stripe(b).addBatch(batch);
                }
            }
        }
    }

    public void markLoaded(World world, int chunkX, int chunkZ) {
        WorldChunks holder = worldsByUuid.computeIfAbsent(world.getUID(),
                _ -> worlds.computeIfAbsent(normalize(world.getName()), _ -> new WorldChunks()));
        long key = Chunk.getChunkKey(chunkX, chunkZ);
        holder.stripe(stripeIndex(key)).add(key);
    }

    public void markUnloaded(World world, int chunkX, int chunkZ) {
        WorldChunks holder = worldsByUuid.get(world.getUID());
        if (holder == null) holder = worlds.get(normalize(world.getName()));
        if (holder != null) {
            long key = Chunk.getChunkKey(chunkX, chunkZ);
            Stripe stripe = holder.stripeIfPresent(stripeIndex(key));
            if (stripe != null) {
                stripe.remove(key);
            }
        }
    }

    public boolean isLoaded(World world, int chunkX, int chunkZ) {
        WorldChunks holder = worldsByUuid.get(world.getUID());
        if (holder == null) holder = worlds.get(normalize(world.getName()));
        if (holder == null) return false;
        long key = Chunk.getChunkKey(chunkX, chunkZ);
        Stripe stripe = holder.stripeIfPresent(stripeIndex(key));
        return stripe != null && stripe.contains(key);
    }

    public void markLoaded(String worldName, int chunkX, int chunkZ) {
        WorldChunks holder = worlds.computeIfAbsent(normalize(worldName), ignored -> new WorldChunks());
        long key = Chunk.getChunkKey(chunkX, chunkZ);
        holder.stripe(stripeIndex(key)).add(key);
    }

    public void markUnloaded(String worldName, int chunkX, int chunkZ) {
        WorldChunks holder = worlds.get(normalize(worldName));
        if (holder != null) {
            long key = Chunk.getChunkKey(chunkX, chunkZ);
            Stripe stripe = holder.stripeIfPresent(stripeIndex(key));
            if (stripe != null) {
                stripe.remove(key);
            }
        }
    }

    public boolean isTicking(World world, int chunkX, int chunkZ) {
        if (!Bukkit.isOwnedByCurrentRegion(world, chunkX, chunkZ) || !world.isChunkLoaded(chunkX, chunkZ)) {
            return false;
        }
        Chunk.LoadLevel level = world.getChunkAt(chunkX, chunkZ).getLoadLevel();
        return level == Chunk.LoadLevel.TICKING || level == Chunk.LoadLevel.ENTITY_TICKING;
    }

    public void removeWorld(String worldName) {
        worlds.remove(normalize(worldName));
    }

    public boolean isLoaded(BlockPos pos) {
        return isLoaded(pos.world(), pos.chunkX(), pos.chunkZ());
    }

    public boolean isLoaded(ChunkKey key) {
        return isLoaded(key.worldName(), key.chunkX(), key.chunkZ());
    }

    public boolean isLoaded(String worldName, int chunkX, int chunkZ) {
        WorldChunks holder = worlds.get(normalize(worldName));
        if (holder == null) {
            return false;
        }
        long key = Chunk.getChunkKey(chunkX, chunkZ);
        Stripe stripe = holder.stripeIfPresent(stripeIndex(key));
        return stripe != null && stripe.contains(key);
    }

    public void clear() {
        worlds.clear();
        worldsByUuid.clear();
        normalizedNames.clear();
    }

    @Override
    public void close() {
        if (listening) {
            listening = false;
            HandlerList.unregisterAll(this);
        }
        clear();
    }

    private String normalize(String worldName) {
        String cached = normalizedNames.get(worldName);
        if (cached != null) return cached;
        String lower = worldName.toLowerCase(Locale.ROOT);
        if (normalizedNames.size() < 256) {
            normalizedNames.putIfAbsent(worldName, lower);
        }
        return lower;
    }

    private static int stripeIndex(long key) {
        long mixed = key ^ (key >>> 33);
        mixed *= 0xff51afd7ed558ccdL;
        mixed ^= mixed >>> 33;
        return ((int) mixed) & STRIPE_MASK;
    }

    private static final class WorldChunks {
        private final AtomicReferenceArray<Stripe> stripes = new AtomicReferenceArray<>(STRIPE_COUNT);

        Stripe stripeIfPresent(int index) {
            return stripes.get(index);
        }

        Stripe stripe(int index) {
            Stripe existing = stripes.get(index);
            if (existing != null) {
                return existing;
            }
            Stripe created = new Stripe();
            return stripes.compareAndSet(index, null, created) ? created : stripes.get(index);
        }
    }

    private static final class Stripe {
        private volatile long[] keys = EMPTY;

        boolean contains(long key) {
            long[] snapshot = this.keys;
            return snapshot.length != 0 && Arrays.binarySearch(snapshot, key) >= 0;
        }

        synchronized void add(long key) {
            long[] current = this.keys;
            int idx = Arrays.binarySearch(current, key);
            if (idx >= 0) {
                return;
            }
            int insertAt = -idx - 1;
            long[] next = new long[current.length + 1];
            System.arraycopy(current, 0, next, 0, insertAt);
            next[insertAt] = key;
            System.arraycopy(current, insertAt, next, insertAt + 1, current.length - insertAt);
            this.keys = next;
        }

        synchronized void addBatch(long[] incoming) {
            long[] current = this.keys;
            long[] merged = new long[current.length + incoming.length];
            System.arraycopy(current, 0, merged, 0, current.length);
            System.arraycopy(incoming, 0, merged, current.length, incoming.length);
            Arrays.sort(merged);
            int unique = 0;
            for (int i = 0; i < merged.length; i++) {
                if (i == 0 || merged[i] != merged[i - 1]) {
                    merged[unique++] = merged[i];
                }
            }
            this.keys = unique == merged.length ? merged : Arrays.copyOf(merged, unique);
        }

        synchronized void remove(long key) {
            long[] current = this.keys;
            int idx = Arrays.binarySearch(current, key);
            if (idx < 0) {
                return;
            }
            if (current.length == 1) {
                this.keys = EMPTY;
                return;
            }
            long[] next = new long[current.length - 1];
            System.arraycopy(current, 0, next, 0, idx);
            System.arraycopy(current, idx + 1, next, idx, current.length - idx - 1);
            this.keys = next;
        }
    }
}
