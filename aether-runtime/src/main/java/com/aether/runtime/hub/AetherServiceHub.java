package com.aether.runtime.hub;

import com.aether.registry.RegistrationHandle;
import com.aether.runtime.ResourceScope;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Thin cross-plugin host bridge delegating directly to the root {@link ServiceHost}
 * ({@code ComponentContainer} on live AetherLib servers). Retains ABI validation, modular
 * plugin detection, and Bukkit {@code ServicesManager} boundary publication while eliminating
 * duplicated scope maps and ad-hoc engine tables.
 */
public final class AetherServiceHub implements AutoCloseable {

    public static final int ABI_VERSION = 3;
    private static final String HOST_NAME = "AetherLib";
    private static final Map<Plugin, AetherServiceHub> LOCAL = new ConcurrentHashMap<>();

    private final Plugin host;
    private final ServiceHost container;

    private AetherServiceHub(Plugin host, ServiceHost container) {
        this.host = Objects.requireNonNull(host, "host");
        this.container = Objects.requireNonNull(container, "container");
    }

    public static AetherServiceHub install(Plugin host, ServiceHost rootContainer) {
        var hub = new AetherServiceHub(host, rootContainer);
        host.getServer().getServicesManager().register(AetherServiceHub.class, hub, host, ServicePriority.Highest);
        AetherServices.invalidate(AetherServiceHub.class);
        return hub;
    }

    public static AetherServiceHub install(Plugin host) {
        return install(host, new LocalServiceHost(host));
    }

    public static boolean isModularPlugin(@Nullable Plugin plugin) {
        if (plugin == null) return false;
        var meta = plugin.getPluginMeta();
        var deps = meta != null ? meta.getPluginDependencies() : null;
        return deps != null && deps.contains(HOST_NAME);
    }

    public static boolean validateEnvironment(Plugin plugin) {
        if (HOST_NAME.equals(plugin.getName())) {
            return true;
        }
        var shared = shared();
        if (isModularPlugin(plugin)) {
            if (shared == null || shared.abiVersion() != ABI_VERSION) {
                plugin.getLogger().severe("AetherLib 运行时缺失或 ABI 不匹配，请安装与当前插件一起构建的 AetherLib。");
                plugin.getServer().getPluginManager().disablePlugin(plugin);
                return false;
            }
            shared.container.scopeFor(ownerKey(plugin));
        } else if (plugin.getServer() != null && plugin.getServer().getPluginManager() != null
                && plugin.getServer().getPluginManager().getPlugin(HOST_NAME) != null) {
            plugin.getLogger().info("已安装 AetherLib。可切换到 modular 发行包以使用共享运行时。");
        }
        return true;
    }

    public static AetherServiceHub forPlugin(Plugin owner) {
        var shared = shared();
        var hub = shared != null ? shared : LOCAL.computeIfAbsent(owner, p -> new AetherServiceHub(p, new LocalServiceHost(p)));
        hub.container.scopeFor(ownerKey(owner));
        return hub;
    }

    public static void closePluginScope(Plugin owner) {
        var local = LOCAL.remove(owner);
        if (local != null) {
            local.close();
        }
        var shared = shared();
        if (shared != null) {
            shared.container.closeOwner(ownerKey(owner));
        }
    }

    private static String ownerKey(Plugin owner) {
        String name = owner.getName();
        return name != null ? name : "plugin@" + Integer.toHexString(System.identityHashCode(owner));
    }

    public static @Nullable AetherServiceHub shared() {
        return Bukkit.getServer() == null ? null : Bukkit.getServicesManager().load(AetherServiceHub.class);
    }

    public int abiVersion() {
        return ABI_VERSION;
    }

    public Plugin host() {
        return host;
    }

    public ServiceHost serviceHost() {
        return container;
    }

    public <T> T engine(Class<T> type, Function<Plugin, T> factory) {
        return container.getOrCreate(type, () -> factory.apply(host));
    }

    public <T> @Nullable T findEngine(Class<T> type) {
        return container.find(type).orElse(null);
    }

    public <T extends AutoCloseable> T track(Plugin owner, T resource) {
        return container.scopeFor(ownerKey(owner)).track(resource);
    }

    public <T> RegistrationHandle bindEngine(Plugin owner, Class<T> type, T engine) {
        Objects.requireNonNull(engine, "engine");
        if (container.find(type).isPresent()) {
            throw new IllegalStateException("An engine is already registered: " + type.getName());
        }
        RegistrationHandle handle = container.register(type, engine, ServicePriority.Normal);
        ResourceScope scope = container.scopeFor(ownerKey(owner));
        RegistrationHandle wrapped = new RegistrationHandle() {
            @Override
            public void close() {
                handle.close();
                scope.untrack(this);
            }
        };
        scope.track(wrapped);
        return wrapped;
    }

    public void forget(Plugin owner, AutoCloseable resource) {
        container.scopeFor(ownerKey(owner)).untrack(resource);
    }

    public List<String> activePlugins() {
        String hostKey = ownerKey(host);
        return container.activeOwners().stream().filter(name -> !name.equals(hostKey)).toList();
    }

    public List<String> activeEngines() {
        return container.registeredTypes();
    }

    @Override
    public void close() {
        container.close();
    }

    /** Minimal fallback {@link ServiceHost} for standalone/headless plugins booted without {@code AetherLibPlugin}. */
    private static final class LocalServiceHost implements ServiceHost {
        private final Plugin host;
        private final ResourceScope rootScope;
        private final ConcurrentHashMap<Class<?>, Object> services = new ConcurrentHashMap<>();
        private final ConcurrentHashMap<String, ResourceScope> ownerScopes = new ConcurrentHashMap<>();

        private LocalServiceHost(Plugin host) {
            this.host = host;
            this.rootScope = new ResourceScope(err -> {
                if (host.getSLF4JLogger() != null) {
                    host.getSLF4JLogger().warn("Failed to close Aether runtime resource", err);
                }
            });
        }

        @Override
        public <T> Optional<T> find(Class<T> type) {
            Object found = services.get(type);
            return found == null ? Optional.empty() : Optional.of(type.cast(found));
        }

        @Override
        public <T> List<T> findAll(Class<T> type) {
            return find(type).map(List::of).orElseGet(List::of);
        }

        @Override
        public <T> T getOrCreate(Class<T> type, Supplier<T> factory) {
            if (rootScope.isClosed()) throw new IllegalStateException("Aether runtime is closed");
            Object existing = services.get(type);
            if (existing != null) return type.cast(existing);
            synchronized (this) {
                if (rootScope.isClosed()) throw new IllegalStateException("Aether runtime is closed");
                Object recheck = services.get(type);
                if (recheck != null) return type.cast(recheck);
                T created = Objects.requireNonNull(factory.get(), "factory returned null");
                services.put(type, created);
                if (created instanceof AutoCloseable c) {
                    rootScope.track(c);
                }
                return created;
            }
        }

        @Override
        public <T> RegistrationHandle register(Class<T> type, T implementation, ServicePriority priority) {
            services.put(type, Objects.requireNonNull(implementation, "implementation"));
            return () -> services.remove(type, implementation);
        }

        @Override
        public ResourceScope scopeFor(String ownerKey) {
            if (rootScope.isClosed()) throw new IllegalStateException("Aether runtime is closed");
            return ownerScopes.computeIfAbsent(ownerKey, _ -> new ResourceScope(err -> {
                if (host.getSLF4JLogger() != null) {
                    host.getSLF4JLogger().warn("Failed to close owner scope resource", err);
                }
            }));
        }

        @Override
        public void closeOwner(String ownerKey) {
            ResourceScope scope = ownerScopes.remove(ownerKey);
            if (scope != null) scope.close();
        }

        @Override
        public List<String> activeOwners() {
            return List.copyOf(ownerScopes.keySet());
        }

        @Override
        public List<String> registeredTypes() {
            return services.keySet().stream().map(Class::getSimpleName).sorted().toList();
        }

        @Override
        public boolean isClosed() {
            return rootScope.isClosed();
        }

        @Override
        public void close() {
            List<ResourceScope> children = new ArrayList<>(ownerScopes.values());
            ownerScopes.clear();
            for (int i = children.size() - 1; i >= 0; i--) {
                children.get(i).close();
            }
            services.clear();
            rootScope.close();
        }
    }
}
