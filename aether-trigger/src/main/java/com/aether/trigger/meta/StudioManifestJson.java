package com.aether.trigger.meta;

import com.aether.action.ActionType;
import com.aether.action.ConditionType;
import com.aether.action.meta.ParamSpec;
import com.aether.trigger.filter.AntiAbuseGuard;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class StudioManifestJson {
    public static final int SCHEMA_VERSION = 4;

    private StudioManifestJson() {}

    public static Map<String, Object> buildManifest(
            String pluginName,
            String pluginVersion,
            Map<String, TriggerType> triggers,
            Map<String, ActionType> actions,
            Map<String, ConditionType> conditions,
            Map<String, Map<String, String>> variables,
            List<Map<String, Object>> savedItems,
            List<String> customItemNamespaces,
            List<String> currencies,
            List<String> worlds,
            Map<String, Object> extras
    ) {
        return buildManifest(
                pluginName, pluginVersion, triggers, actions, conditions, variables,
                savedItems, customItemNamespaces, Map.of(), currencies, worlds,
                List.of(), List.of(), List.of(), List.of(), Map.of(), extras
        );
    }

    public static Map<String, Object> buildManifest(
            String pluginName,
            String pluginVersion,
            Map<String, TriggerType> triggers,
            Map<String, ActionType> actions,
            Map<String, ConditionType> conditions,
            Map<String, Map<String, String>> variables,
            List<Map<String, Object>> savedItems,
            List<String> customItemNamespaces,
            Map<String, List<String>> customItems,
            List<String> currencies,
            List<String> worlds,
            List<String> dialogIds,
            List<String> menuIds,
            List<String> dialogActions,
            List<String> canvasGlyphs,
            Map<String, Object> schemas,
            Map<String, Object> extras
    ) {
        var root = new LinkedHashMap<String, Object>();
        root.put("schemaVersion", SCHEMA_VERSION);
        root.put("plugin", pluginName);
        root.put("pluginVersion", pluginVersion == null ? "" : pluginVersion);
        root.put("generatedAt", Instant.now().toString());
        root.put("triggers", triggers.values().stream()
                .sorted(Comparator.comparing(TriggerType::idString))
                .map(StudioManifestJson::serializeTrigger)
                .toList());
        root.put("actions", actions.values().stream()
                .sorted(Comparator.comparing(ActionType::name))
                .map(StudioManifestJson::serializeAction)
                .toList());
        root.put("conditions", conditions.values().stream()
                .sorted(Comparator.comparing(ConditionType::name))
                .map(StudioManifestJson::serializeCondition)
                .toList());
        root.put("variables", variables == null ? Map.of() : variables);
        root.put("savedItems", savedItems == null ? List.of() : savedItems);
        root.put("customItemNamespaces", customItemNamespaces == null ? List.of() : customItemNamespaces);
        root.put("customItems", customItems == null ? Map.of() : customItems);
        root.put("currencies", currencies == null ? List.of() : currencies);
        root.put("worlds", worlds == null ? List.of() : worlds);
        root.put("dialogIds", dialogIds == null ? List.of() : dialogIds);
        root.put("menuIds", menuIds == null ? List.of() : menuIds);
        root.put("dialogActions", dialogActions == null ? List.of() : dialogActions);
        root.put("canvasGlyphs", canvasGlyphs == null ? List.of() : canvasGlyphs);
        if (schemas != null && !schemas.isEmpty()) {
            root.put("schemas", schemas);
        }
        if (extras != null && !extras.isEmpty()) {
            root.put("extras", extras);
        }
        return root;
    }

    public static Path writeManifest(Path pluginDataDir, Map<String, Object> manifest) throws IOException {
        Objects.requireNonNull(pluginDataDir, "pluginDataDir");
        Path dir = pluginDataDir.resolve(".aether-studio");
        Files.createDirectories(dir);
        Path target = dir.resolve("manifest.json");
        Path staging = Files.createTempFile(dir, "manifest-", ".tmp");
        try {
            Files.writeString(staging, toJson(manifest), StandardCharsets.UTF_8);
            try {
                Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
                Files.move(staging, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(staging);
        }
        return target;
    }

    private static Map<String, Object> serializeTrigger(TriggerType d) {
        var m = new LinkedHashMap<String, Object>();
        m.put("id", d.idString());
        m.put("ownerPlugin", d.ownerPlugin());
        m.put("category", d.category());
        m.put("supportedModes", d.supportedModes());
        m.put("subjectParams", d.subjectParams().stream().map(StudioManifestJson::serializeParam).toList());
        m.put("extraParams", d.extraParams().stream().map(StudioManifestJson::serializeParam).toList());
        m.put("exposedFacts", d.exposedFacts());
        m.put("antiAbuseGuards", d.antiAbuseGuards().stream().map(StudioManifestJson::serializeGuard).toList());
        return m;
    }

    private static Map<String, Object> serializeGuard(AntiAbuseGuard.Rule rule) {
        var m = new LinkedHashMap<String, Object>();
        m.put("guard", rule.guard().name());
        m.put("configKey", rule.guard().configKey());
        m.put("defaultEnabled", rule.defaultEnabled());
        return m;
    }

    private static Map<String, Object> serializeAction(ActionType d) {
        var m = new LinkedHashMap<String, Object>();
        m.put("key", d.key().asString());
        m.put("name", d.name());
        m.put("role", d.role().name());
        m.put("params", d.params().stream().map(StudioManifestJson::serializeParam).toList());
        m.put("template", d.template());
        m.put("ownerPlugin", d.ownerPlugin());
        return m;
    }

    private static Map<String, Object> serializeCondition(ConditionType d) {
        var m = new LinkedHashMap<String, Object>();
        m.put("key", d.key().asString());
        m.put("name", d.name());
        m.put("category", d.category());
        m.put("params", d.params().stream().map(StudioManifestJson::serializeParam).toList());
        m.put("template", d.template());
        m.put("ownerPlugin", d.ownerPlugin());
        return m;
    }

    public static Map<String, Object> serializeParam(ParamSpec p) {
        var m = new LinkedHashMap<String, Object>();
        m.put("key", p.key());
        m.put("type", p.type().name());
        m.put("required", p.required());
        if (p.advanced()) m.put("advanced", true);
        if (p.defaultValue() != null) m.put("defaultValue", p.defaultValue());
        if (p.refKind() != null) m.put("refKind", p.refKind());
        if (!p.options().isEmpty()) m.put("options", p.options());
        if (p.min() != null) m.put("min", p.min());
        if (p.max() != null) m.put("max", p.max());
        if (p.elementType() != null) m.put("elementType", p.elementType().name());
        return m;
    }

    public static String toJson(Object value) {
        var sb = new StringBuilder(4096);
        appendJson(sb, value, 0);
        sb.append('\n');
        return sb.toString();
    }

    private static void appendJson(StringBuilder sb, Object value, int indent) {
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

    private static void appendString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }
}
