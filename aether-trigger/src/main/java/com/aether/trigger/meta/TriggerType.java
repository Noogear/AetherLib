package com.aether.trigger.meta;

import com.aether.action.ActionKeys;
import com.aether.action.meta.ParamSpec;
import com.aether.action.meta.ParamType;
import com.aether.registry.SchemaDescriptor;
import com.aether.trigger.filter.AntiAbuseGuard;
import org.bukkit.NamespacedKey;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public record TriggerType(
        NamespacedKey id,
        String ownerPlugin,
        String category,
        List<String> supportedModes,
        List<ParamSpec> subjectParams,
        List<ParamSpec> extraParams,
        Map<String, String> exposedFacts,
        List<AntiAbuseGuard.Rule> antiAbuseGuards
) implements SchemaDescriptor.Described {
    private static final Set<String> NUMERIC_FACTS = Set.of(
            "x", "y", "z", "amount", "level", "new_value", "value", "damage", "exp", "count", "tier"
    );
    public static final List<String> MODE_INCREMENTAL = List.of("INCREMENTAL");
    public static final List<String> MODE_ALL = List.of("INCREMENTAL", "STATEFUL_BOOL", "STATEFUL_VALUE");
    public static final List<String> MODE_STATEFUL = List.of("STATEFUL_BOOL", "STATEFUL_VALUE");

    public TriggerType {
        Objects.requireNonNull(id, "id");
        ownerPlugin = (ownerPlugin == null || ownerPlugin.isBlank())
                ? id.getNamespace()
                : ActionKeys.normalizeNamespace(ownerPlugin);
        category = (category == null || category.isBlank())
                ? id.getNamespace()
                : category.trim().toLowerCase(Locale.ROOT);
        supportedModes = (supportedModes == null || supportedModes.isEmpty()) ? MODE_INCREMENTAL : List.copyOf(supportedModes);
        subjectParams = subjectParams == null ? List.of() : List.copyOf(subjectParams);
        extraParams = extraParams == null ? List.of() : List.copyOf(extraParams);
        exposedFacts = exposedFacts == null ? Map.of() : Map.copyOf(exposedFacts);
        antiAbuseGuards = antiAbuseGuards == null ? List.of() : List.copyOf(antiAbuseGuards);
    }

    public String idString() {
        return id.asString();
    }

    public String keyName() {
        return id.getKey();
    }

    public boolean supportsGuard(AntiAbuseGuard guard) {
        for (AntiAbuseGuard.Rule rule : antiAbuseGuards) {
            if (rule.guard() == guard) return true;
        }
        return false;
    }

    public boolean defaultEnabled(AntiAbuseGuard guard) {
        for (AntiAbuseGuard.Rule rule : antiAbuseGuards) {
            if (rule.guard() == guard) return rule.defaultEnabled();
        }
        return false;
    }

    public TriggerType withOwner(@Nullable String owner) {
        if (owner == null || owner.isBlank() || !ownerPlugin.equals(id.getNamespace())) {
            return this;
        }
        return new TriggerType(id, owner, category, supportedModes, subjectParams, extraParams, exposedFacts, antiAbuseGuards);
    }

    public TriggerType withMergedFacts(Set<String> discoveredKeys) {
        if (discoveredKeys == null || discoveredKeys.isEmpty()) return this;
        var merged = new LinkedHashMap<>(exposedFacts);
        for (String key : discoveredKeys) {
            merged.putIfAbsent(key, inferFactType(key));
        }
        if (merged.size() == exposedFacts.size()) return this;
        return new TriggerType(id, ownerPlugin, category, supportedModes, subjectParams, extraParams, merged, antiAbuseGuards);
    }

    public static Builder builder(NamespacedKey id, String category) {
        return new Builder(id, category);
    }

    public static Builder builder(String id, String category) {
        return new Builder(ActionKeys.parse(id), category);
    }

    public static TriggerType derive(String id, @Nullable String ownerPlugin, Set<String> factKeys) {
        NamespacedKey key = ActionKeys.parse(id);
        var subjects = new ArrayList<ParamSpec>();
        var facts = new LinkedHashMap<String, String>();
        if (factKeys != null) {
            if (factKeys.contains("block")) subjects.add(ParamSpec.list("blocks", false, ParamType.BLOCK_SPEC));
            if (factKeys.contains("item")) subjects.add(ParamSpec.list("items", false, ParamType.ITEM_SPEC));
            if (factKeys.contains("entity")) subjects.add(ParamSpec.list("entities", false, ParamType.ENTITY_SPEC));
            if (factKeys.contains("statistic")) subjects.add(ParamSpec.list("statistic", false, ParamType.STATISTIC));
            if (factKeys.contains("id")) subjects.add(ParamSpec.list("id", false, ParamType.STRING));
            for (String fact : factKeys) {
                facts.put(fact, inferFactType(fact));
            }
        }
        return new TriggerType(
                key,
                ownerPlugin == null || ownerPlugin.isBlank() ? key.getNamespace() : ownerPlugin,
                key.getNamespace(),
                MODE_ALL,
                subjects,
                List.of(),
                facts,
                List.of()
        );
    }

    @Override
    public SchemaDescriptor schema() {
        List<SchemaDescriptor.FieldDescriptor> fields = new ArrayList<>(subjectParams.size() + extraParams.size());
        for (ParamSpec p : subjectParams) fields.add(p.toFieldDescriptor());
        for (ParamSpec p : extraParams) fields.add(p.toFieldDescriptor());
        return SchemaDescriptor.builder(idString())
                .category(category)
                .owner(ownerPlugin)
                .fields(fields)
                .meta("ownerPlugin", ownerPlugin)
                .meta("supportedModes", supportedModes)
                .meta("subjectParams", subjectParams.stream().map(ParamSpec::toManifestMap).toList())
                .meta("extraParams", extraParams.stream().map(ParamSpec::toManifestMap).toList())
                .meta("exposedFacts", exposedFacts)
                .meta("antiAbuseGuards", serializeGuards())
                .build();
    }

    public Map<String, Object> toManifestMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", idString());
        m.put("ownerPlugin", ownerPlugin);
        m.put("category", category);
        m.put("supportedModes", supportedModes);
        m.put("subjectParams", subjectParams.stream().map(ParamSpec::toManifestMap).toList());
        m.put("extraParams", extraParams.stream().map(ParamSpec::toManifestMap).toList());
        m.put("exposedFacts", exposedFacts);
        m.put("antiAbuseGuards", serializeGuards());
        return m;
    }

    private List<Map<String, Object>> serializeGuards() {
        return antiAbuseGuards.stream().map(rule -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("guard", rule.guard().name());
            m.put("configKey", rule.guard().configKey());
            m.put("defaultEnabled", rule.defaultEnabled());
            return m;
        }).toList();
    }

    private static String inferFactType(String key) {
        return NUMERIC_FACTS.contains(key) ? "number" : "string";
    }

    public static final class Builder {
        private final NamespacedKey id;
        private final String category;
        private @Nullable String ownerPlugin;
        private List<String> supportedModes = MODE_INCREMENTAL;
        private final List<ParamSpec> subjectParams = new ArrayList<>();
        private final List<ParamSpec> extraParams = new ArrayList<>();
        private final Map<String, String> exposedFacts = new LinkedHashMap<>();
        private final List<AntiAbuseGuard.Rule> antiAbuseGuards = new ArrayList<>();

        private Builder(NamespacedKey id, String category) {
            this.id = Objects.requireNonNull(id, "id");
            this.category = category;
        }

        public Builder owner(@Nullable String ownerPlugin) {
            this.ownerPlugin = ownerPlugin;
            return this;
        }

        public Builder modes(List<String> modes) {
            this.supportedModes = modes;
            return this;
        }

        public Builder subject(ParamSpec... params) {
            if (params != null) subjectParams.addAll(List.of(params));
            return this;
        }

        public Builder extra(ParamSpec... params) {
            if (params != null) extraParams.addAll(List.of(params));
            return this;
        }

        public Builder facts(Map<String, String> facts) {
            if (facts != null) exposedFacts.putAll(facts);
            return this;
        }

        public Builder antiAbuse(AntiAbuseGuard.Rule... rules) {
            if (rules != null) antiAbuseGuards.addAll(List.of(rules));
            return this;
        }

        public TriggerType build() {
            return new TriggerType(id, ownerPlugin, category, supportedModes,
                    subjectParams, extraParams, exposedFacts, antiAbuseGuards);
        }
    }
}
