package com.aether.packet;

import com.aether.runtime.spatial.AsyncSpatialEngine;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.runtime.spatial.PlayerPose;
import com.github.retrooper.packetevents.protocol.player.User;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

public final class ChunkSpatialVisibilityIndex<K, T> {
    private static final Set<ChunkSpatialVisibilityIndex<?, ?>> ATTACHED = ConcurrentHashMap.newKeySet();

    public static long nodeCount(VisibilityMode mode) {
        long count = 0;
        for (var index : ATTACHED) count += index.countNodes(mode);
        return count;
    }

    private long countNodes(VisibilityMode mode) {
        Config rules = config;
        return nodes.values().stream().filter(node -> adapter.mode(node.value, rules.mode()) == mode).count();
    }

    public interface Adapter<K, T> {
        K idOf(T node);
        String worldOf(T node);
        double xOf(T node);
        double yOf(T node);
        double zOf(T node);
        default VisibilityMode mode(T node, VisibilityMode configured) { return configured; }
        default double primaryRadius(T node, double configured) { return configured; }
        default boolean horizontalDistanceOnly() { return false; }
        default boolean canViewPrimary(T node, UUID id) { return true; }
        default boolean canViewSecondary(T node, UUID id) { return false; }
        void onEnterPrimary(T node, UUID id, @Nullable User user);
        void onLeavePrimary(T node, UUID id, @Nullable User user);
        default void onEnterSecondary(T node, UUID id, @Nullable User user) {}
        default void onLeaveSecondary(T node, UUID id, @Nullable User user) {}
        default void onFirstViewer(T node) {}
    }

    public record ViewerPosition(String world, double x, double y, double z) {}
    private record ChunkRef(String world, long key) {}
    private record Range(double distance, double movement, double hysteresis) {
        Range {
            if (!Double.isFinite(distance) || !Double.isFinite(movement) || !Double.isFinite(hysteresis)
                    || distance < 0 || movement < 0 || hysteresis < 0) throw new IllegalArgumentException("Invalid visibility range");
        }
    }
    private record Config(VisibilityMode mode, Range primary, Range secondary) {}

    private final Adapter<K, T> adapter;
    private final Map<K, Node> nodes = new ConcurrentHashMap<>();
    private final Map<String, ConcurrentHashMap<Long, List<Node>>> chunksByWorld = new ConcurrentHashMap<>();
    private final Map<UUID, Viewer> viewers = new ConcurrentHashMap<>();
    private final AtomicInteger nearRadiusNodeCount = new AtomicInteger();
    private volatile Config config = new Config(VisibilityMode.NEAR_RADIUS, new Range(48, 1.5, 3), new Range(0, 0, 0));
    private volatile AsyncSpatialEngine engine;
    private volatile PaperChunkVisibilityBridge bridge;

    public ChunkSpatialVisibilityIndex(Adapter<K, T> adapter) { this.adapter = adapter; }

    public PaperChunkVisibilityBridge.Handle attach(Plugin owner, PaperChunkVisibilityBridge bridge, boolean trackNear) {
        this.bridge = bridge;
        engine = AsyncSpatialEngine.sharedOrLocal(owner);
        var chunks = bridge.subscribe(owner, this::onChunk, this::removeOnShard);
        var poses = trackNear ? engine.subscribeAsync(owner, 0, 0, null, this::onPose) : null;
        ATTACHED.add(this);
        var hub = AetherServiceHub.forPlugin(owner);
        return hub.track(owner, new PaperChunkVisibilityBridge.Handle() {
            @Override public void close() {
                ATTACHED.remove(ChunkSpatialVisibilityIndex.this);
                chunks.close();
                if (poses != null) poses.close();
                hub.forget(owner, this);
            }
        });
    }

    public void configure(VisibilityMode mode, double primaryRadius, double secondaryRadius, double primaryMoveThreshold,
                          double secondaryMoveThreshold, double primaryHysteresis, double secondaryHysteresis) {
        Config next = new Config(mode, new Range(primaryRadius, primaryMoveThreshold, primaryHysteresis),
                new Range(secondaryRadius, secondaryMoveThreshold, secondaryHysteresis));
        config = next;
        recountNearRadiusNodes(next);
        viewers.keySet().forEach(id -> execute(id, () -> {
            var viewer = viewers.get(id);
            if (viewer != null) reconcile(viewer, true);
        }));
        nodes.values().forEach(this::refresh);
    }

    private void recountNearRadiusNodes(Config rules) {
        int near = 0;
        for (var node : nodes.values()) {
            boolean isNear = adapter.mode(node.value, rules.mode()) == VisibilityMode.NEAR_RADIUS;
            node.countedNear = isNear;
            if (isNear) near++;
        }
        nearRadiusNodeCount.set(near);
    }

    private void syncNodeModeCount(Node node, Config rules) {
        boolean isNear = adapter.mode(node.value, rules.mode()) == VisibilityMode.NEAR_RADIUS;
        if (node.countedNear != isNear) {
            node.countedNear = isNear;
            if (isNear) nearRadiusNodeCount.incrementAndGet();
            else nearRadiusNodeCount.updateAndGet(c -> Math.max(0, c - 1));
        }
    }

    public void register(T value) {
        var node = new Node(value);
        Node old = nodes.put(node.id, node);
        if (old != null) removeNode(old);
        if (adapter.mode(node.value, config.mode()) == VisibilityMode.NEAR_RADIUS) {
            node.countedNear = true;
            nearRadiusNodeCount.incrementAndGet();
        }
        chunksByWorld.computeIfAbsent(node.chunk.world(), ignored -> new ConcurrentHashMap<>())
                .compute(node.chunk.key(), (key, current) -> {
                    var copy = current == null ? new ArrayList<Node>(1) : new ArrayList<>(current);
                    copy.add(node);
                    return List.copyOf(copy);
                });
        if (nodes.get(node.id) != node) {
            removeNode(node);
            return;
        }
        refresh(node);
    }

    public @Nullable T unregister(K id) {
        var node = nodes.remove(id);
        if (node == null) return null;
        removeNode(node);
        return node.value;
    }

    private void removeNode(Node node) {
        if (node.countedNear) {
            node.countedNear = false;
            nearRadiusNodeCount.updateAndGet(c -> Math.max(0, c - 1));
        }
        var worldChunks = chunksByWorld.get(node.chunk.world());
        if (worldChunks != null) {
            worldChunks.computeIfPresent(node.chunk.key(), (key, previous) -> {
                var copy = new ArrayList<>(previous);
                copy.remove(node);
                return copy.isEmpty() ? null : List.copyOf(copy);
            });
            if (worldChunks.isEmpty()) {
                chunksByWorld.remove(node.chunk.world(), worldChunks);
            }
        }
        refresh(node);
    }

    public @Nullable T get(K id) {
        var node = nodes.get(id);
        return node == null ? null : node.value;
    }

    public void refreshNodeForWorld(K id) {
        var node = nodes.get(id);
        if (node != null) {
            syncNodeModeCount(node, config);
            refresh(node);
        }
    }

    private void refresh(Node node) {
        var subscribed = bridge;
        Set<UUID> ids = new HashSet<>(node.primary);
        if (subscribed == null) ids.addAll(viewers.keySet());
        else ids.addAll(subscribed.viewers(node.chunk.world(), node.chunk.key()));
        for (UUID id : ids) execute(id, () -> {
            var viewer = viewers.get(id);
            if (viewer != null && viewer.world.equals(node.chunk.world())) reconcileNode(viewer, node, config);
            else if (subscribed != null && subscribed.isSent(id, node.chunk.world(), node.chunk.key())) {
                reconcileNode(viewer(id, node.chunk.world(), AetherNettyIngress.user(id)), node, config);
            }
        });
    }

    private void execute(UUID id, Runnable task) {
        var spatial = engine;
        if (spatial == null) task.run();
        else spatial.execute(id, task);
    }

    void onChunk(UUID id, String world, long key, boolean sent) {
        var worldChunks = chunksByWorld.get(world);
        if (worldChunks == null) return;
        var bucket = worldChunks.get(key);
        if (bucket == null) return;
        var existing = viewers.get(id);
        User user = (existing != null && existing.user != null && existing.world.equals(world))
                ? existing.user : AetherNettyIngress.user(id);
        var viewer = sent ? viewer(id, world, user) : existing;
        if (viewer == null || !viewer.world.equals(world)) return;
        Config rules = config;
        for (var node : bucket) {
            if (sent) reconcileNode(viewer, node, rules);
            else leave(viewer, node);
        }
    }

    private void onPose(PlayerPose pose) {
        UUID id = pose.playerId();
        var existing = viewers.get(id);
        User user = (!pose.authoritative() && existing != null && existing.user != null
                && existing.world.equals(pose.worldKey()))
                ? existing.user : AetherNettyIngress.user(id);
        updateViewer(id, pose.worldKey(), pose.x(), pose.y(), pose.z(), user, pose.authoritative());
    }

    void updateViewer(UUID id, String world, double x, double y, double z, @Nullable User user, boolean force) {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return;
        String key = world.toLowerCase(Locale.ROOT);
        var viewer = viewer(id, key, user);
        if (viewer.position == null) force = true;
        viewer.position = new ViewerPosition(key, x, y, z);
        reconcile(viewer, force);
    }

    private Viewer viewer(UUID id, String world, @Nullable User user) {
        var viewer = viewers.get(id);
        if (viewer == null || !viewer.world.equals(world) || user != null && user != viewer.user) {
            removeOnShard(id);
            viewer = new Viewer(id, world, user);
            viewers.put(id, viewer);
        }
        return viewer;
    }

    public @Nullable ViewerPosition viewerPosition(UUID id) {
        var viewer = viewers.get(id);
        return viewer == null ? null : viewer.position;
    }

    public Collection<User> nearbyUsers(String world, double x, double y, double z, double radius) {
        String key = world.toLowerCase(Locale.ROOT);
        double max = radius * radius;
        List<User> result = new ArrayList<>();
        for (var viewer : viewers.values()) {
            var at = viewer.position;
            if (viewer.user != null && at != null && at.world().equals(key)
                    && distanceSquared(at, x, y, z, false) <= max) result.add(viewer.user);
        }
        return result;
    }

    public List<UUID> candidateViewers(K id) {
        var node = nodes.get(id);
        var visibility = bridge;
        if (node == null || visibility == null) return List.of();
        Config rules = config;
        double distance = adapter.primaryRadius(node.value, rules.primary().distance());
        boolean chunkOnly = adapter.mode(node.value, rules.mode()) == VisibilityMode.CHUNK_ONLY;
        List<UUID> ids = new ArrayList<>();
        for (UUID viewerId : visibility.viewers(node.chunk.world(), node.chunk.key())) {
            var viewer = viewers.get(viewerId);
            if (chunkOnly || viewer != null && within(viewer, node, distance, rules.primary().hysteresis())) ids.add(viewerId);
        }
        return ids;
    }

    public void executeForViewer(UUID id, Runnable task) { execute(id, task); }

    public void removePlayer(UUID id) { execute(id, () -> removeOnShard(id)); }

    private void removeOnShard(UUID id) {
        var viewer = viewers.remove(id);
        if (viewer == null) return;
        for (var node : List.copyOf(viewer.primary)) leave(viewer, node);
    }

    public boolean hasPrimaryViewers(K id) { return primaryViewerCount(id) != 0; }
    public int primaryViewerCount(K id) {
        var node = nodes.get(id);
        return node == null ? 0 : node.primaryCount.get();
    }

    public boolean isPrimaryViewer(K nodeId, UUID playerId, User user) {
        var node = nodes.get(nodeId);
        return node != null && node.primaryUsers.get(playerId) == user;
    }

    public boolean isSecondaryViewer(K nodeId, UUID playerId, User user) {
        var node = nodes.get(nodeId);
        return node != null && node.secondaryUsers.get(playerId) == user;
    }

    public Collection<User> primaryViewers(K id) {
        var node = nodes.get(id);
        return node == null ? List.of() : node.primaryUsers.values();
    }

    public Collection<User> secondaryViewers(K id) {
        var node = nodes.get(id);
        return node == null ? List.of() : node.secondaryUsers.values();
    }

    public void clear() {
        for (K id : List.copyOf(nodes.keySet())) unregister(id);
        for (UUID id : viewers.keySet()) removePlayer(id);
    }

    private void reconcile(Viewer viewer, boolean force) {
        ViewerPosition at = viewer.position;
        if (at == null || nodes.isEmpty()) return;
        Config rules = config;
        boolean hasNear = nearRadiusNodeCount.get() > 0;
        boolean hasSecondary = rules.secondary().distance() > 0;
        if (!hasNear && !hasSecondary) return;
        double movement = !hasNear ? rules.secondary().movement()
                : !hasSecondary ? rules.primary().movement()
                : Math.min(rules.primary().movement(), rules.secondary().movement());
        var last = viewer.reconciled;
        int cx = chunk(at.x()), cz = chunk(at.z());
        if (!force && last != null && chunk(last.x()) == cx && chunk(last.z()) == cz
                && distanceSquared(at, last.x(), last.y(), last.z(), adapter.horizontalDistanceOnly()) < movement * movement) return;
        viewer.reconciled = at;
        if (!viewer.primary.isEmpty()) {
            for (var node : List.copyOf(viewer.primary)) {
                if (hasSecondary || adapter.mode(node.value, rules.mode()) != VisibilityMode.CHUNK_ONLY) {
                    reconcileNode(viewer, node, rules);
                }
            }
        }
        if (!hasNear) return;
        var worldChunks = chunksByWorld.get(viewer.world);
        if (worldChunks == null || worldChunks.isEmpty()) return;
        double distance = rules.primary().distance();
        int radius = (int) Math.ceil(distance / 16);
        if (radius == 0) return;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                var bucket = worldChunks.get(pack(cx + dx, cz + dz));
                if (bucket == null) continue;
                for (var node : bucket) {
                    if (!viewer.primary.contains(node) && adapter.mode(node.value, rules.mode()) == VisibilityMode.NEAR_RADIUS) {
                        reconcileNode(viewer, node, rules);
                    }
                }
            }
        }
    }

    private void reconcileNode(Viewer viewer, Node node, Config rules) {
        var subscribed = bridge;
        boolean shown = viewer.primary.contains(node);
        boolean eligible = nodes.get(node.id) == node && viewer.world.equals(node.chunk.world())
                && (subscribed == null || viewer.user != null && subscribed.isSent(viewer.id, viewer.world, node.chunk.key()))
                && adapter.canViewPrimary(node.value, viewer.id);
        if (eligible && adapter.mode(node.value, rules.mode()) == VisibilityMode.NEAR_RADIUS) {
            eligible = within(viewer, node, adapter.primaryRadius(node.value, rules.primary().distance()),
                    shown ? rules.primary().hysteresis() : 0);
        }
        if (!eligible) {
            if (shown) leave(viewer, node);
            return;
        }
        if (!shown) {
            viewer.primary.add(node);
            node.primary.add(viewer.id);
            if (viewer.user != null) node.primaryUsers.put(viewer.id, viewer.user);
            int previous = node.primaryCount.getAndIncrement();
            adapter.onEnterPrimary(node.value, viewer.id, viewer.user);
            if (previous == 0) adapter.onFirstViewer(node.value);
        }
        boolean secondary = viewer.secondary.contains(node);
        if (within(viewer, node, rules.secondary().distance(), secondary ? rules.secondary().hysteresis() : 0)
                && adapter.canViewSecondary(node.value, viewer.id)) {
            if (viewer.secondary.add(node)) {
                if (viewer.user != null) node.secondaryUsers.put(viewer.id, viewer.user);
                adapter.onEnterSecondary(node.value, viewer.id, viewer.user);
            }
        } else if (secondary) {
            leaveSecondary(viewer, node);
        }
    }

    private boolean within(Viewer viewer, Node node, double distance, double hysteresis) {
        var at = viewer.position;
        double limit = distance + hysteresis;
        return at != null && distance > 0 && distanceSquared(at, node.x, node.y, node.z,
                adapter.horizontalDistanceOnly()) <= limit * limit;
    }

    private void leave(Viewer viewer, Node node) {
        if (!viewer.primary.remove(node)) return;
        leaveSecondary(viewer, node);
        node.primary.remove(viewer.id);
        node.primaryUsers.remove(viewer.id);
        node.primaryCount.decrementAndGet();
        adapter.onLeavePrimary(node.value, viewer.id, viewer.user);
    }

    private void leaveSecondary(Viewer viewer, Node node) {
        if (viewer.secondary.remove(node)) {
            node.secondaryUsers.remove(viewer.id);
            adapter.onLeaveSecondary(node.value, viewer.id, viewer.user);
        }
    }

    private static double distanceSquared(ViewerPosition at, double x, double y, double z, boolean horizontal) {
        double dx = at.x() - x, dy = horizontal ? 0 : at.y() - y, dz = at.z() - z;
        return dx * dx + dy * dy + dz * dz;
    }

    private static int chunk(double at) { return (int) Math.floor(at) >> 4; }
    private static long pack(int x, int z) { return (x & 0xffffffffL) | ((long) z << 32); }

    private final class Node {
        final T value;
        final K id;
        final double x, y, z;
        final ChunkRef chunk;
        final Set<UUID> primary = ConcurrentHashMap.newKeySet();
        final Map<UUID, User> primaryUsers = new ConcurrentHashMap<>();
        final Map<UUID, User> secondaryUsers = new ConcurrentHashMap<>();
        final AtomicInteger primaryCount = new AtomicInteger();
        volatile boolean countedNear;

        Node(T value) {
            this.value = value;
            id = adapter.idOf(value);
            x = adapter.xOf(value);
            y = adapter.yOf(value);
            z = adapter.zOf(value);
            chunk = new ChunkRef(adapter.worldOf(value).toLowerCase(Locale.ROOT), pack(chunk(x), chunk(z)));
        }
    }

    private final class Viewer {
        final UUID id;
        final String world;
        final @Nullable User user;
        final Set<Node> primary = new HashSet<>();
        final Set<Node> secondary = new HashSet<>();
        volatile ViewerPosition position;
        ViewerPosition reconciled;

        Viewer(UUID id, String world, @Nullable User user) {
            this.id = id;
            this.world = world;
            this.user = user;
        }
    }
}
