package com.aether.registry;

import com.aether.runtime.hub.AetherServiceHub;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/**
 * Central Studio manifest and schema aggregation hub living in {@code aether-runtime}.
 * Modules and plugins register {@link ManifestSectionContributor}s or self-describing
 * {@link TypeRegistry} instances without cross-module reflection or {@code NoClassDefFoundError} probes.
 */
public final class StudioManifestHub implements AutoCloseable {

    public static final int SCHEMA_VERSION = 4;

    @FunctionalInterface
    public interface ManifestSectionContributor {
        void contribute(ManifestBuilder builder);
    }

    /** Mutable accumulator passed to each {@link ManifestSectionContributor} during manifest assembly. */
    public static final class ManifestBuilder {
        private final Map<String, Object> sections = new LinkedHashMap<>();
        private final Map<String, Object> schemas = new LinkedHashMap<>();
        private final Map<String, Object> extras = new LinkedHashMap<>();
        private final Map<String, TreeSet<String>> stringSets = new LinkedHashMap<>();
        private final Map<String, List<Object>> objectLists = new LinkedHashMap<>();

        public void putSection(String key, @Nullable Object value) {
            if (key != null && !key.isBlank() && value != null) {
                sections.put(key.trim(), value);
            }
        }

        public void addSchema(String id, @Nullable Object schema) {
            if (id != null && !id.isBlank() && schema != null) {
                schemas.put(id.trim(), schema);
            }
        }

        public void addSchema(SchemaDescriptor descriptor) {
            if (descriptor != null) {
                schemas.put(descriptor.id(), descriptor.toMap());
            }
        }

        public void addDescribedSection(String sectionKey, TypeRegistry<? extends SchemaDescriptor.Described> registry) {
            if (sectionKey != null && !sectionKey.isBlank() && registry != null) {
                sections.put(sectionKey.trim(), registry.describeAll());
            }
        }

        public void addUniqueStrings(String sectionKey, @Nullable Collection<String> values) {
            if (sectionKey == null || sectionKey.isBlank() || values == null) return;
            TreeSet<String> set = stringSets.computeIfAbsent(sectionKey.trim(), _ -> new TreeSet<>());
            for (String v : values) {
                if (v != null && !v.isBlank()) {
                    set.add(v.trim());
                }
            }
        }

        public void addListItems(String sectionKey, @Nullable Collection<?> items) {
            if (sectionKey == null || sectionKey.isBlank() || items == null) return;
            List<Object> list = objectLists.computeIfAbsent(sectionKey.trim(), _ -> new ArrayList<>());
            for (Object item : items) {
                if (item != null) list.add(item);
            }
        }

        public void addListItem(String sectionKey, @Nullable Object item) {
            if (sectionKey == null || sectionKey.isBlank() || item == null) return;
            objectLists.computeIfAbsent(sectionKey.trim(), _ -> new ArrayList<>()).add(item);
        }

        public void putExtra(String key, @Nullable Object value) {
            if (key != null && !key.isBlank() && value != null) {
                extras.put(key.trim(), value);
            }
        }

        Map<String, Object> materialize(String pluginName, @Nullable String pluginVersion) {
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("schemaVersion", SCHEMA_VERSION);
            root.put("plugin", Objects.requireNonNull(pluginName, "pluginName"));
            root.put("pluginVersion", pluginVersion == null ? "" : pluginVersion);
            root.put("generatedAt", Instant.now().toString());
            root.putAll(sections);
            for (var e : objectLists.entrySet()) {
                root.put(e.getKey(), List.copyOf(e.getValue()));
            }
            for (var e : stringSets.entrySet()) {
                root.put(e.getKey(), List.copyOf(e.getValue()));
            }
            if (!root.containsKey("worlds") && Bukkit.getServer() != null) {
                root.put("worlds", Bukkit.getWorlds().stream().map(World::getName).sorted().toList());
            }
            if (!schemas.isEmpty()) {
                root.put("schemas", new LinkedHashMap<>(schemas));
            }
            if (!extras.isEmpty()) {
                root.put("extras", new LinkedHashMap<>(extras));
            }
            return root;
        }
    }

    private record Entry(String owner, ManifestSectionContributor contributor) {}

    private final List<Entry> contributors = new CopyOnWriteArrayList<>();

    public static StudioManifestHub sharedOrLocal(Plugin owner) {
        return AetherServiceHub.forPlugin(owner).engine(StudioManifestHub.class, _ -> new StudioManifestHub());
    }

    public RegistrationHandle registerContributor(String owner, ManifestSectionContributor contributor) {
        Objects.requireNonNull(contributor, "contributor");
        String normOwner = (owner == null || owner.isBlank()) ? "aether" : owner.trim();
        Entry entry = new Entry(normOwner, contributor);
        contributors.add(entry);
        return () -> contributors.remove(entry);
    }

    public RegistrationHandle registerSchema(String owner, String schemaId, Supplier<Object> schemaSupplier) {
        Objects.requireNonNull(schemaId, "schemaId");
        Objects.requireNonNull(schemaSupplier, "schemaSupplier");
        return registerContributor(owner, builder -> {
            Object schema = schemaSupplier.get();
            if (schema != null) {
                builder.addSchema(schemaId, schema);
            }
        });
    }

    public RegistrationHandle registerRegistry(
            String owner,
            String sectionKey,
            TypeRegistry<? extends SchemaDescriptor.Described> registry
    ) {
        Objects.requireNonNull(sectionKey, "sectionKey");
        Objects.requireNonNull(registry, "registry");
        return registerContributor(owner, builder -> builder.addDescribedSection(sectionKey, registry));
    }

    public void unregisterOwner(String owner) {
        if (owner == null || owner.isBlank()) return;
        String target = owner.trim();
        contributors.removeIf(e -> target.equals(e.owner()));
    }

    public Map<String, Object> buildManifest(
            String pluginName,
            @Nullable String pluginVersion,
            ManifestSectionContributor... extraContributors
    ) {
        ManifestBuilder builder = new ManifestBuilder();
        for (Entry entry : contributors) {
            entry.contributor().contribute(builder);
        }
        if (extraContributors != null) {
            for (ManifestSectionContributor extra : extraContributors) {
                if (extra != null) extra.contribute(builder);
            }
        }
        return builder.materialize(pluginName, pluginVersion);
    }

    public Path export(
            Path pluginDataDir,
            String pluginName,
            @Nullable String pluginVersion,
            ManifestSectionContributor... extraContributors
    ) throws IOException {
        Objects.requireNonNull(pluginDataDir, "pluginDataDir");
        Map<String, Object> manifest = buildManifest(pluginName, pluginVersion, extraContributors);
        Path target = pluginDataDir.resolve(".aether-studio").resolve("manifest.json");
        return writeJson(target, manifest);
    }

    public static Path writeJson(Path targetFile, Object payload) throws IOException {
        Objects.requireNonNull(targetFile, "targetFile");
        Path dir = targetFile.getParent();
        if (dir != null) {
            Files.createDirectories(dir);
        }
        Path staging = Files.createTempFile(dir != null ? dir : Path.of("."), "manifest-", ".tmp");
        try {
            Files.writeString(staging, toJson(payload), StandardCharsets.UTF_8);
            try {
                Files.move(staging, targetFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
                Files.move(staging, targetFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(staging);
        }
        return targetFile;
    }

    /** Deterministic, zero-dependency pretty-printed JSON serializer with trailing newline. */
    public static String toJson(@Nullable Object value) {
        StringBuilder sb = new StringBuilder(4096);
        appendJson(sb, value, 0);
        sb.append('\n');
        return sb.toString();
    }

    private static void appendJson(StringBuilder sb, @Nullable Object value, int indent) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof Boolean b) {
            sb.append(b ? "true" : "false");
        } else if (value instanceof Number n) {
            double d = n.doubleValue();
            if (!Double.isFinite(d)) {
                sb.append("null");
            } else if (n instanceof Integer || n instanceof Long || n instanceof Short || n instanceof Byte) {
                sb.append(n.longValue());
            } else if (d == Math.rint(d) && Math.abs(d) < 9e15) {
                sb.append((long) d);
            } else {
                sb.append(n);
            }
        } else if (value instanceof String s) {
            appendString(sb, s);
        } else if (value instanceof SchemaDescriptor desc) {
            appendJson(sb, desc.toMap(), indent);
        } else if (value instanceof SchemaDescriptor.Described described) {
            appendJson(sb, described.schema().toMap(), indent);
        } else if (value instanceof Map<?, ?> map) {
            if (map.isEmpty()) {
                sb.append("{}");
                return;
            }
            sb.append("{\n");
            int i = 0;
            int size = map.size();
            for (var entry : map.entrySet()) {
                appendIndent(sb, indent + 2);
                appendString(sb, String.valueOf(entry.getKey()));
                sb.append(": ");
                appendJson(sb, entry.getValue(), indent + 2);
                if (++i < size) sb.append(',');
                sb.append('\n');
            }
            appendIndent(sb, indent);
            sb.append('}');
        } else if (value instanceof Collection<?> col) {
            if (col.isEmpty()) {
                sb.append("[]");
                return;
            }
            sb.append("[\n");
            int i = 0;
            int size = col.size();
            for (Object item : col) {
                appendIndent(sb, indent + 2);
                appendJson(sb, item, indent + 2);
                if (++i < size) sb.append(',');
                sb.append('\n');
            }
            appendIndent(sb, indent);
            sb.append(']');
        } else {
            appendString(sb, value.toString());
        }
    }

    private static void appendIndent(StringBuilder sb, int spaces) {
        for (int i = 0; i < spaces; i++) sb.append(' ');
    }

    private static final String[] JSON_ESCAPES = buildJsonEscapes();

    private static String[] buildJsonEscapes() {
        String[] table = new String[128];
        for (int i = 0; i < 0x20; i++) {
            table[i] = String.format("\\u%04x", i);
        }
        table['"'] = "\\\"";
        table['\\'] = "\\\\";
        table['\b'] = "\\b";
        table['\f'] = "\\f";
        table['\n'] = "\\n";
        table['\r'] = "\\r";
        table['\t'] = "\\t";
        return table;
    }

    private static void appendString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            String esc = c < 128 ? JSON_ESCAPES[c] : null;
            if (esc != null) sb.append(esc);
            else sb.append(c);
        }
        sb.append('"');
    }

    @Override
    public void close() {
        contributors.clear();
    }
}
