package com.aether.registry;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Unified self-describing schema contract shared by every open registry across AetherLib,
 * AetherWeave, and AetherStudio. Every registered type describes its own parameters and metadata
 * inside the type class itself, eliminating parallel hardcoded schema tables.
 */
public record SchemaDescriptor(
        String id,
        List<String> aliases,
        String category,
        String owner,
        @Nullable String template,
        @Nullable String summary,
        List<FieldDescriptor> fields,
        Map<String, Object> metadata
) {

    /** Implemented by any registered type or entry that publishes its own {@link SchemaDescriptor}. */
    @FunctionalInterface
    public interface Described {
        SchemaDescriptor schema();
    }

    /** Normalized parameter kind consumed by validators and AetherStudio form editors. */
    public enum ParamKind {
        STRING,
        NUMBER,
        INTEGER,
        BOOLEAN,
        FORMULA,
        DURATION,
        MATERIAL,
        ENTITY_TYPE,
        POTION_EFFECT,
        SOUND,
        PARTICLE,
        ITEM_SPEC,
        LOCATION,
        TARGET,
        ENUM,
        LIST,
        MAP,
        EXPRESSION,
        REF
    }

    /** Self-describing field specification for a single YAML/DSL parameter. */
    public record FieldDescriptor(
            String key,
            ParamKind kind,
            boolean required,
            boolean advanced,
            @Nullable Object defaultValue,
            @Nullable String refKind,
            List<String> options,
            @Nullable Double min,
            @Nullable Double max,
            @Nullable ParamKind elementKind,
            @Nullable String description
    ) {
        public FieldDescriptor {
            key = Objects.requireNonNull(key, "key").trim();
            if (key.isEmpty()) {
                throw new IllegalArgumentException("FieldDescriptor key must not be blank");
            }
            kind = Objects.requireNonNull(kind, "kind");
            options = options == null ? List.of() : List.copyOf(options);
        }

        public static FieldDescriptor string(String key, boolean required) {
            return new FieldDescriptor(key, ParamKind.STRING, required, false, null, null, List.of(), null, null, null, null);
        }

        public static FieldDescriptor string(String key, boolean required, @Nullable String defaultValue) {
            return new FieldDescriptor(key, ParamKind.STRING, required, false, defaultValue, null, List.of(), null, null, null, null);
        }

        public static FieldDescriptor number(String key, boolean required, @Nullable Double defaultValue, @Nullable Double min, @Nullable Double max) {
            return new FieldDescriptor(key, ParamKind.NUMBER, required, false, defaultValue, null, List.of(), min, max, null, null);
        }

        public static FieldDescriptor integer(String key, boolean required, @Nullable Integer defaultValue, @Nullable Double min, @Nullable Double max) {
            return new FieldDescriptor(key, ParamKind.INTEGER, required, false, defaultValue, null, List.of(), min, max, null, null);
        }

        public static FieldDescriptor bool(String key, boolean required, @Nullable Boolean defaultValue) {
            return new FieldDescriptor(key, ParamKind.BOOLEAN, required, false, defaultValue, null, List.of(), null, null, null, null);
        }

        public static FieldDescriptor formula(String key, boolean required, @Nullable String defaultValue) {
            return new FieldDescriptor(key, ParamKind.FORMULA, required, false, defaultValue, null, List.of(), null, null, null, null);
        }

        public static FieldDescriptor choice(String key, boolean required, List<String> options, @Nullable String defaultValue) {
            return new FieldDescriptor(key, ParamKind.ENUM, required, false, defaultValue, null, options, null, null, null, null);
        }

        public static FieldDescriptor ref(String key, boolean required, String refKind) {
            return new FieldDescriptor(key, ParamKind.REF, required, false, null, refKind, List.of(), null, null, null, null);
        }

        public static FieldDescriptor list(String key, boolean required, ParamKind elementKind) {
            return new FieldDescriptor(key, ParamKind.LIST, required, false, null, null, List.of(), null, null, elementKind, null);
        }

        public static FieldDescriptor of(String key, ParamKind kind, boolean required) {
            return new FieldDescriptor(key, kind, required, false, null, null, List.of(), null, null, null, null);
        }

        public FieldDescriptor withAdvanced(boolean adv) {
            return new FieldDescriptor(key, kind, required, adv, defaultValue, refKind, options, min, max, elementKind, description);
        }

        public FieldDescriptor withDescription(@Nullable String desc) {
            return new FieldDescriptor(key, kind, required, advanced, defaultValue, refKind, options, min, max, elementKind, desc);
        }

        public FieldDescriptor withDefault(@Nullable Object def) {
            return new FieldDescriptor(key, kind, required, advanced, def, refKind, options, min, max, elementKind, description);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", key);
            m.put("type", kind.name());
            m.put("required", required);
            if (advanced) m.put("advanced", true);
            if (defaultValue != null) m.put("defaultValue", defaultValue);
            if (refKind != null) m.put("refKind", refKind);
            if (!options.isEmpty()) m.put("options", options);
            if (min != null) m.put("min", min);
            if (max != null) m.put("max", max);
            if (elementKind != null) m.put("elementType", elementKind.name());
            if (description != null && !description.isBlank()) m.put("description", description);
            return m;
        }
    }

    public SchemaDescriptor {
        id = Objects.requireNonNull(id, "id").trim();
        if (id.isEmpty()) {
            throw new IllegalArgumentException("SchemaDescriptor id must not be blank");
        }
        aliases = aliases == null ? List.of() : List.copyOf(aliases);
        category = category == null || category.isBlank() ? "general" : category.trim();
        owner = owner == null || owner.isBlank() ? "aether" : owner.trim();
        fields = fields == null ? List.of() : List.copyOf(fields);
        metadata = metadata == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
    }

    public static SchemaDescriptor minimal(String id, Collection<String> aliases) {
        return new SchemaDescriptor(id, aliases == null ? List.of() : List.copyOf(aliases),
                "general", "aether", null, null, List.of(), Map.of());
    }

    public static Builder builder(String id) {
        return new Builder(id);
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        if (!aliases.isEmpty()) m.put("aliases", aliases);
        m.put("category", category);
        m.put("owner", owner);
        if (template != null && !template.isBlank()) m.put("template", template);
        if (summary != null && !summary.isBlank()) m.put("summary", summary);
        if (!fields.isEmpty()) {
            m.put("fields", fields.stream().map(FieldDescriptor::toMap).toList());
        }
        if (!metadata.isEmpty()) {
            m.putAll(metadata);
        }
        return m;
    }

    public static final class Builder {
        private final String id;
        private final List<String> aliases = new ArrayList<>();
        private String category = "general";
        private String owner = "aether";
        private @Nullable String template;
        private @Nullable String summary;
        private final List<FieldDescriptor> fields = new ArrayList<>();
        private final Map<String, Object> metadata = new LinkedHashMap<>();

        private Builder(String id) {
            this.id = Objects.requireNonNull(id, "id");
        }

        public Builder aliases(String... values) {
            if (values != null) {
                for (String v : values) {
                    if (v != null && !v.isBlank()) aliases.add(v.trim());
                }
            }
            return this;
        }

        public Builder aliases(Collection<String> values) {
            if (values != null) {
                for (String v : values) {
                    if (v != null && !v.isBlank()) aliases.add(v.trim());
                }
            }
            return this;
        }

        public Builder category(String category) {
            this.category = category;
            return this;
        }

        public Builder owner(String owner) {
            this.owner = owner;
            return this;
        }

        public Builder template(@Nullable String template) {
            this.template = template;
            return this;
        }

        public Builder summary(@Nullable String summary) {
            this.summary = summary;
            return this;
        }

        public Builder field(FieldDescriptor field) {
            this.fields.add(Objects.requireNonNull(field, "field"));
            return this;
        }

        public Builder fields(Collection<FieldDescriptor> list) {
            if (list != null) {
                for (FieldDescriptor f : list) {
                    if (f != null) this.fields.add(f);
                }
            }
            return this;
        }

        public Builder meta(String key, @Nullable Object value) {
            if (key != null && !key.isBlank() && value != null) {
                this.metadata.put(key.trim(), value);
            }
            return this;
        }

        public SchemaDescriptor build() {
            return new SchemaDescriptor(id, aliases, category, owner, template, summary, fields, metadata);
        }
    }
}
