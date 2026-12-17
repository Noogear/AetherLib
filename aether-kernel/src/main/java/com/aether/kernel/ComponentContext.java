package com.aether.kernel;

import com.aether.registry.RegistrationHandle;
import com.aether.runtime.ResourceScope;
import com.aether.runtime.diagnostics.DiagnosticsRegistry;
import com.aether.runtime.scheduler.ScopedScheduler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Per-component isolated lifecycle context injected into {@link ComponentLifecycle.Loadable},
 * {@link ComponentLifecycle.Enableable}, and {@link ComponentLifecycle.PostEnableable} hooks.
 * Every service, listener, scheduled task, reload hook, and resource registered through this
 * context is bound to the component's own {@link ResourceScope} and automatically released in LIFO order.
 */
public final class ComponentContext {

    private final String componentName;
    private final ComponentContainer container;
    private final ResourceScope scope;
    private final @Nullable DiagnosticsRegistry diagnostics;
    private @Nullable ScopedScheduler scheduler;

    ComponentContext(
            String componentName,
            ComponentContainer container,
            ResourceScope scope,
            @Nullable DiagnosticsRegistry diagnostics
    ) {
        this.componentName = Objects.requireNonNull(componentName, "componentName");
        this.container = Objects.requireNonNull(container, "container");
        this.scope = Objects.requireNonNull(scope, "scope");
        this.diagnostics = diagnostics;
    }

    public String componentName() {
        return componentName;
    }

    public ComponentContainer container() {
        return container;
    }

    public @Nullable Plugin plugin() {
        return container.plugin();
    }

    public ResourceScope scope() {
        return scope;
    }

    public ReloadCoordinator reloader() {
        return container.reloader();
    }

    public <T> T get(Class<T> type) {
        return container.get(type);
    }

    public <T> Optional<T> find(Class<T> type) {
        return container.find(type);
    }

    public <T> List<T> findAll(Class<T> type) {
        return container.findAll(type);
    }

    public <T> T register(Class<T> type, T implementation) {
        return register(type, implementation, ServicePriority.Normal);
    }

    public <T> T register(Class<T> type, T implementation, ServicePriority priority) {
        scope.track(container.register(type, implementation, priority, componentName));
        return implementation;
    }

    /** Registers a service directly into the parent container (e.g. an addon exporting to its host), bound to this scope. */
    public <T> T registerInParent(Class<T> type, T implementation, ServicePriority priority) {
        ComponentContainer target = container.parent() != null ? container.parent() : container;
        scope.track(target.register(type, implementation, priority, componentName));
        return implementation;
    }

    public <T> T exportToBukkit(Class<T> type, T implementation) {
        return exportToBukkit(type, implementation, ServicePriority.Normal);
    }

    public <T> T exportToBukkit(Class<T> type, T implementation, ServicePriority priority) {
        scope.track(container.exportToBukkit(type, implementation, priority));
        return implementation;
    }

    /** Lazily creates a component-scoped Folia scheduler automatically cancelled on component disable. */
    public synchronized ScopedScheduler scheduler() {
        if (scheduler == null) {
            Plugin host = container.plugin();
            if (host == null) {
                throw new IllegalStateException("ScopedScheduler requires a host Plugin");
            }
            scheduler = scope.track(new ScopedScheduler(host));
        }
        return scheduler;
    }

    public <T extends AutoCloseable> T track(T resource) {
        return scope.track(resource);
    }

    public RegistrationHandle onClose(Runnable cleanup) {
        return scope.onClose(cleanup);
    }

    public void registerListener(Listener listener) {
        Plugin host = container.plugin();
        if (host == null) {
            throw new IllegalStateException("registerListener requires a host Plugin");
        }
        scope.registerListener(host, listener);
    }

    public void onReload(Reloadable reloadable) {
        scope.track(container.reloader().register(componentName, reloadable));
    }

    public void registerDiagnostics(String sectionId, Supplier<Map<String, Object>> probe) {
        Plugin host = container.plugin();
        if (diagnostics != null && host != null) {
            scope.track(diagnostics.register(host.getName(), sectionId, probe));
        }
    }
}
