package com.aether.runtime.scheduler;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Module-scoped, Folia-first scheduler that tracks only the tasks created through this instance.
 * Closing a {@code ScopedScheduler} cancels only its own tasks and never nukes sibling modules'
 * global or async tasks.
 */
public final class ScopedScheduler implements AutoCloseable {

    private final Plugin plugin;
    private final Set<ScheduledTask> activeTasks = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closed = new AtomicBoolean();

    public ScopedScheduler(Plugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    public Plugin plugin() {
        return plugin;
    }

    public boolean isClosed() {
        return closed.get();
    }

    public int activeTaskCount() {
        activeTasks.removeIf(t -> t.isCancelled() || t.getExecutionState() == ScheduledTask.ExecutionState.FINISHED);
        return activeTasks.size();
    }

    private @Nullable ScheduledTask track(@Nullable ScheduledTask task) {
        if (task == null) return null;
        if (closed.get()) {
            task.cancel();
            return null;
        }
        activeTasks.add(task);
        if (closed.get() && activeTasks.remove(task)) {
            task.cancel();
            return null;
        }
        return task;
    }

    public @Nullable ScheduledTask runForEntity(Entity entity, Runnable task, @Nullable Runnable retired) {
        if (closed.get()) return null;
        return track(entity.getScheduler().run(plugin, st -> {
            try { task.run(); } finally { activeTasks.remove(st); }
        }, retired));
    }

    public void runHereOrForEntity(Entity entity, Runnable task, @Nullable Runnable retired) {
        if (closed.get()) return;
        if (Bukkit.isOwnedByCurrentRegion(entity)) {
            task.run();
        } else {
            runForEntity(entity, task, retired);
        }
    }

    public @Nullable ScheduledTask runForEntityLater(Entity entity, Runnable task, @Nullable Runnable retired, long delayTicks) {
        if (closed.get()) return null;
        return track(entity.getScheduler().runDelayed(plugin, st -> {
            try { task.run(); } finally { activeTasks.remove(st); }
        }, retired, Math.max(1L, delayTicks)));
    }

    public @Nullable ScheduledTask runForEntityTimer(Entity entity, Consumer<ScheduledTask> task, @Nullable Runnable retired, long delayTicks, long periodTicks) {
        if (closed.get()) return null;
        return track(entity.getScheduler().runAtFixedRate(plugin, task, retired, Math.max(1L, delayTicks), Math.max(1L, periodTicks)));
    }

    public @Nullable ScheduledTask runAtLocation(Location location, Runnable task) {
        if (closed.get()) return null;
        return track(Bukkit.getRegionScheduler().run(plugin, location, st -> {
            try { task.run(); } finally { activeTasks.remove(st); }
        }));
    }

    public void runHereOrAtLocation(Location location, Runnable task) {
        if (closed.get()) return;
        if (Bukkit.isOwnedByCurrentRegion(location)) {
            task.run();
        } else {
            runAtLocation(location, task);
        }
    }

    public @Nullable ScheduledTask runAtChunk(World world, int chunkX, int chunkZ, Runnable task) {
        if (closed.get()) return null;
        return track(Bukkit.getRegionScheduler().run(plugin, world, chunkX, chunkZ, st -> {
            try { task.run(); } finally { activeTasks.remove(st); }
        }));
    }

    public void runHereOrAtChunk(World world, int chunkX, int chunkZ, Runnable task) {
        if (closed.get()) return;
        if (Bukkit.isOwnedByCurrentRegion(world, chunkX, chunkZ)) {
            task.run();
        } else {
            runAtChunk(world, chunkX, chunkZ, task);
        }
    }

    public @Nullable ScheduledTask runAtChunkLater(World world, int chunkX, int chunkZ, Runnable task, long delayTicks) {
        if (closed.get()) return null;
        return track(Bukkit.getRegionScheduler().runDelayed(plugin, world, chunkX, chunkZ, st -> {
            try { task.run(); } finally { activeTasks.remove(st); }
        }, Math.max(1L, delayTicks)));
    }

    public @Nullable ScheduledTask runAtLocationLater(Location location, Runnable task, long delayTicks) {
        if (closed.get()) return null;
        return track(Bukkit.getRegionScheduler().runDelayed(plugin, location, st -> {
            try { task.run(); } finally { activeTasks.remove(st); }
        }, Math.max(1L, delayTicks)));
    }

    public @Nullable ScheduledTask runAtLocationTimer(Location location, Consumer<ScheduledTask> task, long delayTicks, long periodTicks) {
        if (closed.get()) return null;
        return track(Bukkit.getRegionScheduler().runAtFixedRate(plugin, location, task, Math.max(1L, delayTicks), Math.max(1L, periodTicks)));
    }

    public @Nullable ScheduledTask runGlobal(Runnable task) {
        if (closed.get()) return null;
        return track(Bukkit.getGlobalRegionScheduler().run(plugin, st -> {
            try { task.run(); } finally { activeTasks.remove(st); }
        }));
    }

    public @Nullable ScheduledTask runGlobalLater(Runnable task, long delayTicks) {
        if (closed.get()) return null;
        return track(Bukkit.getGlobalRegionScheduler().runDelayed(plugin, st -> {
            try { task.run(); } finally { activeTasks.remove(st); }
        }, Math.max(1L, delayTicks)));
    }

    public @Nullable ScheduledTask runGlobalTimer(Consumer<ScheduledTask> task, long delayTicks, long periodTicks) {
        if (closed.get()) return null;
        return track(Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, task, Math.max(1L, delayTicks), Math.max(1L, periodTicks)));
    }

    public @Nullable ScheduledTask runAsync(Runnable task) {
        if (closed.get()) return null;
        return track(Bukkit.getAsyncScheduler().runNow(plugin, st -> {
            try { task.run(); } finally { activeTasks.remove(st); }
        }));
    }

    public @Nullable ScheduledTask runAsyncLater(Runnable task, long delay, TimeUnit unit) {
        if (closed.get()) return null;
        return track(Bukkit.getAsyncScheduler().runDelayed(plugin, st -> {
            try { task.run(); } finally { activeTasks.remove(st); }
        }, Math.max(0L, delay), unit));
    }

    public @Nullable ScheduledTask runAsyncTimer(Consumer<ScheduledTask> task, long initialDelay, long period, TimeUnit unit) {
        if (closed.get()) return null;
        return track(Bukkit.getAsyncScheduler().runAtFixedRate(plugin, task, Math.max(0L, initialDelay), Math.max(1L, period), unit));
    }

    public <T> CompletableFuture<T> supplyForEntity(Entity entity, Supplier<T> supplier) {
        CompletableFuture<T> future = new CompletableFuture<>();
        if (closed.get()) {
            future.cancel(false);
            return future;
        }
        if (Bukkit.isOwnedByCurrentRegion(entity)) {
            completeFrom(future, supplier);
            return future;
        }
        ScheduledTask scheduled = runForEntity(entity, () -> completeFrom(future, supplier), () -> future.cancel(false));
        if (scheduled == null && !future.isDone()) {
            future.cancel(false);
        }
        return future;
    }

    public <T> CompletableFuture<T> supplyAtLocation(Location location, Supplier<T> supplier) {
        CompletableFuture<T> future = new CompletableFuture<>();
        if (closed.get()) {
            future.cancel(false);
            return future;
        }
        if (Bukkit.isOwnedByCurrentRegion(location)) {
            completeFrom(future, supplier);
            return future;
        }
        ScheduledTask scheduled = runAtLocation(location, () -> completeFrom(future, supplier));
        if (scheduled == null && !future.isDone()) {
            future.cancel(false);
        }
        return future;
    }

    public <T> CompletableFuture<T> supplyAsync(Supplier<T> supplier) {
        CompletableFuture<T> future = new CompletableFuture<>();
        if (closed.get()) {
            future.cancel(false);
            return future;
        }
        ScheduledTask scheduled = runAsync(() -> completeFrom(future, supplier));
        if (scheduled == null && !future.isDone()) {
            future.cancel(false);
        }
        return future;
    }

    private static <T> void completeFrom(CompletableFuture<T> future, Supplier<T> supplier) {
        try {
            future.complete(supplier.get());
        } catch (Throwable ex) {
            future.completeExceptionally(ex);
        }
    }

    void cancelActiveTasks() {
        for (ScheduledTask task : activeTasks) {
            try {
                task.cancel();
            } catch (Throwable ignored) {
            }
        }
        activeTasks.clear();
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        cancelActiveTasks();
    }
}
