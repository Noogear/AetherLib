package com.aether.advancement.delivery;

import com.aether.action.Action;
import com.aether.action.EvalContext;
import com.aether.action.ReactionSpec;
import com.aether.item.ItemMatcher;
import com.aether.trigger.action.TriggerActionLibrary;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

public record RewardDisplay(String kind, String key, String summary) {
    public RewardDisplay {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(summary, "summary");
    }

    public static RewardDisplay forItem(ItemStack stack) {
        Objects.requireNonNull(stack, "stack");
        String id = ItemMatcher.itemId(stack);
        return new RewardDisplay("item", id, id + " x" + stack.getAmount());
    }

    public static @Nullable RewardDisplay describe(@Nullable Action action, EvalContext context) {
        if (action == null || action == Action.NOOP || action == Action.STOP) return null;
        if (action instanceof DisplayableReward displayable) {
            return displayable.display(context);
        }
        if (action instanceof ItemReward itemReward) {
            try {
                ItemStack stack = itemReward.resolve(context);
                if (stack != null) return forItem(stack);
            } catch (RuntimeException ignored) {
                return new RewardDisplay("item", "item", "item");
            }
        }
        if (action instanceof TriggerActionLibrary.GiveItem giveItem) {
            try {
                ItemStack stack = giveItem.resolve(context);
                return forItem(stack);
            } catch (RuntimeException ignored) {
                String expanded = context.expand(giveItem.payload()).trim();
                return new RewardDisplay("item", expanded, expanded);
            }
        }
        return null;
    }

    public static @Nullable RewardDisplay forRawLine(@Nullable String rawLine, EvalContext context) {
        if (rawLine == null || rawLine.isBlank()) return null;
        String trimmed = rawLine.trim();
        int colon = trimmed.indexOf(':');
        if (colon <= 0) {
            String lower = trimmed.toLowerCase(Locale.ROOT);
            if ("return".equals(lower) || "break".equals(lower) || "close".equals(lower) || "close-inv".equals(lower)) {
                return null;
            }
            String expanded = context.expand(trimmed);
            return new RewardDisplay("command", expanded, expanded);
        }
        String prefix = trimmed.substring(0, colon).trim().toLowerCase(Locale.ROOT);
        String payload = context.expand(trimmed.substring(colon + 1).trim());
        return switch (prefix) {
            case "give_item" -> new RewardDisplay("item", payload, payload);
            case "money" -> new RewardDisplay("currency", payload, payload);
            case "give_exp", "give-exp", "exp" -> new RewardDisplay("exp", payload, "+" + payload + " XP");
            case "give_level" -> new RewardDisplay("level", payload, "+" + payload + " LVL");
            case "console", "command", "player", "cmd" -> new RewardDisplay("command", prefix, payload);
            case "tell", "msg", "message", "sound", "particle", "actionbar", "title", "bossbar", "toast", "delay", "wait" -> null;
            default -> new RewardDisplay(prefix, prefix, payload);
        };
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
