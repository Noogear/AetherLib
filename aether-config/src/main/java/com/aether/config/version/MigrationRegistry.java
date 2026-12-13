package com.aether.config.version;

import com.aether.config.node.ConfigNode;

import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.UnaryOperator;

/**
 * Ordered schema migration pipeline transforming {@link ConfigNode.MapNode} ASTs sequentially
 * from {@code fromVersion} up to {@code targetVersion} without losing comments or formatting.
 */
public final class MigrationRegistry {

    @FunctionalInterface
    public interface MigrationStep extends UnaryOperator<ConfigNode.MapNode> {
    }

    private final NavigableMap<Integer, MigrationStep> steps = new TreeMap<>();

    public MigrationRegistry register(int fromVersion, MigrationStep step) {
        Objects.requireNonNull(step, "step");
        if (fromVersion < 0) {
            throw new IllegalArgumentException("fromVersion must be >= 0");
        }
        steps.put(fromVersion, step);
        return this;
    }

    public ConfigNode.MapNode migrate(ConfigNode.MapNode root, int currentVersion, int targetVersion) {
        Objects.requireNonNull(root, "root");
        if (currentVersion >= targetVersion || steps.isEmpty()) {
            return root;
        }
        ConfigNode.MapNode node = root;
        for (var entry : steps.subMap(currentVersion, true, targetVersion, false).entrySet()) {
            node = Objects.requireNonNull(entry.getValue().apply(node), "Migration step returned null");
        }
        return node;
    }

    public int stepCount() {
        return steps.size();
    }
}
