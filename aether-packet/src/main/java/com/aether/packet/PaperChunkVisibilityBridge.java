package com.aether.packet;

import com.aether.runtime.hub.AetherServiceHub;
import com.aether.runtime.spatial.AsyncSpatialEngine;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.event.packet.PlayerChunkUnloadEvent;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

public final class PaperChunkVisibilityBridge implements Listener, AutoCloseable {
    @FunctionalInterface
    public interface Observer {
        void onChunk(UUID player, String world, long key, boolean sent);
    }

    public interface Handle extends AutoCloseable {
        @Override void close();
    }

    private static final class SentChunks {
        private final String world;
        private final LongOpenHashSet keys = new LongOpenHashSet(8);

        SentChunks(String world) {
            this.world = world;
        }

        String world() { return world; }
        synchronized boolean add(long key) { return keys.add(key); }
        synchronized boolean remove(long key) { return keys.remove(key); }
        synchronized boolean contains(long key) { return keys.contains(key); }
        synchronized long[] snapshotKeys() { return keys.toLongArray(); }
    }
    private record ChunkRef(String world, long key) {}
    private record Subscription(Plugin owner, Observer observer, Consumer<UUID> quit) {}

    private final AetherServiceHub hub;
    private final AsyncSpatialEngine engine;
    private final ConcurrentHashMap<UUID, SentChunks> players = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ChunkRef, Set<UUID>> viewers = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<Subscription> subscribers = new CopyOnWriteArrayList<>();

    public static PaperChunkVisibilityBridge sharedOrLocal(Plugin owner) {
        var hub = AetherServiceHub.forPlugin(owner);
        var engine = AsyncSpatialEngine.sharedOrLocal(owner);
        return hub.engine(PaperChunkVisibilityBridge.class, host -> new PaperChunkVisibilityBridge(hub, host, engine));
    }

    private PaperChunkVisibilityBridge(AetherServiceHub hub, Plugin host, AsyncSpatialEngine engine) {
        this.hub = hub;
        this.engine = engine;
        host.getServer().getPluginManager().registerEvents(this, host);
        for (var player : host.getServer().getOnlinePlayers()) {
            player.getScheduler().run(host, task -> {
                UUID id = player.getUniqueId();
                String world = worldKey(player.getWorld());
                var keys = Set.copyOf(player.getSentChunkKeys());
                engine.execute(id, () -> {
                    for (long key : keys) update(id, world, key, true);
                });
            }, null);
        }
    }

    public Handle subscribe(Plugin owner, Observer observer, Consumer<UUID> quit) {
        var sub = new Subscription(owner, observer, quit);
        subscribers.add(sub);
        players.keySet().forEach(id -> engine.execute(id, () -> {
            var chunks = players.get(id);
            if (chunks != null && subscribers.contains(sub)) {
                var keys = chunks.snapshotKeys();
                for (long key : keys) observer.onChunk(id, chunks.world(), key, true);
            }
        }));
        return hub.track(owner, new Handle() {
            @Override public void close() {
                subscribers.remove(sub);
                hub.forget(owner, this);
            }
        });
    }

    public boolean isSent(UUID id, String world, long key) {
        var chunks = players.get(id);
        return chunks != null && chunks.world().equals(world) && chunks.contains(key);
    }

    public Set<UUID> viewers(String world, long key) {
        var current = viewers.get(new ChunkRef(world, key));
        return current == null ? Set.of() : current;
    }

    private static String worldKey(World world) { return world.getName().toLowerCase(Locale.ROOT); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onLoad(PlayerChunkLoadEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        String world = worldKey(event.getWorld());
        long key = event.getChunk().getChunkKey();
        engine.execute(id, () -> update(id, world, key, true));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onUnload(PlayerChunkUnloadEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        String world = worldKey(event.getWorld());
        long key = event.getChunk().getChunkKey();
        engine.execute(id, () -> update(id, world, key, false));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        engine.execute(id, () -> {
            clearChunks(id);
            subscribers.forEach(sub -> sub.quit().accept(id));
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        String previous = worldKey(event.getFrom());
        engine.execute(id, () -> {
            var current = players.get(id);
            if (current != null && current.world().equals(previous)) clearChunks(id);
        });
    }

    private void update(UUID id, String world, long key, boolean sent) {
        var current = players.get(id);
        if (current == null || !current.world().equals(world)) {
            if (!sent) return;
            clearChunks(id);
            current = new SentChunks(world);
            players.put(id, current);
        }
        if (sent ? current.add(key) : current.remove(key)) {
            change(id, world, key, sent);
        }
    }

    private void clearChunks(UUID id) {
        var previous = players.remove(id);
        if (previous != null) {
            long[] keys = previous.snapshotKeys();
            for (long key : keys) change(id, previous.world(), key, false);
        }
    }

    private void change(UUID id, String world, long key, boolean sent) {
        var chunk = new ChunkRef(world, key);
        if (sent) {
            viewers.compute(chunk, (ignored, current) -> {
                var users = current == null ? ConcurrentHashMap.<UUID>newKeySet() : current;
                users.add(id);
                return users;
            });
        } else {
            viewers.computeIfPresent(chunk, (ignored, users) -> {
                users.remove(id);
                return users.isEmpty() ? null : users;
            });
        }
        for (var sub : subscribers) {
            try {
                if (sub.owner().isEnabled()) sub.observer().onChunk(id, world, key, sent);
            } catch (RuntimeException error) {
                sub.owner().getSLF4JLogger().warn("Aether chunk visibility callback failed", error);
            }
        }
    }

    @Override
    public void close() {
        HandlerList.unregisterAll(this);
        subscribers.clear();
        players.clear();
        viewers.clear();
    }
}
