package com.aether.extension;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Isolated {@link URLClassLoader} for JAR addons supporting:
 * <ol>
 *   <li>Hard blocking of host internal implementation packages (e.g. {@code com.aether.sky.core.})</li>
 *   <li>Parent-first delegation for JDK, Paper/Adventure/Brigadier, shared un-relocated APIs, and {@code com.aether.extension.}</li>
 *   <li>Child-first loading of the addon JAR's own classes</li>
 *   <li>Explicit DAG delegation across declared {@code depend} / {@code softDepend} addon or external plugin classloaders</li>
 *   <li>Parent fallback for optional third-party server plugins (e.g. Vault, PacketEvents)</li>
 * </ol>
 */
public final class DagAddonClassLoader extends URLClassLoader {

    public static final List<String> DEFAULT_PARENT_FIRST_PREFIXES = List.of(
            "java.",
            "javax.",
            "jdk.",
            "sun.",
            "com.aether.extension.",
            "com.aether.config.",
            "org.bukkit.",
            "io.papermc.",
            "net.kyori.",
            "com.mojang.brigadier.",
            "org.slf4j.",
            "org.jetbrains.annotations."
    );

    private static final ThreadLocal<Set<DagAddonClassLoader>> ACTIVE_LOOKUPS = ThreadLocal.withInitial(HashSet::new);

    private final String addonId;
    private final List<String> blockedPrefixes;
    private final List<String> parentFirstPrefixes;
    private final CopyOnWriteArrayList<ClassLoader> dependencyLoaders = new CopyOnWriteArrayList<>();

    public DagAddonClassLoader(
            String addonId,
            Path jarPath,
            ClassLoader parent,
            Collection<String> blockedPrefixes,
            Collection<String> extraParentFirstPrefixes,
            Collection<? extends ClassLoader> initialDependencyLoaders
    ) throws IOException {
        super("aether-addon-" + Objects.requireNonNull(addonId, "addonId"),
                new URL[]{Objects.requireNonNull(jarPath, "jarPath").toUri().toURL()},
                Objects.requireNonNull(parent, "parent"));
        this.addonId = addonId;
        this.blockedPrefixes = normalizePrefixes(blockedPrefixes);
        List<String> mergedParent = new java.util.ArrayList<>(DEFAULT_PARENT_FIRST_PREFIXES);
        if (extraParentFirstPrefixes != null) {
            for (String p : normalizePrefixes(extraParentFirstPrefixes)) {
                if (!mergedParent.contains(p)) {
                    mergedParent.add(p);
                }
            }
        }
        this.parentFirstPrefixes = List.copyOf(mergedParent);
        if (initialDependencyLoaders != null) {
            for (ClassLoader cl : initialDependencyLoaders) {
                if (cl != null && cl != this && !this.dependencyLoaders.contains(cl)) {
                    this.dependencyLoaders.add(cl);
                }
            }
        }
    }

    public String addonId() {
        return addonId;
    }

    public void addDependencyLoader(ClassLoader loader) {
        if (loader != null && loader != this && !dependencyLoaders.contains(loader)) {
            dependencyLoaders.add(loader);
        }
    }

    public List<ClassLoader> dependencyLoaders() {
        return List.copyOf(dependencyLoaders);
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        for (String blocked : blockedPrefixes) {
            if (name.startsWith(blocked)) {
                throw new ClassNotFoundException(
                        "Addon '" + addonId + "' may not access restricted host internal class: " + name
                );
            }
        }
        synchronized (getClassLoadingLock(name)) {
            Class<?> loaded = findLoadedClass(name);
            if (loaded != null) {
                return resolveIfNeeded(loaded, resolve);
            }

            if (isParentFirst(name)) {
                return super.loadClass(name, resolve);
            }

            // 1. Try local addon JAR first
            try {
                return resolveIfNeeded(findClass(name), resolve);
            } catch (ClassNotFoundException ignored) {
            }

            // 2. Try declared dependency addon/plugin classloaders (DAG-safe)
            Class<?> fromDep = findInDependencies(name, resolve);
            if (fromDep != null) {
                return fromDep;
            }

            // 3. Fallback to parent (server/Paper plugin classpath)
            return super.loadClass(name, resolve);
        }
    }

    /**
     * Attempts to load a class strictly from this addon's JAR (or its own transitive dependencies)
     * without falling back to the global parent classloader.
     */
    public @Nullable Class<?> loadClassFromAddon(String name, boolean resolve) {
        for (String blocked : blockedPrefixes) {
            if (name.startsWith(blocked)) {
                return null;
            }
        }
        Set<DagAddonClassLoader> visited = ACTIVE_LOOKUPS.get();
        if (!visited.add(this)) {
            return null;
        }
        try {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded != null) {
                    return resolveIfNeeded(loaded, resolve);
                }
                try {
                    return resolveIfNeeded(findClass(name), resolve);
                } catch (ClassNotFoundException ignored) {
                }
                return findInDependencies(name, resolve);
            }
        } finally {
            visited.remove(this);
        }
    }

    private @Nullable Class<?> findInDependencies(String name, boolean resolve) {
        if (dependencyLoaders.isEmpty()) {
            return null;
        }
        Set<DagAddonClassLoader> visited = ACTIVE_LOOKUPS.get();
        boolean addedSelf = visited.add(this);
        try {
            for (ClassLoader dep : dependencyLoaders) {
                if (dep instanceof DagAddonClassLoader dagDep) {
                    Class<?> found = dagDep.loadClassFromAddon(name, resolve);
                    if (found != null) {
                        return found;
                    }
                } else {
                    try {
                        return dep.loadClass(name);
                    } catch (ClassNotFoundException ignored) {
                    }
                }
            }
            return null;
        } finally {
            if (addedSelf) {
                visited.remove(this);
            }
        }
    }

    private boolean isParentFirst(String name) {
        for (String prefix : parentFirstPrefixes) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private Class<?> resolveIfNeeded(Class<?> cls, boolean resolve) {
        if (resolve) {
            resolveClass(cls);
        }
        return cls;
    }

    private static List<String> normalizePrefixes(@Nullable Collection<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<String> out = new java.util.ArrayList<>(raw.size());
        for (String s : raw) {
            if (s != null && !s.isBlank()) {
                String trimmed = s.trim();
                out.add(trimmed.endsWith(".") ? trimmed : trimmed + ".");
            }
        }
        return List.copyOf(out);
    }
}
