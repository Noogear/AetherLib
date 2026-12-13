package com.aether.action;

import org.bukkit.configuration.ConfigurationSection;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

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

    record Conditional(Object condition, List<ReactionSpec> actions, List<ReactionSpec> deny)
            implements ReactionSpec {
        public Conditional {
            if (condition == null || condition instanceof String text && text.isBlank()) {
                throw new IllegalArgumentException("Reaction block requires a condition");
            }
            actions = actions == null ? List.of() : List.copyOf(actions);
            deny = deny == null ? List.of() : List.copyOf(deny);
        }
    }

    record Targeted(String selector, @Nullable Object filter, List<ReactionSpec> actions) implements ReactionSpec {
        public Targeted {
            Objects.requireNonNull(selector, "selector");
            if (selector.isBlank()) throw new IllegalArgumentException("Expected target selector");
            actions = List.copyOf(actions);
        }
    }

    record WeightedEntry(double weight, List<ReactionSpec> actions) {
        public WeightedEntry {
            if (!Double.isFinite(weight) || weight <= 0) throw new IllegalArgumentException("Invalid reaction weight");
            actions = List.copyOf(actions);
        }
    }

    record WeightedRandom(int picks, List<WeightedEntry> entries) implements ReactionSpec {
        public WeightedRandom {
            entries = List.copyOf(entries);
            if (picks < 1 || picks > entries.size()) throw new IllegalArgumentException("Invalid number of reaction picks");
        }

        public int[] select() {
            var random = ThreadLocalRandom.current();
            int[] result = new int[picks];
            boolean[] selected = new boolean[entries.size()];
            for (int draw = 0; draw < picks; draw++) {
                // Exponential races avoid overflow when summing weights and work without replacement.
                double best = Double.NEGATIVE_INFINITY;
                int winner = -1;
                for (int index = 0; index < selected.length; index++) {
                    if (selected[index]) continue;
                    double score = Math.log(entries.get(index).weight()) - Math.log(-Math.log1p(-random.nextDouble()));
                    if (winner < 0 || score > best) {
                        best = score;
                        winner = index;
                    }
                }
                selected[winner] = true;
                result[draw] = winner;
            }
            return result;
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
            if (trimmed.isEmpty()) return List.of();
            int colon = trimmed.indexOf(':');
            if (trimmed.startsWith("to_") && colon > 3) {
                String head = trimmed.substring(3, colon).trim().toLowerCase(Locale.ROOT);
                if (Set.of("self", "target", "team", "island", "all").contains(head)) {
                    return List.of(new Targeted(head, null, parseObject(trimmed.substring(colon + 1))));
                }
                if (Set.of("player", "world", "range").contains(head)) {
                    int secondColon = trimmed.indexOf(':', colon + 1);
                    if (secondColon <= colon + 1) {
                        throw new IllegalArgumentException("Expected to_" + head + ":<arg>: <action>");
                    }
                    String arg = trimmed.substring(colon + 1, secondColon).trim();
                    if (arg.isEmpty() || containsWhitespace(arg)) {
                        throw new IllegalArgumentException("Invalid target selector argument in: " + trimmed);
                    }
                    String rest = trimmed.substring(secondColon + 1).trim();
                    if (rest.isEmpty()) {
                        throw new IllegalArgumentException("Missing action after target selector in: " + trimmed);
                    }
                    return List.of(new Targeted(head + ":" + arg, null, parseObject(rest)));
                }
            }
            return List.of(new ActionLine(trimmed));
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
        if (map.containsKey("weighted-random")) {
            if (map.size() != 1) throw new IllegalArgumentException("weighted-random must be its own reaction block");
            var spec = mappings(map.get("weighted-random"));
            if (!spec.keySet().equals(Set.of("picks", "entries"))
                    || !(spec.get("picks") instanceof Number count) || count.intValue() != count.doubleValue()
                    || !(spec.get("entries") instanceof List<?> entries)) {
                throw new IllegalArgumentException("Expected weighted-random picks and entries");
            }
            var weighted = new ArrayList<WeightedEntry>(entries.size());
            for (Object raw : entries) {
                var entry = mappings(raw);
                if (!entry.keySet().equals(Set.of("weight", "actions")) || !(entry.get("weight") instanceof Number weight)) {
                    throw new IllegalArgumentException("Expected weighted entry with weight and actions");
                }
                weighted.add(new WeightedEntry(weight.doubleValue(), parseObject(entry.get("actions"))));
            }
            return List.of(new WeightedRandom(count.intValue(), weighted));
        }
        if (map.containsKey("target")) {
            if (!(map.get("target") instanceof String selector) || !map.containsKey("actions")
                    || !Set.of("target", "filter", "actions").containsAll(map.keySet())) {
                throw new IllegalArgumentException("Expected target, actions, and optional filter");
            }
            return List.of(new Targeted(selector.trim(), map.get("filter"), parseObject(map.get("actions"))));
        }
        Object condition = null;
        Object actionsRaw = null;
        Object denyRaw = null;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String key = String.valueOf(entry.getKey()).trim().toLowerCase(Locale.ROOT);
            switch (key) {
                case "condition" -> condition = entry.getValue();
                case "actions" -> actionsRaw = entry.getValue();
                case "deny" -> denyRaw = entry.getValue();
                default -> throw new IllegalArgumentException(
                        "Unsupported reaction block key '" + key + "' (expected condition, actions, deny)");
            }
        }
        return List.of(new Conditional(condition, parseObject(actionsRaw), parseObject(denyRaw)));
    }

    private static boolean containsWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) return true;
        }
        return false;
    }

    private static Map<?, ?> mappings(Object raw) {
        if (raw instanceof Map<?, ?> map) return map;
        if (raw instanceof ConfigurationSection section) return section.getValues(false);
        throw new IllegalArgumentException("Expected a reaction mapping");
    }
}
