package com.aether.kernel;

import com.aether.registry.RegistrationHandle;
import com.aether.runtime.ResourceScope;
import com.aether.runtime.diagnostics.DiagnosticsRegistry;
import com.aether.runtime.hub.AetherServices;
import com.aether.runtime.hub.ServiceHost;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Tree-structured hierarchical component and service container ({@code AetherLib root -> Plugin child -> Addon child}).
 * Unifies service resolution, priority-sorted multi-implementations, per-component LIFO {@link ResourceScope}s,
 * multi-phase {@link ComponentLifecycle} orchestration, and two-phase atomic {@link ReloadCoordinator}.
 */
public final class ComponentContainer implements ServiceHost {

    public record Binding<T>(
            Class<T> type,
            T instance,
            String owner,
            ServicePriority priority,
            long sequence
    ) {}

    private record ManagedComponent(
            String name,
            Object instance,
            ResourceScope scope,
            ComponentContext context,
            AtomicBoolean active
    ) {}

    private static final Comparator<Binding<?>> BINDING_ORDER = Comparator
            .<Binding<?>>comparingInt(b -> b.priority().ordinal()).reversed()
            .thenComparing(Comparator.comparingLong((Binding<?> b) -> b.sequence()).reversed());

    private final String name;
    private final @Nullable Plugin plugin;
    private final @Nullable ComponentContainer parent;
    private final @Nullable DiagnosticsRegistry diagnostics;
    private final Consumer<Throwable> errorHandler;
    private final ResourceScope rootScope;
    private final ReloadCoordinator reloader = new ReloadCoordinator();
    private final ConcurrentHashMap<Class<?>, List<Binding<?>>> bindings = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ResourceScope> ownerScopes = new ConcurrentHashMap<>();
    private final List<ManagedComponent> components = new ArrayList<>();
    private final List<ComponentContainer> children = new ArrayList<>();
    private final AtomicLong sequence = new AtomicLong();
    private final AtomicBoolean closed = new AtomicBoolean();
    private long startupMillis;
    private boolean started;

    public ComponentContainer(String name, @Nullable Plugin plugin, @Nullable ComponentContainer parent,
                              @Nullable DiagnosticsRegistry diagnostics, @Nullable Consumer<Throwable> errorHandler) {
        this.name = Objects.requireNonNull(name, "name");
        this.plugin = plugin;
        this.parent = parent;
        this.diagnostics = diagnostics;
        this.errorHandler = errorHandler != null ? errorHandler : _ -> {};
        this.rootScope = new ResourceScope(this.errorHandler);
    }

    public static ComponentContainer root(String name, @Nullable Plugin plugin,
                                          @Nullable DiagnosticsRegistry diagnostics, @Nullable Consumer<Throwable> errorHandler) {
        return new ComponentContainer(name, plugin, null, diagnostics, errorHandler);
    }

    public static ComponentContainer standalone(String name) {
        return root(name, null, null, null);
    }

    public String name() {
        return name;
    }

    public @Nullable Plugin plugin() {
        return plugin;
    }

    public @Nullable ComponentContainer parent() {
        return parent;
    }

    public ReloadCoordinator reloader() {
        return reloader;
    }

    public long startupMillis() {
        return startupMillis;
    }

    public synchronized ComponentContainer createChild(String childName, @Nullable Plugin childPlugin) {
        if (closed.get()) {
            throw new IllegalStateException("ComponentContainer '" + name + "' is closed");
        }
        ComponentContainer child = new ComponentContainer(
                childName, childPlugin != null ? childPlugin : this.plugin, this, diagnostics, errorHandler);
        children.add(child);
        return child;
    }

    public <T> RegistrationHandle register(Class<T> type, T implementation) {
        return register(type, implementation, ServicePriority.Normal, name);
    }

    @Override
    public <T> RegistrationHandle register(Class<T> type, T implementation, ServicePriority priority) {
        return register(type, implementation, priority, name);
    }

    public <T> RegistrationHandle register(Class<T> type, T implementation, ServicePriority priority, String owner) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(implementation, "implementation");
        Objects.requireNonNull(priority, "priority");
        if (!type.isInstance(implementation)) {
            throw new IllegalArgumentException(implementation.getClass().getName() + " does not implement " + type.getName());
        }
        String normOwner = (owner == null || owner.isBlank()) ? name : owner;
        Binding<T> binding = new Binding<>(type, implementation, normOwner, priority, sequence.incrementAndGet());
        bindings.compute(type, (_, existing) -> {
            List<Binding<?>> next = existing == null ? new ArrayList<>(2) : new ArrayList<>(existing.size() + 1);
            if (existing != null) next.addAll(existing);
            next.add(binding);
            next.sort(BINDING_ORDER);
            return List.copyOf(next);
        });
        AtomicBoolean removed = new AtomicBoolean();
        return () -> {
            if (removed.compareAndSet(false, true)) {
                removeBinding(binding);
            }
        };
    }

    public <T> RegistrationHandle exportToBukkit(Class<T> type, T implementation, ServicePriority priority) {
        RegistrationHandle local = register(type, implementation, priority, name);
        if (plugin == null || plugin.getServer() == null || plugin.getServer().getServicesManager() == null) {
            return local;
        }
        RegistrationHandle bukkit = AetherServices.register(plugin, type, implementation, priority);
        return RegistrationHandle.composite(local, bukkit);
    }

    public int unregisterOwner(String owner) {
        if (owner == null || owner.isBlank()) return 0;
        int total = 0;
        for (Class<?> type : List.copyOf(bindings.keySet())) {
            int[] count = {0};
            bindings.computeIfPresent(type, (_, existing) -> {
                List<Binding<?>> next = new ArrayList<>(existing.size());
                for (Binding<?> b : existing) {
                    if (owner.equals(b.owner())) count[0]++;
                    else next.add(b);
                }
                return next.isEmpty() ? null : List.copyOf(next);
            });
            total += count[0];
        }
        return total;
    }

    public <T> T get(Class<T> type) {
        return find(type).orElseThrow(() ->
                new NoSuchElementException("Service not found in container '" + name + "': " + type.getName()));
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> Optional<T> find(Class<T> type) {
        Objects.requireNonNull(type, "type");
        List<Binding<?>> bucket = bindings.get(type);
        if (bucket != null && !bucket.isEmpty()) {
            return Optional.of((T) bucket.getFirst().instance());
        }
        return parent != null ? parent.find(type) : Optional.empty();
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> List<T> findAll(Class<T> type) {
        Objects.requireNonNull(type, "type");
        List<Binding<?>> merged = new ArrayList<>();
        collectBindings(type, merged);
        if (merged.isEmpty()) return List.of();
        merged.sort(BINDING_ORDER);
        List<T> out = new ArrayList<>(merged.size());
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Binding<?> b : merged) {
            if (seen.add(b.instance())) {
                out.add((T) b.instance());
            }
        }
        return List.copyOf(out);
    }

    private void collectBindings(Class<?> type, List<Binding<?>> out) {
        List<Binding<?>> local = bindings.get(type);
        if (local != null) out.addAll(local);
        if (parent != null) parent.collectBindings(type, out);
    }

    @Override
    public <T> T getOrCreate(Class<T> type, Supplier<T> factory) {
        if (closed.get()) throw new IllegalStateException("ComponentContainer '" + name + "' is closed");
        Optional<T> existing = find(type);
        if (existing.isPresent()) return existing.get();
        synchronized (this) {
            if (closed.get()) throw new IllegalStateException("ComponentContainer '" + name + "' is closed");
            Optional<T> recheck = find(type);
            if (recheck.isPresent()) return recheck.get();
            T created = Objects.requireNonNull(factory.get(), "factory returned null for " + type.getName());
            rootScope.track(register(type, created, ServicePriority.Normal, name));
            if (created instanceof AutoCloseable c) {
                rootScope.track(c);
            }
            return created;
        }
    }

    public List<Binding<?>> snapshotBindings() {
        List<Binding<?>> out = new ArrayList<>();
        for (List<Binding<?>> bucket : bindings.values()) {
            out.addAll(bucket);
        }
        out.sort(Comparator.comparing((Binding<?> b) -> b.type().getName()).thenComparing(BINDING_ORDER));
        return List.copyOf(out);
    }

    @Override
    public ResourceScope scopeFor(String ownerKey) {
        if (closed.get()) throw new IllegalStateException("ComponentContainer '" + name + "' is closed");
        return ownerScopes.computeIfAbsent(ownerKey, _ -> new ResourceScope(errorHandler));
    }

    @Override
    public void closeOwner(String ownerKey) {
        unregisterOwner(ownerKey);
        ResourceScope scope = ownerScopes.remove(ownerKey);
        if (scope != null) {
            scope.close();
        }
    }

    @Override
    public List<String> activeOwners() {
        return List.copyOf(ownerScopes.keySet());
    }

    @Override
    public List<String> registeredTypes() {
        return bindings.keySet().stream().map(Class::getSimpleName).sorted().toList();
    }

    public List<String> componentNames() {
        return components.stream().map(ManagedComponent::name).toList();
    }

    public Map<String, Object> containerMetrics() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("components", componentNames());
        out.put("componentCount", components.size());
        out.put("serviceCount", bindings.size());
        out.put("startupMs", startupMillis);
        out.put("reloads", reloader.reloadCount());
        ReloadReport last = reloader.lastReport();
        if (last != null) {
            out.put("lastReload", last.isSuccess() ? "OK" : last.getClass().getSimpleName());
        }
        return out;
    }

    /**
     * Starts all declared components through Load -> Enable -> PostEnable phases.
     * Automatically registers {@link Listener}, {@link AutoCloseable}, and {@link ComponentLifecycle.ReloadableComponent}
     * instances, and rolls back all initialized components in strict LIFO order if any step throws.
     */
    @SuppressWarnings("unchecked")
    public synchronized void start(List<Object> declaredComponents) {
        if (started || closed.get()) {
            throw new IllegalStateException("ComponentContainer '" + name + "' has already been used");
        }
        started = true;
        long startNanos = System.nanoTime();
        try {
            for (Object comp : Objects.requireNonNull(declaredComponents, "declaredComponents")) {
                Objects.requireNonNull(comp, "Component must not be null");
                String compName = comp.getClass().getSimpleName();
                ResourceScope compScope = new ResourceScope(errorHandler);
                ComponentContext ctx = new ComponentContext(compName, this, compScope, diagnostics);
                ManagedComponent managed = new ManagedComponent(compName, comp, compScope, ctx, new AtomicBoolean());
                components.add(managed);
                Class<Object> concreteType = (Class<Object>) comp.getClass();
                compScope.track(register(concreteType, comp, ServicePriority.Normal, compName));
                if (comp instanceof AutoCloseable closeable) {
                    compScope.track(closeable);
                }
                if (comp instanceof ComponentLifecycle.ReloadableComponent reloadable) {
                    ctx.onReload(reloadable);
                }
            }

            // Phase 1: Loadable
            for (ManagedComponent m : components) {
                m.active.set(true);
                if (m.instance instanceof ComponentLifecycle.Loadable loadable) {
                    loadable.load(m.context);
                }
                if (closed.get()) throw new IllegalStateException("Container closed during load of " + m.name);
            }

            // Phase 2: Enableable + automatic Listener registration
            for (ManagedComponent m : components) {
                if (m.instance instanceof ComponentLifecycle.Enableable enableable) {
                    enableable.enable(m.context);
                }
                if (m.instance instanceof Listener listener && plugin != null) {
                    m.context.registerListener(listener);
                }
                if (closed.get()) throw new IllegalStateException("Container closed during enable of " + m.name);
            }

            // Phase 3: PostEnableable
            for (ManagedComponent m : components) {
                if (m.instance instanceof ComponentLifecycle.PostEnableable post) {
                    post.postEnable(m.context);
                }
                if (closed.get()) throw new IllegalStateException("Container closed during postEnable of " + m.name);
            }

            startupMillis = (System.nanoTime() - startNanos) / 1_000_000L;
            if (diagnostics != null && plugin != null) {
                rootScope.track(diagnostics.register(plugin.getName(), "container", this::containerMetrics));
            }
        } catch (Throwable failure) {
            close();
            if (failure instanceof RuntimeException re) throw re;
            if (failure instanceof Error err) throw err;
            throw new IllegalStateException("Failed to start ComponentContainer '" + name + "'", failure);
        }
    }

    @Override
    public boolean isClosed() {
        return closed.get();
    }

    @Override
    public void close() {
        List<ComponentContainer> childSnapshot;
        List<ManagedComponent> compSnapshot;
        List<ResourceScope> ownerScopeSnapshot;
        synchronized (this) {
            if (!closed.compareAndSet(false, true)) return;
            childSnapshot = new ArrayList<>(children);
            children.clear();
            compSnapshot = new ArrayList<>(components);
            components.clear();
            ownerScopeSnapshot = new ArrayList<>(ownerScopes.values());
            ownerScopes.clear();
        }
        if (parent != null) {
            parent.detachChild(this);
        }
        for (int i = childSnapshot.size() - 1; i >= 0; i--) {
            try {
                childSnapshot.get(i).close();
            } catch (Throwable ex) {
                errorHandler.accept(ex);
            }
        }
        for (int i = compSnapshot.size() - 1; i >= 0; i--) {
            ManagedComponent m = compSnapshot.get(i);
            if (m.active.get() && m.instance instanceof ComponentLifecycle.Disposable disposable) {
                try {
                    disposable.disable();
                } catch (Throwable ex) {
                    errorHandler.accept(ex);
                }
            }
            m.scope.close();
        }
        for (int i = ownerScopeSnapshot.size() - 1; i >= 0; i--) {
            ownerScopeSnapshot.get(i).close();
        }
        reloader.clear();
        rootScope.close();
        bindings.clear();
    }

    private synchronized void detachChild(ComponentContainer child) {
        children.remove(child);
    }

    private void removeBinding(Binding<?> target) {
        bindings.computeIfPresent(target.type(), (_, existing) -> {
            List<Binding<?>> next = new ArrayList<>(existing.size());
            for (Binding<?> b : existing) {
                if (b.sequence() != target.sequence()) next.add(b);
            }
            return next.isEmpty() ? null : List.copyOf(next);
        });
    }
}
