package com.aether.advancement.config;

import com.aether.advancement.model.AdvancementNodeDef;
import com.aether.advancement.model.AdvancementTabDef;
import com.aether.advancement.model.PointMilestoneDef;

import java.util.List;

public record AdvancementPack(List<AdvancementTabDef> tabs, List<AdvancementNodeDef> nodes,
                              List<PointMilestoneDef> milestones) {
    public AdvancementPack {
        tabs = List.copyOf(tabs);
        nodes = List.copyOf(nodes);
        milestones = List.copyOf(milestones);
    }
}
