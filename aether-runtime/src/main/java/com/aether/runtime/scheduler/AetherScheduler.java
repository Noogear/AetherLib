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

    private final ScopedScheduler delegate;

    public AetherScheduler(Plugin plugin) {
        this.delegate = new ScopedScheduler(Objects.requireNonNull(plugin, "plugin"));
    }

    public Plugin plugin() {
        return delegate.plugin();
    }

    public ScopedScheduler scoped() {
        return delegate;
    }

    public void runForEntity(Entity entity, Runnable task, @Nullable Runnable retired) {
        delegate.runForEntity(entity, task, retired);
    }

    public void runHereOrForEntity(Entity entity, Runnable task, @Nullable Runnable retired) {
        delegate.runHereOrForEntity(entity, task, retired);
    }

    public @Nullable ScheduledTask runForEntityLater(
            Entity entity,
            Runnable task,
            @Nullable Runnable retired,
            long delayTicks
    ) {
        return delegate.runForEntityLater(entity, task, retired, delayTicks);
    }

    public @Nullable ScheduledTask runForEntityTimer(
            Entity entity,
            Consumer<ScheduledTask> task,
            @Nullable Runnable retired,
            long delayTicks,
            long periodTicks
    ) {
        return delegate.runForEntityTimer(entity, task, retired, delayTicks, periodTicks);
    }

    public void runAtLocation(Location location, Runnable task) {
        delegate.runAtLocation(location, task);
    }

    public void runHereOrAtLocation(Location location, Runnable task) {
        delegate.runHereOrAtLocation(location, task);
    }

    public void runAtChunk(World world, int chunkX, int chunkZ, Runnable task) {
        delegate.runAtChunk(world, chunkX, chunkZ, task);
    }

    public void runHereOrAtChunk(World world, int chunkX, int chunkZ, Runnable task) {
        delegate.runHereOrAtChunk(world, chunkX, chunkZ, task);
    }

    public ScheduledTask runAtLocationLater(Location location, Runnable task, long delayTicks) {
        return delegate.runAtLocationLater(location, task, delayTicks);
    }

    public ScheduledTask runAtChunkLater(World world, int chunkX, int chunkZ, Runnable task, long delayTicks) {
        return delegate.runAtChunkLater(world, chunkX, chunkZ, task, delayTicks);
    }

    public ScheduledTask runAtLocationTimer(
            Location location,
            Consumer<ScheduledTask> task,
            long delayTicks,
            long periodTicks
    ) {
        return delegate.runAtLocationTimer(location, task, delayTicks, periodTicks);
    }

    public ScheduledTask runGlobal(Runnable task) {
        return delegate.runGlobal(task);
    }

    public ScheduledTask runGlobalLater(Runnable task, long delayTicks) {
        return delegate.runGlobalLater(task, delayTicks);
    }

    public ScheduledTask runGlobalTimer(Consumer<ScheduledTask> task, long delayTicks, long periodTicks) {
        return delegate.runGlobalTimer(task, delayTicks, periodTicks);
    }

    public ScheduledTask runAsync(Runnable task) {
        return delegate.runAsync(task);
    }

    public ScheduledTask runAsyncLater(Runnable task, long delay, TimeUnit unit) {
        return delegate.runAsyncLater(task, delay, unit);
    }

    public ScheduledTask runAsyncTimer(Consumer<ScheduledTask> task, long initialDelay, long period, TimeUnit unit) {
        return delegate.runAsyncTimer(task, initialDelay, period, unit);
    }

    public void cancelAll() {
        delegate.cancelActiveTasks();
        if (Bukkit.getServer() != null) {
            Bukkit.getGlobalRegionScheduler().cancelTasks(delegate.plugin());
            Bukkit.getAsyncScheduler().cancelTasks(delegate.plugin());
        }
    }

    @Override
    public void close() {
        cancelAll();
        delegate.close();
    }
}
