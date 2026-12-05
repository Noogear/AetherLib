package com.aether.extension;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Comparator;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.Function;

/**
 * Generic Kahn topological sorter validating hard {@code depend}, ordering {@code softDepend},
 * supporting pre-existing external dependency IDs (e.g. external Paper plugins), and rejecting
 * missing or cyclic subgraphs deterministically.
 */
public final class DependencyGraphSorter {

    public record SortResult<T>(
            List<T> ordered,
            Map<String, String> rejectedWithReason
    ) {
        public SortResult {
            ordered = List.copyOf(ordered);
            rejectedWithReason = Collections.unmodifiableMap(new LinkedHashMap<>(rejectedWithReason));
        }
    }

    private DependencyGraphSorter() {
    }

    public static SortResult<AddonManifest> sortManifests(Collection<AddonManifest> manifests) {
        return sortManifests(manifests, Set.of());
    }

    public static SortResult<AddonManifest> sortManifests(
            Collection<AddonManifest> manifests,
            Set<String> externalAvailableIds
    ) {
        return sort(
                manifests,
                AddonManifest::id,
                AddonManifest::depend,
                AddonManifest::softDepend,
                externalAvailableIds
        );
    }

    public static <T> SortResult<T> sort(
            Collection<T> items,
            Function<T, String> idExtractor,
            Function<T, List<String>> dependExtractor,
            Function<T, List<String>> softDependExtractor,
            Set<String> externalAvailableIds
    ) {
        return sort(items, idExtractor, dependExtractor, softDependExtractor, externalAvailableIds, null);
    }

    public static <T> SortResult<T> sort(
            Collection<T> items, Function<T, String> idExtractor, Function<T, List<String>> dependExtractor,
            Function<T, List<String>> softDependExtractor, Set<String> externalAvailableIds, Comparator<T> readyOrder
    ) {
        Objects.requireNonNull(items, "items");
        Objects.requireNonNull(idExtractor, "idExtractor");
        Objects.requireNonNull(dependExtractor, "dependExtractor");
        Objects.requireNonNull(softDependExtractor, "softDependExtractor");
        Set<String> external = externalAvailableIds != null ? externalAvailableIds : Set.of();

        Map<String, T> byId = new LinkedHashMap<>();
        Map<String, String> rejected = new LinkedHashMap<>();

        for (T item : items) {
            String id = idExtractor.apply(item);
            if (byId.containsKey(id)) {
                rejected.put(id, "Duplicate addon id: " + id);
            } else {
                byId.put(id, item);
            }
        }

        // Iteratively reject items with missing or rejected hard dependencies
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String id : new ArrayList<>(byId.keySet())) {
                T item = byId.get(id);
                List<String> deps = dependExtractor.apply(item);
                if (deps == null) {
                    continue;
                }
                for (String dep : deps) {
                    if (dep == null || dep.isBlank()) {
                        continue;
                    }
                    if (id.equals(dep)) {
                        byId.remove(id);
                        rejected.put(id, "Self dependency: " + dep);
                        changed = true;
                        break;
                    }
                    if (!byId.containsKey(dep) && !external.contains(dep)) {
                        byId.remove(id);
                        rejected.put(id, "Missing hard dependency: " + dep);
                        changed = true;
                        break;
                    }
                }
            }
        }

        Map<String, Set<String>> edges = new HashMap<>();
        Map<String, Integer> inDegree = new LinkedHashMap<>();
        for (String id : byId.keySet()) {
            edges.put(id, new HashSet<>());
            inDegree.put(id, 0);
        }

        for (Map.Entry<String, T> entry : byId.entrySet()) {
            String id = entry.getKey();
            T item = entry.getValue();
            List<String> hardDeps = dependExtractor.apply(item);
            if (hardDeps != null) {
                for (String dep : hardDeps) {
                    if (byId.containsKey(dep) && edges.get(dep).add(id)) {
                        inDegree.merge(id, 1, Integer::sum);
                    }
                }
            }
            List<String> softDeps = softDependExtractor.apply(item);
            if (softDeps != null) {
                for (String soft : softDeps) {
                    if (soft != null && !soft.equals(id) && byId.containsKey(soft) && edges.get(soft).add(id)) {
                        inDegree.merge(id, 1, Integer::sum);
                    }
                }
            }
        }

        Queue<String> ready = readyOrder == null ? new ArrayDeque<>() : new PriorityQueue<>(
                Comparator.<String, T>comparing(byId::get, readyOrder).thenComparing(Comparator.naturalOrder()));
        for (Map.Entry<String, Integer> e : inDegree.entrySet()) {
            if (e.getValue() == 0) {
                ready.add(e.getKey());
            }
        }

        List<T> ordered = new ArrayList<>(byId.size());
        Set<String> visited = new HashSet<>();
        while (!ready.isEmpty()) {
            String current = ready.poll();
            visited.add(current);
            ordered.add(byId.get(current));
            for (String dependent : edges.getOrDefault(current, Set.of())) {
                int deg = inDegree.merge(dependent, -1, Integer::sum);
                if (deg == 0) {
                    ready.add(dependent);
                }
            }
        }

        if (visited.size() < byId.size()) {
            for (String id : byId.keySet()) {
                if (!visited.contains(id)) {
                    rejected.put(id, "Circular dependency detected");
                }
            }
        }

        return new SortResult<>(ordered, rejected);
    }
}
