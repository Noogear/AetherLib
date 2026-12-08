package com.aether.dialog.canvas;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;

public final class PackSyncTarget {
    public enum Mode { CRAFT_ENGINE, ITEMS_ADDER, NEXO, PROVIDED_ZIP, GRID_SNAP_ONLY }
    public record Result(boolean changed, String fingerprint, String sha1, Path output) {}

    private final Mode mode;
    private final Path output;
    private final String namespace;
    private String lastFingerprint;
    private String lastSha1;

    public PackSyncTarget(Mode mode, Path output) {
        this(mode, output, "aether_dialog");
    }

    public PackSyncTarget(Mode mode, Path output, String namespace) {
        if (namespace == null || !namespace.matches("[a-z0-9_.-]+")) {
            throw new IllegalArgumentException("Invalid canvas namespace " + namespace);
        }
        this.mode = mode;
        this.output = output;
        this.namespace = namespace;
    }

    public static PackSyncTarget discover(Mode mode, Plugin owner, Path configured) {
        return discover(mode, owner, configured, "aether_dialog");
    }

    public static PackSyncTarget discover(Mode mode, Plugin owner, Path configured, String namespace) {
        if (mode == Mode.GRID_SNAP_ONLY) return new PackSyncTarget(mode, null, namespace);
        if (mode == Mode.PROVIDED_ZIP) {
            return new PackSyncTarget(mode, configured == null ? owner.getDataFolder().toPath().resolve("canvas.zip") : configured, namespace);
        }
        if (configured != null) return new PackSyncTarget(mode, configured, namespace);
        var manager = owner.getServer().getPluginManager();
        Path root = switch (mode) {
            case CRAFT_ENGINE -> plugin(manager, "CraftEngine", "net.momirealms.craftengine.bukkit.plugin.BukkitCraftEngine")
                    .getDataFolder().toPath().resolve("resources/" + namespace + "/resourcepack");
            case ITEMS_ADDER -> plugin(manager, "ItemsAdder", "dev.lone.itemsadder.api.ItemsAdder")
                    .getDataFolder().toPath().resolve("contents/" + namespace + "/resourcepack");
            case NEXO -> plugin(manager, "Nexo", "com.nexomc.nexo.api.NexoItems")
                    .getDataFolder().toPath().resolve("pack");
            default -> throw new IllegalArgumentException("Unsupported pack mode");
        };
        return new PackSyncTarget(mode, root, namespace);
    }

    private static Plugin plugin(PluginManager manager, String id, String api) {
        var plugin = manager.getPlugin(id);
        if (plugin == null || !manager.isPluginEnabled(plugin)) throw new IllegalStateException(id + " is unavailable");
        try {
            Class.forName(api, false, plugin.getClass().getClassLoader());
            return plugin;
        } catch (ClassNotFoundException | LinkageError failure) {
            throw new IllegalStateException("Cannot load " + id + " API. Configure pack.export-dir for that installation.", failure);
        }
    }

    public synchronized Result sync(Map<String, byte[]> input) throws IOException {
        if (mode == Mode.GRID_SNAP_ONLY) return new Result(false, null, null, null);
        var assets = new TreeMap<>(input);
        String allowedPrefix = "assets/" + namespace + "/";
        for (String name : assets.keySet()) {
            if (!name.matches("[a-z0-9_/.-]+") || (!name.startsWith(allowedPrefix) && !name.equals("pack.mcmeta"))
                    || name.contains("../") || name.endsWith("/..") || name.contains("//")) {
                throw new IllegalArgumentException("Invalid canvas asset path " + name);
            }
        }
        Path target = output.toAbsolutePath().normalize();
        String fingerprint = fingerprint(assets);
        if (mode == Mode.PROVIDED_ZIP) {
            if (fingerprint.equals(lastFingerprint) && lastSha1 != null && Files.exists(target)) {
                return new Result(false, fingerprint, lastSha1, target);
            }
            Result result = zip(target, assets, fingerprint);
            lastFingerprint = fingerprint;
            lastSha1 = result.sha1();
            return result;
        }

        if (fingerprint.equals(lastFingerprint) && Files.isDirectory(target)) {
            return new Result(false, fingerprint, null, target);
        }

        boolean changed = false;
        Files.createDirectories(target);
        Path root = target.toRealPath();
        for (var asset : assets.entrySet()) {
            if (asset.getKey().equals("pack.mcmeta")) continue;
            Path destination = root.resolve(asset.getKey());
            Path directory = root;
            for (Path part : root.relativize(destination.getParent())) {
                directory = directory.resolve(part);
                if (Files.isSymbolicLink(directory)) throw new IOException("Refusing symlink in canvas asset path " + directory);
                Files.createDirectories(directory);
            }
            if (Files.isSymbolicLink(destination)) throw new IOException("Refusing symlink at " + destination);
            byte[] data = asset.getValue();
            if (Files.exists(destination) && Files.size(destination) == data.length
                    && java.util.Arrays.equals(Files.readAllBytes(destination), data)) continue;
            writeFile(destination, data);
            changed = true;
        }
        Path namespaceRoot = root.resolve(allowedPrefix);
        if (Files.isDirectory(namespaceRoot) && !Files.isSymbolicLink(namespaceRoot)) {
            try (var walk = Files.walk(namespaceRoot)) {
                var stale = walk.filter(path -> Files.isRegularFile(path) && !Files.isSymbolicLink(path))
                        .filter(path -> !assets.containsKey(root.relativize(path).toString().replace('\\', '/')))
                        .toList();
                for (Path file : stale) {
                    Files.deleteIfExists(file);
                    changed = true;
                }
            }
        }
        lastFingerprint = fingerprint;
        return new Result(changed, fingerprint, null, target);
    }

    private static Result zip(Path target, Map<String, byte[]> assets, String fingerprint) throws IOException {
        Files.createDirectories(target.getParent());
        Path temporary = Files.createTempFile(target.getParent(), ".canvas-", ".zip");
        try {
            try (var output = new ZipOutputStream(Files.newOutputStream(temporary))) {
                for (var asset : assets.entrySet()) {
                    var entry = new ZipEntry(asset.getKey());
                    entry.setTime(946684800000L); // 2000-01-01T00:00:00Z deterministic UTC epoch
                    output.putNextEntry(entry);
                    output.write(asset.getValue());
                    output.closeEntry();
                }
            }
            boolean changed = !Files.exists(target) || Files.mismatch(target, temporary) != -1L;
            if (changed) replace(temporary, target);
            String sha1 = HexFormat.of().formatHex(digest("SHA-1").digest(Files.readAllBytes(target)));
            return new Result(changed, fingerprint, sha1, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static String fingerprint(Map<String, byte[]> assets) {
        var sha = digest("SHA-256");
        var contentSha = digest("SHA-256");
        assets.forEach((path, content) -> {
            sha.update(path.getBytes(StandardCharsets.UTF_8));
            sha.update((byte) 0);
            contentSha.reset();
            sha.update(contentSha.digest(content));
        });
        return HexFormat.of().formatHex(sha.digest());
    }

    private static MessageDigest digest(String algorithm) {
        try {
            return MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException failure) {
            throw new AssertionError(failure);
        }
    }

    private static void writeFile(Path target, byte[] data) throws IOException {
        Path temporary = Files.createTempFile(target.getParent(), ".canvas-", ".tmp");
        try {
            Files.write(temporary, data);
            replace(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void replace(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
