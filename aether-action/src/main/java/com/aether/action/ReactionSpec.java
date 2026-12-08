package com.aether.action;

import org.bukkit.configuration.ConfigurationSection;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Unified declarative reaction AST shared across menus ({@code aether-gui}), shops, and event hooks:
 * <ul>
 *   <li>{@link ActionLine}: single {@code prefix: payload} (or keyword such as {@code return}) action;</li>
 *   <li>{@link Conditional}: nestable {@code condition / actions / deny} branch block.</li>
 * </ul>
 */
public sealed interface ReactionSpec {

    record ActionLine(String raw) implements ReactionSpec {
        public ActionLine {
            raw = raw == null ? "" : raw.trim();
        }
    }

    record Conditional(String condition, List<ReactionSpec> actions, List<ReactionSpec> deny)
            implements ReactionSpec {
        public Conditional {
            condition = condition == null ? "" : condition.trim();
            actions = actions == null ? List.of() : List.copyOf(actions);
            deny = deny == null ? List.of() : List.copyOf(deny);
        }
    }

    /**
     * Parses a YAML value ({@link String}, {@link List}, {@link Map}, or Bukkit {@link ConfigurationSection})
     * into an immutable list of {@link ReactionSpec} nodes.
     */
    static List<ReactionSpec> parseObject(@Nullable Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (raw instanceof String s) {
            String trimmed = s.trim();
            return trimmed.isEmpty() ? List.of() : List.of(new ActionLine(trimmed));
        }
        if (raw instanceof List<?> list) {
            if (list.isEmpty()) return List.of();
            List<ReactionSpec> out = new ArrayList<>(list.size());
            for (Object elem : list) {
                out.addAll(parseObject(elem));
            }
            return List.copyOf(out);
        }
        if (raw instanceof ConfigurationSection sec) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (String key : sec.getKeys(false)) {
                map.put(key, sec.get(key));
            }
            return parseMap(map);
        }
        if (raw instanceof Map<?, ?> map) {
            return parseMap(map);
        }
        String fallback = String.valueOf(raw).trim();
        return fallback.isEmpty() ? List.of() : List.of(new ActionLine(fallback));
    }

    private static List<ReactionSpec> parseMap(Map<?, ?> map) {
        String condition = null;
        Object actionsRaw = null;
        Object denyRaw = null;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String key = String.valueOf(entry.getKey()).trim().toLowerCase(Locale.ROOT);
            switch (key) {
                case "condition" -> condition = entry.getValue() != null ? String.valueOf(entry.getValue()).trim() : "";
                case "actions" -> actionsRaw = entry.getValue();
                case "deny" -> denyRaw = entry.getValue();
                default -> throw new IllegalArgumentException(
                        "Unsupported reaction block key '" + key + "' (expected condition, actions, deny)");
            }
        }
        if (condition == null || condition.isBlank()) {
            throw new IllegalArgumentException("Reaction block requires a non-blank 'condition'");
        }
        return List.of(new Conditional(condition, parseObject(actionsRaw), parseObject(denyRaw)));
    }
}
