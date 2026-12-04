package com.aether.extension;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Exception-safe LIFO resource lifecycle container tracking Bukkit {@link Listener}s,
 * Paper/Folia {@link ScheduledTask}s, {@link ServiceRegistry} registrations, and arbitrary
 * {@link AutoCloseable} cleanup hooks so addon unload or failed startup leaves zero leaks.
 */
public final class ResourceScope implements AutoCloseable {

    private final List<AutoCloseable> cleanups = new CopyOnWriteArrayList<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final @Nullable Consumer<Throwable> errorHandler;

    public ResourceScope() {
        this(null);
    }

    public ResourceScope(@Nullable Consumer<Throwable> errorHandler) {
        this.errorHandler = errorHandler;
    }

    public boolean isClosed() {
        return closed.get();
    }

    public int trackedCount() {
        return cleanups.size();
    }

    public <T extends AutoCloseable> T track(T handle) {
        Objects.requireNonNull(handle, "handle");
        if (closed.get()) {
            closeSafely(handle);
            return handle;
        }
        cleanups.add(handle);
        if (closed.get() && cleanups.remove(handle)) {
            closeSafely(handle);
        }
        return handle;
    }

    public AutoCloseable onClose(Runnable action) {
        Objects.requireNonNull(action, "action");
        return track(action::run);
    }

    public void registerListener(Plugin hostPlugin, Listener listener) {
        Objects.requireNonNull(hostPlugin, "hostPlugin");
        Objects.requireNonNull(listener, "listener");
        if (closed.get()) {
            return;
        }
        if (Bukkit.getServer() != null) {
            Bukkit.getPluginManager().registerEvents(listener, hostPlugin);
        }
        onClose(() -> HandlerList.unregisterAll(listener));
    }

    public ScheduledTask trackTask(ScheduledTask task) {
        Objects.requireNonNull(task, "task");
        if (closed.get()) {
            task.cancel();
            return task;
        }
        onClose(task::cancel);
        return task;
    }

    public <T> ServiceRegistry.Registration<T> registerService(
            ServiceRegistry registry,
            Class<T> serviceType,
            T implementation,
            String ownerId,
            ServicePriority priority
    ) {
        Objects.requireNonNull(registry, "registry");
        ServiceRegistry.Registration<T> reg = registry.register(serviceType, implementation, ownerId, priority);
        onClose(() -> registry.unregister(reg));
        return reg;
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        List<AutoCloseable> snapshot = new ArrayList<>(cleanups);
        cleanups.clear();
        Collections.reverse(snapshot);
        for (AutoCloseable handle : snapshot) {
            closeSafely(handle);
        }
    }

    private void closeSafely(AutoCloseable handle) {
        try {
            handle.close();
        } catch (Throwable ex) {
            if (errorHandler != null) {
                errorHandler.accept(ex);
            }
        }
    }
}
