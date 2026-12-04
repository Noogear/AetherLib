package com.aether.gui.menu;

import com.aether.config.core.ConfigManager;
import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.view.ConfigSection;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Loads and hot-reloads a directory of Aether declarative YAML menu files ({@code menus/*.yml})
 * directly into a {@link MenuRegistry}.
 */
public final class MenuDirectoryLoader {

    public record LoadReport(int loadedCount, List<String> menuIds, List<String> errors) {
        public LoadReport {
            menuIds = List.copyOf(menuIds);
            errors = List.copyOf(errors);
        }

        public boolean hasErrors() {
            return !errors.isEmpty();
        }
    }

    private final Path menusDir;
    private final ConfigManager configManager;
    private final MenuRegistry registry;
    private final ResourceProvider resourceProvider;
    private final List<String> defaultMenuResources;

    public MenuDirectoryLoader(
            Path menusDir,
            ConfigManager configManager,
            MenuRegistry registry,
            ResourceProvider resourceProvider,
            Collection<String> defaultMenuResources
    ) {
        this.menusDir = Objects.requireNonNull(menusDir, "menusDir");
        this.configManager = Objects.requireNonNull(configManager, "configManager");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.resourceProvider = resourceProvider != null ? resourceProvider : name -> null;
        this.defaultMenuResources = defaultMenuResources != null
                ? List.copyOf(defaultMenuResources)
                : Collections.emptyList();
    }

    /**
     * Ensures default bundled menu YAML files exist, clears previously compiled menus,
     * and parses/compiles every {@code *.yml} / {@code *.yaml} file in {@code menusDir}.
     */
    public LoadReport loadAll() {
        return loadAll(true);
    }

    /**
     * Loads all YAML menus from {@code menusDir}. When {@code clearExisting} is {@code false},
     * menus are merged into the shared {@link MenuRegistry} without wiping menus loaded from
     * other directories (ideal for mounting addon menu directories onto a host).
     */
    public LoadReport loadAll(boolean clearExisting) {
        List<String> loaded = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        try {
            Files.createDirectories(menusDir);
            extractMissingDefaults(errors);
        } catch (IOException ex) {
            errors.add("Failed to prepare menus directory " + menusDir + ": " + ex.getMessage());
            return new LoadReport(0, loaded, errors);
        }

        Map<String, CompiledMenu> previousMenus = registry.menusSnapshot();
        if (clearExisting) {
            registry.clearMenus();
        }
        List<Path> files;
        try (Stream<Path> stream = Files.walk(menusDir)) {
            files = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        return n.endsWith(".yml") || n.endsWith(".yaml");
                    })
                    .sorted(Comparator.comparing(p -> menusDir.relativize(p).toString().replace('\\', '/')))
                    .toList();
        } catch (IOException ex) {
            previousMenus.forEach(registry::restoreMenu);
            errors.add("Failed to list menus directory " + menusDir + ": " + ex.getMessage());
            return new LoadReport(previousMenus.size(), List.copyOf(previousMenus.keySet()), errors);
        }

        Map<String, String> defaultByMenuId = new java.util.LinkedHashMap<>();
        for (String resourcePath : defaultMenuResources) {
            if (resourcePath == null || resourcePath.isBlank()) continue;
            String rel = relativeMenuPath(resourcePath);
            String id = stripExtension(rel).toLowerCase(Locale.ROOT);
            defaultByMenuId.put(id, resourcePath);
        }

        for (Path file : files) {
            String relPath = menusDir.relativize(file).toString().replace('\\', '/');
            String menuId = stripExtension(relPath).toLowerCase(Locale.ROOT);
            try {
                String raw = Files.readString(file, StandardCharsets.UTF_8);
                ConfigDiagnostics diag = new ConfigDiagnostics();
                ConfigSection section = configManager.parseSection(relPath, new StringReader(raw), diag);
                if (diag.hasErrors()) {
                    errors.add(relPath + ": " + diag.formatAll());
                    if (restoreOrFallback(menuId, previousMenus, defaultByMenuId.get(menuId))) {
                        loaded.add(menuId);
                    }
                    continue;
                }
                registry.loadAndCompile(menuId, section);
                loaded.add(menuId);
            } catch (Exception ex) {
                errors.add(relPath + ": " + ex.getMessage());
                if (restoreOrFallback(menuId, previousMenus, defaultByMenuId.get(menuId))) {
                    loaded.add(menuId);
                }
            }
        }
        return new LoadReport(loaded.size(), loaded, errors);
    }

    private boolean restoreOrFallback(
            String menuId,
            Map<String, CompiledMenu> previousMenus,
            @Nullable String bundledResourcePath
    ) {
        CompiledMenu prev = previousMenus.get(menuId);
        if (prev != null) {
            registry.restoreMenu(menuId, prev);
            return true;
        }
        if (bundledResourcePath != null) {
            try (InputStream in = resourceProvider.open(bundledResourcePath)) {
                if (in != null) {
                    String raw = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    ConfigDiagnostics diag = new ConfigDiagnostics();
                    ConfigSection section = configManager.parseSection(bundledResourcePath, new StringReader(raw), diag);
                    if (!diag.hasErrors()) {
                        registry.loadAndCompile(menuId, section);
                        return true;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    private void extractMissingDefaults(List<String> errors) {
        for (String resourcePath : defaultMenuResources) {
            if (resourcePath == null || resourcePath.isBlank()) {
                continue;
            }
            String rel = relativeMenuPath(resourcePath);
            Path target = menusDir.resolve(rel).normalize();
            if (!target.startsWith(menusDir) || Files.exists(target)) {
                continue;
            }
            try (InputStream in = resourceProvider.open(resourcePath)) {
                if (in != null) {
                    if (target.getParent() != null) {
                        Files.createDirectories(target.getParent());
                    }
                    Files.copy(in, target);
                }
            } catch (IOException ex) {
                errors.add("Failed to extract default menu " + resourcePath + ": " + ex.getMessage());
            }
        }
    }

    private static String relativeMenuPath(String resourcePath) {
        String norm = resourcePath.trim().replace('\\', '/');
        while (norm.startsWith("/")) {
            norm = norm.substring(1);
        }
        if (norm.startsWith("menus/")) {
            norm = norm.substring("menus/".length());
        } else if (norm.contains("/")) {
            // Preserve only nested path after the top resource folder if not under menus/
            int idx = norm.lastIndexOf('/');
            norm = norm.substring(idx + 1);
        }
        return norm;
    }

    private static String stripExtension(String path) {
        int slash = path.lastIndexOf('/');
        int dot = path.lastIndexOf('.');
        return dot > slash ? path.substring(0, dot) : path;
    }
}
