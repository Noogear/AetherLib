package com.aether.runtime.hub;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

public final class AetherServiceHub implements AutoCloseable {
    public static final int ABI_VERSION = 3;
    private static final String HOST_NAME = "AetherLib";
    private static final Map<Plugin, AetherServiceHub> LOCAL = new ConcurrentHashMap<>();

    private final Plugin host;
    private final ConcurrentHashMap<Class<?>, Object> engines = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Class<?>, Object> bindings = new ConcurrentHashMap<>();
    private final Map<Plugin, Set<AutoCloseable>> scopes = new LinkedHashMap<>();
    private volatile boolean closed;

    private AetherServiceHub(Plugin host) {
        this.host = host;
    }

    public static AetherServiceHub install(Plugin host) {
        var hub = new AetherServiceHub(host);
        host.getServer().getServicesManager().register(AetherServiceHub.class, hub, host, ServicePriority.Highest);
        return hub;
    }

    public static boolean isModularPlugin(Plugin plugin) {
        if (plugin == null) {
            return false;
        }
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
            shared.openScope(plugin);
        } else if (plugin.getServer().getPluginManager().getPlugin(HOST_NAME) != null) {
            plugin.getLogger().info("已安装 AetherLib。可切换到 modular 发行包以使用共享运行时。");
        }
        return true;
    }

    public static AetherServiceHub forPlugin(Plugin owner) {
        var shared = shared();
        var hub = shared != null ? shared : LOCAL.computeIfAbsent(owner, AetherServiceHub::new);
        hub.openScope(owner);
        return hub;
    }

    public static Plugin hostFor(Plugin owner) {
        var shared = shared();
        return shared == null ? owner : shared.host();
    }

    public static void closePluginScope(Plugin owner) {
        var local = LOCAL.remove(owner);
        if (local != null) {
            local.close();
        }
        var shared = shared();
        if (shared != null) {
            shared.closeScope(owner);
        }
    }

    public static @org.jetbrains.annotations.Nullable AetherServiceHub shared() {
        return Bukkit.getServer() == null ? null : Bukkit.getServicesManager().load(AetherServiceHub.class);
    }

    public int abiVersion() {
        return ABI_VERSION;
    }

    public Plugin host() {
        return host;
    }

    public <T> T engine(Class<T> type, Function<Plugin, T> factory) {
        if (closed) {
            throw new IllegalStateException("Aether runtime is closed");
        }
        Object existing = engines.get(type);
        if (existing == null) existing = bindings.get(type);
        if (existing != null) {
            return type.cast(existing);
        }
        synchronized (this) {
            if (closed) {
                throw new IllegalStateException("Aether runtime is closed");
            }
            Object recheck = engines.get(type);
            if (recheck == null) recheck = bindings.get(type);
            if (recheck != null) {
                return type.cast(recheck);
            }
            T created = factory.apply(host);
            engines.put(type, created);
            return created;
        }
    }

    public synchronized <T extends AutoCloseable> T track(Plugin owner, T resource) {
        openScope(owner).add(resource);
        return resource;
    }

    public synchronized <T> AutoCloseable bindEngine(Plugin owner, Class<T> type, T engine) {
        openScope(owner);
        if (engines.containsKey(type) || bindings.putIfAbsent(type, java.util.Objects.requireNonNull(engine)) != null) {
            throw new IllegalStateException("An engine is already registered: " + type.getName());
        }
        return track(owner, new AutoCloseable() {
            @Override public void close() {
                synchronized (AetherServiceHub.this) {
                    bindings.remove(type, engine);
                    forget(owner, this);
                }
            }
        });
    }

    public synchronized void forget(Plugin owner, AutoCloseable resource) {
        var scope = scopes.get(owner);
        if (scope != null) {
            scope.remove(resource);
        }
    }

    private synchronized Set<AutoCloseable> openScope(Plugin owner) {
        if (closed) {
            throw new IllegalStateException("Aether runtime is closed");
        }
        return scopes.computeIfAbsent(owner, ignored -> new LinkedHashSet<>());
    }

    void closeScope(Plugin owner) {
        Set<AutoCloseable> resources;
        synchronized (this) {
            resources = scopes.remove(owner);
        }
        if (resources != null) {
            closeAll(new ArrayList<>(resources));
        }
    }

    public <T> T findEngine(Class<T> type) {
        Object found = engines.get(type);
        if (found == null) found = bindings.get(type);
        return type.cast(found);
    }

    public synchronized List<String> activePlugins() {
        return scopes.keySet().stream().filter(plugin -> plugin != host).map(Plugin::getName).toList();
    }

    public List<String> activeEngines() {
        return java.util.stream.Stream.concat(engines.keySet().stream(), bindings.keySet().stream())
                .map(Class::getSimpleName).toList();
    }

    @Override
    public void close() {
        var resources = new ArrayList<Object>();
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            resources.addAll(engines.values());
            scopes.values().forEach(resources::addAll);
            engines.clear();
            bindings.clear();
            scopes.clear();
        }
        closeAll(resources);
    }

    private void closeAll(ArrayList<?> resources) {
        for (Object resource : resources.reversed()) {
            if (resource instanceof AutoCloseable closeable) {
                try {
                    closeable.close();
                } catch (Exception error) {
                    host.getSLF4JLogger().warn("Failed to close Aether runtime resource", error);
                }
            }
        }
    }
}
