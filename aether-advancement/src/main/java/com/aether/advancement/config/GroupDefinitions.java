package com.aether.advancement.config;

import org.bukkit.configuration.ConfigurationSection;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Reusable named {@code condition-groups} and {@code reward-groups} with cycle-safe recursive expansion,
 * shared across achievements, challenges, and quests.
 */
public final class GroupDefinitions {
    public static final GroupDefinitions EMPTY = new GroupDefinitions(Map.of(), Map.of());

    private final Map<String, Object> conditionGroups;
    private final Map<String, List<Object>> rewardGroups;

    public GroupDefinitions(@Nullable Map<String, Object> conditionGroups,
                            @Nullable Map<String, List<Object>> rewardGroups) {
        var condCopy = new LinkedHashMap<String, Object>();
        if (conditionGroups != null) {
            conditionGroups.forEach((key, value) -> {
                if (key != null && !key.isBlank() && value != null) {
                    condCopy.put(normalize(key), value);
                }
            });
        }
        var rewCopy = new LinkedHashMap<String, List<Object>>();
        if (rewardGroups != null) {
            rewardGroups.forEach((key, value) -> {
                if (key != null && !key.isBlank() && value != null) {
                    rewCopy.put(normalize(key), List.copyOf(value));
                }
            });
        }
        this.conditionGroups = Collections.unmodifiableMap(condCopy);
        this.rewardGroups = Collections.unmodifiableMap(rewCopy);
    }

    public static GroupDefinitions parse(@Nullable Object rawConditionGroups, @Nullable Object rawRewardGroups) {
        Map<String, Object> conditions = toStringMap(rawConditionGroups, "condition-groups");
        Map<String, Object> rawRewards = toStringMap(rawRewardGroups, "reward-groups");
        var rewards = new LinkedHashMap<String, List<Object>>(rawRewards.size());
        rawRewards.forEach((name, val) -> {
            if (val instanceof List<?> list) {
                var items = new ArrayList<Object>(list.size());
                for (Object item : list) {
                    if (item != null) items.add(item);
                }
                rewards.put(name, items);
            } else if (val != null) {
                rewards.put(name, List.of(val));
            }
        });
        if (conditions.isEmpty() && rewards.isEmpty()) return EMPTY;
        return new GroupDefinitions(conditions, rewards);
    }

    public Map<String, Object> conditionGroups() { return conditionGroups; }
    public Map<String, List<Object>> rewardGroups() { return rewardGroups; }
    public boolean isEmpty() { return conditionGroups.isEmpty() && rewardGroups.isEmpty(); }

    public @Nullable Object expandCondition(@Nullable Object raw) {
        if (raw == null) return null;
        return expandCondition(raw, new ArrayDeque<>());
    }

    private Object expandCondition(Object raw, Deque<String> stack) {
        if (raw instanceof String s) {
            String trimmed = s.trim();
            if (trimmed.regionMatches(true, 0, "group:", 0, 6)) {
                String name = normalize(trimmed.substring(6));
                return resolveConditionGroup(name, stack);
            }
            if (trimmed.regionMatches(true, 0, "!group:", 0, 7)) {
                String name = normalize(trimmed.substring(7));
                return Map.of("not", resolveConditionGroup(name, stack));
            }
            return raw;
        }
        if (raw instanceof List<?> list) {
            var expanded = new ArrayList<Object>(list.size());
            for (Object item : list) {
                if (item != null) expanded.add(expandCondition(item, stack));
            }
            return expanded;
        }
        if (raw instanceof ConfigurationSection section) {
            return expandCondition(section.getValues(false), stack);
        }
        if (raw instanceof Map<?, ?> map) {
            if (map.size() == 1) {
                var entry = map.entrySet().iterator().next();
                String key = String.valueOf(entry.getKey()).trim().toLowerCase(Locale.ROOT);
                if ("group".equals(key)) {
                    if (entry.getValue() == null) {
                        throw new IllegalArgumentException("Condition group reference requires a name");
                    }
                    String name = normalize(String.valueOf(entry.getValue()));
                    return resolveConditionGroup(name, stack);
                }
                if ("all".equals(key) || "any".equals(key)) {
                    if (!(entry.getValue() instanceof List<?> items)) {
                        throw new IllegalArgumentException(key + " requires a list of conditions");
                    }
                    var expanded = new ArrayList<Object>(items.size());
                    for (Object item : items) {
                        if (item != null) expanded.add(expandCondition(item, stack));
                    }
                    return Map.of(key, expanded);
                }
                if ("not".equals(key)) {
                    if (entry.getValue() == null) {
                        throw new IllegalArgumentException("not requires a condition");
                    }
                    return Map.of("not", expandCondition(entry.getValue(), stack));
                }
            }
            return raw;
        }
        return raw;
    }

    private Object resolveConditionGroup(String name, Deque<String> stack) {
        if (name.isEmpty()) throw new IllegalArgumentException("Empty condition group name");
        Object target = conditionGroups.get(name);
        if (target == null) {
            throw new IllegalArgumentException("Unknown condition group: " + name);
        }
        if (stack.contains(name)) {
            throw new IllegalArgumentException("Cyclic condition group reference: " + name + " (" + stack + ")");
        }
        stack.push(name);
        try {
            return expandCondition(target, stack);
        } finally {
            stack.pop();
        }
    }

    public List<Object> expandActions(@Nullable Object raw) {
        if (raw == null) return List.of();
        var out = new ArrayList<Object>();
        expandActionsInto(raw, new ArrayDeque<>(), out);
        return List.copyOf(out);
    }

    private void expandActionsInto(Object raw, Deque<String> stack, List<Object> out) {
        if (raw instanceof String s) {
            String trimmed = s.trim();
            String groupName = extractActionGroupRef(trimmed);
            if (groupName != null) {
                expandRewardGroup(groupName, stack, out);
                return;
            }
            if (!trimmed.isEmpty()) out.add(trimmed);
            return;
        }
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item != null) expandActionsInto(item, stack, out);
            }
            return;
        }
        if (raw instanceof ConfigurationSection section) {
            expandActionMap(section.getValues(false), stack, out);
            return;
        }
        if (raw instanceof Map<?, ?> map) {
            expandActionMap(map, stack, out);
            return;
        }
        out.add(raw);
    }

    private void expandActionMap(Map<?, ?> map, Deque<String> stack, List<Object> out) {
        if (map.size() == 1) {
            var entry = map.entrySet().iterator().next();
            String key = String.valueOf(entry.getKey()).trim().toLowerCase(Locale.ROOT);
            if ("reward-group".equals(key) || "reward_group".equals(key) || "group".equals(key)) {
                if (entry.getValue() == null) {
                    throw new IllegalArgumentException("Reward group reference requires a name");
                }
                expandRewardGroup(normalize(String.valueOf(entry.getValue())), stack, out);
                return;
            }
            if ("weighted-random".equals(key)) {
                Map<String, Object> wr = toStringMap(entry.getValue(), "weighted-random");
                var copy = new LinkedHashMap<String, Object>(wr);
                if (wr.get("entries") instanceof List<?> entries) {
                    var expandedEntries = new ArrayList<Object>(entries.size());
                    for (Object rawEntry : entries) {
                        Map<String, Object> eMap = toStringMap(rawEntry, "weighted-random entry");
                        var eCopy = new LinkedHashMap<String, Object>(eMap);
                        if (eMap.containsKey("actions")) {
                            var sub = new ArrayList<Object>();
                            expandActionsInto(eMap.get("actions"), stack, sub);
                            eCopy.put("actions", sub);
                        }
                        expandedEntries.add(eCopy);
                    }
                    copy.put("entries", expandedEntries);
                }
                out.add(Map.of("weighted-random", copy));
                return;
            }
        }
        var copy = new LinkedHashMap<String, Object>(map.size());
        for (var entry : map.entrySet()) {
            String key = String.valueOf(entry.getKey()).trim();
            String lower = key.toLowerCase(Locale.ROOT);
            Object val = entry.getValue();
            if (("condition".equals(lower) || "filter".equals(lower)) && val != null) {
                copy.put(key, expandCondition(val));
            } else if (("actions".equals(lower) || "deny".equals(lower)) && val != null) {
                var sub = new ArrayList<Object>();
                expandActionsInto(val, stack, sub);
                copy.put(key, sub);
            } else {
                copy.put(key, val);
            }
        }
        out.add(copy);
    }

    private void expandRewardGroup(String name, Deque<String> stack, List<Object> out) {
        if (name.isEmpty()) throw new IllegalArgumentException("Empty reward group name");
        List<Object> group = rewardGroups.get(name);
        if (group == null) {
            throw new IllegalArgumentException("Unknown reward group: " + name);
        }
        if (stack.contains(name)) {
            throw new IllegalArgumentException("Cyclic reward group reference: " + name + " (" + stack + ")");
        }
        stack.push(name);
        try {
            for (Object entry : group) {
                if (entry != null) expandActionsInto(entry, stack, out);
            }
        } finally {
            stack.pop();
        }
    }

    private static @Nullable String extractActionGroupRef(String trimmed) {
        int colon = trimmed.indexOf(':');
        if (colon <= 0) return null;
        String prefix = trimmed.substring(0, colon).trim().toLowerCase(Locale.ROOT);
        if ("reward_group".equals(prefix) || "reward-group".equals(prefix) || "group".equals(prefix)) {
            return normalize(trimmed.substring(colon + 1));
        }
        return null;
    }

    private static String normalize(String name) {
        return name.trim().toLowerCase(Locale.ROOT);
    }

    private static Map<String, Object> toStringMap(@Nullable Object raw, String label) {
        if (raw == null) return Map.of();
        if (raw instanceof ConfigurationSection section) return section.getValues(false);
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Expected mapping for " + label);
        }
        var out = new LinkedHashMap<String, Object>(map.size());
        map.forEach((k, v) -> out.put(String.valueOf(k), v));
        return out;
    }
}
