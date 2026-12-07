package com.aether.text.placeholder.registry;

import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.aether.text.placeholder.registry.EpochScopedCache.Group;
import static com.aether.text.placeholder.registry.EpochScopedCache.TagEpoch;
import static com.aether.text.placeholder.registry.EpochScopedCache.Tagged;

public final class CompiledExpansion {
    private final String identifier;
    private final String author;
    private final String version;
    private final Runnable changed;
    private final EpochScopedCache cache = new EpochScopedCache();
    private final List<Module> modules = new ArrayList<>();
    private volatile Snapshot routes = Snapshot.EMPTY;
    private volatile boolean exportToPapi;
    private int nextSlot;
    private boolean retired;

    CompiledExpansion(String identifier, String author, String version, boolean exportToPapi, Runnable changed) {
        this.identifier = normalize(identifier);
        if (this.identifier.isEmpty() || !this.identifier.chars().allMatch(c -> c >= 'a' && c <= 'z' || c >= '0' && c <= '9')) {
            throw new IllegalArgumentException("Invalid placeholder expansion: " + identifier);
        }
        this.author = author;
        this.version = version;
        this.exportToPapi = exportToPapi;
        this.changed = changed;
    }

    public String identifier() { return identifier; }
    public String author() { return author; }
    public String version() { return version; }
    public boolean exportToPapi() { return exportToPapi; }

    public void setExportToPapi(boolean export) {
        if (exportToPapi != export) {
            exportToPapi = export;
            changed.run();
        }
    }

    public PlaceholderModuleBuilder module(String namespace, String owner) {
        return new PlaceholderModuleBuilder(this, namespace, owner);
    }

    Module register(String namespace, String owner, List<PlaceholderModuleBuilder.Definition> definitions) {
        Module module = new Module(namespace, owner);
        synchronized (this) {
            if (retired) throw new IllegalStateException("Placeholder expansion is closed: " + identifier);
            Map<String, TagEpoch> tags = new HashMap<>(routes.tags());
            for (var definition : definitions) {
                cache.retainEpochsFor(definition.cache().ttlNanos());
                module.slots.add(new Slot(nextSlot++, definition, tags.computeIfAbsent(definition.tag(), ignored -> new TagEpoch())));
            }
            modules.add(module);
            try {
                rebuild();
            } catch (IllegalArgumentException ex) {
                modules.removeLast();
                throw ex;
            }
        }
        changed.run();
        return module;
    }

    public int unregisterOwner(String owner) {
        List<Module> removed;
        synchronized (this) {
            removed = modules.stream().filter(module -> module.owner.equals(owner)).toList();
            if (removed.isEmpty()) return 0;
            modules.removeAll(removed);
            rebuild();
            removed.forEach(Module::retire);
        }
        changed.run();
        return removed.size();
    }

    synchronized void retire() {
        retired = true;
        routes = Snapshot.EMPTY;
        modules.forEach(Module::retire);
        modules.clear();
        cache.clear();
    }

    private void rebuild() {
        Map<String, Slot> exact = new HashMap<>();
        Map<String, Slot> relational = new HashMap<>();
        Map<String, List<Slot>> patterns = new HashMap<>();
        Map<String, TagEpoch> tags = new HashMap<>();
        Set<String> documents = new LinkedHashSet<>();
        Set<String> namespaces = new LinkedHashSet<>();
        for (Module module : modules) {
            if (!module.namespace.isEmpty()) {
                namespaces.add(module.namespace);
            }
            for (Slot slot : module.slots) {
                var definition = slot.definition;
                PrefixPattern pattern = definition.pattern();
                String doc = "%" + (definition.relational() ? "rel_" : "") + identifier + "_"
                        + (pattern == null ? definition.key() : pattern.documented()) + "%";
                if (!documents.add(doc)) {
                    throw new IllegalArgumentException("Duplicate placeholder: " + doc);
                }
                tags.put(definition.tag(), slot.tag);
                if (pattern != null) {
                    patterns.computeIfAbsent(pattern.prefix(), ignored -> new ArrayList<>()).add(slot);
                } else {
                    (definition.relational() ? relational : exact).put(definition.key(), slot);
                }
            }
        }
        List<PatternBucket> buckets = patterns.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder())))
                .map(entry -> new PatternBucket(entry.getKey(), List.copyOf(entry.getValue()))).toList();
        routes = new Snapshot(Map.copyOf(exact), Map.copyOf(relational), buckets, Map.copyOf(tags),
                List.copyOf(documents), Set.copyOf(namespaces));
    }

    public @Nullable String resolve(@Nullable OfflinePlayer player, String params) {
        var route = lookup(params, false);
        return route == null ? null : route.resolve(player, null);
    }

    public @Nullable String resolveRelational(@Nullable Player viewer, @Nullable Player target, String params) {
        if (viewer == null || target == null) {
            return null;
        }
        var route = lookup(params, true);
        return route == null ? null : route.resolve(target, viewer);
    }

    @Nullable Route lookup(@Nullable String params, boolean relational) {
        if (params == null || params.isEmpty()) {
            return null;
        }
        Snapshot snapshot = routes;
        Map<String, Slot> exact = relational ? snapshot.relational() : snapshot.exact();
        Slot slot = exact.get(params);
        if (slot != null) {
            return slot;
        }
        String normalized = normalize(params);
        if (normalized != params && (slot = exact.get(normalized)) != null) {
            return slot;
        }
        if (!relational) {
            for (PatternBucket bucket : snapshot.patterns()) {
                if (normalized.startsWith(bucket.prefix())) {
                    for (Slot candidate : bucket.slots()) {
                        var definition = candidate.definition;
                        ParsedArgs args = definition == null ? null : definition.pattern().match(normalized);
                        if (args != null) {
                            return new MatchedRoute(candidate, normalized, args);
                        }
                    }
                }
            }
        }
        return null;
    }

    public List<String> documents() { return routes.documents(); }
    public Set<String> namespaces() { return routes.namespaces(); }

    public void invalidateTag(@Nullable String tag) {
        if (tag == null) {
            cache.invalidateAll();
        } else {
            TagEpoch epoch = routes.tags().get(normalize(tag));
            if (epoch != null) {
                epoch.version.incrementAndGet();
            }
        }
    }

    public void invalidatePlayer(@Nullable UUID playerId, @Nullable String tag) {
        if (playerId != null) {
            invalidate(playerId, tag);
        }
    }

    public void invalidateGroup(Object groupId, @Nullable String tag) {
        invalidate(new Group(groupId), tag);
    }

    private void invalidate(Object subject, @Nullable String tag) {
        if (tag == null) {
            cache.invalidate(subject);
        } else {
            var epoch = routes.tags().get(normalize(tag));
            if (epoch != null) {
                cache.invalidate(new Tagged(epoch, subject));
            }
        }
    }

    public void clearCache() { cache.clear(); }

    public Stats stats() {
        var snapshot = routes;
        int patterns = snapshot.patterns().stream().mapToInt(bucket -> bucket.slots().size()).sum();
        return new Stats(identifier, snapshot.exact().size() + snapshot.relational().size(), patterns,
                exportToPapi, cache.hits(), cache.misses(), cache.epochs());
    }

    static String normalize(String input) {
        String trimmed = input.trim();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c >= 'A' && c <= 'Z' || c > 127) {
                return trimmed.toLowerCase(Locale.ROOT);
            }
        }
        return trimmed;
    }

    public final class Module implements AutoCloseable {
        private final String namespace;
        private final String owner;
        private final List<Slot> slots = new ArrayList<>();

        private Module(String namespace, String owner) {
            this.namespace = namespace;
            this.owner = owner;
        }

        @Override
        public void close() {
            synchronized (CompiledExpansion.this) {
                if (!modules.remove(this)) {
                    return;
                }
                rebuild();
                retire();
            }
            changed.run();
        }

        void retire() {
            slots.forEach(slot -> slot.definition = null);
            slots.clear();
        }
    }

    interface Route {
        @Nullable String resolve(@Nullable OfflinePlayer player, @Nullable Player viewer);
    }

    private final class Slot implements Route {
        private final int id;
        private volatile @Nullable PlaceholderModuleBuilder.Definition definition;
        private final TagEpoch tag;

        Slot(int id, PlaceholderModuleBuilder.Definition definition, TagEpoch tag) {
            this.id = id;
            this.definition = definition;
            this.tag = tag;
        }

        @Override
        public @Nullable String resolve(@Nullable OfflinePlayer player, @Nullable Player viewer) {
            return resolve(player, viewer, null, ParsedArgs.EMPTY);
        }

        @Nullable String resolve(@Nullable OfflinePlayer player, @Nullable Player viewer, @Nullable String argKey, ParsedArgs args) {
            var definition = this.definition;
            if (definition == null) return null;
            if (definition.cache().scope() == CachePolicy.Scope.NONE) {
                return definition.resolver().resolve(new PlaceholderContext(player, viewer), args);
            }
            var context = definition.group() == null ? null : new PlaceholderContext(player, viewer);
            Object groupId = context == null ? null : context.get(definition.group());
            Group group = groupId == null ? null : new Group(groupId);
            Object first = switch (definition.cache().scope()) {
                case GROUP -> group;
                case PLAYER, RELATIONAL -> player == null ? null : player.getUniqueId();
                case NONE, GLOBAL -> null;
            };
            if (first == null && definition.cache().scope() != CachePolicy.Scope.GLOBAL) {
                return definition.resolver().resolve(context != null ? context : new PlaceholderContext(player, viewer), args);
            }
            return cache.resolve(id, argKey, definition.cache().ttlNanos(), tag, first,
                    viewer == null ? null : viewer.getUniqueId(), definition.cache().scope() == CachePolicy.Scope.GROUP ? null : group,
                    () -> definition.resolver().resolve(context != null ? context : new PlaceholderContext(player, viewer), args));
        }
    }

    private record MatchedRoute(Slot slot, String argKey, ParsedArgs args) implements Route {
        @Override
        public @Nullable String resolve(@Nullable OfflinePlayer player, @Nullable Player viewer) {
            return slot.resolve(player, viewer, argKey, args);
        }
    }

    private record PatternBucket(String prefix, List<Slot> slots) { }

    private record Snapshot(Map<String, Slot> exact, Map<String, Slot> relational, List<PatternBucket> patterns,
                            Map<String, TagEpoch> tags, List<String> documents, Set<String> namespaces) {
        static final Snapshot EMPTY = new Snapshot(Map.of(), Map.of(), List.of(), Map.of(), List.of(), Set.of());
    }

    public record Stats(String identifier, int exact, int patterns, boolean exportToPapi,
                        long hits, long misses, long epochBuckets) { }
}
