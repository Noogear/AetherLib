package com.aether.trigger.builtin;

import com.aether.item.RegistryKeys;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.runtime.spatial.AsyncSpatialEngine;
import com.aether.runtime.spatial.PlayerPose;
import com.aether.trigger.bus.FactExtractor;
import com.aether.trigger.bus.MutableSignal;
import com.aether.trigger.bus.TriggerBus;
import com.aether.trigger.bus.TriggerSignal;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

public final class SpatialRegionChannel implements AutoCloseable {
    public static final String REACH = "spatial:reach_location";
    public static final String ENTER = "spatial:enter_region";
    public static final String LEAVE = "spatial:leave_region";

    private static final Set<String> KEYS = Set.of(TriggerSignal.OBJECTIVE, "world", "x", "y", "z");

    private static final FactExtractor<String> EXTRACTOR = new FactExtractor<>() {
        @Override
        public @Nullable Object raw(String objectiveId, MutableSignal signal, String key) {
            Player actor = signal.actor();
            return switch (key) {
                case TriggerSignal.OBJECTIVE -> objectiveId;
                case "world" -> actor != null ? actor.getWorld() : null;
                case "x" -> actor != null ? actor.getX() : null;
                case "y" -> actor != null ? actor.getY() : null;
                case "z" -> actor != null ? actor.getZ() : null;
                default -> null;
            };
        }

        @Override
        public double numeric(String objectiveId, MutableSignal signal, String key) {
            Player actor = signal.actor();
            if (actor == null) return Double.NaN;
            return switch (key) {
                case "x" -> actor.getX();
                case "y" -> actor.getY();
                case "z" -> actor.getZ();
                default -> Double.NaN;
            };
        }

        @Override
        public @Nullable String string(String objectiveId, MutableSignal signal, String key) {
            Player actor = signal.actor();
            return switch (key) {
                case TriggerSignal.OBJECTIVE -> objectiveId;
                case "x" -> actor != null ? Integer.toString((int) Math.floor(actor.getX())) : null;
                case "y" -> actor != null ? Integer.toString((int) Math.floor(actor.getY())) : null;
                case "z" -> actor != null ? Integer.toString((int) Math.floor(actor.getZ())) : null;
                default -> RegistryKeys.format(raw(objectiveId, signal, key));
            };
        }

        @Override
        public Set<String> keys() {
            return KEYS;
        }
    };

    @FunctionalInterface
    public interface RegionResolver {
        Predicate<PlayerPose> resolve(String world, String regionName, Map<String, ?> params);
    }

    private final Plugin host;
    private final TriggerBus bus;
    private final ConcurrentHashMap<String, Map<String, Target>> worlds = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<RegionResolver> regionResolvers = new CopyOnWriteArrayList<>();
    private AsyncSpatialEngine engine;
    private AsyncSpatialEngine.Handle handle;
    private boolean closed;

    private record Target(String trigger, Predicate<PlayerPose> inRegion, Set<UUID> inside) {}

    public SpatialRegionChannel(Plugin host, TriggerBus bus) {
        this.host = host;
        this.bus = bus;
    }

    public AutoCloseable registerRegionResolver(Plugin owner, RegionResolver resolver) {
        Objects.requireNonNull(resolver);
        regionResolvers.add(resolver);
        if (owner == null) {
            return () -> regionResolvers.remove(resolver);
        }
        var hub = AetherServiceHub.forPlugin(owner);
        class Registration implements AutoCloseable {
            @Override
            public void close() {
                regionResolvers.remove(resolver);
                hub.forget(owner, this);
            }
        }
        var registration = new Registration();
        try {
            return hub.track(owner, registration);
        } catch (RuntimeException error) {
            registration.close();
            throw error;
        }
    }

    public synchronized TriggerBus.Subscription register(String objective, String trigger, Map<String, ?> params) {
        if (closed) throw new IllegalStateException("Spatial trigger channel is closed");
        String worldName = Objects.toString(params.get("world"), "").toLowerCase(Locale.ROOT);
        if (worldName.isBlank()) throw new IllegalArgumentException("Missing spatial objective world");
        Target target = new Target(trigger, compile(worldName, trigger, params, regionResolvers), ConcurrentHashMap.newKeySet());
        worlds.compute(worldName, (_, entries) -> {
            var updated = entries == null ? new HashMap<String, Target>() : new HashMap<>(entries);
            if (updated.putIfAbsent(objective, target) != null) {
                throw new IllegalArgumentException("Duplicate spatial objective: " + objective);
            }
            return Map.copyOf(updated);
        });
        if (handle == null) {
            engine = AsyncSpatialEngine.sharedOrLocal(host);
            handle = engine.subscribeAsync(host, 0, 250, null, this::onPose);
        }
        return () -> remove(worldName, objective, target);
    }

    private synchronized void remove(String world, String id, Target target) {
        worlds.computeIfPresent(world, (_, entries) -> {
            var updated = new HashMap<>(entries);
            updated.remove(id, target);
            return updated.isEmpty() ? null : Map.copyOf(updated);
        });
        if (worlds.isEmpty() && handle != null) {
            handle.close();
            handle = null;
        }
    }

    private void onPose(PlayerPose pose) {
        UUID player = pose.playerId();
        String world = pose.worldKey();
        if ((pose.flags() & PlayerPose.FLAG_WORLD_CHANGE) != 0) {
            exitOtherWorlds(player, world);
        }
        var entries = worlds.get(world);
        if (entries == null) return;
        entries.forEach((id, target) -> {
            if (!target.inRegion.test(pose)) {
                if (target.inside.remove(player) && LEAVE.equals(target.trigger) && bus.demand(LEAVE) > 0) {
                    emitLeave(world, id, target, player);
                }
                return;
            }
            if (!target.inside.add(player)) return;
            if (LEAVE.equals(target.trigger) || bus.demand(target.trigger) == 0) return;
            engine.runOnPlayer(host, player, actor -> {
                var current = worlds.get(world);
                if (current == null || current.get(id) != target || !target.inside.contains(player)) return;
                bus.publish(target.trigger, actor, null, 1.0, id, EXTRACTOR);
            }, () -> {});
        });
    }

    private void exitOtherWorlds(UUID player, String currentWorld) {
        boolean hasLeaveDemand = bus.demand(LEAVE) > 0;
        worlds.forEach((worldName, targets) -> {
            if (worldName.equals(currentWorld)) return;
            targets.forEach((id, target) -> {
                if (target.inside.remove(player) && hasLeaveDemand && LEAVE.equals(target.trigger)) {
                    emitLeave(worldName, id, target, player);
                }
            });
        });
    }

    private void emitLeave(String world, String id, Target target, UUID player) {
        engine.runOnPlayer(host, player, actor -> {
            var current = worlds.get(world);
            if (current == null || current.get(id) != target || target.inside.contains(player)) return;
            bus.publish(LEAVE, actor, null, 1.0, id, EXTRACTOR);
        }, () -> {});
    }

    public void forget(UUID player) {
        worlds.values().forEach(targets -> targets.values().forEach(target -> target.inside.remove(player)));
    }

    public static boolean isSpatial(@Nullable String trigger) {
        return REACH.equals(trigger) || ENTER.equals(trigger) || LEAVE.equals(trigger);
    }

    public static void validateParams(String trigger, Map<String, ?> params) {
        if (!isSpatial(trigger)) {
            throw new IllegalArgumentException("Invalid spatial trigger: " + trigger);
        }
        Objects.requireNonNull(params, "params");
        String worldName = Objects.toString(params.get("world"), "").trim();
        if (worldName.isBlank()) {
            throw new IllegalArgumentException("Missing spatial objective world");
        }
        if (REACH.equals(trigger)) {
            number(params.get("x"));
            number(params.get("y"));
            number(params.get("z"));
            double radius = number(params.get("radius"));
            if (radius < 0 || !Double.isFinite(radius * radius)) {
                throw new IllegalArgumentException("Invalid spatial radius");
            }
            return;
        }
        Object rawRegion = params.get("region");
        if (rawRegion != null && !rawRegion.toString().isBlank()) {
            return;
        }
        var min = vector(params.get("min"));
        var max = vector(params.get("max"));
        if (min[0] > max[0] || min[1] > max[1] || min[2] > max[2]) {
            throw new IllegalArgumentException("Spatial minimum exceeds maximum");
        }
    }

    static Predicate<PlayerPose> compile(String trigger, Map<String, ?> params) {
        return compile("", trigger, params, List.of());
    }

    static Predicate<PlayerPose> compile(String worldName, String trigger, Map<String, ?> params,
                                         List<RegionResolver> resolvers) {
        if (trigger.equals(REACH)) {
            double x = number(params.get("x"));
            double y = number(params.get("y"));
            double z = number(params.get("z"));
            double radius = number(params.get("radius"));
            if (radius < 0 || !Double.isFinite(radius * radius)) throw new IllegalArgumentException("Invalid spatial radius");
            double radiusSquared = radius * radius;
            return pose -> {
                double dx = pose.x() - x;
                double dy = pose.y() - y;
                double dz = pose.z() - z;
                return dx * dx + dy * dy + dz * dz <= radiusSquared;
            };
        }
        if (!trigger.equals(ENTER) && !trigger.equals(LEAVE)) {
            throw new IllegalArgumentException("Invalid spatial trigger: " + trigger);
        }
        Object rawRegion = params.get("region");
        if (rawRegion != null && !rawRegion.toString().isBlank()) {
            String regionName = rawRegion.toString().trim();
            for (RegionResolver resolver : resolvers) {
                Predicate<PlayerPose> predicate = resolver.resolve(worldName, regionName, params);
                if (predicate != null) return predicate;
            }
            throw new IllegalArgumentException("No region resolver registered for region: " + regionName);
        }
        var min = vector(params.get("min"));
        var max = vector(params.get("max"));
        if (min[0] > max[0] || min[1] > max[1] || min[2] > max[2]) {
            throw new IllegalArgumentException("Spatial minimum exceeds maximum");
        }
        return pose -> pose.x() >= min[0] && pose.x() <= max[0]
                && pose.y() >= min[1] && pose.y() <= max[1] && pose.z() >= min[2] && pose.z() <= max[2];
    }

    private static double[] vector(Object raw) {
        if (!(raw instanceof List<?> values) || values.size() != 3) {
            throw new IllegalArgumentException("Expected three spatial coordinates");
        }
        return new double[]{number(values.get(0)), number(values.get(1)), number(values.get(2))};
    }

    private static double number(Object value) {
        if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())) {
            throw new IllegalArgumentException("Invalid spatial coordinate: " + value);
        }
        return number.doubleValue();
    }

    @Override
    public synchronized void close() {
        closed = true;
        worlds.clear();
        regionResolvers.clear();
        if (handle != null) handle.close();
        handle = null;
    }
}
