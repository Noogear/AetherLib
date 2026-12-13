package com.aether.advancement.config;

import com.aether.advancement.layout.PlacedNode;
import com.aether.advancement.layout.TreeLayoutEngine;
import com.aether.advancement.model.AdvancementNodeDef;
import com.aether.advancement.model.AdvancementTabDef;
import com.aether.advancement.model.PointMilestoneDef;
import com.aether.item.RegistryKeys;
import com.aether.runtime.PaperMaterials;
import com.aether.trigger.bus.TriggerSignal;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

public final class AdvancementValidator {
    public record ObjectiveRef(AdvancementNodeDef node, int index) {}

    /**
     * Inverted primary-key index per trigger channel for O(1) zero-allocation candidate lookup
     * preserving compile-time {@link #dispatchOrder(List)} ordering.
     */
    public static final class TriggerDispatchIndex {
        private static final ObjectiveRef[] EMPTY_REFS = new ObjectiveRef[0];
        public static final TriggerDispatchIndex EMPTY = new TriggerDispatchIndex(
                EMPTY_REFS, null, EMPTY_REFS, null, EMPTY_REFS);

        private static final class EntityLookup {
            static final Map<String, EntityType> BY_KEY = build();

            private static Map<String, EntityType> build() {
                var map = new HashMap<String, EntityType>();
                for (EntityType type : EntityType.values()) {
                    map.put(RegistryKeys.entityType(type), type);
                    map.put(type.name().toLowerCase(Locale.ROOT), type);
                }
                return Map.copyOf(map);
            }
        }

        private final ObjectiveRef[] all;
        private final @Nullable EnumMap<Material, ObjectiveRef[]> byMaterial;
        private final ObjectiveRef[] wildcardMaterials;
        private final @Nullable EnumMap<EntityType, ObjectiveRef[]> byEntity;
        private final ObjectiveRef[] wildcardEntities;

        private TriggerDispatchIndex(
                ObjectiveRef[] all,
                @Nullable EnumMap<Material, ObjectiveRef[]> byMaterial,
                ObjectiveRef[] wildcardMaterials,
                @Nullable EnumMap<EntityType, ObjectiveRef[]> byEntity,
                ObjectiveRef[] wildcardEntities
        ) {
            this.all = all;
            this.byMaterial = byMaterial;
            this.wildcardMaterials = wildcardMaterials;
            this.byEntity = byEntity;
            this.wildcardEntities = wildcardEntities;
        }

        public static TriggerDispatchIndex build(List<ObjectiveRef> orderedRefs) {
            if (orderedRefs == null || orderedRefs.isEmpty()) return EMPTY;
            ObjectiveRef[] all = orderedRefs.toArray(ObjectiveRef[]::new);
            EnumSet<Material> mentionedMaterials = EnumSet.noneOf(Material.class);
            EnumSet<EntityType> mentionedEntities = EnumSet.noneOf(EntityType.class);
            boolean anyMaterialFilter = false;
            boolean anyEntityFilter = false;
            for (ObjectiveRef ref : all) {
                var spec = ref.node().objectives().get(ref.index());
                Set<Material> mats = spec.primaryMaterials();
                if (mats != null) {
                    anyMaterialFilter = true;
                    mentionedMaterials.addAll(mats);
                }
                Set<EntityType> ents = spec.primaryEntities();
                if (ents != null) {
                    anyEntityFilter = true;
                    mentionedEntities.addAll(ents);
                }
            }
            EnumMap<Material, ObjectiveRef[]> matIndex = null;
            ObjectiveRef[] matWild = EMPTY_REFS;
            if (anyMaterialFilter) {
                matIndex = new EnumMap<>(Material.class);
                var wildList = new ArrayList<ObjectiveRef>();
                for (ObjectiveRef ref : all) {
                    if (ref.node().objectives().get(ref.index()).primaryMaterials() == null) {
                        wildList.add(ref);
                    }
                }
                matWild = wildList.isEmpty() ? EMPTY_REFS : wildList.toArray(ObjectiveRef[]::new);
                for (Material mat : mentionedMaterials) {
                    var bucket = new ArrayList<ObjectiveRef>();
                    for (ObjectiveRef ref : all) {
                        Set<Material> mats = ref.node().objectives().get(ref.index()).primaryMaterials();
                        if (mats == null || mats.contains(mat)) bucket.add(ref);
                    }
                    matIndex.put(mat, bucket.toArray(ObjectiveRef[]::new));
                }
            }
            EnumMap<EntityType, ObjectiveRef[]> entIndex = null;
            ObjectiveRef[] entWild = EMPTY_REFS;
            if (anyEntityFilter) {
                entIndex = new EnumMap<>(EntityType.class);
                var wildList = new ArrayList<ObjectiveRef>();
                for (ObjectiveRef ref : all) {
                    if (ref.node().objectives().get(ref.index()).primaryEntities() == null) {
                        wildList.add(ref);
                    }
                }
                entWild = wildList.isEmpty() ? EMPTY_REFS : wildList.toArray(ObjectiveRef[]::new);
                for (EntityType type : mentionedEntities) {
                    var bucket = new ArrayList<ObjectiveRef>();
                    for (ObjectiveRef ref : all) {
                        Set<EntityType> ents = ref.node().objectives().get(ref.index()).primaryEntities();
                        if (ents == null || ents.contains(type)) bucket.add(ref);
                    }
                    entIndex.put(type, bucket.toArray(ObjectiveRef[]::new));
                }
            }
            return new TriggerDispatchIndex(all, matIndex, matWild, entIndex, entWild);
        }

        public ObjectiveRef[] candidates(TriggerSignal signal) {
            if (all.length == 0) return EMPTY_REFS;
            if (byMaterial != null) {
                Material mat = extractMaterial(signal);
                if (mat != null) {
                    ObjectiveRef[] hit = byMaterial.get(mat);
                    return hit != null ? hit : wildcardMaterials;
                }
            }
            if (byEntity != null) {
                EntityType entity = extractEntity(signal);
                if (entity != null) {
                    ObjectiveRef[] hit = byEntity.get(entity);
                    return hit != null ? hit : wildcardEntities;
                }
            }
            return all;
        }

        public ObjectiveRef[] forMaterial(Material material) {
            if (byMaterial == null) return all;
            ObjectiveRef[] hit = byMaterial.get(material);
            return hit != null ? hit : wildcardMaterials;
        }

        public ObjectiveRef[] forEntity(EntityType entityType) {
            if (byEntity == null) return all;
            ObjectiveRef[] hit = byEntity.get(entityType);
            return hit != null ? hit : wildcardEntities;
        }

        public ObjectiveRef[] all() { return all; }
        public boolean isEmpty() { return all.length == 0; }
        public boolean hasMaterialIndex() { return byMaterial != null; }
        public boolean hasEntityIndex() { return byEntity != null; }

        private static @Nullable Material extractMaterial(TriggerSignal signal) {
            Object rawBlock = signal.rawVariable("block");
            if (rawBlock instanceof Material m) return m;
            Material attachedBlock = signal.attachment(TriggerSignal.BLOCK);
            if (attachedBlock != null) return attachedBlock;
            ItemStack attachedItem = signal.attachment(TriggerSignal.ITEM);
            if (attachedItem != null) return attachedItem.getType();
            Object rawItem = signal.rawVariable("item");
            if (rawItem instanceof Material m) return m;
            if (rawBlock instanceof String s) return PaperMaterials.find(s);
            if (rawItem instanceof String s) return PaperMaterials.find(s);
            return null;
        }

        private static @Nullable EntityType extractEntity(TriggerSignal signal) {
            Object raw = signal.rawVariable("entity");
            if (raw instanceof EntityType e) return e;
            EntityType attached = signal.attachment(TriggerSignal.ENTITY);
            if (attached != null) return attached;
            if (raw instanceof String s) return EntityLookup.BY_KEY.get(s.toLowerCase(Locale.ROOT));
            return null;
        }
    }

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
            Map<String, TriggerDispatchIndex> dispatchIndices,
            List<ObjectiveRef> stateful,
            List<PointMilestoneDef> milestones,
            List<String> warnings
    ) {
        public TriggerDispatchIndex dispatchIndex(String triggerId) {
            return dispatchIndices.getOrDefault(triggerId, TriggerDispatchIndex.EMPTY);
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
            if (node.rules().objectiveGroup() == AdvancementNodeDef.ObjectiveGroup.MIN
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
                if (!registeredTrigger.test(objective.triggerId())) {
                    errors.add(ValidationDiagnostic.error("node", node.id() + "/objectives[" + index + "]",
                            "Unknown trigger: " + objective.triggerId()));
                }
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
        var dispatchIndices = new HashMap<String, TriggerDispatchIndex>(triggers.size());
        triggers.forEach((triggerId, refs) -> dispatchIndices.put(triggerId, TriggerDispatchIndex.build(refs)));
        milestones.sort(Comparator.comparingInt(PointMilestoneDef::points));

        var catalog = new Catalog(
                Collections.unmodifiableMap(orderedTabs),
                Collections.unmodifiableMap(ordered),
                Map.copyOf(tabNodes),
                Map.copyOf(positions),
                Map.copyOf(triggers),
                Map.copyOf(dispatchIndices),
                List.copyOf(stateful),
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
