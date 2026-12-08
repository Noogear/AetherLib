package com.aether.config.core;

import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Standard runtime data directory layout shared across all Aether series plugins:
 * <pre>
 * plugins/Aether&lt;Name&gt;/
 * ├── config.yml
 * ├── lang/
 * │   ├── zh_CN.yml
 * │   └── en_US.yml
 * ├── menus/
 * ├── settings/
 * ├── &lt;domain&gt;/
 * └── data/
 *     ├── storage.db
 *     ├── userdata/
 *     ├── backups/
 *     ├── snapshots/
 *     └── dumps/
 * </pre>
 */
public final class AetherDataLayout {

    public static final String CONFIG_FILE = "config.yml";
    public static final String LANG_DIR = "lang";
    public static final String MENUS_DIR = "menus";
    public static final String SETTINGS_DIR = "settings";
    public static final String DATA_DIR = "data";

    public static final String DEFAULT_LOCALE = "en_US";
    public static final String FALLBACK_LOCALE = "en_US";
    public static final String DEFAULT_SQLITE_FILE = "data/storage.db";

    private final Path root;

    public AetherDataLayout(Path root) {
        this.root = Objects.requireNonNull(root, "root");
    }

    public static AetherDataLayout of(Path root) {
        return new AetherDataLayout(root);
    }

    public Path root() {
        return root;
    }

    public Path configFile() {
        return root.resolve(CONFIG_FILE);
    }

    public Path langDir() {
        return root.resolve(LANG_DIR);
    }

    public Path langFile(@Nullable String locale) {
        return langDir().resolve(normalizeLocale(locale) + ".yml");
    }

    public String langResource(@Nullable String locale) {
        return LANG_DIR + "/" + normalizeLocale(locale) + ".yml";
    }

    public Path menusDir() {
        return root.resolve(MENUS_DIR);
    }

    public Path menuFile(String name) {
        return menusDir().resolve(ensureYamlExtension(name));
    }

    public String menuResource(String name) {
        return MENUS_DIR + "/" + ensureYamlExtension(name);
    }

    public Path settingsDir() {
        return root.resolve(SETTINGS_DIR);
    }

    public Path settingFile(String name) {
        return settingsDir().resolve(ensureYamlExtension(name));
    }

    public String settingResource(String name) {
        return SETTINGS_DIR + "/" + ensureYamlExtension(name);
    }

    public Path domainDir(String name) {
        Objects.requireNonNull(name, "name");
        return root.resolve(name);
    }

    public Path dataDir() {
        return root.resolve(DATA_DIR);
    }

    /**
     * Resolves a SQLite file path. Bare relative names (e.g. {@code storage.db}) are placed
     * inside {@code data/}; paths already starting with {@code data/} or absolute paths are
     * preserved cleanly.
     */
    public Path sqliteFile(@Nullable String configuredFile) {
        String raw = (configuredFile == null || configuredFile.isBlank()) ? "storage.db" : configuredFile.trim();
        Path p = Path.of(raw);
        if (p.isAbsolute()) {
            return p;
        }
        String normalized = raw.replace('\\', '/');
        if (normalized.startsWith(DATA_DIR + "/") || normalized.equals(DATA_DIR)) {
            return root.resolve(p);
        }
        return dataDir().resolve(p);
    }

    public Path userDataDir() {
        return dataDir().resolve("userdata");
    }

    public Path backupsDir() {
        return dataDir().resolve("backups");
    }

    public Path snapshotsDir() {
        return dataDir().resolve("snapshots");
    }

    public Path dumpsDir() {
        return dataDir().resolve("dumps");
    }

    public static String normalizeLocale(@Nullable String raw) {
        return normalizeLocale(raw, DEFAULT_LOCALE);
    }

    public static String normalizeLocale(@Nullable String raw, String fallbackLocale) {
        String fallback = (fallbackLocale == null || fallbackLocale.isBlank()) ? DEFAULT_LOCALE : fallbackLocale.trim();
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String cleaned = raw.trim().replace('-', '_');
        if (cleaned.endsWith(".yml")) {
            cleaned = cleaned.substring(0, cleaned.length() - 4);
        } else if (cleaned.endsWith(".yaml")) {
            cleaned = cleaned.substring(0, cleaned.length() - 5);
        }
        return cleaned.isEmpty() ? fallback : cleaned;
    }

    private static String ensureYamlExtension(String name) {
        Objects.requireNonNull(name, "name");
        String trimmed = name.trim();
        return (trimmed.endsWith(".yml") || trimmed.endsWith(".yaml")) ? trimmed : trimmed + ".yml";
    }
}
