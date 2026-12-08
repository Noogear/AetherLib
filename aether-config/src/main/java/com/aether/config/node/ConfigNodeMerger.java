package com.aether.config.node;

import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.diagnostic.DiagnosticCategory;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class ConfigNodeMerger {
    private ConfigNodeMerger() {
    }

    public static ConfigNode.MapNode deepMerge(ConfigNode.MapNode base, ConfigNode.MapNode overlay) {
        Map<String, ConfigNode.MapEntry> entries = new LinkedHashMap<>(base.entries());
        overlay.entries().forEach((key, entry) -> entries.merge(key, entry, (previous, next) ->
                previous.value() instanceof ConfigNode.MapNode parent && next.value() instanceof ConfigNode.MapNode child
                        ? next.withValue(deepMerge(parent, child)) : next));
        return new ConfigNode.MapNode(entries, overlay.span(), overlay.comments());
    }

    public static Map<String, ConfigNode.MapNode> resolveInheritance(
            Map<String, ConfigNode.MapNode> rawEntries, String extendsKey, @Nullable String abstractKey,
            ConfigDiagnostics diagnostics
    ) {
        Map<String, ConfigNode.MapNode> resolved = new HashMap<>();
        Set<String> failed = new HashSet<>();
        Map<String, ConfigNode.MapNode> result = new LinkedHashMap<>();
        for (String id : rawEntries.keySet()) {
            List<Frame> stack = new ArrayList<>();
            Map<String, Integer> active = new HashMap<>();
            if (!resolved.containsKey(id) && !failed.contains(id)) {
                push(id, rawEntries.get(id), extendsKey, stack, active, diagnostics);
            }
            while (!stack.isEmpty()) {
                Frame frame = stack.getLast();
                if (frame.invalid || frame.next == frame.parents.size()) {
                    stack.removeLast();
                    active.remove(frame.id);
                    if (frame.invalid) {
                        failed.add(frame.id);
                    } else {
                        Map<String, ConfigNode.MapEntry> payload = new LinkedHashMap<>(frame.node.entries());
                        payload.remove(extendsKey);
                        payload.remove(abstractKey);
                        resolved.put(frame.id, deepMerge(frame.merged,
                                new ConfigNode.MapNode(payload, frame.node.span(), frame.node.comments())));
                    }
                    continue;
                }
                String parent = frame.parents.get(frame.next);
                ConfigNode.MapNode inherited = resolved.get(parent);
                if (inherited != null) {
                    frame.merged = deepMerge(frame.merged, inherited);
                    frame.next++;
                } else if (failed.contains(parent)) {
                    frame.invalid = true;
                } else if (active.containsKey(parent)) {
                    List<String> cycle = new ArrayList<>();
                    for (int i = active.get(parent); i < stack.size(); i++) {
                        cycle.add(stack.get(i).id);
                    }
                    cycle.add(parent);
                    diagnostics.error(DiagnosticCategory.SCHEMA, frame.node.child(extendsKey).span(),
                            frame.id + "." + extendsKey, "Circular inheritance: " + String.join(" -> ", cycle));
                    frame.invalid = true;
                } else if (!rawEntries.containsKey(parent)) {
                    diagnostics.error(DiagnosticCategory.SCHEMA, frame.node.child(extendsKey).span(),
                            frame.id + "." + extendsKey, "Missing parent template '" + parent + "'");
                    frame.invalid = true;
                } else {
                    push(parent, rawEntries.get(parent), extendsKey, stack, active, diagnostics);
                }
            }
            ConfigNode marker = abstractKey == null ? null : rawEntries.get(id).child(abstractKey);
            if (resolved.containsKey(id) && !isAbstract(marker)) {
                result.put(id, resolved.get(id));
            }
        }
        return result;
    }

    private static boolean isAbstract(@Nullable ConfigNode marker) {
        return marker instanceof ConfigNode.ScalarNode scalar
                && Boolean.parseBoolean(scalar.value().toString().trim());
    }

    private static void push(String id, ConfigNode.MapNode node, String extendsKey, List<Frame> stack,
                             Map<String, Integer> active, ConfigDiagnostics diagnostics) {
        Frame frame = new Frame(id, node);
        ConfigNode directive = node.child(extendsKey);
        if (directive != null && !(directive instanceof ConfigNode.NullNode)) {
            List<ConfigNode> values = directive instanceof ConfigNode.ListNode list ? list.elements() : List.of(directive);
            for (ConfigNode value : values) {
                if (value instanceof ConfigNode.ScalarNode scalar && scalar.value() instanceof String parent
                        && !parent.isBlank()) {
                    frame.parents.add(parent.trim());
                } else {
                    diagnostics.error(DiagnosticCategory.TYPE, value.span(), id + "." + extendsKey,
                            "Expected a parent template ID");
                    frame.invalid = true;
                }
            }
        }
        active.put(id, stack.size());
        stack.add(frame);
    }

    private static final class Frame {
        final String id;
        final ConfigNode.MapNode node;
        final List<String> parents = new ArrayList<>();
        ConfigNode.MapNode merged = ConfigNode.MapNode.EMPTY;
        int next;
        boolean invalid;

        Frame(String id, ConfigNode.MapNode node) {
            this.id = id;
            this.node = node;
        }
    }
}
