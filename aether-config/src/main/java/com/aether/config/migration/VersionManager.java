package com.aether.config.migration;

import com.aether.config.annotation.Version;
import com.aether.config.bind.NamingStrategy;
import com.aether.config.bind.PropertySchema;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.diagnostic.DiagnosticCategory;
import com.aether.config.node.ConfigDocument;
import com.aether.config.node.ConfigNode;
import com.aether.config.node.SourceSpan;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;

/**
 * Evaluates {@link Version} metadata on configuration schemas, triggers backups, and stamps schema versions.
 */
public final class VersionManager {

    private VersionManager() {
    }

    public record VersionDescriptor(int expectedVersion, String key, boolean autoBackup) {
    }

    public static @Nullable VersionDescriptor inspect(Class<?> configType, NamingStrategy naming) {
        Version typeAnn = configType.getAnnotation(Version.class);
        if (typeAnn != null) {
            String key = typeAnn.key().isEmpty() ? "config-version" : typeAnn.key();
            return new VersionDescriptor(typeAnn.value(), key, typeAnn.autoBackup());
        }
        for (PropertySchema prop : PropertySchema.forType(configType)) {
            if (prop.version() != null) {
                Version ann = prop.version();
                String key = ann.key().isEmpty() ? prop.resolveKey(naming) : ann.key();
                return new VersionDescriptor(ann.value(), key, ann.autoBackup());
            }
        }
        return null;
    }

    /** Fast check avoiding {@link ConfigDocument} allocation when no version stamp or backup is needed. */
    public static boolean needsMigration(
            Class<?> configType,
            ConfigNode.MapNode rawNode,
            boolean isNewFile,
            NamingStrategy naming
    ) {
        VersionDescriptor desc = inspect(configType, naming);
        if (desc == null || desc.expectedVersion() < 0) {
            return false;
        }
        ConfigNode verNode = rawNode.child(desc.key());
        if (isNewFile) {
            return verNode == null;
        }
        int actual = parseVersionInt(verNode);
        return actual != desc.expectedVersion();
    }

    private static int parseVersionInt(@Nullable ConfigNode node) {
        if (node == null) return 0;
        Object raw = node.rawValue();
        if (raw instanceof Number n) return n.intValue();
        if (raw instanceof String s) {
            try { return Integer.parseInt(s.trim()); } catch (NumberFormatException ignored) {}
        }
        return 0;
    }

    public static boolean migrateIfNeeded(
            Class<?> configType,
            @Nullable Path sourceFile,
            boolean isNewFile,
            ConfigDocument document,
            NamingStrategy naming,
            ConfigDiagnostics diagnostics
    ) {
        VersionDescriptor desc = inspect(configType, naming);
        if (desc == null || desc.expectedVersion() < 0) {
            return false;
        }
        if (isNewFile) {
            if (!document.has(desc.key())) {
                document.setRaw(desc.key(), desc.expectedVersion());
            }
            return false;
        }

        int actualVersion = document.has(desc.key()) ? document.getInt(desc.key(), 0) : 0;
        if (actualVersion == desc.expectedVersion()) {
            return false;
        }

        SourceSpan span = sourceFile != null
                ? SourceSpan.ofSource(sourceFile.getFileName().toString())
                : SourceSpan.UNKNOWN;

        if (actualVersion > desc.expectedVersion()) {
            diagnostics.warn(
                    DiagnosticCategory.MIGRATION,
                    span,
                    desc.key(),
                    "Configuration file version " + actualVersion + " is newer than schema version " + desc.expectedVersion() + "."
            );
            return false;
        }

        if (desc.autoBackup() && sourceFile != null) {
            try {
                Path backupPath = ConfigBackup.backup(sourceFile, "v" + actualVersion);
                if (backupPath != null) {
                    diagnostics.info(
                            DiagnosticCategory.MIGRATION,
                            span,
                            desc.key(),
                            "Backed up v" + actualVersion + " configuration to " + backupPath.getFileName() + "."
                    );
                }
            } catch (Exception ex) {
                diagnostics.error(
                        DiagnosticCategory.MIGRATION,
                        span,
                        desc.key(),
                        "Failed to back up configuration before migration: " + ex.getMessage()
                );
                return false;
            }
        }

        document.setRaw(desc.key(), desc.expectedVersion());
        diagnostics.info(
                DiagnosticCategory.MIGRATION,
                span,
                desc.key(),
                "Migrated configuration from v" + actualVersion + " to v" + desc.expectedVersion() + "."
        );
        return true;
    }
}
