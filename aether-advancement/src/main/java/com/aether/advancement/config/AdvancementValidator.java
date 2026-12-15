package com.aether.advancement.config;

import com.aether.objective.ObjectiveGroup;

import com.aether.objective.ValidationException;

import com.aether.objective.ValidationDiagnostic;

import com.aether.advancement.layout.PlacedNode;
import com.aether.advancement.layout.TreeLayoutEngine;
import com.aether.advancement.model.AdvancementNodeDef;
import com.aether.advancement.model.AdvancementTabDef;
import com.aether.advancement.model.PointMilestoneDef;
import com.aether.objective.NearbyBlockScanner;
import com.aether.objective.ObjectiveDispatchIndex;
import com.aether.objective.ObjectiveSpec;
import com.aether.objective.ObjectiveValidator;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

public final class AdvancementValidator {
    public record ObjectiveRef(AdvancementNodeDef node, int index) {}

    private static final ObjectiveDispatchIndex<ObjectiveRef> EMPTY_INDEX =
            ObjectiveDispatchIndex.empty(ObjectiveRef.class);

    public record ValidationOutcome(@Nullable Catalog catalog, List<ValidationDiagnostic> errors, List<String> warnings) {
        public ValidationOutcome {
            errors = List.copyOf(errors);
            warnings = List.copyOf(warnings);
        }

        public boolean isValid() {
            return errors.isEmpty();
        }
    }

    public record Catalog(
            Map<String, AdvancementTabDef> tabs,
            Map<String, AdvancementNodeDef> nodes,
            Map<String, List<AdvancementNodeDef>> tabNodes,
            Map<String, PlacedNode> positions,
            Map<String, List<ObjectiveRef>> triggers,
            Map<String, ObjectiveDispatchIndex<ObjectiveRef>> dispatchIndices,
            List<ObjectiveRef> stateful,
            Map<ObjectiveSpec, NearbyBlockScanner> scanners,
            List<PointMilestoneDef> milestones,
            List<String> warnings
    ) {
        public ObjectiveDispatchIndex<ObjectiveRef> dispatchIndex(String triggerId) {
            return dispatchIndices.getOrDefault(triggerId, EMPTY_INDEX);
        }
    }

    private AdvancementValidator() {}

    public static Catalog validate(Collection<AdvancementPack> packs, Predicate<String> registeredTrigger) {
        ValidationOutcome outcome = validateDetailed(packs, registeredTrigger);
        if (!outcome.isValid()) {
            throw new ValidationException(outcome.errors());
        }
        return outcome.catalog();
    }

    public static ValidationOutcome validateDetailed(Collection<AdvancementPack> packs,
                                                     Predicate<String> registeredTrigger) {
        var errors = new ArrayList<ValidationDiagnostic>();
        var tabs = new HashMap<String, AdvancementTabDef>();
        var nodes = new LinkedHashMap<String, AdvancementNodeDef>();
        var milestones = new ArrayList<PointMilestoneDef>();
        var pointThresholds = new HashSet<Integer>();

        for (var pack : packs) {
            for (var tab : pack.tabs()) {
                if (tab.id().startsWith("minecraft:")) {
                    errors.add(ValidationDiagnostic.error("tab", tab.id(), "Reserved minecraft: namespace"));
                }
                if (tabs.putIfAbsent(tab.id(), tab) != null) {
                    errors.add(ValidationDiagnostic.error("tab", tab.id(), "Duplicate tab: " + tab.id()));
                }
            }
            for (var node : pack.nodes()) {
                if (nodes.putIfAbsent(node.id(), node) != null) {
                    errors.add(ValidationDiagnostic.error("node", node.id(), "Duplicate node: " + node.id()));
                }
            }
            for (var milestone : pack.milestones()) {
                if (!pointThresholds.add(milestone.points())) {
                    errors.add(ValidationDiagnostic.error("milestone", Integer.toString(milestone.points()),
                            "Duplicate milestone: " + milestone.points()));
                } else {
                    milestones.add(milestone);
                }
            }
        }

        var orderedTabs = new LinkedHashMap<String, AdvancementTabDef>();
        tabs.values().stream()
                .sorted(Comparator.comparingInt(AdvancementTabDef::order).thenComparing(AdvancementTabDef::id))
                .forEach(tab -> orderedTabs.put(tab.id(), tab));

        var dependents = new HashMap<String, List<AdvancementNodeDef>>();
        var remaining = new HashMap<String, Integer>();
        var ready = new ArrayDeque<AdvancementNodeDef>();
        var scanners = new HashMap<ObjectiveSpec, NearbyBlockScanner>();

        for (var node : nodes.values()) {
            if (!tabs.containsKey(node.tabId())) {
                errors.add(ValidationDiagnostic.error("node", node.id(), "Unknown tab " + node.tabId()));
            }
            if (node.id().startsWith("minecraft:")) {
                errors.add(ValidationDiagnostic.error("node", node.id(), "Reserved minecraft: namespace"));
            }
            if (node.rules().minParents() < 0 || node.rules().minParents() > node.parents().size()) {
                errors.add(ValidationDiagnostic.error("node", node.id(),
                        "Invalid min-parents " + node.rules().minParents() + " (parents=" + node.parents().size() + ")"));
            }
            if (node.rules().objectiveGroup() == com.aether.objective.ObjectiveGroup.MIN
                    && (node.rules().minObjectives() < 1 || node.rules().minObjectives() > node.objectives().size())) {
                errors.add(ValidationDiagnostic.error("node", node.id(),
                        "Invalid min-objectives " + node.rules().minObjectives() + " (objectives=" + node.objectives().size() + ")"));
            }
            var uniqueParents = new HashSet<String>();
            int validParents = 0;
            for (String parent : node.parents()) {
                if (parent.equals(node.id())) {
                    errors.add(ValidationDiagnostic.error("node", node.id(), "Node cannot be its own parent"));
                    continue;
                }
                if (!uniqueParents.add(parent)) {
                    errors.add(ValidationDiagnostic.error("node", node.id(), "Duplicate parent: " + parent));
                    continue;
                }
                if (!nodes.containsKey(parent)) {
                    errors.add(ValidationDiagnostic.error("node", node.id(), "Missing parent: " + parent));
                    continue;
                }
                dependents.computeIfAbsent(parent, _ -> new ArrayList<>()).add(node);
                validParents++;
            }
            remaining.put(node.id(), validParents);
            if (validParents == 0) ready.add(node);

            for (int index = 0; index < node.objectives().size(); index++) {
                var objective = node.objectives().get(index);
                ObjectiveValidator.validate("node", node.id() + "/objectives[" + index + "]",
                        objective, registeredTrigger, errors, scanners);
            }
        }

        var ordered = new LinkedHashMap<String, AdvancementNodeDef>();
        var tabNodes = new HashMap<String, List<AdvancementNodeDef>>();
        var triggers = new HashMap<String, List<ObjectiveRef>>();
        var stateful = new ArrayList<ObjectiveRef>();
        while (!ready.isEmpty()) {
            var node = ready.removeFirst();
            ordered.put(node.id(), node);
            tabNodes.computeIfAbsent(node.tabId(), _ -> new ArrayList<>()).add(node);
            for (int index = 0; index < node.objectives().size(); index++) {
                var objective = node.objectives().get(index);
                var ref = new ObjectiveRef(node, index);
                triggers.computeIfAbsent(objective.triggerId(), _ -> new ArrayList<>()).add(ref);
                if (objective.stateful()) stateful.add(ref);
            }
            for (var dependent : dependents.getOrDefault(node.id(), List.of())) {
                if (remaining.computeIfPresent(dependent.id(), (_, count) -> count - 1) == 0) {
                    ready.add(dependent);
                }
            }
        }

        if (ordered.size() != nodes.size()) {
            var cyclic = remaining.entrySet().stream()
                    .filter(entry -> entry.getValue() > 0)
                    .map(Map.Entry::getKey)
                    .sorted()
                    .toList();
            errors.add(ValidationDiagnostic.error("dag", String.join(",", cyclic),
                    "Cyclic parents: " + cyclic));
        }

        if (!errors.isEmpty()) {
            return new ValidationOutcome(null, errors, List.of());
        }

        var positions = new HashMap<String, PlacedNode>();
        var warnings = new ArrayList<String>();
        for (var tab : orderedTabs.values()) {
            var input = tabNodes.getOrDefault(tab.id(), List.of()).stream().map(node -> {
                var parent = nodes.get(node.primaryParent());
                return new TreeLayoutEngine.Node(node.id(), parent != null && parent.tabId().equals(tab.id())
                        ? parent.id() : null, node.pos());
            }).toList();
            var layout = TreeLayoutEngine.layout(input, tab.spacing());
            positions.putAll(layout.nodes());
            for (String warning : layout.warnings()) warnings.add(tab.id() + ": " + warning);
        }
        tabNodes.replaceAll((_, entries) -> List.copyOf(entries));
        triggers.replaceAll((_, entries) -> dispatchOrder(entries));
        var dispatchIndices = new HashMap<String, ObjectiveDispatchIndex<ObjectiveRef>>(triggers.size());
        triggers.forEach((triggerId, refs) -> dispatchIndices.put(triggerId,
                ObjectiveDispatchIndex.build(ObjectiveRef.class, refs, ref -> ref.node().objectives().get(ref.index()))));
        milestones.sort(Comparator.comparingInt(PointMilestoneDef::points));

        var catalog = new Catalog(
                Collections.unmodifiableMap(orderedTabs),
                Collections.unmodifiableMap(ordered),
                Map.copyOf(tabNodes),
                Map.copyOf(positions),
                Map.copyOf(triggers),
                Map.copyOf(dispatchIndices),
                List.copyOf(stateful),
                Map.copyOf(scanners),
                List.copyOf(milestones),
                List.copyOf(warnings)
        );
        return new ValidationOutcome(catalog, List.of(), catalog.warnings());
    }

    public static List<ObjectiveRef> dispatchOrder(List<ObjectiveRef> candidates) {
        if (candidates.size() <= 1) return List.copyOf(candidates);
        var ordered = new ArrayList<ObjectiveRef>(candidates.size());
        for (var ref : candidates) {
            if (ref.node().objectives().get(ref.index()).stateful()) ordered.add(ref);
        }
        for (int index = candidates.size() - 1; index >= 0; index--) {
            var ref = candidates.get(index);
            if (!ref.node().objectives().get(ref.index()).stateful()) ordered.add(ref);
        }
        return List.copyOf(ordered);
    }
}
