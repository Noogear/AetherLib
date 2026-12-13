package com.aether.advancement;

import com.aether.advancement.layout.TreeLayoutEngine;
import com.aether.advancement.layout.TreeLayoutEngine.Node;
import com.aether.advancement.layout.TreeLayoutEngine.Position;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class TreeLayoutEngineTest {
    @Test
    void arrangesUnevenContoursAndCentersParents() {
        var layout = TreeLayoutEngine.layout(List.of(
                new Node("root", null, null), new Node("left", "root", null), new Node("right", "root", null),
                new Node("left.leaf", "left", null), new Node("right.fork", "right", null),
                new Node("branch1", "right.fork", null), new Node("branch2", "right.fork", null),
                new Node("left.lower", "left.leaf", null)), new Position(1, 1));
        assertTrue(layout.warnings().isEmpty(), layout.warnings().toString());
        assertEquals(0, layout.nodes().get("root").x());
        assertEquals((layout.nodes().get("left").y() + layout.nodes().get("right").y()) / 2,
                layout.nodes().get("root").y());
        assertEquals(0, layout.nodes().values().stream().mapToDouble(node -> node.y()).min().orElseThrow());
    }

    @Test
    void normalizesOverridesAndWarnsWhenThereIsOverlap() {
        var layout = TreeLayoutEngine.layout(List.of(new Node("one", null, null),
                new Node("two", "one", new Position(-1, -2)),
                new Node("three", "one", new Position(-1, -2))), new Position(0.5f, 2));
        assertEquals(0, layout.nodes().get("two").x());
        assertEquals(0, layout.nodes().get("two").y());
        assertEquals(0.5, layout.nodes().get("one").x());
        assertTrue(layout.warnings().stream().anyMatch(warning -> warning.contains("spacing")));
        assertTrue(layout.warnings().stream().anyMatch(warning -> warning.contains("collision")));
    }

    @Test
    void compactLayoutKeepsContoursSeparatedAcrossSeededTrees() {
        var random = new Random(20261210);
        for (int tree = 0; tree < 40; tree++) {
            var input = new ArrayList<Node>();
            input.add(new Node("0", null, null));
            for (int index = 1; index < 128; index++) {
                input.add(new Node(Integer.toString(index), Integer.toString(random.nextInt(index)), null));
            }
            var layout = TreeLayoutEngine.layout(input, new Position(1, 1));
            assertEquals(128, layout.nodes().size());
            assertTrue(layout.warnings().isEmpty(), layout.warnings().toString());
        }
    }
}
