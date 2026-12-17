package com.aether.runtime.spatial;

import com.aether.loop.ShardedEventLoopGroup;
import com.aether.runtime.hub.AetherServiceHub;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Predicate;

public final class AsyncSpatialEngine implements Listener, AutoCloseable {
    public interface Handle extends AutoCloseable { @Override void close(); }

    private static final class Subscription {
        final Plugin owner;
        final double distanceSquared;
        final long interval;
        final Predicate<String> filter;
        final Consumer<PlayerPose> observer;
        volatile boolean active = true;

        Subscription(Plugin owner, double distanceSquared, long interval,
                     Predicate<String> filter, Consumer<PlayerPose> observer) {
            this.owner = owner;
            this.distanceSquared = distanceSquared;
            this.interval = interval;
            this.filter = filter;
            this.observer = observer;
        }

        Plugin owner() { return owner; }
        double distanceSquared() { return distanceSquared; }
        long interval() { return interval; }
        Predicate<String> filter() { return filter; }
        Consumer<PlayerPose> observer() { return observer; }
    }
    private record Delivery(PlayerPose pose, long nanos) {}

    public static final class IngressSlot {
        private static final long TELEPORT_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(2);

        private final Player player;
        private final UUID id;
        private final io.papermc.paper.threadedregions.scheduler.EntityScheduler scheduler;
        private final HashMap<Subscription, Delivery> delivered = new HashMap<>();
        private volatile PlayerPose anchor;
        private volatile PlayerPose latest;
        private volatile HighFreqBinding highFreq;
        private volatile ScheduledTask fallback;
        private long lastIngressNanos;
        private long lastIngressAnchor;
        private final AtomicLong pendingTeleport = new AtomicLong(Long.MIN_VALUE);
        private volatile long pendingTeleportDeadlineNanos;

        public void awaitTeleport(int teleportId) {
            awaitTeleport(teleportId, System.nanoTime());
        }

        public void awaitTeleport(int teleportId, long nowNanos) {
            pendingTeleportDeadlineNanos = nowNanos + TELEPORT_TIMEOUT_NANOS;
            pendingTeleport.set(teleportId);
        }

        public boolean awaitingTeleport() {
            return awaitingTeleport(System.nanoTime());
        }

        public boolean awaitingTeleport(long nowNanos) {
            long pending = pendingTeleport.get();
            if (pending == Long.MIN_VALUE) return false;
            if (nowNanos - pendingTeleportDeadlineNanos > 0L) {
                pendingTeleport.compareAndSet(pending, Long.MIN_VALUE);
                return false;
            }
            return true;
        }

        public boolean confirmTeleport(int teleportId) {
            return pendingTeleport.compareAndSet(teleportId, Long.MIN_VALUE);
        }

        private IngressSlot(Player player) {
            this.player = player;
            id = player.getUniqueId();
            scheduler = player.getScheduler();
        }

        public PlayerPose anchor() { return anchor; }
        public HighFreqPoseChannel highFreq() { var binding = highFreq; return binding == null ? null : binding.channel; }

        public boolean spatialDue(long now, long interval, long anchorSeq) {
            if (lastIngressAnchor != anchorSeq) {
                lastIngressAnchor = anchorSeq;
                lastIngressNanos = 0;
            }
            if (lastIngressNanos != 0 && now - lastIngressNanos < interval) return false;
            lastIngressNanos = now;
            return true;
        }
    }

    private final class HighFreqBinding implements Handle {
        final Plugin owner;
        final IngressSlot slot;
        final HighFreqPoseChannel channel = new HighFreqPoseChannel();

        HighFreqBinding(Plugin owner, IngressSlot slot) {
            this.owner = owner;
            this.slot = slot;
        }

        @Override
        public void close() {
            synchronized (slot) {
                if (slot.highFreq == this) slot.highFreq = null;
                updateFallback(slot);
            }
            hub.forget(owner, this);
        }
    }

    private final AetherServiceHub hub;
    private final Plugin host;
    private final ShardedEventLoopGroup loops;
    private final String configuredPump;
    private final long period;
    private final long ingressInterval;
    private final AtomicLong sequence = new AtomicLong();
    private final ConcurrentHashMap<UUID, IngressSlot> players = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<Subscription> subscribers = new CopyOnWriteArrayList<>();
    private volatile boolean netty;
    private volatile boolean closed;

    public static AsyncSpatialEngine sharedOrLocal(Plugin owner) {
        var hub = AetherServiceHub.forPlugin(owner);
        var loops = hub.engine(ShardedEventLoopGroup.class, host -> {
            var config = host instanceof JavaPlugin plugin && "AetherLib".equals(host.getName()) ? plugin.getConfig() : null;
            var group = new ShardedEventLoopGroup("AetherSpatial", config == null ? 0 : config.getInt("event-loop-threads"),
                    null, error -> host.getSLF4JLogger().error("Aether event loop failure", error));
            group.startAll();
            return group;
        });
        return hub.engine(AsyncSpatialEngine.class, host -> new AsyncSpatialEngine(hub, host, loops));
    }

    private AsyncSpatialEngine(AetherServiceHub hub, Plugin host, ShardedEventLoopGroup loops) {
        this.hub = hub;
        this.host = host;
        this.loops = loops;
        var config = host instanceof JavaPlugin plugin && "AetherLib".equals(host.getName()) ? plugin.getConfig() : null;
        configuredPump = config == null ? "auto" : config.getString("spatial-pump", "auto");
        period = config == null ? 4L : Math.max(1L, config.getLong("spatial-period-ticks", 4L));
        ingressInterval = TimeUnit.MILLISECONDS.toNanos(config == null ? 200L : Math.max(1L, config.getLong("spatial-interval-ms", 200L)));
        host.getServer().getPluginManager().registerEvents(this, host);
        for (Player player : host.getServer().getOnlinePlayers()) {
            var slot = start(player);
            player.getScheduler().run(host, task -> {
                if (slot.anchor == null) anchor(slot, player.getLocation(), 0);
            }, () -> retire(player));
        }
    }

    public Handle subscribeAsync(Plugin owner, double minMoveBlocks, long minIntervalMillis,
                                 @Nullable Predicate<String> filter, Consumer<PlayerPose> observer) {
        var sub = new Subscription(owner, minMoveBlocks * minMoveBlocks, TimeUnit.MILLISECONDS.toNanos(minIntervalMillis),
                filter == null ? ignored -> true : filter, observer);
        Handle handle = new Handle() {
            @Override public void close() {
                sub.active = false;
                subscribers.remove(sub);
                players.values().forEach(slot -> {
                    execute(slot.id, () -> slot.delivered.remove(sub));
                    synchronized (slot) {
                        updateFallback(slot);
                    }
                });
                hub.forget(owner, this);
            }
        };
        subscribers.add(sub);
        players.values().forEach(slot -> {
            execute(slot.id, () -> {
                PlayerPose anchor = slot.anchor;
                PlayerPose latest = slot.latest;
                if (isCurrent(slot, anchor) && latest != null && latest.seq() >= anchor.seq()) {
                    deliver(sub, slot, latest);
                }
            });
            synchronized (slot) {
                updateFallback(slot);
            }
        });
        return hub.track(owner, handle);
    }

    public void execute(UUID playerId, Runnable task) {
        if (!closed) loops.spatialShard(playerId).execute(task);
    }

    public void runOnPlayer(Plugin owner, UUID id, Consumer<Player> action, Runnable finished) {
        var slot = players.get(id);
        if (!owner.isEnabled() || slot == null || slot.scheduler.run(owner, task -> {
            try {
                if (players.get(id) == slot) action.accept(slot.player);
            } finally {
                finished.run();
            }
        }, finished) == null) finished.run();
    }

    public HighFreqPoseChannel enableHighFreq(Plugin owner, UUID playerId) {
        IngressSlot slot = players.get(playerId);
        if (slot == null) throw new IllegalStateException("Player has no spatial session: " + playerId);
        HighFreqBinding existing;
        HighFreqBinding binding = new HighFreqBinding(owner, slot);
        synchronized (slot) {
            existing = slot.highFreq;
            if (slot.anchor != null) {
                PlayerPose pose = slot.latest;
                if (pose == null || pose.seq() < slot.anchor.seq()) pose = slot.anchor;
                binding.channel.anchor(pose, slot.anchor.seq());
            }
            slot.highFreq = hub.track(owner, binding);
            updateFallback(slot);
        }
        if (existing != null) existing.close();
        return binding.channel;
    }

    public void disableHighFreq(Plugin owner, UUID playerId, HighFreqPoseChannel channel) {
        var slot = players.get(playerId);
        var binding = slot == null ? null : slot.highFreq;
        if (binding != null && binding.owner == owner && binding.channel == channel) binding.close();
    }

    public boolean setNettyAvailable(boolean available) {
        boolean next = available && !"fallback".equalsIgnoreCase(configuredPump);
        if (netty != next) {
            netty = next;
            players.values().forEach(slot -> {
                if (!next) slot.pendingTeleport.set(Long.MIN_VALUE);
                synchronized (slot) {
                    updateFallback(slot);
                }
            });
        }
        return netty;
    }

    public String pumpMode() { return netty ? "NETTY" : "FALLBACK"; }
    public long ingressInterval() { return ingressInterval; }
    public int playerTaskCount() { return (int) players.values().stream().filter(slot -> slot.fallback != null).count(); }
    public int highFreqCount() { return (int) players.values().stream().filter(slot -> slot.highFreq != null).count(); }
    public int subscriptionCount() { return subscribers.size(); }
    public boolean hasPoseSubscribers() { return !subscribers.isEmpty(); }
    public IngressSlot ingressSlot(UUID id) { return netty ? players.get(id) : null; }

    public void ingestNettyPose(IngressSlot slot, PlayerPose anchor, double x, double y, double z,
                                float yaw, float pitch, boolean position, boolean rotation, int flags, boolean publish) {
        if (!netty || slot.awaitingTeleport() || !isCurrent(slot, anchor) || position && !finite(x, y, z)
                || rotation && (!Float.isFinite(yaw) || !Float.isFinite(pitch))) return;
        var high = slot.highFreq();
        if (high != null) high.write(x, y, z, yaw, pitch, position, rotation, flags, anchor.seq());
        if (publish && position) {
            var previous = slot.latest;
            if (previous != null && previous.x() == x && previous.y() == y && previous.z() == z) return;
            publish(slot, anchor, new PlayerPose(slot.id, anchor.worldId(), anchor.worldKey(), x, y, z,
                    rotation ? yaw : anchor.yaw(), rotation ? pitch : anchor.pitch(), flags, sequence.incrementAndGet()));
        }
    }

    public void refreshAfterTeleport(UUID playerId) {
        execute(playerId, () -> runOnPlayer(host, playerId, player -> {
            var slot = players.get(playerId);
            if (slot != null && !slot.awaitingTeleport()) anchor(slot, player.getLocation(), PlayerPose.FLAG_TELEPORT);
        }, () -> {}));
    }

    public void ingestClientAction(IngressSlot slot, int set, int clear, int pulse) {
        var high = slot.highFreq();
        if (netty && high != null) high.updateAction(set, clear, pulse);
    }

    private static boolean finite(double x, double y, double z) {
        return Math.abs(x) <= 30_000_000 && Math.abs(y) <= 20_000_000 && Math.abs(z) <= 30_000_000;
    }

    private boolean isCurrent(IngressSlot slot, PlayerPose anchor) {
        return anchor != null && slot.anchor == anchor && players.get(slot.id) == slot;
    }

    private void publish(IngressSlot slot, PlayerPose anchor, PlayerPose pose) {
        execute(slot.id, () -> {
            if (!isCurrent(slot, anchor) || slot.latest != null && slot.latest.seq() > pose.seq()) return;
            slot.latest = pose;
            for (var sub : subscribers) deliver(sub, slot, pose);
        });
    }

    private void deliver(Subscription sub, IngressSlot slot, PlayerPose pose) {
        if (!sub.active || !sub.owner().isEnabled()) return;
        try {
            if (!sub.filter().test(pose.worldKey())) {
                slot.delivered.remove(sub);
                return;
            }
            long now = System.nanoTime();
            Delivery previous = slot.delivered.get(sub);
            if (previous != null && !pose.authoritative() && previous.pose().worldId().equals(pose.worldId())) {
                double dx = pose.x() - previous.pose().x();
                double dy = pose.y() - previous.pose().y();
                double dz = pose.z() - previous.pose().z();
                if (dx * dx + dy * dy + dz * dz < sub.distanceSquared() || now - previous.nanos() < sub.interval()) return;
            }
            slot.delivered.put(sub, new Delivery(pose, now));
            sub.observer().accept(pose);
        } catch (RuntimeException error) {
            sub.owner().getSLF4JLogger().warn("Failed to deliver Aether player position", error);
        }
    }

    private IngressSlot start(Player player) {
        var slot = players.computeIfAbsent(player.getUniqueId(), ignored -> new IngressSlot(player));
        synchronized (slot) {
            updateFallback(slot);
        }
        return slot;
    }

    private void updateFallback(IngressSlot slot) {
        boolean required = !closed && !netty && players.get(slot.id) == slot
                && (!subscribers.isEmpty() || slot.highFreq != null);
        if (required && slot.fallback == null) {
            Location scratch = new Location(null, 0, 0, 0);
            long delay = 1L + Math.floorMod(slot.player.getUniqueId().hashCode(), period);
            slot.fallback = slot.player.getScheduler().runAtFixedRate(host,
                    _ -> sample(slot, slot.player.getLocation(scratch)), () -> retire(slot.player), delay, period);
        } else if (!required && slot.fallback != null) {
            slot.fallback.cancel();
            slot.fallback = null;
        }
    }

    private void sample(IngressSlot slot, Location at) {
        if (netty || players.get(slot.id) != slot) return;
        PlayerPose anchor = slot.anchor;
        World world = at.getWorld();
        if (world == null) return;
        if (anchor == null || !anchor.worldId().equals(world.getUID())) {
            anchor(slot, at, PlayerPose.FLAG_WORLD_CHANGE);
            return;
        }
        var high = slot.highFreq();
        int flags = 0;
        if (high != null) {
            flags = ((org.bukkit.entity.Entity) slot.player).isOnGround() ? PlayerPose.FLAG_ON_GROUND : 0;
            high.write(at.getX(), at.getY(), at.getZ(), at.getYaw(), at.getPitch(), true, true, flags, anchor.seq());
        }
        var old = slot.latest;
        if (old != null && old.x() == at.getX() && old.y() == at.getY() && old.z() == at.getZ()) return;
        publish(slot, anchor, new PlayerPose(slot.id, anchor.worldId(), anchor.worldKey(), at.getX(),
                at.getY(), at.getZ(), at.getYaw(), at.getPitch(), flags | PlayerPose.FLAG_SERVER_SAMPLE, sequence.incrementAndGet()));
    }

    private void anchor(IngressSlot slot, Location location, int flags) {
        World world = location.getWorld();
        if (world == null || players.get(slot.id) != slot) return;
        PlayerPose pose;
        synchronized (slot) {
            if (players.get(slot.id) != slot) return;
            pose = new PlayerPose(slot.id, world.getUID(), world.getName().toLowerCase(Locale.ROOT),
                    location.getX(), location.getY(), location.getZ(), location.getYaw(), location.getPitch(),
                    flags | PlayerPose.FLAG_AUTHORITATIVE | (((org.bukkit.entity.Entity) slot.player).isOnGround() ? PlayerPose.FLAG_ON_GROUND : 0),
                    sequence.incrementAndGet());
            slot.anchor = pose;
            var high = slot.highFreq();
            if (high != null) high.anchor(pose, pose.seq());
        }
        publish(slot, pose, pose);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        anchor(start(event.getPlayer()), event.getPlayer().getLocation(), 0);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (event.getTo() != null) anchor(start(event.getPlayer()), event.getTo(), PlayerPose.FLAG_TELEPORT);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        anchor(start(event.getPlayer()), event.getRespawnLocation(), PlayerPose.FLAG_TELEPORT);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        anchor(start(event.getPlayer()), event.getPlayer().getLocation(), PlayerPose.FLAG_WORLD_CHANGE);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        retire(event.getPlayer());
    }

    private void retire(Player player) {
        var slot = players.get(player.getUniqueId());
        if (slot == null || slot.player != player || !players.remove(slot.id, slot)) return;
        HighFreqBinding binding;
        synchronized (slot) {
            binding = slot.highFreq;
            slot.highFreq = null;
            updateFallback(slot);
        }
        if (binding != null) binding.close();
    }

    @Override
    public void close() {
        closed = true;
        HandlerList.unregisterAll(this);
        for (var sub : subscribers) sub.active = false;
        subscribers.clear();
        for (var slot : players.values()) retire(slot.player);
    }
}
