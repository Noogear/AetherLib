package com.aether.common.notify;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

/**
 * Folia-safe periodic batched notifier aggregating high-frequency per-player events (such as auto-sell
 * earnings) and flushing periodic summaries on {@code GlobalRegionScheduler}.
 */
public final class BatchedNotifierService implements AutoCloseable {

    public record Summary(long itemCount, double revenue, int eventCount) {
    }

    private static final long REVENUE_SCALE = 10_000L;

    private final Plugin plugin;
    private final BiConsumer<Player, Summary> deliveryHandler;
    private final ConcurrentHashMap<UUID, PendingAccumulator> pending = new ConcurrentHashMap<>();
    private @Nullable ScheduledTask task;

    public BatchedNotifierService(Plugin plugin, BiConsumer<Player, Summary> deliveryHandler) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.deliveryHandler = Objects.requireNonNull(deliveryHandler, "deliveryHandler");
    }

    public synchronized void start(long intervalTicks) {
        stop();
        if (intervalTicks <= 0L || Bukkit.getServer() == null) {
            return;
        }
        this.task = Bukkit.getGlobalRegionScheduler().runAtFixedRate(
                plugin,
                ignored -> flushOnlinePlayers(),
                intervalTicks,
                intervalTicks
        );
    }

    public synchronized void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        pending.clear();
    }

    @Override
    public void close() {
        stop();
    }

    public void record(UUID playerId, long itemCount, double revenue) {
        if (playerId == null || (itemCount <= 0L && revenue <= 0.0)) {
            return;
        }
        PendingAccumulator acc = pending.computeIfAbsent(playerId, ignored -> new PendingAccumulator());
        if (itemCount > 0L) {
            acc.items.addAndGet(itemCount);
        }
        if (Double.isFinite(revenue) && revenue > 0.0) {
            acc.revenueScaled.addAndGet(Math.round(revenue * REVENUE_SCALE));
        }
        acc.events.incrementAndGet();
    }

    public void flushOnlinePlayers() {
        if (pending.isEmpty() || Bukkit.getServer() == null) {
            return;
        }
        for (Map.Entry<UUID, PendingAccumulator> entry : pending.entrySet()) {
            UUID playerId = entry.getKey();
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                continue;
            }
            PendingAccumulator removed = pending.remove(playerId);
            if (removed == null) {
                continue;
            }
            long items = removed.items.get();
            double rev = removed.revenueScaled.get() / (double) REVENUE_SCALE;
            int events = removed.events.get();
            if (items > 0L || rev > 0.0) {
                deliveryHandler.accept(player, new Summary(items, rev, events));
            }
        }
    }

    public void clearPlayer(UUID playerId) {
        if (playerId != null) {
            pending.remove(playerId);
        }
    }

    private static final class PendingAccumulator {
        final AtomicLong items = new AtomicLong();
        final AtomicLong revenueScaled = new AtomicLong();
        final AtomicInteger events = new AtomicInteger();
    }
}
