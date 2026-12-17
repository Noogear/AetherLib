package com.aether.extension;

import com.aether.kernel.ComponentContainer;
import com.aether.kernel.ReloadReport;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Reusable topological JAR addon lifecycle manager backed by {@link DependencyGraphSorter},
 * {@link DagAddonClassLoader}, and per-addon child {@link ComponentContainer}s so every addon
 * enjoys the exact same {@code load / enable / postEnable / reload / disable} lifecycle as a main plugin.
 */
public final class AddonManager<A extends AddonManager.ManagedAddon> implements AutoCloseable {

    /**
     * Minimal lifecycle SPI implemented by host addon base classes.
     * Addons may either implement {@link com.aether.kernel.ComponentLifecycle} hooks directly on
     * {@code this} or override {@link #components(ComponentContainer)} to expose multiple components.
     */
    public interface ManagedAddon {
        default List<Object> components(ComponentContainer container) {
            return List.of(this);
        }
    }

    public record LoadedAddon<A extends ManagedAddon>(
            AddonManifest manifest,
            Path jarPath,
            DagAddonClassLoader classLoader,
            A instance,
            ComponentContainer container
    ) {}

    public record DiscoveryEntry(AddonManifest manifest, Path jarPath) {}

    @FunctionalInterface
    public interface Instantiator<A extends ManagedAddon> {
        A instantiate(AddonManifest manifest, DagAddonClassLoader classLoader) throws Exception;
    }

    private final ClassLoader hostLoader;
    private final ComponentContainer parentContainer;
    private final boolean ownsParentContainer;
    private final List<String> blockedPrefixes;
    private final List<String> extraParentFirstPrefixes;
    private final Consumer<Throwable> errorHandler;
    private final Map<String, LoadedAddon<A>> loaded = new ConcurrentHashMap<>();
    private final List<String> loadOrder = new ArrayList<>();

    public AddonManager(
            ClassLoader hostLoader,
            @Nullable ComponentContainer parentContainer,
            Collection<String> blockedPrefixes,
            Collection<String> extraParentFirstPrefixes,
            @Nullable Consumer<Throwable> errorHandler
    ) {
        this.hostLoader = Objects.requireNonNull(hostLoader, "hostLoader");
        this.errorHandler = errorHandler != null ? errorHandler : _ -> {};
        this.ownsParentContainer = parentContainer == null;
        this.parentContainer = parentContainer != null
                ? parentContainer
                : ComponentContainer.root("addons", null, null, this.errorHandler);
        this.blockedPrefixes = List.copyOf(blockedPrefixes != null ? blockedPrefixes : List.of());
        this.extraParentFirstPrefixes = List.copyOf(extraParentFirstPrefixes != null ? extraParentFirstPrefixes : List.of());
    }

    public ComponentContainer parentContainer() {
        return parentContainer;
    }

    public synchronized Map<String, String> loadAll(
            Collection<DiscoveryEntry> discovered,
            Set<String> availableExternalPlugins,
            Instantiator<A> instantiator
    ) {
        var sort = DependencyGraphSorter.sort(
                discovered,
                e -> e.manifest().id(),
                e -> e.manifest().depend(),
                e -> e.manifest().softDepend(),
                availableExternalPlugins != null ? availableExternalPlugins : Set.of()
        );
        Map<String, String> failures = new LinkedHashMap<>(sort.rejectedWithReason());
        for (DiscoveryEntry entry : sort.ordered()) {
            String id = entry.manifest().id();
            if (loaded.containsKey(id)) continue;
            List<ClassLoader> depLoaders = new ArrayList<>();
            for (String dep : entry.manifest().depend()) {
                LoadedAddon<A> target = loaded.get(dep);
                if (target != null) depLoaders.add(target.classLoader());
            }
            for (String dep : entry.manifest().softDepend()) {
                LoadedAddon<A> target = loaded.get(dep);
                if (target != null) depLoaders.add(target.classLoader());
            }
            ComponentContainer childContainer = parentContainer.createChild("addon:" + id, parentContainer.plugin());
            DagAddonClassLoader loader = null;
            try {
                loader = new DagAddonClassLoader(
                        id, entry.jarPath(), hostLoader, blockedPrefixes, extraParentFirstPrefixes, depLoaders
                );
                A addon = Objects.requireNonNull(instantiator.instantiate(entry.manifest(), loader), "null addon instance");
                childContainer.start(addon.components(childContainer));
                loaded.put(id, new LoadedAddon<>(entry.manifest(), entry.jarPath(), loader, addon, childContainer));
                loadOrder.add(id);
            } catch (Throwable ex) {
                errorHandler.accept(ex);
                childContainer.close();
                if (loader != null) {
                    try { loader.close(); } catch (Exception ignored) {}
                }
                failures.put(id, ex.getClass().getSimpleName() + ": " + ex.getMessage());
            }
        }
        return Collections.unmodifiableMap(failures);
    }

    public Map<String, ReloadReport> reloadAll() {
        Map<String, ReloadReport> reports = new LinkedHashMap<>();
        for (LoadedAddon<A> addon : loadedAddons()) {
            reports.put(addon.manifest().id(), addon.container().reloader().reloadSync());
        }
        return Collections.unmodifiableMap(reports);
    }

    public Optional<LoadedAddon<A>> find(String id) {
        return Optional.ofNullable(loaded.get(id));
    }

    public List<LoadedAddon<A>> loadedAddons() {
        List<LoadedAddon<A>> out = new ArrayList<>(loadOrder.size());
        synchronized (this) {
            for (String id : loadOrder) {
                LoadedAddon<A> entry = loaded.get(id);
                if (entry != null) out.add(entry);
            }
        }
        return List.copyOf(out);
    }

    public synchronized boolean unload(String id) {
        LoadedAddon<A> entry = loaded.remove(id);
        if (entry == null) return false;
        loadOrder.remove(id);
        try {
            entry.container().close();
        } catch (Throwable ex) {
            errorHandler.accept(ex);
        } finally {
            try { entry.classLoader().close(); } catch (Exception ignored) {}
        }
        return true;
    }

    @Override
    public synchronized void close() {
        List<String> reverse = new ArrayList<>(loadOrder);
        Collections.reverse(reverse);
        for (String id : reverse) {
            unload(id);
        }
        if (ownsParentContainer) {
            parentContainer.close();
        }
    }
}
