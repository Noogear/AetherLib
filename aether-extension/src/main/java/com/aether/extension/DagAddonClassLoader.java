package com.aether.extension;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Map;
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

    static {
        registerAsParallelCapable();
    }

    public static final List<String> DEFAULT_PARENT_FIRST_PREFIXES = List.of(
            "java.",
            "javax.",
            "jdk.",
            "sun.",
            "com.aether.extension.",
            "com.aether.config.",
            "com.aether.common.",
            "com.aether.database.",
            "com.aether.text.",
            "com.aether.runtime.",
            "com.aether.registry.",
            "com.aether.loop.",
            "com.aether.kernel.",
            "com.aether.hook.",
            "com.aether.action.",
            "com.aether.command.",
            "com.aether.dialog.",
            "com.aether.gui.",
            "com.aether.item.",
            "com.aether.math.",
            "com.aether.packet.",
            "com.aether.protection.",
            "com.aether.trigger.",
            "com.aether.objective.",
            "com.aether.advancement.",
            "com.aether.world.",
            "com.aether.economy.",
            "com.google.",
            "it.unimi.dsi.fastutil.",
            "org.joml.",
            "com.github.benmanes.caffeine.",
            "org.yaml.snakeyaml.",
            "org.bukkit.",
            "io.papermc.",
            "net.kyori.",
            "com.mojang.brigadier.",
            "org.slf4j.",
            "org.jetbrains.annotations."
    );

    private static final ThreadLocal<Set<DagAddonClassLoader>> ACTIVE_LOOKUPS = ThreadLocal.withInitial(HashSet::new);

    private final String addonId;
    private final URL addonUrl;
    private final List<String> blockedResourcePrefixes;
    private final List<String> parentFirstResourcePrefixes;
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
        this.addonUrl = getURLs()[0];
        this.blockedResourcePrefixes = resourcePrefixes(this.blockedPrefixes);
        this.parentFirstResourcePrefixes = resourcePrefixes(parentFirstPrefixes);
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

            // The addon JAR has already been searched.
            return resolveIfNeeded(getParent().loadClass(name), resolve);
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
            if (visited.isEmpty()) {
                ACTIVE_LOOKUPS.remove();
            }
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
                if (visited.isEmpty()) {
                    ACTIVE_LOOKUPS.remove();
                }
            }
        }
    }

    @Override
    public @Nullable URL getResource(String name) {
        String path = resourcePath(name);
        if (path == null) return null;
        if (matches(parentFirstResourcePrefixes, path)) return super.getResource(path);
        URL found = findResource(path);
        if (found == null && !dependencyLoaders.isEmpty()) {
            Set<ClassLoader> visited = new HashSet<>();
            visited.add(this);
            found = findDependencyResource(path, visited);
        }
        return found != null ? found : getParent().getResource(path);
    }

    @Override
    public Enumeration<URL> getResources(String name) throws IOException {
        String path = resourcePath(name);
        if (path == null) return Collections.emptyEnumeration();
        if (matches(parentFirstResourcePrefixes, path)) return super.getResources(path);
        Map<String, URL> resources = new LinkedHashMap<>();
        collectAddonResources(path, new HashSet<>(), resources);
        addResources(resources, getParent().getResources(path));
        return Collections.enumeration(resources.values());
    }

    @Override
    public @Nullable InputStream getResourceAsStream(String name) {
        return open(getResource(name));
    }

    public @Nullable URL findLocalResource(String name) {
        String path = resourcePath(name);
        if (path == null) return null;
        URL resource = findResource(path);
        if (resource == null) return null;
        String expectedPrefix = "jar:" + addonUrl.toExternalForm() + "!/";
        if (resource.toExternalForm().startsWith(expectedPrefix)) {
            return resource;
        }
        try {
            var connection = resource.openConnection();
            connection.setUseCaches(false);
            if (connection instanceof JarURLConnection jar
                    && jar.getJarFileURL().toExternalForm().equals(addonUrl.toExternalForm())) {
                return resource;
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    public @Nullable InputStream openLocalResource(String name) {
        return open(findLocalResource(name));
    }

    private @Nullable URL findDependencyResource(String path, Set<ClassLoader> visited) {
        for (ClassLoader dependency : dependencyLoaders) {
            if (!visited.add(dependency)) continue;
            URL found;
            if (dependency instanceof DagAddonClassLoader addon) {
                if (addon.resourcePath(path) == null) continue;
                found = addon.findResource(path);
                if (found == null) found = addon.findDependencyResource(path, visited);
            } else {
                found = dependency.getResource(path);
            }
            if (found != null) return found;
        }
        return null;
    }

    private void collectAddonResources(String path, Set<ClassLoader> visited, Map<String, URL> resources)
            throws IOException {
        if (!visited.add(this) || resourcePath(path) == null) return;
        addResources(resources, findResources(path));
        for (ClassLoader dependency : dependencyLoaders) {
            if (dependency instanceof DagAddonClassLoader addon) {
                addon.collectAddonResources(path, visited, resources);
            } else if (visited.add(dependency)) {
                addResources(resources, dependency.getResources(path));
            }
        }
    }

    private static void addResources(Map<String, URL> resources, Enumeration<URL> found) {
        while (found.hasMoreElements()) {
            URL url = found.nextElement();
            resources.putIfAbsent(url.toExternalForm(), url);
        }
    }

    private @Nullable String resourcePath(String name) {
        if (name == null) return null;
        int start = 0;
        while (start < name.length() && name.charAt(start) == '/') start++;
        String path = name.substring(start);
        if (path.isEmpty() || path.indexOf('\\') >= 0 || path.contains("//")
                || path.startsWith("./") || path.startsWith("../") || path.contains("/./")
                || path.contains("/../") || path.endsWith("/.") || path.endsWith("/..")) return null;
        return matches(blockedResourcePrefixes, path) ? null : path;
    }

    private static @Nullable InputStream open(@Nullable URL resource) {
        if (resource == null) return null;
        try {
            var connection = resource.openConnection();
            connection.setUseCaches(false);
            return connection.getInputStream();
        } catch (IOException ignored) {
            return null;
        }
    }

    private static List<String> resourcePrefixes(List<String> prefixes) {
        return prefixes.stream().map(prefix -> prefix.replace('.', '/')).toList();
    }

    private static boolean matches(List<String> prefixes, String name) {
        for (String prefix : prefixes) {
            if (name.startsWith(prefix)) return true;
        }
        return false;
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
