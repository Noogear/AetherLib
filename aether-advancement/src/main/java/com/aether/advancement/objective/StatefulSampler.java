package com.aether.advancement.objective;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

@FunctionalInterface
public interface StatefulSampler {
    @Nullable SampleResult sample(Player player, Map<String, ?> params);
}
