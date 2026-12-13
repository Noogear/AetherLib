package com.aether.advancement.runtime;

import com.aether.advancement.AdvancementService;
import com.aether.advancement.AdvancementService.NodeView;
import com.aether.advancement.model.FirstClearRecord;
import com.aether.advancement.storage.AdvancementStorage.Profile;
import com.aether.advancement.storage.AdvancementStorage.TeamEntry;
import com.aether.text.placeholder.registry.CachePolicy;
import com.aether.text.placeholder.registry.CompiledExpansion;
import com.aether.text.placeholder.registry.PlaceholderModuleBuilder;
import com.aether.trigger.scope.ScopeType;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

public final class OwnerIndexSnapshot {

    public static final class Stats {
        public static final Stats EMPTY = new Stats(0, 0, 0, 0, 0);

        private final int completed;
        private final int total;
        private final int points;
        private final int unclaimed;
        private final int teamCompleted;
        private final String completedStr;
        private final String totalStr;
        private final String pctStr;
        private final String pointsStr;
        private final String unclaimedStr;
        private final String teamCompletedStr;

        public Stats(int completed, int total, int points, int unclaimed, int teamCompleted) {
            this.completed = completed;
            this.total = total;
            this.points = points;
            this.unclaimed = unclaimed;
            this.teamCompleted = teamCompleted;
            this.completedStr = Integer.toString(completed);
            this.totalStr = Integer.toString(total);
            this.pctStr = percent(completed, total);
            this.pointsStr = Integer.toString(points);
            this.unclaimedStr = Integer.toString(unclaimed);
            this.teamCompletedStr = Integer.toString(teamCompleted);
        }

        public int completed() { return completed; }
        public int total() { return total; }
        public int points() { return points; }
        public int unclaimed() { return unclaimed; }
        public int teamCompleted() { return teamCompleted; }

        public String completedStr() { return completedStr; }
        public String totalStr() { return totalStr; }
        public String pctStr() { return pctStr; }
        public String pointsStr() { return pointsStr; }
        public String unclaimedStr() { return unclaimedStr; }
        public String teamCompletedStr() { return teamCompletedStr; }

        Stats add(NodeView view) {
            boolean done = view.done();
            boolean teamDone = done && view.owner() != null
                    && (view.owner().type() == ScopeType.ISLAND || view.owner().type() == ScopeType.TEAM);
            return new Stats(
                    completed + (done ? 1 : 0),
                    total + 1,
                    Math.clamp((long) points + (done ? view.node().points() : 0), 0, Integer.MAX_VALUE),
                    unclaimed + (view.pending() ? 1 : 0),
                    teamCompleted + (teamDone ? 1 : 0)
            );
        }

        public @Nullable String metric(String metric) {
            return switch (metric) {
                case "completed" -> completedStr;
                case "total" -> totalStr;
                case "pct" -> pctStr;
                case "points" -> pointsStr;
                case "unclaimed" -> unclaimedStr;
                case "team_completed" -> teamCompletedStr;
                default -> null;
            };
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Stats that)) return false;
            return completed == that.completed && total == that.total && points == that.points
                    && unclaimed == that.unclaimed && teamCompleted == that.teamCompleted;
        }

        @Override
        public int hashCode() {
            return Objects.hash(completed, total, points, unclaimed, teamCompleted);
        }

        @Override
        public String toString() {
            return "Stats[completed=" + completed + ", total=" + total + ", points=" + points
                    + ", unclaimed=" + unclaimed + ", teamCompleted=" + teamCompleted + "]";
        }
    }

    public static final class Node {
        private final String title;
        private final String owner;
        private final double current;
        private final double target;
        private final boolean done;
        private final boolean claimed;
        private final String firstClearName;
        private final long firstClearAt;
        private final String curStr;
        private final String targetStr;
        private final String remainingStr;
        private final String pctStr;
        private final String barStr;
        private final String doneStr;
        private final String claimedStr;
        private final String firstClearAtStr;

        public Node(String title, String owner, double current, double target, boolean done, boolean claimed) {
            this(title, owner, current, target, done, claimed, "", 0L);
        }

        public Node(String title, String owner, double current, double target, boolean done, boolean claimed,
                    @Nullable String firstClearName, long firstClearAt) {
            this.title = title == null ? "" : title;
            this.owner = owner == null ? "" : owner;
            this.current = current;
            this.target = target;
            this.done = done;
            this.claimed = claimed;
            this.firstClearName = firstClearName == null ? "" : firstClearName;
            this.firstClearAt = Math.max(0L, firstClearAt);
            this.curStr = number(current);
            this.targetStr = number(target);
            this.remainingStr = number(Math.max(0.0, target - current));
            this.pctStr = percent(current, target);
            this.barStr = bar(current, target);
            this.doneStr = Boolean.toString(done);
            this.claimedStr = Boolean.toString(claimed);
            this.firstClearAtStr = this.firstClearAt > 0L ? Long.toString(this.firstClearAt) : "";
        }

        public String title() { return title; }
        public String owner() { return owner; }
        public double current() { return current; }
        public double target() { return target; }
        public boolean done() { return done; }
        public boolean claimed() { return claimed; }
        public String firstClearName() { return firstClearName; }
        public long firstClearAt() { return firstClearAt; }

        public String curStr() { return curStr; }
        public String targetStr() { return targetStr; }
        public String remainingStr() { return remainingStr; }
        public String pctStr() { return pctStr; }
        public String barStr() { return barStr; }
        public String firstClearAtStr() { return firstClearAtStr; }

        public @Nullable String metric(String metric) {
            return switch (metric) {
                case "title" -> title;
                case "owner" -> owner;
                case "cur" -> curStr;
                case "target" -> targetStr;
                case "remaining" -> remainingStr;
                case "bar" -> barStr;
                case "pct" -> pctStr;
                case "done" -> doneStr;
                case "claimed" -> claimedStr;
                case "first_clear_name" -> firstClearName;
                case "first_clear_at" -> firstClearAtStr;
                default -> null;
            };
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Node that)) return false;
            return Double.compare(current, that.current) == 0
                    && Double.compare(target, that.target) == 0
                    && done == that.done && claimed == that.claimed
                    && firstClearAt == that.firstClearAt
                    && title.equals(that.title) && owner.equals(that.owner)
                    && firstClearName.equals(that.firstClearName);
        }

        @Override
        public int hashCode() {
            return Objects.hash(title, owner, current, target, done, claimed, firstClearName, firstClearAt);
        }
    }

    public static final OwnerIndexSnapshot EMPTY = new OwnerIndexSnapshot(
            Stats.EMPTY, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), null);

    private final Stats global;
    private final Map<String, Stats> byOwner;
    private final Map<String, Stats> byTab;
    private final Map<String, Stats> byTag;
    private final Map<String, Node> nodes;
    private final Map<String, Map<String, Node>> nodesByOwner;
    private final Map<String, Map<String, Stats>> tabsByOwner;
    private final @Nullable Map<String, Map<String, Stats>> tagsByOwner;
    private final @Nullable Node pinned;

    public OwnerIndexSnapshot(Stats global, Map<String, Stats> byOwner, Map<String, Stats> byTab,
                              Map<String, Stats> byTag, Map<String, Node> nodes, @Nullable Node pinned) {
        this.global = Objects.requireNonNull(global, "global");
        this.byOwner = Map.copyOf(byOwner);
        this.byTab = Map.copyOf(byTab);
        this.byTag = Map.copyOf(byTag);
        this.nodes = Map.copyOf(nodes);
        this.pinned = pinned;
        this.nodesByOwner = indexNodesByOwner(this.nodes);
        this.tabsByOwner = indexTabsByOwner(this.byTab);
        this.tagsByOwner = null;
    }

    private OwnerIndexSnapshot(Stats global, Map<String, Stats> byOwner, Map<String, Stats> byTab,
                               Map<String, Stats> byTag, Map<String, Node> nodes,
                               Map<String, Map<String, Node>> nodesByOwner,
                               Map<String, Map<String, Stats>> tabsByOwner,
                               @Nullable Map<String, Map<String, Stats>> tagsByOwner,
                               @Nullable Node pinned) {
        this.global = global;
        this.byOwner = byOwner;
        this.byTab = byTab;
        this.byTag = byTag;
        this.nodes = nodes;
        this.nodesByOwner = nodesByOwner;
        this.tabsByOwner = tabsByOwner;
        this.tagsByOwner = tagsByOwner;
        this.pinned = pinned;
    }

    private static Map<String, Map<String, Node>> indexNodesByOwner(Map<String, Node> nodes) {
        if (nodes.isEmpty()) return Map.of();
        var grouped = new HashMap<String, Map<String, Node>>();
        for (var entry : nodes.entrySet()) {
            String fullId = entry.getKey();
            Node node = entry.getValue();
            String owner = node.owner();
            var ownerMap = grouped.computeIfAbsent(owner, _ -> new HashMap<>());
            ownerMap.put(fullId, node);
            int colon = fullId.indexOf(':');
            if (colon > 0 && fullId.regionMatches(0, owner, 0, colon) && owner.length() == colon) {
                ownerMap.putIfAbsent(fullId.substring(colon + 1), node);
            }
        }
        var frozen = new HashMap<String, Map<String, Node>>(grouped.size());
        grouped.forEach((k, v) -> frozen.put(k, Map.copyOf(v)));
        return Map.copyOf(frozen);
    }

    private static Map<String, Map<String, Stats>> indexTabsByOwner(Map<String, Stats> byTab) {
        if (byTab.isEmpty()) return Map.of();
        var grouped = new HashMap<String, Map<String, Stats>>();
        for (var entry : byTab.entrySet()) {
            String tabId = entry.getKey();
            int colon = tabId.indexOf(':');
            if (colon > 0) {
                String owner = tabId.substring(0, colon);
                var ownerMap = grouped.computeIfAbsent(owner, _ -> new HashMap<>());
                ownerMap.put(tabId, entry.getValue());
                ownerMap.putIfAbsent(tabId.substring(colon + 1), entry.getValue());
            }
        }
        var frozen = new HashMap<String, Map<String, Stats>>(grouped.size());
        grouped.forEach((k, v) -> frozen.put(k, Map.copyOf(v)));
        return Map.copyOf(frozen);
    }

    public Stats global() { return global; }
    public Map<String, Stats> byOwner() { return byOwner; }
    public Map<String, Stats> byTab() { return byTab; }
    public Map<String, Stats> byTag() { return byTag; }
    public Map<String, Node> nodes() { return nodes; }
    public @Nullable Node pinned() { return pinned; }

    public @Nullable Node nodeForOwner(String ownerId, String nodeId) {
        var map = nodesByOwner.get(ownerId);
        return map == null ? null : map.get(nodeId);
    }

    public Stats tabForOwner(String ownerId, String tabId) {
        var map = tabsByOwner.get(ownerId);
        if (map != null) {
            Stats hit = map.get(tabId);
            if (hit != null) return hit;
        }
        return Stats.EMPTY;
    }

    public Stats tagForOwner(String ownerId, String tag) {
        if (tagsByOwner != null) {
            var map = tagsByOwner.get(ownerId);
            return map == null ? Stats.EMPTY : map.getOrDefault(tag, Stats.EMPTY);
        }
        return byTag.getOrDefault(tag, Stats.EMPTY);
    }

    public static OwnerIndexSnapshot build(Player player, List<NodeView> views, @Nullable String pin,
                                           @Nullable AdvancementSyncBridge bridge) {
        return build(player, views, pin, bridge, 0, Map.of());
    }

    public static OwnerIndexSnapshot build(Player player, List<NodeView> views, @Nullable String pin,
                                           @Nullable AdvancementSyncBridge bridge, int unclaimedMilestones) {
        return build(player, views, pin, bridge, unclaimedMilestones, Map.of());
    }

    public static OwnerIndexSnapshot build(Player player, List<NodeView> views, @Nullable String pin,
                                           @Nullable AdvancementSyncBridge bridge, int unclaimedMilestones,
                                           Map<String, FirstClearRecord> firstClears) {
        String normalizedPin = pin != null && pin.startsWith("adv:") ? pin.substring(4) : pin;
        Stats global = Stats.EMPTY;
        var owners = new HashMap<String, Stats>();
        var tabs = new HashMap<String, Stats>();
        var tags = new HashMap<String, Stats>();
        var nodes = new HashMap<String, Node>();
        var ownerNodes = new HashMap<String, Map<String, Node>>();
        var ownerTabs = new HashMap<String, Map<String, Stats>>();
        var ownerTags = new HashMap<String, Map<String, Stats>>();

        for (var view : views) {
            var def = view.node();
            String ownerPlugin = def.ownerPlugin();
            global = global.add(view);
            owners.compute(ownerPlugin, (_, old) -> add(old, view));
            tabs.compute(def.tabId(), (_, old) -> add(old, view));

            var oTabMap = ownerTabs.computeIfAbsent(ownerPlugin, _ -> new HashMap<>());
            Stats updatedTab = add(oTabMap.get(def.tabId()), view);
            oTabMap.put(def.tabId(), updatedTab);
            int tabColon = def.tabId().indexOf(':');
            if (tabColon > 0 && def.tabId().regionMatches(0, ownerPlugin, 0, tabColon)
                    && ownerPlugin.length() == tabColon) {
                oTabMap.put(def.tabId().substring(tabColon + 1), updatedTab);
            }

            var oTagMap = ownerTags.computeIfAbsent(ownerPlugin, _ -> new HashMap<>());
            for (String tag : def.tags()) {
                tags.compute(tag, (_, old) -> add(old, view));
                oTagMap.compute(tag, (_, old) -> add(old, view));
            }

            String title = def.id().equals(normalizedPin) && bridge != null
                    ? PlainTextComponentSerializer.plainText().serialize(bridge.render(player, def.title(), def.templateVars()))
                    : def.title();
            FirstClearRecord fc = firstClears.get(def.id());
            var nodeEntry = new Node(title, ownerPlugin, view.current(), view.target(), view.done(), view.claimed(),
                    fc == null ? "" : fc.displayName(), fc == null ? 0L : fc.achievedAt());
            nodes.put(def.id(), nodeEntry);

            var oNodeMap = ownerNodes.computeIfAbsent(ownerPlugin, _ -> new HashMap<>());
            oNodeMap.put(def.id(), nodeEntry);
            int nodeColon = def.id().indexOf(':');
            if (nodeColon > 0 && def.id().regionMatches(0, ownerPlugin, 0, nodeColon)
                    && ownerPlugin.length() == nodeColon) {
                oNodeMap.putIfAbsent(def.id().substring(nodeColon + 1), nodeEntry);
            }
        }

        if (unclaimedMilestones > 0) {
            global = new Stats(global.completed, global.total, global.points,
                    global.unclaimed + unclaimedMilestones, global.teamCompleted);
        }
        return new OwnerIndexSnapshot(
                global,
                Map.copyOf(owners),
                Map.copyOf(tabs),
                Map.copyOf(tags),
                Map.copyOf(nodes),
                freezeNested(ownerNodes),
                freezeNested(ownerTabs),
                freezeNested(ownerTags),
                normalizedPin == null ? null : nodes.get(normalizedPin)
        );
    }

    private static <V> Map<String, Map<String, V>> freezeNested(Map<String, Map<String, V>> source) {
        var frozen = new HashMap<String, Map<String, V>>(source.size());
        source.forEach((k, v) -> frozen.put(k, Map.copyOf(v)));
        return Map.copyOf(frozen);
    }

    private static Stats add(@Nullable Stats stats, NodeView view) {
        return (stats == null ? Stats.EMPTY : stats).add(view);
    }

    public static CompiledExpansion.Module bind(AdvancementService engine, Plugin owner,
                                                CompiledExpansion expansion, String prefix, boolean includeGlobal) {
        return bind(
                engine::snapshot,
                engine::top,
                engine::rank,
                engine::teamTop,
                (scope, playerId) -> {
                    Object key = engine.triggers().scopes().resolveScopeKey(scope, playerId);
                    return key == null ? 0 : engine.teamRank(scope, key);
                },
                owner.getName(),
                expansion,
                prefix,
                includeGlobal
        );
    }

    public static CompiledExpansion.Module bind(AdvancementService engine, Plugin owner,
                                                CompiledExpansion expansion, String prefix) {
        return bind(engine, owner, expansion, prefix, false);
    }

    public static CompiledExpansion.Module bindModule(AdvancementService engine, String ownerId,
                                                      PlaceholderModuleBuilder builder, String prefix) {
        String pluginId = ownerId.toLowerCase(Locale.ROOT);
        populateMetrics(engine::snapshot, pluginId, false, builder, prefix);
        return builder.register();
    }

    static CompiledExpansion.Module bind(Function<UUID, OwnerIndexSnapshot> snapshots,
                                         Supplier<List<Profile>> leaders,
                                         ToIntFunction<UUID> rank,
                                         Function<ScopeType, List<TeamEntry>> teamLeaders,
                                         BiFunction<ScopeType, UUID, Integer> teamRank,
                                         String ownerName,
                                         CompiledExpansion expansion,
                                         String prefix,
                                         boolean includeGlobal) {
        String pluginId = ownerName.toLowerCase(Locale.ROOT);
        var builder = expansion.module("", pluginId);
        populateMetrics(snapshots, pluginId, includeGlobal, builder, prefix);
        if (!includeGlobal) return builder.register();

        builder.player(prefix + "rank", CachePolicy.none(), ctx ->
                        ctx.player() == null ? "0" : Integer.toString(rank.applyAsInt(ctx.player().getUniqueId())))
                .pattern(prefix + "top_{rank:int}_name", CachePolicy.none(), (_, args) -> {
                    var top = top(leaders.get(), args.intAt(0));
                    return top == null ? "" : top.name();
                })
                .pattern(prefix + "top_{rank:int}_points", CachePolicy.none(), (_, args) -> {
                    var top = top(leaders.get(), args.intAt(0));
                    return top == null ? "0" : Integer.toString(top.points());
                })
                .pattern(prefix + "team_rank_{scope}", CachePolicy.none(), (ctx, args) -> {
                    if (ctx.player() == null) return "0";
                    ScopeType scope = parseTeamScope(args.stringAt(0));
                    if (scope == null) return "0";
                    Integer r = teamRank.apply(scope, ctx.player().getUniqueId());
                    return r == null ? "0" : Integer.toString(r);
                })
                .pattern(prefix + "team_top_{scope}_{rank:int}_name", CachePolicy.none(), (_, args) -> {
                    var entry = teamTop(teamLeaders, args.stringAt(0), args.intAt(1));
                    return entry == null ? "" : entry.displayName();
                })
                .pattern(prefix + "team_top_{scope}_{rank:int}_points", CachePolicy.none(), (_, args) -> {
                    var entry = teamTop(teamLeaders, args.stringAt(0), args.intAt(1));
                    return entry == null ? "0" : Integer.toString(entry.points());
                })
                .pattern(prefix + "team_top_{scope}_{rank:int}_completed", CachePolicy.none(), (_, args) -> {
                    var entry = teamTop(teamLeaders, args.stringAt(0), args.intAt(1));
                    return entry == null ? "0" : Integer.toString(entry.completedCount());
                });
        return builder.register();
    }

    private static void populateMetrics(Function<UUID, OwnerIndexSnapshot> snapshots,
                                        String pluginId, boolean includeGlobal,
                                        PlaceholderModuleBuilder builder, String prefix) {
        List<String> statMetrics = List.of("team_completed", "completed", "total", "pct", "points", "unclaimed");
        for (String metric : statMetrics) {
            builder.player(prefix + metric, CachePolicy.none(), ctx -> {
                var view = snapshot(snapshots, ctx.player());
                if (includeGlobal) return view.global.metric(metric);
                return view.byOwner.getOrDefault(pluginId, Stats.EMPTY).metric(metric);
            });
            if (includeGlobal) {
                builder.pattern(prefix + "plugin_{owner}_" + metric, CachePolicy.none(),
                        (ctx, args) -> snapshot(snapshots, ctx.player())
                                .byOwner.getOrDefault(args.stringAt(0), Stats.EMPTY).metric(metric));
            }
            builder.pattern(prefix + "tab_{tab}_" + metric, CachePolicy.none(), (ctx, args) -> {
                var view = snapshot(snapshots, ctx.player());
                String tab = args.stringAt(0);
                return includeGlobal
                        ? view.byTab.getOrDefault(tab, Stats.EMPTY).metric(metric)
                        : view.tabForOwner(pluginId, tab).metric(metric);
            });
            builder.pattern(prefix + "tag_{tag}_" + metric, CachePolicy.none(), (ctx, args) -> {
                var view = snapshot(snapshots, ctx.player());
                String tag = args.stringAt(0);
                return includeGlobal
                        ? view.byTag.getOrDefault(tag, Stats.EMPTY).metric(metric)
                        : view.tagForOwner(pluginId, tag).metric(metric);
            });
        }
        for (String metric : List.of("title", "cur", "target", "pct", "bar", "owner")) {
            builder.player(prefix + "pinned_" + metric, CachePolicy.none(), ctx -> {
                var pinned = snapshot(snapshots, ctx.player()).pinned;
                if (pinned == null || (!includeGlobal && !pluginId.equals(pinned.owner))) return "";
                return pinned.metric(metric);
            });
        }
        for (String metric : List.of("done", "cur", "target", "remaining", "pct", "bar", "claimed", "owner",
                "first_clear_name", "first_clear_at")) {
            builder.pattern(prefix + "node_{id}_" + metric, CachePolicy.none(), (ctx, args) -> {
                var view = snapshot(snapshots, ctx.player());
                String id = args.stringAt(0);
                Node node = includeGlobal ? view.nodes.get(id) : view.nodeForOwner(pluginId, id);
                return node == null ? null : node.metric(metric);
            });
        }
    }

    private static @Nullable ScopeType parseTeamScope(@Nullable String raw) {
        if (raw == null) return null;
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "island" -> ScopeType.ISLAND;
            case "team" -> ScopeType.TEAM;
            default -> null;
        };
    }

    private static @Nullable TeamEntry teamTop(Function<ScopeType, List<TeamEntry>> teamLeaders, String rawScope, int rank) {
        ScopeType scope = parseTeamScope(rawScope);
        if (scope == null || rank <= 0) return null;
        List<TeamEntry> list = teamLeaders.apply(scope);
        return list != null && rank <= list.size() ? list.get(rank - 1) : null;
    }

    private static @Nullable Profile top(List<Profile> profiles, int rank) {
        return rank > 0 && rank <= profiles.size() ? profiles.get(rank - 1) : null;
    }

    private static OwnerIndexSnapshot snapshot(Function<UUID, OwnerIndexSnapshot> snapshots,
                                               @Nullable OfflinePlayer player) {
        return player == null ? EMPTY : snapshots.apply(player.getUniqueId());
    }

    private static String number(double number) {
        return number == (long) number ? Long.toString((long) number) : Double.toString(number);
    }

    private static String bar(double current, double target) {
        int filled = target <= 0 ? 0 : Math.clamp((int) Math.floor(current / target * 10), 0, 10);
        return "█".repeat(filled) + "░".repeat(10 - filled);
    }

    private static String percent(double current, double target) {
        return target == 0 ? "0" : number(Math.round(current / target * 10000.0) / 100.0);
    }
}
