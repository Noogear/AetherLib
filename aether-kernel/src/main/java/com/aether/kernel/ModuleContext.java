package com.aether.kernel;

import com.aether.extension.ResourceScope;
import com.aether.runtime.diagnostics.DiagnosticsRegistry;
import com.aether.runtime.hub.AetherServices;
import com.aether.runtime.scheduler.ScopedScheduler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Isolated lifecycle context injected into each kernel module. Every listener, scheduled task,
 * service registration, reload hook, and diagnostic section registered through this context is
 * bound to the module's {@link ResourceScope} and automatically torn down on failure or shutdown.
 */
public final class ModuleContext {

    private final String moduleId;
    private final @Nullable Plugin plugin;
    private final ResourceScope scope;
    private final ReloadCoordinator reloader;
    private final @Nullable DiagnosticsRegistry diagnostics;
    private @Nullable ScopedScheduler scheduler;

    ModuleContext(
            String moduleId,
            @Nullable Plugin plugin,
            ResourceScope scope,
            ReloadCoordinator reloader,
            @Nullable DiagnosticsRegistry diagnostics
    ) {
        this.moduleId = Objects.requireNonNull(moduleId, "moduleId");
        this.plugin = plugin;
        this.scope = Objects.requireNonNull(scope, "scope");
        this.reloader = Objects.requireNonNull(reloader, "reloader");
        this.diagnostics = diagnostics;
    }

    public String moduleId() {
        return moduleId;
    }

    public @Nullable Plugin plugin() {
        return plugin;
    }

    public ResourceScope scope() {
        return scope;
    }

    public ReloadCoordinator reloader() {
        return reloader;
    }

    /** Lazily creates a module-scoped Folia scheduler automatically closed with this module. */
    public synchronized ScopedScheduler scheduler() {
        if (scheduler == null) {
            if (plugin == null) {
                throw new IllegalStateException("ScopedScheduler requires a host Plugin");
            }
            scheduler = scope.track(new ScopedScheduler(plugin));
        }
        return scheduler;
    }

    public <T extends AutoCloseable> T track(T resource) {
        return scope.track(resource);
    }

    public AutoCloseable onClose(Runnable cleanup) {
        return scope.onClose(cleanup);
    }

    public void registerListener(Listener listener) {
        if (plugin == null) {
            throw new IllegalStateException("registerListener requires a host Plugin");
        }
        scope.registerListener(plugin, listener);
    }

    public <T> T registerService(Class<T> type, T implementation, ServicePriority priority) {
        if (plugin == null) {
            throw new IllegalStateException("registerService requires a host Plugin");
        }
        scope.track(AetherServices.register(plugin, type, implementation, priority));
        return implementation;
    }

    public <T> T registerService(Class<T> type, T implementation) {
        return registerService(type, implementation, ServicePriority.Normal);
    }

    public void onReload(Reloadable reloadable) {
        scope.track(reloader.register(moduleId, reloadable));
    }

    public void registerDiagnostics(String sectionId, Supplier<Map<String, Object>> probe) {
        if (diagnostics != null && plugin != null) {
            scope.track(diagnostics.register(plugin.getName(), sectionId, probe));
        }
    }
}
