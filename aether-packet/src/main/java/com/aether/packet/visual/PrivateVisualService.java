package com.aether.packet.visual;

import com.aether.packet.AetherNettyIngress;
import com.aether.packet.EntityIdAllocator;
import com.aether.packet.PacketDispatcher;
import com.aether.packet.ParticleEmitter;
import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.text.ParticleSpec;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Single-viewer private packet visual service built on {@code AetherLib:aether-packet}
 * ({@link PacketDispatcher#writeAtomicBundle} + {@link EntityIdAllocator}).
 *
 * <p>Provides:
 * <ul>
 *   <li>True per-player private glowing block outlines via invisible glowing virtual {@code SHULKER} packets
 *       (zero server entities spawned, invisible to all other players — powers {@code ore_radar} &amp; {@code seismic_ping});</li>
 *   <li>Single-viewer private glowing entity outline via metadata bit {@code 0x40};</li>
 *   <li>Single-viewer private particle points (powers {@code archery:trajectory_sight} &amp; {@code hunter:blood_trail}).</li>
 * </ul>
 */
public final class PrivateVisualService implements com.aether.runtime.sandbox.BlockHighlightBridge, AutoCloseable {

    private static final byte FLAG_SWIMMING = 0x10;
    private static final byte FLAG_INVISIBLE = 0x20;
    private static final byte FLAG_GLOWING = 0x40;
    private static final byte FLAG_GLIDING = (byte) 0x80;
    private static volatile @Nullable List<EntityData<?>> shulkerMeta;

    private static List<EntityData<?>> shulkerMeta() {
        List<EntityData<?>> cached = shulkerMeta;
        if (cached != null) return cached;
        List<EntityData<?>> created = List.of(
                new EntityData<>(0, EntityDataTypes.BYTE, (byte) (FLAG_INVISIBLE | FLAG_GLOWING)),
                new EntityData<>(5, EntityDataTypes.BOOLEAN, true) // NoGravity
        );
        shulkerMeta = created;
        return created;
    }

    private record HighlightKey(UUID viewerId, UUID targetId) {}

    private volatile int maxPerViewer;
    private final Plugin plugin;
    private final AetherScheduler scheduler;
    private volatile @Nullable PacketDispatcher dispatcher;
    private volatile @Nullable ParticleEmitter particleEmitter;
    private final EntityIdAllocator idAllocator = new EntityIdAllocator();
    private final ConcurrentHashMap<UUID, Set<Integer>> activeVirtualIds = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<HighlightKey, Long> highlightGenerations = new ConcurrentHashMap<>();
    private final AtomicLong highlightSeq = new AtomicLong();

    public PrivateVisualService(Plugin plugin, AetherScheduler scheduler) {
        this(plugin, scheduler, 64);
    }

    public PrivateVisualService(Plugin plugin, AetherScheduler scheduler, int maxPerViewer) {
        this.plugin = plugin;
        this.scheduler = scheduler;
        this.maxPerViewer = Math.max(1, maxPerViewer);
        dispatcher();
    }

    private @Nullable PacketDispatcher dispatcher() {
        PacketDispatcher existing = this.dispatcher;
        if (existing != null) return existing;
        try {
            var api = PacketEvents.getAPI();
            if (api == null || !api.isLoaded()) return null;
            PacketDispatcher created = PacketDispatcher.sharedOrLocal(plugin);
            this.particleEmitter = new ParticleEmitter(created);
            this.dispatcher = created;
            return created;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private @Nullable ParticleEmitter particleEmitter() {
        return dispatcher() != null ? this.particleEmitter : null;
    }

    public void setMaxPerViewer(int maxPerViewer) {
        this.maxPerViewer = Math.max(1, maxPerViewer);
    }

    /** Sends an invisible glowing virtual shulker packet centered on {@code blockLoc} solely to {@code viewer}. */
    public void highlightBlock(Player viewer, Location blockLoc, long durationTicks) {
        if (blockLoc == null) return;
        highlightBlock(viewer, blockLoc.getBlockX(), blockLoc.getBlockY(), blockLoc.getBlockZ(), durationTicks);
    }

    @Override
    public void highlightBlock(Player viewer, int blockX, int blockY, int blockZ, long durationTicks) {
        PacketDispatcher dispatcher = dispatcher();
        if (viewer == null || !viewer.isOnline() || dispatcher == null) return;
        User user = AetherNettyIngress.user(viewer.getUniqueId());
        if (user == null) return;
        Set<Integer> tracked = activeVirtualIds.computeIfAbsent(viewer.getUniqueId(), _ -> ConcurrentHashMap.newKeySet());
        if (tracked.size() >= maxPerViewer) return;

        int entityId = idAllocator.nextEntityId();
        tracked.add(entityId);
        double x = blockX + 0.5;
        double y = blockY;
        double z = blockZ + 0.5;

        var spawn = new WrapperPlayServerSpawnEntity(
                entityId, Optional.of(UUID.randomUUID()), EntityTypes.SHULKER,
                new Vector3d(x, y, z), 0f, 0f, 0f, 0, Optional.empty()
        );
        var metaPkt = new WrapperPlayServerEntityMetadata(entityId, shulkerMeta());
        dispatcher.writeAtomicBundle(user, List.of(spawn, metaPkt));

        long ticks = Math.max(10L, durationTicks);
        UUID viewerId = viewer.getUniqueId();
        scheduler.runForEntityLater(viewer, () -> destroyVirtual(viewerId, entityId),
                () -> untrack(viewerId, entityId), ticks);
    }

    /** Sends a batch of private block highlights inside one atomic {@code Bundle} packet frame. */
    public int highlightBlocks(Player viewer, List<Location> blocks, long durationTicks) {
        PacketDispatcher dispatcher = dispatcher();
        if (viewer == null || !viewer.isOnline() || blocks.isEmpty() || dispatcher == null) return 0;
        User user = AetherNettyIngress.user(viewer.getUniqueId());
        if (user == null) return 0;
        Set<Integer> tracked = activeVirtualIds.computeIfAbsent(viewer.getUniqueId(), _ -> ConcurrentHashMap.newKeySet());

        List<PacketWrapper<?>> packets = new ArrayList<>(blocks.size() * 2);
        List<Integer> spawned = new ArrayList<>();
        for (Location blockLoc : blocks) {
            if (tracked.size() >= maxPerViewer) break;
            int id = idAllocator.nextEntityId();
            tracked.add(id);
            spawned.add(id);
            packets.add(new WrapperPlayServerSpawnEntity(
                    id, Optional.of(UUID.randomUUID()), EntityTypes.SHULKER,
                    new Vector3d(blockLoc.getBlockX() + 0.5, blockLoc.getBlockY(), blockLoc.getBlockZ() + 0.5),
                    0f, 0f, 0f, 0, Optional.empty()
            ));
            packets.add(new WrapperPlayServerEntityMetadata(id, shulkerMeta()));
        }
        if (spawned.isEmpty()) return 0;
        dispatcher.writeAtomicBundle(user, packets);

        int[] ids = toIntArray(spawned);
        UUID viewerId = viewer.getUniqueId();
        scheduler.runForEntityLater(viewer, () -> destroyVirtualBatch(viewerId, ids),
                () -> untrackBatch(viewerId, ids), Math.max(10L, durationTicks));
        return spawned.size();
    }

    /** Sends a private entity-glowing metadata packet solely to {@code viewer}, reverting after {@code durationTicks}. */
    public void highlightEntity(Player viewer, Entity target, long durationTicks) {
        if (viewer == null || target == null || !viewer.isOnline()) return;
        PacketDispatcher dispatcher = dispatcher();
        if (dispatcher == null) {
            spawnPrivateParticle(viewer, Particle.END_ROD, target.getLocation().add(0, 1.2, 0), 4);
            return;
        }
        UUID viewerId = viewer.getUniqueId();
        HighlightKey key = new HighlightKey(viewerId, target.getUniqueId());
        long generation = highlightSeq.incrementAndGet();
        highlightGenerations.put(key, generation);
        long ticks = Math.max(10L, durationTicks);
        final PacketDispatcher activeDispatcher = dispatcher;
        scheduler.runHereOrForEntity(target, () -> {
            if (!isCurrentHighlight(key, generation)) return;
            if (!target.isValid()) {
                highlightGenerations.remove(key, generation);
                return;
            }
            Player liveViewer = Bukkit.getPlayer(viewerId);
            if (liveViewer == null || !liveViewer.isOnline()) {
                highlightGenerations.remove(key, generation);
                return;
            }
            User user = AetherNettyIngress.user(viewerId);
            if (user == null) {
                highlightGenerations.remove(key, generation);
                return;
            }
            byte base = computeBaseFlags(target);
            int targetId = target.getEntityId();
            var enable = new WrapperPlayServerEntityMetadata(targetId,
                    List.of(new EntityData<>(0, EntityDataTypes.BYTE, (byte) (base | FLAG_GLOWING))));
            activeDispatcher.writeOrSend(user, enable);
            scheduler.runForEntityLater(target, () -> {
                if (!highlightGenerations.remove(key, generation)) return;
                if (!target.isValid()) return;
                Player revertViewer = Bukkit.getPlayer(viewerId);
                if (revertViewer == null || !revertViewer.isOnline()) return;
                User live = AetherNettyIngress.user(viewerId);
                if (live == null) return;
                activeDispatcher.writeOrSend(live, new WrapperPlayServerEntityMetadata(targetId,
                        List.of(new EntityData<>(0, EntityDataTypes.BYTE, computeBaseFlags(target)))));
            }, () -> highlightGenerations.remove(key, generation), ticks);
        }, null);
    }

    private boolean isCurrentHighlight(HighlightKey key, long generation) {
        Long current = highlightGenerations.get(key);
        return current != null && current == generation;
    }

    /** Spawns a particle visible strictly to {@code viewer}. */
    public void spawnPrivateParticle(Player viewer, Particle particle, Location loc, int count) {
        if (viewer == null || !viewer.isOnline() || particle == null || loc == null) return;
        int amount = Math.max(1, count);
        if (particle.getDataType() == Void.class) {
            ParticleEmitter emitter = particleEmitter();
            if (emitter != null) {
                User user = AetherNettyIngress.user(viewer.getUniqueId());
                if (user != null) {
                    ParticleSpec spec = new ParticleSpec(
                            particle.name(), amount, 0.0, 0.0, 0.0, 0.0, false, null, 1.0f, null, null);
                    emitter.emitAtPoints(List.of(user), spec,
                            List.of(new Vector3d(loc.getX(), loc.getY(), loc.getZ())));
                    return;
                }
            }
        }
        viewer.spawnParticle(particle, loc, amount, 0.0, 0.0, 0.0, 0.0);
    }

    public void forgetPlayer(UUID viewerId) {
        highlightGenerations.keySet().removeIf(k -> k.viewerId().equals(viewerId));
        Set<Integer> tracked = activeVirtualIds.remove(viewerId);
        if (tracked == null || tracked.isEmpty()) return;
        User user = AetherNettyIngress.user(viewerId);
        PacketDispatcher dispatcher = dispatcher();
        if (user == null || dispatcher == null) return;
        int[] ids = toIntArray(tracked);
        dispatcher.writeOrSend(user, new WrapperPlayServerDestroyEntities(ids));
    }

    private void untrack(UUID viewerId, int entityId) {
        activeVirtualIds.computeIfPresent(viewerId, (_, set) -> {
            set.remove(entityId);
            return set.isEmpty() ? null : set;
        });
    }

    private void untrackBatch(UUID viewerId, int[] ids) {
        activeVirtualIds.computeIfPresent(viewerId, (_, set) -> {
            for (int id : ids) set.remove(id);
            return set.isEmpty() ? null : set;
        });
    }

    private void destroyVirtual(UUID viewerId, int entityId) {
        untrack(viewerId, entityId);
        User user = AetherNettyIngress.user(viewerId);
        PacketDispatcher dispatcher = dispatcher();
        if (user != null && dispatcher != null) {
            dispatcher.writeOrSend(user, new WrapperPlayServerDestroyEntities(entityId));
        }
    }

    private void destroyVirtualBatch(UUID viewerId, int[] ids) {
        untrackBatch(viewerId, ids);
        User user = AetherNettyIngress.user(viewerId);
        PacketDispatcher dispatcher = dispatcher();
        if (user != null && dispatcher != null) {
            dispatcher.writeOrSend(user, new WrapperPlayServerDestroyEntities(ids));
        }
    }

    private static int[] toIntArray(Collection<Integer> values) {
        int[] out = new int[values.size()];
        int i = 0;
        for (int v : values) {
            if (i >= out.length) break;
            out[i++] = v;
        }
        return i == out.length ? out : java.util.Arrays.copyOf(out, i);
    }

    private static byte computeBaseFlags(Entity e) {
        byte flags = 0;
        if (e.getFireTicks() > 0) flags |= 0x01;
        if (e instanceof Player p) {
            if (p.isSneaking()) flags |= 0x02;
            if (p.isSprinting()) flags |= 0x08;
        }
        if (e instanceof LivingEntity le) {
            if (le.isSwimming()) flags |= FLAG_SWIMMING;
            if (le.isGliding()) flags |= FLAG_GLIDING;
        }
        if (e.isInvisible()) flags |= FLAG_INVISIBLE;
        if (e.isGlowing()) flags |= FLAG_GLOWING;
        return flags;
    }

    @Override
    public void close() {
        for (UUID id : activeVirtualIds.keySet().toArray(UUID[]::new)) {
            forgetPlayer(id);
        }
        highlightGenerations.clear();
    }
}
