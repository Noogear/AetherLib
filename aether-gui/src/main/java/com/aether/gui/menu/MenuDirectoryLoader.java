package com.aether.gui.menu;

import com.aether.config.core.ConfigManager;
import com.aether.config.core.DeclarativePackLoader;
import com.aether.config.core.ResourceProvider;

import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Loads and hot-reloads a directory of Aether declarative YAML menu files ({@code menus/*.yml})
 * directly into a {@link MenuRegistry}, backed by the shared {@link DeclarativePackLoader}.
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
    private final DeclarativePackLoader<CompiledMenu> packLoader;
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
        this.packLoader = new DeclarativePackLoader<>(Objects.requireNonNull(configManager, "configManager"), "menus");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.resourceProvider = resourceProvider != null ? resourceProvider : name -> null;
        this.defaultMenuResources = defaultMenuResources != null
                ? List.copyOf(defaultMenuResources)
                : Collections.emptyList();
    }

    public LoadReport loadAll() {
        return loadAll(true);
    }

    public LoadReport loadAll(boolean clearExisting) {
        Map<String, CompiledMenu> previousMenus = registry.menusSnapshot();
        if (clearExisting) {
            registry.clearMenus();
        }
        DeclarativePackLoader.PackLoadResult<CompiledMenu> res = packLoader.loadDirectory(
                menusDir,
                resourceProvider,
                defaultMenuResources,
                previousMenus,
                registry::loadAndCompile,
                registry::restoreMenu
        );
        List<String> loaded = List.copyOf(res.loaded().keySet());
        return new LoadReport(loaded.size(), loaded, res.errors());
    }
}
