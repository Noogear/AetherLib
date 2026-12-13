package com.aether.runtime.notify;

import com.aether.runtime.scheduler.AetherScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Generic Folia-safe periodic batched player notifier aggregating high-frequency per-player
 * state in caller-defined accumulators {@code A} and flushing summaries via {@link AetherScheduler}.
 */
public final class BatchedPlayerNotifier<A> implements AutoCloseable {

    private final Plugin plugin;
    private final AetherScheduler scheduler;
    private final Supplier<A> accumulatorFactory;
    private final Predicate<A> hasPendingData;
    private final BiConsumer<Player, A> deliveryHandler;
    private final ConcurrentHashMap<UUID, A> pending = new ConcurrentHashMap<>();
    private @Nullable ScheduledTask task;

    public BatchedPlayerNotifier(
            Plugin plugin,
            Supplier<A> accumulatorFactory,
            BiConsumer<Player, A> deliveryHandler
    ) {
        this(plugin, accumulatorFactory, ignored -> true, deliveryHandler);
    }

    public BatchedPlayerNotifier(
            Plugin plugin,
            Supplier<A> accumulatorFactory,
            Predicate<A> hasPendingData,
            BiConsumer<Player, A> deliveryHandler
    ) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.scheduler = new AetherScheduler(this.plugin);
        this.accumulatorFactory = Objects.requireNonNull(accumulatorFactory, "accumulatorFactory");
        this.hasPendingData = Objects.requireNonNull(hasPendingData, "hasPendingData");
        this.deliveryHandler = Objects.requireNonNull(deliveryHandler, "deliveryHandler");
    }

    public synchronized void start(long intervalTicks) {
        stop();
        if (intervalTicks <= 0L || Bukkit.getServer() == null) {
            return;
        }
        this.task = scheduler.runGlobalTimer(ignored -> flushOnlinePlayers(), intervalTicks, intervalTicks);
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

    public void accumulate(UUID playerId, Consumer<A> mutator) {
        if (playerId == null || mutator == null) {
            return;
        }
        pending.compute(playerId, (ignored, existing) -> {
            A acc = existing != null ? existing : accumulatorFactory.get();
            mutator.accept(acc);
            return acc;
        });
    }

    public void flushOnlinePlayers() {
        if (pending.isEmpty() || Bukkit.getServer() == null) {
            return;
        }
        for (Map.Entry<UUID, A> entry : pending.entrySet()) {
            UUID playerId = entry.getKey();
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                pending.remove(playerId, entry.getValue());
                continue;
            }
            A removed = pending.remove(playerId);
            if (removed != null && hasPendingData.test(removed)) {
                if (Bukkit.isOwnedByCurrentRegion(player)) {
                    deliveryHandler.accept(player, removed);
                } else if (plugin.isEnabled()) {
                    player.getScheduler().run(plugin, _ -> {
                        if (player.isOnline()) {
                            deliveryHandler.accept(player, removed);
                        }
                    }, null);
                }
            }
        }
    }

    public void clearPlayer(UUID playerId) {
        if (playerId != null) {
            pending.remove(playerId);
        }
    }
}
