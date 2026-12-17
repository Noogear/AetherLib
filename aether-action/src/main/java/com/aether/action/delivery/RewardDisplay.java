package com.aether.action.delivery;

import com.aether.action.Action;
import com.aether.action.EvalContext;
import com.aether.action.ReactionSpec;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;

public record RewardDisplay(String kind, String key, String summary) {

    private static final Set<String> SILENT_PREFIXES = Set.of(
            "tell", "broadcast", "sound", "particle", "actionbar", "title", "bossbar", "delay"
    );

    private static final Map<String, BiFunction<String, String, RewardDisplay>> FORMATTERS = Map.of(
            "give_item", (_, payload) -> new RewardDisplay("item", payload, payload),
            "money", (_, payload) -> new RewardDisplay("currency", payload, payload),
            "give_exp", (_, payload) -> new RewardDisplay("exp", payload, "+" + payload + " XP"),
            "give_level", (_, payload) -> new RewardDisplay("level", payload, "+" + payload + " LVL"),
            "console", (prefix, payload) -> new RewardDisplay("command", prefix, payload),
            "command", (prefix, payload) -> new RewardDisplay("command", prefix, payload)
    );

    public RewardDisplay {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(summary, "summary");
    }

    public static RewardDisplay forItem(ItemStack stack) {
        Objects.requireNonNull(stack, "stack");
        String id = stack.getType().key().asString();
        return new RewardDisplay("item", id, id + " x" + stack.getAmount());
    }

    public static @Nullable RewardDisplay describe(@Nullable Action action, EvalContext context) {
        if (action == null || action == Action.NOOP || action == Action.STOP) return null;
        if (action instanceof DisplayableReward displayable) {
            try {
                RewardDisplay display = displayable.display(context);
                if (display != null) return display;
            } catch (RuntimeException ignored) {
                return new RewardDisplay("reward", "reward", "reward");
            }
        }
        if (action instanceof ItemReward itemReward) {
            try {
                ItemStack stack = itemReward.resolve(context);
                if (stack != null) return forItem(stack);
            } catch (RuntimeException ignored) {
                return new RewardDisplay("item", "item", "item");
            }
        }
        return null;
    }

    public static @Nullable RewardDisplay forRawLine(@Nullable String rawLine, EvalContext context) {
        if (rawLine == null || rawLine.isBlank()) return null;
        String trimmed = rawLine.trim();
        int colon = trimmed.indexOf(':');
        if (colon <= 0) return null;
        String prefix = trimmed.substring(0, colon).trim().toLowerCase(Locale.ROOT);
        if (SILENT_PREFIXES.contains(prefix)) return null;
        String payload = context.expand(trimmed.substring(colon + 1).trim());
        var formatter = FORMATTERS.get(prefix);
        return formatter != null ? formatter.apply(prefix, payload) : new RewardDisplay(prefix, prefix, payload);
    }

    public static List<RewardDisplay> collect(Iterable<? extends Action> actions, EvalContext context) {
        var out = new ArrayList<RewardDisplay>();
        for (Action action : actions) {
            RewardDisplay display = describe(action, context);
            if (display != null) out.add(display);
        }
        return List.copyOf(out);
    }

    public static List<RewardDisplay> fromSpecs(@Nullable List<ReactionSpec> specs, EvalContext context) {
        if (specs == null || specs.isEmpty()) return List.of();
        var out = new ArrayList<RewardDisplay>();
        collectSpecs(specs, context, out);
        return List.copyOf(out);
    }

    private static void collectSpecs(List<ReactionSpec> specs, EvalContext context, List<RewardDisplay> out) {
        for (ReactionSpec spec : specs) {
            if (spec == null) continue;
            switch (spec) {
                case ReactionSpec.ActionLine line -> {
                    RewardDisplay display = forRawLine(line.raw(), context);
                    if (display != null) out.add(display);
                }
                case ReactionSpec.Targeted targeted -> collectSpecs(targeted.actions(), context, out);
                case ReactionSpec.Conditional conditional -> collectSpecs(conditional.actions(), context, out);
                case ReactionSpec.WeightedRandom random -> out.add(new RewardDisplay("random", "weighted-random",
                        random.picks() + " random reward(s)"));
            }
        }
    }
}
