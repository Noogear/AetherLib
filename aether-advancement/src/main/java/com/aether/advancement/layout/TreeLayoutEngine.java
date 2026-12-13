package com.aether.advancement.layout;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class TreeLayoutEngine {
    public record Position(float x, float y) {
        public Position {
            if (!Float.isFinite(x) || !Float.isFinite(y)) throw new IllegalArgumentException("Non-finite position");
        }
    }

    public record Node(String id, String primaryParentId, Float x, Float y) {
        public Node(String id, String primaryParentId, Position override) {
            this(id, primaryParentId, override == null ? null : override.x(), override == null ? null : override.y());
        }
    }
    public record Layout(Map<String, PlacedNode> nodes, List<String> warnings) {}

    private TreeLayoutEngine() {}

    public static Layout layout(List<Node> input, Position spacing) {
        if (spacing.x <= 0 || spacing.y <= 0) throw new IllegalArgumentException("Spacing must be positive");
        var entries = new LinkedHashMap<String, Entry>();
        var root = new Entry(null);
        for (Node node : input) {
            if (entries.putIfAbsent(node.id, new Entry(node)) != null) {
                throw new IllegalArgumentException("Duplicate layout node: " + node.id);
            }
        }
        for (Entry entry : entries.values()) {
            Entry parent = entries.get(entry.node.primaryParentId);
            if (parent == null) parent = root;
            entry.parent = parent;
            entry.sibling = parent.children.size();
            parent.children.add(entry);
        }
        firstWalk(root);
        secondWalk(root, 0, -1);
        float minX = 0, minY = 0;
        for (Entry entry : entries.values()) {
            if (entry.depth < 0) throw new IllegalArgumentException("Cyclic layout parent at " + entry.node.id);
            entry.x = (entry.node.x == null ? entry.depth : entry.node.x) * spacing.x;
            entry.y = (entry.node.y == null ? entry.y : entry.node.y) * spacing.y;
            minX = Math.min(minX, entry.x);
            minY = Math.min(minY, entry.y);
        }
        var placed = new LinkedHashMap<String, PlacedNode>();
        for (Entry entry : entries.values()) {
            var point = new Position(entry.x - minX, entry.y - minY);
            placed.put(entry.node.id, new PlacedNode(entry.node.id, entry.parent == root ? null : entry.parent.node.id,
                    point.x, point.y, entry.depth));
        }
        var warnings = new ArrayList<String>();
        if (spacing.x < 1 || spacing.y < 1) warnings.add("Layout spacing below 1.0");
        collisions(placed, warnings);
        return new Layout(java.util.Collections.unmodifiableMap(placed), List.copyOf(warnings));
    }

    private static void firstWalk(Entry node) {
        Entry left = node.leftSibling();
        if (node.children.isEmpty()) {
            if (left != null) node.prelim = left.prelim + 1;
            return;
        }
        Entry ancestor = node.children.getFirst();
        for (Entry child : node.children) {
            firstWalk(child);
            ancestor = apportion(child, ancestor);
        }
        float shift = 0, change = 0;
        for (Entry child : node.children.reversed()) {
            child.prelim += shift;
            child.mod += shift;
            change += child.change;
            shift += child.shift + change;
        }
        float midpoint = (node.children.getFirst().prelim + node.children.getLast().prelim) / 2;
        if (left == null) {
            node.prelim = midpoint;
        } else {
            node.prelim = left.prelim + 1;
            node.mod = node.prelim - midpoint;
        }
    }

    private static Entry apportion(Entry node, Entry ancestor) {
        Entry innerLeft = node.leftSibling();
        if (innerLeft == null) return ancestor;
        Entry innerRight = node;
        Entry outerLeft = node.parent.children.getFirst();
        Entry outerRight = node;
        float il = innerLeft.mod, ir = innerRight.mod, ol = outerLeft.mod, or = outerRight.mod;
        while (innerLeft.right() != null && innerRight.left() != null) {
            innerLeft = innerLeft.right();
            innerRight = innerRight.left();
            outerLeft = outerLeft.left();
            outerRight = outerRight.right();
            outerRight.ancestor = node;
            float distance = innerLeft.prelim + il - innerRight.prelim - ir + 1;
            if (distance > 0) {
                Entry base = innerLeft.ancestor.parent == node.parent ? innerLeft.ancestor : ancestor;
                moveSubtree(base, node, distance);
                ir += distance;
                or += distance;
            }
            il += innerLeft.mod;
            ir += innerRight.mod;
            ol += outerLeft.mod;
            or += outerRight.mod;
        }
        if (innerLeft.right() != null && outerRight.right() == null) {
            outerRight.thread = innerLeft.right();
            outerRight.mod += il - or;
        }
        if (innerRight.left() != null && outerLeft.left() == null) {
            outerLeft.thread = innerRight.left();
            outerLeft.mod += ir - ol;
            return node;
        }
        return ancestor;
    }

    private static void moveSubtree(Entry left, Entry right, float distance) {
        float change = distance / (right.sibling - left.sibling);
        right.change -= change;
        right.shift += distance;
        left.change += change;
        right.prelim += distance;
        right.mod += distance;
    }

    private static void secondWalk(Entry entry, float mod, int depth) {
        entry.depth = depth;
        entry.y = entry.prelim + mod;
        for (Entry child : entry.children) secondWalk(child, mod + entry.mod, depth + 1);
    }

    private static void collisions(Map<String, PlacedNode> nodes, List<String> warnings) {
        record Cell(long x, long y) {}
        var grid = new HashMap<Cell, List<PlacedNode>>();
        for (PlacedNode node : nodes.values()) {
            long x = (long) Math.floor(node.x()), y = (long) Math.floor(node.y());
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (PlacedNode other : grid.getOrDefault(new Cell(x + dx, y + dy), List.of())) {
                        if (Math.abs(node.x() - other.x()) < 0.95f && Math.abs(node.y() - other.y()) < 0.95f) {
                            warnings.add("Layout collision: " + other.nodeId() + " and " + node.nodeId());
                        }
                    }
                }
            }
            grid.computeIfAbsent(new Cell(x, y), _ -> new ArrayList<>()).add(node);
        }
    }

    private static final class Entry {
        private final Node node;
        private final List<Entry> children = new ArrayList<>();
        private Entry parent, thread, ancestor = this;
        private int sibling, depth = -1;
        private float prelim, mod, shift, change, x, y;

        private Entry(Node node) {
            this.node = node;
        }

        private Entry leftSibling() { return sibling == 0 ? null : parent.children.get(sibling - 1); }
        private Entry left() { return children.isEmpty() ? thread : children.getFirst(); }
        private Entry right() { return children.isEmpty() ? thread : children.getLast(); }
    }
}
