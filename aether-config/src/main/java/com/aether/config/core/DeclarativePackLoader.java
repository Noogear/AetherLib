package com.aether.config.core;

import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.view.ConfigSection;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.stream.Stream;

/**
 * Shared declarative YAML directory pack loader unifying directory scanning, bundled default
 * extraction, per-entry rollback/fallback on parse error, and draft YAML preview parsing across
 * {@code aether-gui} and {@code aether-dialog}.
 */
public final class DeclarativePackLoader<T> {

    public record PackLoadResult<T>(
            Map<String, T> loaded,
            List<String> errors
    ) {
        public PackLoadResult {
            loaded = Map.copyOf(loaded);
            errors = List.copyOf(errors);
        }

        public boolean hasErrors() {
            return !errors.isEmpty();
        }
    }

    private final ConfigManager configManager;
    private final String defaultFolderPrefix;

    public DeclarativePackLoader(ConfigManager configManager, String defaultFolderPrefix) {
        this.configManager = Objects.requireNonNull(configManager, "configManager");
        this.defaultFolderPrefix = defaultFolderPrefix == null ? "" : defaultFolderPrefix.trim();
    }

    /** Parses a single YAML draft string (used by Studio live preview across menus & dialogs). */
    public T parseDraft(String id, String rawYaml, BiFunction<String, ConfigSection, T> compiler) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(rawYaml, "rawYaml");
        Objects.requireNonNull(compiler, "compiler");
        ConfigDiagnostics diag = new ConfigDiagnostics();
        ConfigSection section = configManager.parseSection(id + ".yml", new StringReader(rawYaml), diag);
        if (diag.hasErrors()) {
            throw new IllegalArgumentException(id + ": " + diag.formatAll());
        }
        T result = compiler.apply(id, section);
        if (diag.hasErrors()) {
            throw new IllegalArgumentException(id + ": " + diag.formatAll());
        }
        return result;
    }

    /** Ensures bundled default YAML files exist on disk under {@code directory}. */
    public List<String> extractMissingDefaults(
            Path directory,
            @Nullable ResourceProvider resourceProvider,
            @Nullable Collection<String> defaultResources
    ) {
        List<String> errors = new ArrayList<>();
        if (resourceProvider == null || defaultResources == null || defaultResources.isEmpty()) {
            return errors;
        }
        for (String resourcePath : defaultResources) {
            if (resourcePath == null || resourcePath.isBlank()) continue;
            String rel = relativeResourcePath(resourcePath);
            Path target = directory.resolve(rel).normalize();
            if (!target.startsWith(directory) || Files.exists(target)) continue;
            try (InputStream in = resourceProvider.open(resourcePath)) {
                if (in != null) {
                    if (target.getParent() != null) {
                        Files.createDirectories(target.getParent());
                    }
                    Files.copy(in, target);
                }
            } catch (IOException ex) {
                errors.add("Failed to extract default resource " + resourcePath + ": " + ex.getMessage());
            }
        }
        return errors;
    }

    /** Walks all {@code *.yml} / {@code *.yaml} files in deterministic relative-path order. */
    public List<Path> scanYamlFiles(Path directory) throws IOException {
        try (Stream<Path> stream = Files.walk(directory)) {
            return stream
                    .filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .filter(DeclarativePackLoader::isYamlFile)
                    .sorted(Comparator.comparing(p -> directory.relativize(p).toString().replace('\\', '/')))
                    .toList();
        }
    }

    /**
     * Loads and compiles all YAML entries from {@code directory} with automatic fallback to
     * {@code previousEntries} or bundled default resources if an individual file fails to parse.
     */
    public PackLoadResult<T> loadDirectory(
            Path directory,
            @Nullable ResourceProvider resourceProvider,
            @Nullable Collection<String> defaultResources,
            Map<String, T> previousEntries,
            BiFunction<String, ConfigSection, T> compiler,
            @Nullable BiConsumer<String, T> restorer
    ) {
        Map<String, T> loaded = new LinkedHashMap<>();
        List<String> errors = new ArrayList<>();
        try {
            Files.createDirectories(directory);
            errors.addAll(extractMissingDefaults(directory, resourceProvider, defaultResources));
        } catch (IOException ex) {
            errors.add("Failed to prepare directory " + directory + ": " + ex.getMessage());
            return new PackLoadResult<>(loaded, errors);
        }

        List<Path> files;
        try {
            files = scanYamlFiles(directory);
        } catch (IOException ex) {
            if (restorer != null) previousEntries.forEach(restorer);
            errors.add("Failed to list directory " + directory + ": " + ex.getMessage());
            return new PackLoadResult<>(previousEntries, errors);
        }

        Map<String, String> defaultById = indexDefaultResources(defaultResources);
        for (Path file : files) {
            String relPath = directory.relativize(file).toString().replace('\\', '/');
            String id = stripExtension(relPath).toLowerCase(Locale.ROOT);
            try {
                String raw = Files.readString(file, StandardCharsets.UTF_8);
                ConfigDiagnostics diag = new ConfigDiagnostics();
                ConfigSection section = configManager.parseSection(relPath, new StringReader(raw), diag);
                if (diag.hasErrors()) {
                    errors.add(relPath + ": " + diag.formatAll());
                    T restored = restoreOrFallback(id, previousEntries, defaultById.get(id), resourceProvider, compiler, restorer);
                    if (restored != null) loaded.put(id, restored);
                    continue;
                }
                T compiled = compiler.apply(id, section);
                if (compiled != null) loaded.put(id, compiled);
            } catch (Exception ex) {
                errors.add(relPath + ": " + ex.getMessage());
                T restored = restoreOrFallback(id, previousEntries, defaultById.get(id), resourceProvider, compiler, restorer);
                if (restored != null) loaded.put(id, restored);
            }
        }
        return new PackLoadResult<>(loaded, errors);
    }

    private @Nullable T restoreOrFallback(
            String id,
            Map<String, T> previousEntries,
            @Nullable String bundledResource,
            @Nullable ResourceProvider resourceProvider,
            BiFunction<String, ConfigSection, T> compiler,
            @Nullable BiConsumer<String, T> restorer
    ) {
        T prev = previousEntries.get(id);
        if (prev != null) {
            if (restorer != null) restorer.accept(id, prev);
            return prev;
        }
        if (bundledResource != null && resourceProvider != null) {
            try (InputStream in = resourceProvider.open(bundledResource)) {
                if (in != null) {
                    String raw = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    ConfigDiagnostics diag = new ConfigDiagnostics();
                    ConfigSection section = configManager.parseSection(bundledResource, new StringReader(raw), diag);
                    if (!diag.hasErrors()) {
                        return compiler.apply(id, section);
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private Map<String, String> indexDefaultResources(@Nullable Collection<String> defaultResources) {
        Map<String, String> map = new LinkedHashMap<>();
        if (defaultResources != null) {
            for (String resourcePath : defaultResources) {
                if (resourcePath == null || resourcePath.isBlank()) continue;
                String rel = relativeResourcePath(resourcePath);
                map.put(stripExtension(rel).toLowerCase(Locale.ROOT), resourcePath);
            }
        }
        return map;
    }

    public String relativeResourcePath(String resourcePath) {
        String norm = resourcePath.trim().replace('\\', '/');
        while (norm.startsWith("/")) norm = norm.substring(1);
        if (!defaultFolderPrefix.isEmpty()) {
            String prefix = defaultFolderPrefix.endsWith("/") ? defaultFolderPrefix : defaultFolderPrefix + "/";
            if (norm.startsWith(prefix)) {
                return norm.substring(prefix.length());
            }
        }
        int idx = norm.lastIndexOf('/');
        return idx >= 0 ? norm.substring(idx + 1) : norm;
    }

    public static String stripExtension(String path) {
        int slash = path.lastIndexOf('/');
        int dot = path.lastIndexOf('.');
        return dot > slash ? path.substring(0, dot) : path;
    }

    public static boolean isYamlFile(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".yml") || name.endsWith(".yaml");
    }
}
