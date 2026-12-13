package com.aether.advancement.config;

import com.aether.action.Action;
import com.aether.action.ConditionExpr;
import com.aether.action.ReactionPlan;
import com.aether.action.ReactionSpec;
import com.aether.advancement.layout.TreeLayoutEngine.Position;
import com.aether.advancement.model.AdvancementNodeDef;
import com.aether.advancement.model.AdvancementNodeDef.ClaimMode;
import com.aether.advancement.model.AdvancementTabDef;
import com.aether.advancement.model.MemberLeavePolicy;
import com.aether.advancement.model.PointMilestoneDef;
import com.aether.advancement.model.TeamDisbandPolicy;
import com.aether.advancement.objective.InteractiveTriggerChannel;
import com.aether.advancement.objective.ObjectiveMode;
import com.aether.advancement.objective.ObjectiveSpec;
import com.aether.advancement.objective.PapiObjective;
import com.aether.packet.advancement.AdvancementFrame;
import com.aether.trigger.action.TriggerActionLibrary;
import com.aether.trigger.bus.TriggerBus;
import com.aether.trigger.filter.AntiAbusePolicy;
import com.aether.trigger.filter.TriggerFilterCompiler;
import com.aether.trigger.scope.ScopeType;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.node.ConfigNode;
import com.aether.config.yaml.YamlFormat;
import org.bukkit.GameMode;
import org.bukkit.configuration.InvalidConfigurationException;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class DeclarativeAdvancementLoader {
    public record Settings(boolean hideVanillaTabs, ClaimMode claimMode,
                           String overflowChannel, String silhouetteIcon, List<PointMilestoneDef> milestones) {
        public Settings {
            milestones = List.copyOf(milestones);
        }

        public static final Settings DEFAULT = new Settings(false, ClaimMode.AUTO,
                "claim_box", "gray_dye", List.of());
    }

    public record LoadResult(AdvancementPack pack, List<ValidationDiagnostic> errors) {
        public LoadResult {
            errors = List.copyOf(errors);
        }

        public boolean hasErrors() {
            return !errors.isEmpty();
        }
    }

    private final Action.Registry actions;

    public DeclarativeAdvancementLoader(Action.Registry actions) {
        this.actions = actions;
    }

    public GroupDefinitions groups(Path file) throws IOException, InvalidConfigurationException {
        if (!Files.exists(file)) return GroupDefinitions.EMPTY;
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            var values = yaml(reader);
            return GroupDefinitions.parse(values.get("condition-groups"), values.get("reward-groups"));
        }
    }

    public Settings settings(Path file) throws IOException, InvalidConfigurationException {
        return settings(file, null);
    }

    public Settings settings(Path file, @Nullable GroupDefinitions externalGroups)
            throws IOException, InvalidConfigurationException {
        if (!Files.exists(file)) return Settings.DEFAULT;
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            var values = yaml(reader);
            GroupDefinitions groups = externalGroups != null ? externalGroups
                    : GroupDefinitions.parse(values.get("condition-groups"), values.get("reward-groups"));
            ClaimMode mode = enumValue(ClaimMode.class, values.get("claim-mode"), ClaimMode.AUTO);
            String overflow = string(values, "overflow-channel", "claim_box");
            var milestones = new ArrayList<PointMilestoneDef>();
            for (Object entry : list(values.get("milestones"))) {
                var data = map(entry);
                milestones.add(new PointMilestoneDef(integer(data, "points", 0), string(data, "title", ""),
                        enumValue(ClaimMode.class, data.get("claim-mode"), mode),
                        string(data, "overflow-channel", overflow),
                        compileReactions(data.get("rewards"), groups)));
            }
            return new Settings(bool(values, "hide-vanilla-tabs", false), mode, overflow,
                    string(values, "silhouette-icon", "gray_dye"), milestones);
        }
    }

    public AdvancementPack directory(Path root, String owner, Settings settings) throws IOException {
        return directory(root, owner, settings, GroupDefinitions.EMPTY);
    }

    public AdvancementPack directory(Path root, String owner, Settings settings, GroupDefinitions groups)
            throws IOException {
        LoadResult result = directoryDetailed(root, owner, settings, groups);
        if (result.hasErrors()) {
            throw new ValidationException(result.errors());
        }
        return result.pack();
    }

    public LoadResult directoryDetailed(Path root, String owner, Settings settings, @Nullable GroupDefinitions groups)
            throws IOException {
        GroupDefinitions effectiveGroups = groups == null ? GroupDefinitions.EMPTY : groups;
        var tabs = new ArrayList<AdvancementTabDef>();
        var nodes = new ArrayList<AdvancementNodeDef>();
        var errors = new ArrayList<ValidationDiagnostic>();
        for (String directory : List.of("tabs", "attach")) {
            Path dir = root.resolve(directory);
            if (!Files.isDirectory(dir)) continue;
            try (var stream = Files.walk(dir)) {
                var files = stream.filter(file -> Files.isRegularFile(file) && file.toString().endsWith(".yml"))
                        .sorted().toList();
                for (Path path : files) {
                    String sourceName = root.relativize(path).toString().replace('\\', '/');
                    try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                        var fileResult = readDetailed(sourceName, reader, owner, settings, effectiveGroups);
                        tabs.addAll(fileResult.pack().tabs());
                        nodes.addAll(fileResult.pack().nodes());
                        errors.addAll(fileResult.errors());
                    } catch (IOException error) {
                        errors.add(ValidationDiagnostic.error(sourceName, "", "Failed to read file: " + error.getMessage()));
                    }
                }
            }
        }
        return new LoadResult(new AdvancementPack(tabs, nodes, List.of()), errors);
    }

    public AdvancementPack read(Reader source, String owner, Settings settings)
            throws IOException, InvalidConfigurationException {
        return read(source, owner, settings, GroupDefinitions.EMPTY);
    }

    public AdvancementPack read(Reader source, String owner, Settings settings, GroupDefinitions groups)
            throws IOException, InvalidConfigurationException {
        LoadResult result = readDetailed("<stream>", source, owner, settings, groups);
        if (result.hasErrors()) {
            throw new ValidationException(result.errors());
        }
        return result.pack();
    }

    public LoadResult readDetailed(String sourceName, Reader source, String owner, Settings settings,
                                   @Nullable GroupDefinitions groups) {
        GroupDefinitions effectiveGroups = groups == null ? GroupDefinitions.EMPTY : groups;
        var errors = new ArrayList<ValidationDiagnostic>();
        Map<String, Object> doc;
        try {
            doc = yaml(source);
        } catch (IOException | InvalidConfigurationException | IllegalArgumentException error) {
            errors.add(ValidationDiagnostic.error(sourceName, "", "YAML syntax error: " + error.getMessage()));
            return new LoadResult(new AdvancementPack(List.of(), List.of(), List.of()), errors);
        }

        String normalizedOwner = owner.toLowerCase(Locale.ROOT);
        String attach = string(doc, "attach-to-tab", "");
        AdvancementTabDef tab = null;
        String tabId = null;
        if (attach.isEmpty()) {
            try {
                tab = tab(map(doc.get("tab")), normalizedOwner, effectiveGroups);
                tabId = tab.id();
            } catch (IllegalArgumentException error) {
                errors.add(ValidationDiagnostic.error(sourceName, "tab", error.getMessage()));
            }
        } else {
            try {
                tabId = qualified(normalizedOwner, attach);
            } catch (IllegalArgumentException error) {
                errors.add(ValidationDiagnostic.error(sourceName, "attach-to-tab", error.getMessage()));
            }
        }

        var nodes = new ArrayList<AdvancementNodeDef>();
        Map<String, Object> rawNodes;
        try {
            rawNodes = map(doc.get("nodes"));
        } catch (IllegalArgumentException error) {
            errors.add(ValidationDiagnostic.error(sourceName, "nodes", error.getMessage()));
            return new LoadResult(new AdvancementPack(tab == null ? List.of() : List.of(tab), List.of(), List.of()), errors);
        }

        final String resolvedTabId = tabId;
        final AdvancementTabDef resolvedTab = tab;
        for (var entry : rawNodes.entrySet()) {
            String id = entry.getKey();
            try {
                if (resolvedTabId == null) {
                    errors.add(ValidationDiagnostic.error(sourceName, "nodes." + id, "Missing valid tab or attach-to-tab"));
                    continue;
                }
                var parent = map(entry.getValue());
                List<?> tiers = list(parent.get("tiers"));
                if (!parent.containsKey("tiers")) {
                    nodes.add(node(qualified(normalizedOwner, id), resolvedTabId, normalizedOwner, resolvedTab,
                            settings, parent, Map.of(), effectiveGroups));
                    continue;
                }
                if (tiers.isEmpty() || tiers.size() > 3999) {
                    errors.add(ValidationDiagnostic.error(sourceName, "nodes." + id + ".tiers", "Invalid tier count: " + id));
                    continue;
                }
                String previous = null;
                for (int index = 0; index < tiers.size(); index++) {
                    try {
                        var overlay = map(tiers.get(index));
                        var merged = new LinkedHashMap<>(parent);
                        merged.putAll(overlay);
                        if (parent.get("objective") != null && overlay.get("objective") != null) {
                            var objective = new LinkedHashMap<>(map(parent.get("objective")));
                            objective.putAll(map(overlay.get("objective")));
                            merged.put("objective", objective);
                        }
                        if (previous != null) {
                            merged.remove("parent");
                            merged.put("parents", List.of(previous));
                        }
                        int tier = index + 1;
                        String tierId = qualified(normalizedOwner, string(overlay, "id", id + "_" + tier));
                        String target = formatTarget(map(merged.get("objective")).getOrDefault("target", 1));
                        nodes.add(node(tierId, resolvedTabId, normalizedOwner, resolvedTab, settings, merged,
                                Map.of("tier", Integer.toString(tier), "tier_roman", roman(tier), "target", target),
                                effectiveGroups));
                        previous = tierId;
                    } catch (IllegalArgumentException tierError) {
                        errors.add(ValidationDiagnostic.error(sourceName, "nodes." + id + ".tiers[" + index + "]",
                                tierError.getMessage()));
                    }
                }
            } catch (IllegalArgumentException nodeError) {
                errors.add(ValidationDiagnostic.error(sourceName, "nodes." + id, nodeError.getMessage()));
            }
        }
        return new LoadResult(new AdvancementPack(tab == null ? List.of() : List.of(tab), nodes, List.of()), errors);
    }

    private AdvancementTabDef tab(Map<String, Object> values, String owner, GroupDefinitions groups) {
        String id = qualified(owner, string(values, "id", ""));
        var spacing = map(values.get("spacing"));
        return new AdvancementTabDef(id, owner, string(values, "title", id), string(values, "icon", "book"),
                string(values, "background", "minecraft:textures/block/stone.png"), integer(values, "order", 0),
                bool(values, "discover-on-trigger", false), enumValue(ScopeType.class, values.get("default-scope"), ScopeType.PLAYER),
                enumValue(AdvancementNodeDef.Visibility.class, values.get("default-visibility"), AdvancementNodeDef.Visibility.VANILLA),
                new Position((float) decimal(spacing, "x", 1), (float) decimal(spacing, "y", 1)),
                string(values, "tab-hint", ""), bool(values, "enabled", true),
                string(values, "permission", ""), compileCondition(values.get("requirements"), groups),
                compileReactions(values.get("rewards"), groups));
    }

    private AdvancementNodeDef node(String id, String tabId, String owner, @Nullable AdvancementTabDef tab,
                                    Settings settings, Map<String, Object> fields, Map<String, String> substitutions,
                                    GroupDefinitions groups) {
        var parents = strings(fields.getOrDefault("parents", fields.get("parent"))).stream()
                .map(parent -> qualified(owner, parent)).toList();
        var objectives = new ArrayList<ObjectiveSpec>();
        for (Object entry : list(fields.get("objectives"))) objectives.add(objective(map(entry), groups));
        if (fields.containsKey("objective")) {
            if (!objectives.isEmpty()) throw new IllegalArgumentException("Use objective or objectives: " + id);
            objectives.add(objective(map(fields.get("objective")), groups));
        }
        var position = list(fields.get("pos"));
        if (!position.isEmpty() && (position.size() != 2 || !(position.get(0) instanceof Number)
                || !(position.get(1) instanceof Number))) throw new IllegalArgumentException("Invalid pos: " + id);
        var templateVars = new LinkedHashMap<>(substitutions);
        if (!templateVars.containsKey("target") && objectives.size() == 1) {
            templateVars.put("target", formatTarget(objectives.getFirst().target()));
        }
        var rules = new AdvancementNodeDef.Rules(
                bool(fields, "enabled", true),
                integer(fields, "min-parents", parents.size()),
                enumValue(AdvancementNodeDef.ObjectiveGroup.class, fields.get("objective-mode"), AdvancementNodeDef.ObjectiveGroup.ALL),
                integer(fields, "min-objectives", 1),
                compileCondition(fields.get("requirements"), groups),
                compileReactions(fields.get("on-progress"), groups),
                compileReactions(fields.get("on-complete"), groups),
                compileReactions(fields.get("on-first-clear"), groups),
                compileReactions(fields.get("on-deny"), groups),
                enumValue(MemberLeavePolicy.class, fields.get("leave-policy"), MemberLeavePolicy.KEEP),
                enumValue(TeamDisbandPolicy.class, fields.get("disband-policy"), TeamDisbandPolicy.RESET),
                bool(fields, "track-contributions", false),
                decimal(fields, "min-contribution", 0.0),
                decimal(fields, "min-online-ratio", 0.0),
                bool(fields, "atomic-submit", false)
        );
        return new AdvancementNodeDef(id, owner, tabId, Set.copyOf(strings(fields.get("tags"))), parents,
                substitute(string(fields, "title", id), templateVars),
                substitute(string(fields, "description", ""), templateVars), string(fields, "icon", "book"),
                enumValue(AdvancementFrame.class, fields.get("frame"), AdvancementFrame.TASK),
                enumValue(AdvancementNodeDef.Visibility.class, fields.get("visibility"),
                        tab == null ? AdvancementNodeDef.Visibility.VANILLA : tab.defaultVisibility()),
                bool(fields, "silhouette", false), string(fields, "silhouette-hint", ""),
                position.isEmpty() ? null : new Position(((Number) position.get(0)).floatValue(), ((Number) position.get(1)).floatValue()),
                integer(fields, "points", 0), enumValue(ScopeType.class, fields.get("scope"),
                        tab == null ? ScopeType.PLAYER : tab.defaultScope()),
                enumValue(AdvancementNodeDef.SoloPolicy.class, fields.get("solo-policy"), AdvancementNodeDef.SoloPolicy.LOCKED),
                enumValue(AdvancementNodeDef.RewardScope.class, fields.get("reward-scope"), AdvancementNodeDef.RewardScope.PER_PLAYER),
                enumValue(ClaimMode.class, fields.get("claim-mode"), settings.claimMode()),
                string(fields, "overflow-channel", settings.overflowChannel()),
                enumValue(AdvancementNodeDef.ClaimPolicy.class, fields.get("claim-policy"), AdvancementNodeDef.ClaimPolicy.JOINED_BEFORE_COMPLETE),
                bool(fields, "announce", false), bool(fields, "first-clear", false), objectives,
                compileReactions(fields.getOrDefault("player-rewards", fields.get("rewards")), groups),
                compileReactions(fields.get("team-rewards"), groups),
                templateVars, rules);
    }

    public ObjectiveSpec objective(Map<String, Object> fields) {
        return objective(fields, GroupDefinitions.EMPTY);
    }

    public ObjectiveSpec objective(Map<String, Object> fields, @Nullable GroupDefinitions groups) {
        GroupDefinitions effectiveGroups = groups == null ? GroupDefinitions.EMPTY : groups;
        String id = string(fields, "trigger", "");
        var params = new LinkedHashMap<>(fields);
        params.keySet().removeAll(Set.of("trigger", "condition", "mode", "target", "anti-abuse"));
        var mode = enumValue(ObjectiveMode.class, fields.get("mode"),
                id.equals(PapiObjective.ID) ? ObjectiveMode.STATEFUL_BOOL : ObjectiveMode.INCREMENTAL);
        var antiAbuse = map(fields.get("anti-abuse"));
        var gameModes = EnumSet.noneOf(GameMode.class);
        for (String gameMode : strings(antiAbuse.getOrDefault("ignore-game-modes", List.of("CREATIVE")))) {
            gameModes.add(GameMode.valueOf(gameMode.toUpperCase(Locale.ROOT)));
        }
        var policy = new AntiAbusePolicy(gameModes, Set.copyOf(strings(antiAbuse.get("world-blacklist"))),
                Set.copyOf(strings(antiAbuse.get("world-whitelist"))), bool(antiAbuse, "ignore-placed-blocks", true),
                bool(antiAbuse, "ignore-spawner", true), bool(antiAbuse, "ignore-silk-touch", false),
                TriggerActionLibrary.ttlMillis(string(antiAbuse, "pvp-victim-cooldown", "0")));
        Object expandedCondition = effectiveGroups.expandCondition(fields.get("condition"));
        Map<String, ?> filterFields = (id.equals(InteractiveTriggerChannel.NEARBY_SCAN) || id.equals(PapiObjective.ID))
                ? Map.of() : fields;
        TriggerFilterCompiler.CompiledFilter compiledFilter = TriggerFilterCompiler.compile(actions, expandedCondition, filterFields);
        double target = id.equals(PapiObjective.ID) && mode == ObjectiveMode.STATEFUL_BOOL
                ? 1 : decimal(fields, "target", 1);
        if (id.equals(PapiObjective.ID)) {
            String placeholder = string(params, "placeholder", "");
            if (!placeholder.matches("%[^%]+%")) throw new IllegalArgumentException("Invalid PAPI placeholder");
            if (mode == ObjectiveMode.STATEFUL_BOOL) {
                var check = new PapiObjective.Check(placeholder, string(params, "operator", "=="),
                        string(fields, "target", ""));
                ConditionExpr base = compiledFilter.condition();
                compiledFilter = new TriggerFilterCompiler.CompiledFilter(
                        ctx -> ctx.player() != null && base.test(ctx) && check.matches(ctx.player()), null, null);
            } else if (mode != ObjectiveMode.STATEFUL_VALUE) {
                throw new IllegalArgumentException("PAPI objectives require a stateful mode");
            }
        }
        if (id.equals(InteractiveTriggerChannel.SUBMIT_ITEM)) {
            Object rawItem = params.get("item");
            String item = rawItem == null ? "" : rawItem.toString();
            target = decimal(params, "amount", target);
            if (item.isBlank() || target <= 0 || target != Math.rint(target) || target > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Invalid item submission");
            }
            if (params.containsKey("consume")) bool(params, "consume", true);
        }
        if (id.equals(InteractiveTriggerChannel.SUBMIT_EXP)) {
            target = decimal(params, "amount", target);
            if (target <= 0 || target != Math.rint(target) || target > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Invalid experience submission");
            }
        }
        if (id.equals(InteractiveTriggerChannel.SUBMIT_CURRENCY)) {
            target = decimal(params, "amount", target);
            if (!Double.isFinite(target) || target <= 0) {
                throw new IllegalArgumentException("Invalid currency submission");
            }
            if (params.containsKey("consume")) bool(params, "consume", true);
        }
        return new ObjectiveSpec(id, compiledFilter, target, mode, params, policy);
    }

    private ConditionExpr compileCondition(@Nullable Object raw, GroupDefinitions groups) {
        return actions.compileCondition(groups.expandCondition(raw));
    }

    private ReactionPlan compileReactions(@Nullable Object raw, GroupDefinitions groups) {
        if (raw == null) return ReactionPlan.EMPTY;
        List<Object> expanded = groups.expandActions(raw);
        return expanded.isEmpty() ? ReactionPlan.EMPTY : actions.compilePlan(ReactionSpec.parseObject(expanded));
    }

    private static Map<String, Object> yaml(Reader reader) throws IOException, InvalidConfigurationException {
        ConfigDiagnostics diag = new ConfigDiagnostics();
        ConfigNode.MapNode parsed = YamlFormat.create().parse("advancement.yml", reader, diag);
        if (diag.hasErrors()) {
            throw new InvalidConfigurationException("Invalid YAML: " + diag.entries());
        }
        Object raw = parsed.rawValue();
        return raw instanceof Map<?, ?> ? map(raw) : Map.of();
    }

    private static Map<String, Object> map(Object value) {
        if (value == null) return Map.of();
        if (!(value instanceof Map<?, ?> map)) throw new IllegalArgumentException("Expected a YAML mapping");
        var result = new LinkedHashMap<String, Object>();
        map.forEach((key, entry) -> {
            if (!(key instanceof String string)) throw new IllegalArgumentException("Expected a string YAML key");
            result.put(string, entry);
        });
        return result;
    }

    private static List<?> list(Object value) {
        if (value == null) return List.of();
        return value instanceof List<?> list ? list : List.of(value);
    }

    private static List<String> strings(Object value) {
        return list(value).stream().map(item -> {
            if (!(item instanceof String text)) throw new IllegalArgumentException("Expected text, got " + item);
            return text;
        }).toList();
    }

    private static String qualified(String owner, String id) {
        String value = id.indexOf(':') == -1 ? owner + ":" + id : id;
        TriggerBus.validateId(value);
        return value;
    }

    private static String string(Map<String, Object> values, String key, String fallback) {
        Object raw = values.get(key);
        return raw == null ? fallback : raw.toString();
    }

    private static int integer(Map<String, Object> values, String key, int fallback) {
        double value = decimal(values, key, fallback);
        if (value != Math.rint(value) || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Expected integer for " + key);
        }
        return (int) value;
    }

    private static double decimal(Map<String, Object> values, String key, double fallback) {
        Object value = values.get(key);
        if (value == null) return fallback;
        if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())) {
            throw new IllegalArgumentException("Expected finite number for " + key);
        }
        return number.doubleValue();
    }

    private static boolean bool(Map<String, Object> values, String key, boolean fallback) {
        Object value = values.get(key);
        if (value == null) return fallback;
        if (!(value instanceof Boolean bool)) throw new IllegalArgumentException("Expected boolean for " + key);
        return bool;
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, Object value, E fallback) {
        return value == null ? fallback : Enum.valueOf(type, value.toString().replace('-', '_').toUpperCase(Locale.ROOT));
    }

    private static String substitute(String value, Map<String, String> substitutions) {
        for (var entry : substitutions.entrySet()) value = value.replace("{" + entry.getKey() + "}", entry.getValue());
        return value;
    }

    private static String formatTarget(Object raw) {
        if (raw instanceof Number number) {
            double value = number.doubleValue();
            return value == (long) value ? Long.toString((long) value) : Double.toString(value);
        }
        return String.valueOf(raw);
    }

    private static String roman(int number) {
        int[] values = {1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1};
        String[] digits = {"M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I"};
        var out = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            out.append(digits[i].repeat(number / values[i]));
            number %= values[i];
        }
        return out.toString();
    }
}
