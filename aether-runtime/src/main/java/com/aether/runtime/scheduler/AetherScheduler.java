package com.aether.runtime.scheduler;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Folia-first unified scheduler bridge wrapping Paper's {@code EntityScheduler},
 * {@code RegionScheduler}, {@code GlobalRegionScheduler}, and {@code AsyncScheduler}.
 */
public final class AetherScheduler implements AutoCloseable {

    private final Plugin plugin;

    public AetherScheduler(Plugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    public Plugin plugin() {
        return plugin;
    }

    public void runForEntity(Entity entity, Runnable task, @Nullable Runnable retired) {
        entity.getScheduler().run(plugin, ignored -> task.run(), retired);
    }

    public void runHereOrForEntity(Entity entity, Runnable task, @Nullable Runnable retired) {
        if (Bukkit.isOwnedByCurrentRegion(entity)) {
            task.run();
        } else {
            runForEntity(entity, task, retired);
        }
    }

    public @Nullable ScheduledTask runForEntityLater(
            Entity entity,
            Runnable task,
            @Nullable Runnable retired,
            long delayTicks
    ) {
        return entity.getScheduler().runDelayed(
                plugin,
                ignored -> task.run(),
                retired,
                Math.max(1L, delayTicks)
        );
    }

    public @Nullable ScheduledTask runForEntityTimer(
            Entity entity,
            Consumer<ScheduledTask> task,
            @Nullable Runnable retired,
            long delayTicks,
            long periodTicks
    ) {
        return entity.getScheduler().runAtFixedRate(
                plugin,
                task,
                retired,
                Math.max(1L, delayTicks),
                Math.max(1L, periodTicks)
        );
    }

    public void runAtLocation(Location location, Runnable task) {
        Bukkit.getRegionScheduler().execute(plugin, location, task);
    }

    public void runHereOrAtLocation(Location location, Runnable task) {
        if (Bukkit.isOwnedByCurrentRegion(location)) {
            task.run();
        } else {
            runAtLocation(location, task);
        }
    }

    public void runAtChunk(World world, int chunkX, int chunkZ, Runnable task) {
        Bukkit.getRegionScheduler().execute(plugin, world, chunkX, chunkZ, task);
    }

    public void runHereOrAtChunk(World world, int chunkX, int chunkZ, Runnable task) {
        if (Bukkit.isOwnedByCurrentRegion(world, chunkX, chunkZ)) {
            task.run();
        } else {
            runAtChunk(world, chunkX, chunkZ, task);
        }
    }

    public ScheduledTask runAtLocationLater(Location location, Runnable task, long delayTicks) {
        return Bukkit.getRegionScheduler().runDelayed(plugin, location, ignored -> task.run(), Math.max(1L, delayTicks));
    }

    public ScheduledTask runAtChunkLater(World world, int chunkX, int chunkZ, Runnable task, long delayTicks) {
        return Bukkit.getRegionScheduler().runDelayed(plugin, world, chunkX, chunkZ, ignored -> task.run(), Math.max(1L, delayTicks));
    }

    public ScheduledTask runAtLocationTimer(
            Location location,
            Consumer<ScheduledTask> task,
            long delayTicks,
            long periodTicks
    ) {
        return Bukkit.getRegionScheduler().runAtFixedRate(
                plugin,
                location,
                task,
                Math.max(1L, delayTicks),
                Math.max(1L, periodTicks)
        );
    }

    public ScheduledTask runGlobal(Runnable task) {
        return Bukkit.getGlobalRegionScheduler().run(plugin, ignored -> task.run());
    }

    public ScheduledTask runGlobalLater(Runnable task, long delayTicks) {
        return Bukkit.getGlobalRegionScheduler().runDelayed(plugin, ignored -> task.run(), Math.max(1L, delayTicks));
    }

    public ScheduledTask runGlobalTimer(Consumer<ScheduledTask> task, long delayTicks, long periodTicks) {
        return Bukkit.getGlobalRegionScheduler().runAtFixedRate(
                plugin,
                task,
                Math.max(1L, delayTicks),
                Math.max(1L, periodTicks)
        );
    }

    public ScheduledTask runAsync(Runnable task) {
        return Bukkit.getAsyncScheduler().runNow(plugin, ignored -> task.run());
    }

    public ScheduledTask runAsyncLater(Runnable task, long delay, TimeUnit unit) {
        return Bukkit.getAsyncScheduler().runDelayed(plugin, ignored -> task.run(), Math.max(0L, delay), unit);
    }

    public ScheduledTask runAsyncTimer(Consumer<ScheduledTask> task, long initialDelay, long period, TimeUnit unit) {
        return Bukkit.getAsyncScheduler().runAtFixedRate(
                plugin,
                task,
                Math.max(0L, initialDelay),
                Math.max(1L, period),
                unit
        );
    }

    public void cancelAll() {
        if (Bukkit.getServer() != null) {
            Bukkit.getGlobalRegionScheduler().cancelTasks(plugin);
            Bukkit.getAsyncScheduler().cancelTasks(plugin);
        }
    }

    @Override
    public void close() {
        cancelAll();
    }
}
