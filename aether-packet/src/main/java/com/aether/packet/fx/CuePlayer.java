package com.aether.packet.fx;

import com.aether.packet.PacketDispatcher;
import com.aether.packet.ParticleEmitter;
import com.aether.packet.SpatialViewerTracker;
import com.aether.packet.WorldSpatialGrid;
import com.aether.text.CuePriority;
import com.aether.text.ParticleSpec;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Compile-once VFX/SFX cue player gated by {@link FxBudget}, supporting PacketEvents
 * {@link ParticleEmitter} + {@link SpatialViewerTracker} delivery with automatic Paper fallback,
 * parametric particle shapes ({@code POINT}, {@code RING}, {@code HELIX}, {@code SPHERE}, {@code LINE}),
 * and MC 26.3 Registry sound resolution.
 */
public final class CuePlayer {

    private static final double TWO_PI = Math.PI * 2.0;
    private static final double FOUR_PI = Math.PI * 4.0;
    private static final double GOLDEN_ANGLE = Math.PI * (3.0 - Math.sqrt(5.0));
    public static final double DEFAULT_VIEWER_RADIUS = 32.0;

    public enum ParticleShape {
        POINT,
        RING,
        HELIX,
        SPHERE,
        LINE;

        public static ParticleShape parse(@Nullable String raw) {
            if (raw == null || raw.isBlank()) return POINT;
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "ring", "circle" -> RING;
                case "helix", "spiral" -> HELIX;
                case "sphere" -> SPHERE;
                case "line", "beam" -> LINE;
                default -> POINT;
            };
        }
    }

    public record ResolvedSound(@Nullable Sound sound, String fallbackKey) {}

    /** Pre-compiled static particle descriptor for zero-lookup hot-path playback. */
    public record CompiledParticleCue(
            CuePriority priority,
            Particle particle,
            String particleName,
            boolean packetSupported,
            @Nullable ParticleSpec staticPacketSpec,
            int staticPointCount,
            ParticleShape shape,
            int points,
            double radius,
            double speed,
            double height,
            double spread,
            boolean groundBelow,
            @Nullable Object staticParticleData
    ) {}

    private final FxBudget budget;
    private final @Nullable ParticleEmitter particleEmitter;
    private final @Nullable SpatialViewerTracker viewerTracker;

    public CuePlayer(FxBudget budget) {
        this(budget, null, null);
    }

    public CuePlayer(FxBudget budget, @Nullable PacketDispatcher dispatcher) {
        this(budget, dispatcher, null);
    }

    public CuePlayer(
            FxBudget budget,
            @Nullable PacketDispatcher dispatcher,
            @Nullable SpatialViewerTracker viewerTracker
    ) {
        this.budget = Objects.requireNonNull(budget, "budget");
        this.particleEmitter = dispatcher != null ? new ParticleEmitter(dispatcher) : null;
        this.viewerTracker = viewerTracker;
    }

    public FxBudget budget() {
        return budget;
    }

    public boolean supportsPacketParticle(@Nullable String lowerParticleName) {
        return lowerParticleName != null
                && particleEmitter != null
                && particleEmitter.resolveParticleType(lowerParticleName) != null;
    }

    /** Compiles a static particle cue once so repeated emissions reuse the cached {@link ParticleSpec}. */
    public CompiledParticleCue compileStaticParticle(
            CuePriority priority,
            Particle particle,
            ParticleShape shape,
            int points,
            double radius,
            double speed,
            double height,
            double spread,
            boolean groundBelow,
            @Nullable Object staticParticleData
    ) {
        String name = particle.name().toLowerCase(Locale.ROOT);
        boolean packetOk = supportsPacketParticle(name);
        int clampedPts = Math.max(1, points);
        ParticleSpec spec = null;
        int staticCount = -1;
        if (packetOk && !groundBelow) {
            if (shape != ParticleShape.POINT) {
                spec = buildPacketParticleSpec(particle, name, staticParticleData, 1, 0.0, speed);
            } else {
                staticCount = clampedPts;
                spec = buildPacketParticleSpec(particle, name, staticParticleData, clampedPts, spread, speed);
            }
        }
        return new CompiledParticleCue(
                priority != null ? priority : CuePriority.NORMAL,
                particle, name, packetOk, spec, staticCount,
                shape != null ? shape : ParticleShape.POINT,
                clampedPts, radius, speed, height, spread, groundBelow, staticParticleData
        );
    }

    /** Plays a pre-compiled static particle cue with zero compilation overhead. */
    public void playParticle(CompiledParticleCue cue, Location origin, @Nullable Location endPoint) {
        playParticle(
                cue.priority(), cue.particle(), cue.particleName(), cue.packetSupported(),
                cue.staticPacketSpec(), cue.staticPointCount(), cue.shape(),
                cue.points(), cue.radius(), cue.speed(), cue.height(), cue.spread(),
                cue.groundBelow(), cue.staticParticleData(), origin, endPoint, FxBudget.currentBucket()
        );
    }

    /** Hot-path particle emitter supporting dynamic per-invocation numbers alongside compile-time static caches. */
    public void playParticle(
            CuePriority priority,
            @Nullable Particle particle,
            @Nullable String staticParticleName,
            boolean staticPacketSupported,
            @Nullable ParticleSpec staticPacketSpec,
            int staticPointCount,
            ParticleShape shape,
            int requestedPoints,
            double radius,
            double speed,
            double height,
            double spread,
            boolean groundBelow,
            @Nullable Object staticParticleData,
            @Nullable Location origin,
            @Nullable Location endPoint,
            long tickBucket
    ) {
        if (origin == null || particle == null) return;
        World world = origin.getWorld();
        if (world == null) return;

        int reqPoints = Math.max(1, requestedPoints);
        int points = budget.allocatePoints(priority, reqPoints, tickBucket);
        if (points <= 0) return;

        Object extraData = groundBelow ? sampleGroundBelow(origin) : staticParticleData;
        double ox = origin.getX();
        double oy = origin.getY();
        double oz = origin.getZ();

        if (particleEmitter != null && viewerTracker != null) {
            String particleName = staticParticleName != null ? staticParticleName : particle.name().toLowerCase(Locale.ROOT);
            boolean packetOk = staticParticleName != null
                    ? staticPacketSupported
                    : particleEmitter.resolveParticleType(particleName) != null;
            if (packetOk) {
                List<User> viewers = nearbyViewers(world, ox, oy, oz, DEFAULT_VIEWER_RADIUS);
                if (viewers != null && !viewers.isEmpty()) {
                    if (shape == ParticleShape.POINT) {
                        ParticleSpec spec = (staticPacketSpec != null && points == staticPointCount)
                                ? staticPacketSpec
                                : buildPacketParticleSpec(particle, particleName, extraData, points, spread, speed);
                        if (spec != null) {
                            particleEmitter.emit(viewers, spec, ox, oy + 0.5, oz);
                            return;
                        }
                    } else {
                        ParticleSpec spec = staticPacketSpec != null
                                ? staticPacketSpec
                                : buildPacketParticleSpec(particle, particleName, extraData, 1, 0.0, speed);
                        if (spec != null) {
                            List<Vector3d> shapePoints = buildShapePoints(
                                    shape, points, ox, oy, oz, radius, height, origin, endPoint);
                            particleEmitter.emitAtPoints(viewers, spec, shapePoints);
                            return;
                        }
                    }
                }
            }
        }

        switch (shape) {
            case RING -> {
                double step = TWO_PI / points;
                for (int i = 0; i < points; i++) {
                    double a = i * step;
                    spawnSafe(world, particle, ox + Math.cos(a) * radius, oy + 0.15, oz + Math.sin(a) * radius, 1, 0, 0, 0, speed, extraData);
                }
            }
            case HELIX -> {
                int denom = Math.max(1, points - 1);
                for (int i = 0; i < points; i++) {
                    double t = (double) i / denom;
                    double a = t * FOUR_PI;
                    spawnSafe(world, particle, ox + Math.cos(a) * radius, oy + t * height, oz + Math.sin(a) * radius, 1, 0, 0, 0, speed, extraData);
                }
            }
            case SPHERE -> {
                int denom = Math.max(1, points - 1);
                for (int i = 0; i < points; i++) {
                    double y = 1.0 - (i / (double) denom) * 2.0;
                    double r = Math.sqrt(Math.max(0.0, 1.0 - y * y));
                    double theta = GOLDEN_ANGLE * i;
                    spawnSafe(world, particle, ox + Math.cos(theta) * r * radius, oy + 1.0 + y * radius, oz + Math.sin(theta) * r * radius, 1, 0, 0, 0, speed, extraData);
                }
            }
            case LINE -> {
                double toX, toY, toZ;
                if (endPoint != null) {
                    toX = endPoint.getX();
                    toY = endPoint.getY();
                    toZ = endPoint.getZ();
                } else {
                    var dir = origin.getDirection();
                    double len = Math.max(2.0, radius);
                    toX = ox + dir.getX() * len;
                    toY = oy + dir.getY() * len;
                    toZ = oz + dir.getZ() * len;
                }
                int denom = Math.max(1, points - 1);
                double dx = (toX - ox) / denom;
                double dy = (toY - oy) / denom;
                double dz = (toZ - oz) / denom;
                for (int i = 0; i < points; i++) {
                    spawnSafe(world, particle, ox + dx * i, oy + dy * i, oz + dz * i, 1, 0, 0, 0, speed, extraData);
                }
            }
            case POINT -> spawnSafe(world, particle, ox, oy + 0.5, oz, points, spread, spread, spread, speed, extraData);
        }
    }

    public void playSound(@Nullable ResolvedSound sound, @Nullable Location origin, float volume, float pitch) {
        if (origin == null || sound == null || (sound.sound() == null && sound.fallbackKey().isEmpty())) return;
        World world = origin.getWorld();
        if (world == null) return;
        if (sound.sound() != null) {
            world.playSound(origin, sound.sound(), volume, pitch);
        } else {
            world.playSound(origin, sound.fallbackKey(), volume, pitch);
        }
    }

    public @Nullable List<User> nearbyViewers(World world, double x, double y, double z) {
        return nearbyViewers(world, x, y, z, DEFAULT_VIEWER_RADIUS);
    }

    public @Nullable List<User> nearbyViewers(World world, double x, double y, double z, double radius) {
        SpatialViewerTracker tracker = this.viewerTracker;
        if (tracker == null) return null;
        UUID worldId = world.getUID();
        if (worldId == null) return List.of();
        List<WorldSpatialGrid.ViewerEntry> entries = tracker.queryNearbyViewers(worldId, x, y, z, radius);
        if (entries.isEmpty()) return List.of();
        List<User> users = new ArrayList<>(entries.size());
        for (int i = 0, size = entries.size(); i < size; i++) {
            WorldSpatialGrid.ViewerEntry entry = entries.get(i);
            if (entry != null && entry.user() != null) {
                users.add(entry.user());
            }
        }
        return users;
    }

    public static @Nullable ParticleSpec buildPacketParticleSpec(
            Particle particle,
            String particleName,
            @Nullable Object extraData,
            int count,
            double spread,
            double speed
    ) {
        Class<?> dataType = particle.getDataType();
        Color dustColor = null;
        float dustSize = 1.0f;
        Material blockMaterial = null;
        if (dataType == Void.class) {
            // no extra payload
        } else if (dataType == Particle.DustOptions.class && extraData instanceof Particle.DustOptions dust) {
            dustColor = dust.getColor();
            dustSize = dust.getSize();
        } else if (dataType == BlockData.class && extraData instanceof BlockData blockData) {
            blockMaterial = blockData.getMaterial();
        } else {
            return null;
        }
        return new ParticleSpec(particleName, count, spread, spread, spread, speed, false,
                dustColor, dustSize, blockMaterial, null);
    }

    public static @Nullable Particle resolveParticle(@Nullable String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return Particle.valueOf(raw.trim().toUpperCase(Locale.ROOT).replace('-', '_'));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    public static @Nullable ResolvedSound parseSound(@Nullable String raw) {
        if (raw == null || raw.isBlank()) return null;
        String trimmed = raw.trim();
        Sound sound = null;
        if (Bukkit.getServer() != null) {
            String keyStr = trimmed.toLowerCase(Locale.ROOT);
            if (!keyStr.contains(".")) keyStr = keyStr.replace('_', '.');
            NamespacedKey key = keyStr.contains(":") ? NamespacedKey.fromString(keyStr) : NamespacedKey.minecraft(keyStr);
            if (key != null) {
                sound = RegistryAccess.registryAccess().getRegistry(RegistryKey.SOUND_EVENT).get(key);
            }
        }
        return new ResolvedSound(sound, trimmed.toLowerCase(Locale.ROOT).replace('_', '.'));
    }

    public static List<Vector3d> buildShapePoints(
            ParticleShape shape,
            int points,
            double ox,
            double oy,
            double oz,
            double radius,
            double height,
            Location origin,
            @Nullable Location endPoint
    ) {
        List<Vector3d> out = new ArrayList<>(points);
        switch (shape) {
            case RING -> {
                double step = TWO_PI / points;
                for (int i = 0; i < points; i++) {
                    double a = i * step;
                    out.add(new Vector3d(ox + Math.cos(a) * radius, oy + 0.15, oz + Math.sin(a) * radius));
                }
            }
            case HELIX -> {
                int denom = Math.max(1, points - 1);
                for (int i = 0; i < points; i++) {
                    double t = (double) i / denom;
                    double a = t * FOUR_PI;
                    out.add(new Vector3d(ox + Math.cos(a) * radius, oy + t * height, oz + Math.sin(a) * radius));
                }
            }
            case SPHERE -> {
                int denom = Math.max(1, points - 1);
                for (int i = 0; i < points; i++) {
                    double y = 1.0 - (i / (double) denom) * 2.0;
                    double r = Math.sqrt(Math.max(0.0, 1.0 - y * y));
                    double theta = GOLDEN_ANGLE * i;
                    out.add(new Vector3d(ox + Math.cos(theta) * r * radius, oy + 1.0 + y * radius,
                            oz + Math.sin(theta) * r * radius));
                }
            }
            case LINE -> {
                double toX, toY, toZ;
                if (endPoint != null) {
                    toX = endPoint.getX();
                    toY = endPoint.getY();
                    toZ = endPoint.getZ();
                } else {
                    var dir = origin.getDirection();
                    double len = Math.max(2.0, radius);
                    toX = ox + dir.getX() * len;
                    toY = oy + dir.getY() * len;
                    toZ = oz + dir.getZ() * len;
                }
                int denom = Math.max(1, points - 1);
                double dx = (toX - ox) / denom;
                double dy = (toY - oy) / denom;
                double dz = (toZ - oz) / denom;
                for (int i = 0; i < points; i++) {
                    out.add(new Vector3d(ox + dx * i, oy + dy * i, oz + dz * i));
                }
            }
            case POINT -> out.add(new Vector3d(ox, oy + 0.5, oz));
        }
        return out;
    }

    private static BlockData sampleGroundBelow(Location origin) {
        BlockData below = origin.getWorld().getBlockData(origin.getBlockX(), (int) Math.floor(origin.getY() - 0.6), origin.getBlockZ());
        return below.getMaterial().isAir() ? Material.STONE.createBlockData() : below;
    }

    private static void spawnSafe(World w, Particle p, double x, double y, double z, int count,
                                  double ox, double oy, double oz, double speed, @Nullable Object data) {
        if (p.getDataType() == Void.class) {
            w.spawnParticle(p, x, y, z, count, ox, oy, oz, speed);
        } else if (data != null && p.getDataType().isInstance(data)) {
            w.spawnParticle(p, x, y, z, count, ox, oy, oz, speed, data);
        }
    }
}
