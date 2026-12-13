package com.aether.packet.advancement;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Minimal structural and progress delta between two advancement snapshots for a player namespace.
 */
public record AdvancementDiff(
        List<AdvancementNodeSpec> addedOrUpdated,
        Set<String> removedIds,
        List<AdvancementNodeSpec> progressUpdates
) {
    public static final AdvancementDiff EMPTY = new AdvancementDiff(List.of(), Set.of(), List.of());

    public boolean isEmpty() {
        return addedOrUpdated.isEmpty() && removedIds.isEmpty() && progressUpdates.isEmpty();
    }

    /**
     * Computes a minimal delta from {@code previous} to {@code desired}.
     *
     * <p>Nodes whose display, topology, or criteria count changed are placed in both
     * {@code removedIds} and {@code addedOrUpdated} (vanilla clients apply removals before
     * additions within the same {@code UpdateAdvancements} packet). Nodes whose only change is
     * {@code completedSteps} emit a lightweight entry in {@code progressUpdates} without
     * removing or re-sending their display tree.
     */
    public static AdvancementDiff compute(
            Map<String, AdvancementNodeSpec> previous,
            Map<String, AdvancementNodeSpec> desired
    ) {
        Set<String> removed = new LinkedHashSet<>();
        List<AdvancementNodeSpec> added = new ArrayList<>();
        List<AdvancementNodeSpec> progress = new ArrayList<>();

        for (String oldId : previous.keySet()) {
            if (!desired.containsKey(oldId)) {
                removed.add(oldId);
            }
        }

        for (AdvancementNodeSpec next : desired.values()) {
            AdvancementNodeSpec old = previous.get(next.id());
            if (old == null) {
                added.add(next);
                progress.add(next);
            } else if (!old.sameStructure(next)) {
                removed.add(next.id());
                added.add(next);
                progress.add(next);
            } else if (!old.sameProgress(next)) {
                progress.add(next);
            }
        }

        if (added.isEmpty() && removed.isEmpty() && progress.isEmpty()) {
            return EMPTY;
        }
        return new AdvancementDiff(
                List.copyOf(added),
                Set.copyOf(removed),
                List.copyOf(progress)
        );
    }
}
