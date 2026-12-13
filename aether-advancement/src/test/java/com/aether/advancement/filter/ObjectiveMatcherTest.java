package com.aether.advancement.filter;

import com.aether.action.Action;
import com.aether.advancement.objective.ObjectiveMatcher;
import com.aether.advancement.objective.ObjectiveMode;
import com.aether.advancement.objective.ObjectiveSpec;
import com.aether.trigger.bus.TriggerSignal;
import com.aether.trigger.filter.AntiAbusePolicy;
import com.aether.trigger.filter.TriggerFilterCompiler;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ObjectiveMatcherTest {
    @Test
    void objectiveCompilesFiltersExposesPrimaryMaterialsAndRejectsPlacedMaterials() {
        String id = "vanilla:block_break";
        var filter = TriggerFilterCompiler.compile(Action.Registry.core(), "{x} >= 2 || {debug}",
                Map.of("blocks", List.of("stone", "minecraft:granite")));
        var objective = new ObjectiveSpec(id, filter, 4, ObjectiveMode.INCREMENTAL, Map.of(), AntiAbusePolicy.DEFAULT);
        assertEquals(Set.of(Material.STONE, Material.GRANITE), objective.primaryMaterials());
        assertNull(objective.primaryEntities());

        var match = TriggerSignal.of(id, null, Map.of("block", "minecraft:stone", "x", "2"), 9);
        var placed = TriggerSignal.of(id, null, Map.of("block", "minecraft:stone", "x", "2", "player_placed", "true"), 1);
        var wrongBlock = TriggerSignal.of(id, null, Map.of("block", "minecraft:iron_ore", "x", "2"), 2);
        assertEquals(4, ObjectiveMatcher.delta(objective, match, match));
        assertEquals(0, ObjectiveMatcher.delta(objective, placed, placed));
        assertEquals(0, ObjectiveMatcher.delta(objective, wrongBlock, wrongBlock));
    }
}
