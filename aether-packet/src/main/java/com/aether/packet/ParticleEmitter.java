package com.aether.packet;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.aether.text.ParticleSpec;
import com.aether.runtime.spatial.BlockPos;
import com.github.retrooper.packetevents.protocol.particle.Particle;
import com.github.retrooper.packetevents.protocol.particle.data.ParticleBlockStateData;
import com.github.retrooper.packetevents.protocol.particle.data.ParticleData;
import com.github.retrooper.packetevents.protocol.particle.data.ParticleDustData;
import com.github.retrooper.packetevents.protocol.particle.data.ParticleItemStackData;
import com.github.retrooper.packetevents.protocol.particle.type.ParticleType;
import com.github.retrooper.packetevents.protocol.particle.type.ParticleTypes;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerParticle;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure-packet particle fan-out using PacketEvents {@link WrapperPlayServerParticle} and
 * {@link PacketDispatcher} zero-copy version-bucketed broadcast (zero server world particle calls).
 */
public final class ParticleEmitter {

    public static final Vector3f DEFAULT_BLOCK_OFFSET = new Vector3f(0.15f, 0.15f, 0.15f);

    private record CachedSpec(Particle<?> particle, Vector3f offset, float speed, int count, boolean longDistance) {}

    private final PacketDispatcher dispatcher;
    private final Cache<String, ParticleType<?>> typeCache = Caffeine.newBuilder().maximumSize(256).build();
    private final Cache<ParticleSpec, CachedSpec> specCache = Caffeine.newBuilder().maximumSize(256).build();

    public ParticleEmitter(PacketDispatcher dispatcher) {
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
    }

    public static boolean previewForPlayer(org.bukkit.entity.Player player, @Nullable String particleName,
                                           @Nullable org.bukkit.Location anchor, int count) {
        if (particleName == null || particleName.isBlank() || count <= 0) {
            return false;
        }
        org.bukkit.Location target = anchor;
        if (target == null || target.getWorld() != player.getWorld()
                || target.distanceSquared(player.getLocation()) > 24.0 * 24.0) {
            target = player.getEyeLocation();
            target.add(target.getDirection().multiply(1.8));
        }
        try {
            org.bukkit.Particle particle = ParticleSpec.resolveParticle(particleName);
            if (particle == null) return false;
            Class<?> type = particle.getDataType();
            Object data;
            if (type == Void.class) {
                data = null;
            } else if (type == org.bukkit.Particle.DustOptions.class) {
                data = new org.bukkit.Particle.DustOptions(org.bukkit.Color.AQUA, 1.0f);
            } else if (type == org.bukkit.Particle.DustTransition.class) {
                data = new org.bukkit.Particle.DustTransition(org.bukkit.Color.AQUA, org.bukkit.Color.WHITE, 1.0f);
            } else if (type == org.bukkit.block.data.BlockData.class) {
                data = org.bukkit.Material.STONE.createBlockData();
            } else if (type == org.bukkit.inventory.ItemStack.class) {
                data = new org.bukkit.inventory.ItemStack(org.bukkit.Material.STONE);
            } else if (type == org.bukkit.Color.class) {
                data = org.bukkit.Color.AQUA;
            } else if (type == Float.class) {
                data = 1.0f;
            } else if (type == Integer.class) {
                data = 0;
            } else {
                return false;
            }
            player.spawnParticle(particle, target, count, 0.35, 0.35, 0.35, 0.02, data);
            return true;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    public @Nullable ParticleType<?> resolveParticleType(@Nullable String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        ParticleType<?> rawCached = typeCache.getIfPresent(name);
        if (rawCached != null) {
            return rawCached;
        }
        String key = name.trim().toLowerCase(Locale.ROOT);
        if (!key.equals(name)) {
            ParticleType<?> keyCached = typeCache.getIfPresent(key);
            if (keyCached != null) {
                typeCache.put(name, keyCached);
                return keyCached;
            }
        }
        String namespaced = key.indexOf(':') >= 0 ? key : "minecraft:" + key;
        ParticleType<?> resolved = ParticleTypes.getByName(namespaced);
        if (resolved == null && org.bukkit.Bukkit.getServer() != null) {
            var ns = org.bukkit.NamespacedKey.fromString(key.replace('-', '_'));
            if (ns != null) {
                var bukkit = io.papermc.paper.registry.RegistryAccess.registryAccess()
                        .getRegistry(io.papermc.paper.registry.RegistryKey.PARTICLE_TYPE).get(ns);
                if (bukkit != null) {
                    resolved = SpigotConversionUtil.fromBukkitParticle(bukkit);
                }
            }
        }
        if (resolved != null) {
            typeCache.put(key, resolved);
            typeCache.put(name, resolved);
        }
        return resolved;
    }

    public static ParticleData dustData(int r, int g, int b, float scale) {
        return new ParticleDustData(Math.max(0.01f, scale), r, g, b);
    }

    public static ParticleData blockData(org.bukkit.block.data.BlockData blockData) {
        return new ParticleBlockStateData(SpigotConversionUtil.fromBukkitBlockData(blockData));
    }

    public static ParticleData itemData(org.bukkit.inventory.ItemStack stack) {
        return new ParticleItemStackData(SpigotConversionUtil.fromBukkitItemStack(stack));
    }

    public static @Nullable ParticleData buildData(ParticleSpec spec) {
        if (spec == null || spec.isDisabled()) {
            return null;
        }
        if (spec.dustColor() != null) {
            org.bukkit.Color c = spec.dustColor();
            return dustData(c.getRed(), c.getGreen(), c.getBlue(), spec.dustSize());
        }
        if (spec.blockMaterial() != null && spec.blockMaterial().isBlock()) {
            return blockData(spec.blockMaterial().createBlockData());
        }
        if (spec.itemMaterial() != null && spec.itemMaterial().isItem()) {
            return itemData(new org.bukkit.inventory.ItemStack(spec.itemMaterial()));
        }
        return null;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private @Nullable CachedSpec resolveSpec(ParticleSpec spec) {
        CachedSpec cached = specCache.getIfPresent(spec);
        if (cached != null) return cached;
        ParticleType<?> type = resolveParticleType(spec.type());
        if (type == null) return null;
        ParticleData data = buildData(spec);
        Particle<?> particle = data != null ? new Particle(type, data) : new Particle(type);
        CachedSpec built = new CachedSpec(
                particle,
                new Vector3f((float) spec.offsetX(), (float) spec.offsetY(), (float) spec.offsetZ()),
                (float) spec.speed(),
                Math.max(1, spec.count()),
                spec.longDistance()
        );
        specCache.put(spec, built);
        return built;
    }

    public void emit(Collection<User> viewers, @Nullable ParticleSpec spec, double x, double y, double z) {
        if (spec == null || spec.isDisabled() || viewers.isEmpty()) return;
        CachedSpec resolved = resolveSpec(spec);
        if (resolved == null) return;
        dispatcher.broadcastSharedPacket(viewers, new WrapperPlayServerParticle(
                resolved.particle, resolved.longDistance, new Vector3d(x, y, z),
                resolved.offset, resolved.speed, resolved.count));
    }

    public void emitAtPoints(Collection<User> viewers, @Nullable ParticleSpec spec, List<Vector3d> points) {
        if (spec == null || spec.isDisabled() || viewers.isEmpty() || points.isEmpty()) return;
        CachedSpec resolved = resolveSpec(spec);
        if (resolved == null) return;
        if (points.size() == 1) {
            dispatcher.broadcastSharedPacket(viewers, new WrapperPlayServerParticle(
                    resolved.particle, resolved.longDistance, points.getFirst(),
                    resolved.offset, resolved.speed, resolved.count));
            return;
        }
        List<PacketWrapper<?>> batch = new ArrayList<>(points.size());
        for (int i = 0, size = points.size(); i < size; i++) {
            batch.add(new WrapperPlayServerParticle(
                    resolved.particle, resolved.longDistance, points.get(i),
                    resolved.offset, resolved.speed, resolved.count));
        }
        dispatcher.broadcastSharedBatch(viewers, batch);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public void emitSingle(
            Collection<User> viewers,
            @Nullable String particleName,
            double x,
            double y,
            double z,
            Vector3f offset,
            float maxSpeed,
            int count
    ) {
        emitSingle(viewers, particleName, x, y, z, offset, maxSpeed, count, false, null);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public void emitSingle(
            Collection<User> viewers,
            @Nullable String particleName,
            double x,
            double y,
            double z,
            Vector3f offset,
            float maxSpeed,
            int count,
            boolean longDistance,
            @Nullable ParticleData data
    ) {
        if (viewers.isEmpty()) {
            return;
        }
        ParticleType<?> type = resolveParticleType(particleName);
        if (type == null) {
            return;
        }
        Particle particle = data != null ? new Particle(type, data) : new Particle(type);
        PacketWrapper<?> packet = new WrapperPlayServerParticle(
                particle,
                longDistance,
                new Vector3d(x, y, z),
                offset != null ? offset : DEFAULT_BLOCK_OFFSET,
                maxSpeed,
                Math.max(1, count)
        );
        dispatcher.broadcastSharedPacket(viewers, packet);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public void emitAtPoints(
            Collection<User> viewers,
            @Nullable String particleName,
            List<Vector3d> points,
            Vector3f offset,
            float maxSpeed,
            int count
    ) {
        emitAtPoints(viewers, particleName, points, offset, maxSpeed, count, false, null);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public void emitAtPoints(
            Collection<User> viewers,
            @Nullable String particleName,
            List<Vector3d> points,
            Vector3f offset,
            float maxSpeed,
            int count,
            boolean longDistance,
            @Nullable ParticleData data
    ) {
        if (viewers.isEmpty() || points.isEmpty()) {
            return;
        }
        ParticleType<?> type = resolveParticleType(particleName);
        if (type == null) {
            return;
        }
        Particle particle = data != null ? new Particle(type, data) : new Particle(type);
        Vector3f effectiveOffset = offset != null ? offset : DEFAULT_BLOCK_OFFSET;
        int amount = Math.max(1, count);
        if (points.size() == 1) {
            PacketWrapper<?> packet = new WrapperPlayServerParticle(
                    particle, longDistance, points.get(0), effectiveOffset, maxSpeed, amount
            );
            dispatcher.broadcastSharedPacket(viewers, packet);
            return;
        }
        List<PacketWrapper<?>> batch = new ArrayList<>(points.size());
        for (int i = 0, size = points.size(); i < size; i++) {
            batch.add(new WrapperPlayServerParticle(
                    particle, longDistance, points.get(i), effectiveOffset, maxSpeed, amount
            ));
        }
        dispatcher.broadcastSharedBatch(viewers, batch);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public void emitAtBlocks(Collection<User> viewers, @Nullable String particleName, List<BlockPos> points, int count) {
        if (viewers.isEmpty() || points.isEmpty() || particleName == null) {
            return;
        }
        ParticleType<?> type = resolveParticleType(particleName);
        if (type == null) {
            return;
        }
        Particle particle = new Particle(type);
        int amount = Math.max(1, count);
        if (points.size() == 1) {
            BlockPos p = points.getFirst();
            dispatcher.broadcastSharedPacket(viewers, new WrapperPlayServerParticle(
                    particle, false, new Vector3d(p.centerX(), p.y() + 1.0, p.centerZ()),
                    DEFAULT_BLOCK_OFFSET, 0.02f, amount));
            return;
        }
        List<PacketWrapper<?>> batch = new ArrayList<>(points.size());
        for (int i = 0, size = points.size(); i < size; i++) {
            BlockPos p = points.get(i);
            batch.add(new WrapperPlayServerParticle(
                    particle, false, new Vector3d(p.centerX(), p.y() + 1.0, p.centerZ()),
                    DEFAULT_BLOCK_OFFSET, 0.02f, amount));
        }
        dispatcher.broadcastSharedBatch(viewers, batch);
    }
}
