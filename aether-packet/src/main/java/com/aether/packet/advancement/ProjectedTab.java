package com.aether.packet.advancement;

import java.util.Collection;
import java.util.List;

public record ProjectedTab(String namespace, Collection<AdvancementNodeSpec> nodes) {
    public ProjectedTab {
        nodes = List.copyOf(nodes);
    }
}
