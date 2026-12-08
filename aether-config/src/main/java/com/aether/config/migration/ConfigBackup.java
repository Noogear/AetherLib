package com.aether.config.migration;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Creates timestamped backups of configuration files before destructive or schema-migrating writes,
 * with automatic retention pruning so backups never grow unbounded.
 */
public final class ConfigBackup {

    public static final int DEFAULT_MAX_BACKUPS = 10;
    private static final DateTimeFormatter TS_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private ConfigBackup() {
    }

    public static @Nullable Path backup(Path sourceFile, @Nullable String label) throws IOException {
        return backup(sourceFile, label, DEFAULT_MAX_BACKUPS);
    }

    public static @Nullable Path backup(Path sourceFile, @Nullable String label, int maxBackups) throws IOException {
        if (Files.notExists(sourceFile)) {
            return null;
        }
        Path parent = sourceFile.getParent();
        Path backupDir = parent != null ? parent.resolve("backups") : Path.of("backups");
        Files.createDirectories(backupDir);

        String fileName = sourceFile.getFileName().toString();
        int dot = fileName.lastIndexOf('.');
        String stem = dot > 0 ? fileName.substring(0, dot) : fileName;
        String ext = dot > 0 ? fileName.substring(dot) : "";
        String tag = label != null && !label.isBlank() ? "_" + label.trim() : "";
        String timestamp = LocalDateTime.now().format(TS_FORMAT);

        Path target = backupDir.resolve(stem + tag + "_" + timestamp + ext);
        int counter = 1;
        while (Files.exists(target)) {
            target = backupDir.resolve(stem + tag + "_" + timestamp + "_" + counter + ext);
            counter++;
        }
        Files.copy(sourceFile, target, StandardCopyOption.COPY_ATTRIBUTES);
        if (maxBackups > 0) {
            Pattern matchPattern = buildBackupPattern(stem, ext, label);
            pruneOldBackups(backupDir, matchPattern, maxBackups);
        }
        return target;
    }

    private static Pattern buildBackupPattern(String stem, String ext, @Nullable String label) {
        String labelGroup;
        if (label != null && !label.isBlank()) {
            labelGroup = "(?:_(?:v\\d+|" + Pattern.quote(label.trim()) + "))?";
        } else {
            labelGroup = "(?:_v\\d+)?";
        }
        return Pattern.compile(
                "^" + Pattern.quote(stem) + labelGroup + "_\\d{8}_\\d{6}(?:_\\d+)?" + Pattern.quote(ext) + "$"
        );
    }

    private static void pruneOldBackups(Path backupDir, Pattern matchPattern, int keep) {
        try (Stream<Path> files = Files.list(backupDir)) {
            List<Path> matching = files
                    .filter(Files::isRegularFile)
                    .filter(p -> matchPattern.matcher(p.getFileName().toString()).matches())
                    .sorted(Comparator.comparing((Path p) -> {
                        try {
                            return Files.getLastModifiedTime(p).toMillis();
                        } catch (IOException ex) {
                            return 0L;
                        }
                    }).reversed().thenComparing(p -> p.getFileName().toString(), Comparator.reverseOrder()))
                    .toList();
            for (int i = keep; i < matching.size(); i++) {
                Files.deleteIfExists(matching.get(i));
            }
        } catch (IOException ignored) {
        }
    }
}
