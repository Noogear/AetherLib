package com.aether.gui.menu;

import com.aether.action.Action;
import com.aether.action.ActionResult;
import com.aether.action.ConditionExpr;
import com.aether.action.EvalContext;
import com.aether.action.ReactionPlan;
import com.aether.action.ReactionSpec;
import com.aether.action.TargetResolver;
import com.aether.text.placeholder.PlaceholderEvalScope;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

final class GuiReactionCompiler {
    private static final ClickType[] CLICKS = ClickType.values();
    private static final Map<String, EnumSet<ClickType>> CLICK_TYPE_ALIASES = Map.ofEntries(
            Map.entry("left", EnumSet.of(ClickType.LEFT)),
            Map.entry("right", EnumSet.of(ClickType.RIGHT)),
            Map.entry("shift-left", EnumSet.of(ClickType.SHIFT_LEFT)),
            Map.entry("shift-right", EnumSet.of(ClickType.SHIFT_RIGHT)),
            Map.entry("middle", EnumSet.of(ClickType.MIDDLE)),
            Map.entry("drop", EnumSet.of(ClickType.DROP, ClickType.CONTROL_DROP)),
            Map.entry("offhand", EnumSet.of(ClickType.SWAP_OFFHAND)),
            Map.entry("swap", EnumSet.of(ClickType.SWAP_OFFHAND)),
            Map.entry("number", EnumSet.of(ClickType.NUMBER_KEY)),
            Map.entry("hotbar", EnumSet.of(ClickType.NUMBER_KEY)),
            Map.entry("double", EnumSet.of(ClickType.DOUBLE_CLICK))
    );

    private GuiReactionCompiler() {}

    static final class ClickTable {
        private final ReactionPlan all;
        private final ReactionPlan[] byClick = new ReactionPlan[CLICKS.length];

        ClickTable(Map<String, List<ReactionSpec>> actions, MenuRegistry registry) {
            List<ReactionSpec> common = new ArrayList<>();
            Map<ClickType, List<ReactionSpec>> specific = new EnumMap<>(ClickType.class);
            actions.forEach((key, reactions) -> {
                if ("all".equalsIgnoreCase(key)) {
                    common.addAll(reactions);
                } else {
                    for (ClickType type : mapClickTypes(key)) {
                        specific.computeIfAbsent(type, _ -> new ArrayList<>()).addAll(reactions);
                    }
                }
            });
            ReactionPlan.Compiler compiler = compilerFor(registry);
            all = ReactionPlan.compile(common, compiler);
            for (ClickType type : CLICKS) {
                List<ReactionSpec> extra = specific.get(type);
                if (extra == null) {
                    byClick[type.ordinal()] = all;
                } else {
                    List<ReactionSpec> merged = new ArrayList<>(common.size() + extra.size());
                    merged.addAll(common);
                    merged.addAll(extra);
                    byClick[type.ordinal()] = ReactionPlan.compile(merged, compiler);
                }
            }
        }

        ReactionPlan actions(@Nullable ClickType click) {
            return click == null ? all : byClick[click.ordinal()];
        }
    }

    static ReactionPlan compile(List<ReactionSpec> specs, MenuRegistry registry) {
        return ReactionPlan.compile(specs, compilerFor(registry));
    }

    static ActionResult execute(
            ReactionPlan plan,
            @Nullable ItemClick click,
            @Nullable Player player,
            MenuSession session,
            MenuRegistry registry
    ) {
        if (plan == null || plan.isEmpty()) {
            return ActionResult.CONTINUE;
        }
        GuiEvalContext ctx = new GuiEvalContext(click, player, session, registry);
        try {
            return registry.withPlaceholders(() -> plan.execute(ctx));
        } finally {
            session.invalidateRenderFrame();
        }
    }

    static ActionResult executeAction(
            Action action,
            @Nullable ItemClick click,
            @Nullable Player player,
            MenuSession session,
            MenuRegistry registry
    ) {
        if (action == null || action == Action.NOOP) {
            return ActionResult.CONTINUE;
        }
        GuiEvalContext ctx = new GuiEvalContext(click, player, session, registry);
        try {
            return registry.withPlaceholders(() -> action.execute(ctx));
        } finally {
            session.invalidateRenderFrame();
        }
    }

    static ReactionPlan.Compiler compilerFor(MenuRegistry registry) {
        return new ReactionPlan.Compiler() {
            @Override
            public Action compileAction(String raw) {
                return GuiReactionCompiler.compileAction(raw, registry);
            }

            @Override
            public ConditionExpr compileCondition(@Nullable Object expression) {
                MenuCondition condition = MenuCondition.compile(expression, registry.actionRegistry());
                if (condition == MenuCondition.ALWAYS_TRUE) return ConditionExpr.ALWAYS_TRUE;
                if (condition == MenuCondition.ALWAYS_FALSE) return ConditionExpr.ALWAYS_FALSE;
                return ctx -> {
                    if (ctx instanceof GuiEvalContext gui) {
                        ItemClick click = gui.click;
                        int slot = click != null ? click.windowSlot() : -1;
                        return condition.test(
                                gui.player,
                                gui.session,
                                slot,
                                condition.usesSlotState() ? SlotStateController.from(click) : null,
                                click != null ? click.clickType() : null
                        );
                    }
                    return condition.test(ctx.player(), MenuSession.EMPTY);
                };
            }

            @Override
            public ActionResult dispatch(String selector, EvalContext source, Consumer<EvalContext> continuation) {
                GuiEvalContext gui = source instanceof GuiEvalContext g ? g : null;
                return TargetResolver.execute(selector, EvalContext.of(registry.plugin(), source.player()), recipient -> {
                    Player viewer = recipient.player();
                    if (viewer == null) return;
                    boolean same = gui != null && viewer == gui.player;
                    MenuSession audienceSession = same ? gui.session : MenuSession.EMPTY;
                    GuiEvalContext targetCtx = new GuiEvalContext(same ? gui.click : null, viewer, audienceSession, registry);
                    try {
                        registry.withPlaceholders(() -> {
                            continuation.accept(targetCtx);
                            return null;
                        });
                    } finally {
                        audienceSession.invalidateRenderFrame();
                    }
                });
            }
        };
    }

    static Action compileAction(String raw, @Nullable MenuRegistry registry) {
        if (raw == null || raw.isBlank() || registry == null) {
            return Action.NOOP;
        }
        String trimmed = raw.trim();
        int colon = trimmed.indexOf(':');
        if (colon > 0) {
            String prefix = trimmed.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            if (registry.actionRegistry().hasAction(prefix)) {
                return registry.actionRegistry().compile(trimmed);
            }
            return registry.actionRegistry().compile("call: " + trimmed);
        }
        if (registry.actionRegistry().hasAction(trimmed)) {
            return registry.actionRegistry().compile(trimmed);
        }
        return registry.actionRegistry().compile("call: " + trimmed);
    }

    static EnumSet<ClickType> mapClickTypes(String key) {
        EnumSet<ClickType> types = EnumSet.noneOf(ClickType.class);
        for (String token : key.split("[,;]", -1)) {
            String norm = token.trim().toLowerCase(Locale.ROOT).replace('_', '-');
            EnumSet<ClickType> part = CLICK_TYPE_ALIASES.get(norm);
            if (part == null || part.isEmpty()) return EnumSet.noneOf(ClickType.class);
            types.addAll(part);
        }
        return types;
    }

    static List<String> splitTokens(String input) {
        if (input == null || input.isBlank()) {
            return List.of();
        }
        List<String> out = new ArrayList<>(4);
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        boolean token = false;
        for (int i = 0, n = input.length(); i < n; i++) {
            char c = input.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    cur.append(c);
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
                token = true;
            } else if (Character.isWhitespace(c)) {
                if (token) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    token = false;
                }
            } else {
                cur.append(c);
                token = true;
            }
        }
        if (token) {
            out.add(cur.toString());
        }
        return out;
    }

    static void clearState(@Nullable ItemClick click) {
        SlotStateController controller = SlotStateController.from(click);
        if (controller != null) controller.clear();
    }

    static List<String> expandArguments(List<String> args, Player player, MenuSession session, MenuRegistry registry) {
        if (args.isEmpty()) return List.of();
        List<String> expanded = new ArrayList<>(args.size());
        PlaceholderEvalScope.run(() -> {
            for (String arg : args) {
                expanded.add(expandTokens(MenuLocalization.expand(arg, player, registry), player, session, true, false));
            }
        });
        return expanded;
    }

    static String expandTokens(String template, Player player, @Nullable MenuSession session, boolean emptyMissing, boolean escapeMarkup) {
        if (template.indexOf('{') < 0) return template;
        StringBuilder out = new StringBuilder(template.length() + 16);
        int cursor = 0;
        int len = template.length();
        while (cursor < len) {
            int open = template.indexOf('{', cursor);
            if (open < 0) {
                out.append(template, cursor, len);
                break;
            }
            int close = template.indexOf('}', open + 1);
            if (close < 0) {
                out.append(template, cursor, len);
                break;
            }
            out.append(template, cursor, open);
            String key = template.substring(open + 1, close).trim();
            if (!emptyMissing && "player".equalsIgnoreCase(key)) {
                out.append(player.getName());
            } else if (!emptyMissing && "uuid".equalsIgnoreCase(key)) {
                out.append(player.getUniqueId());
            } else if (session != null) {
                String resolved = session.resolveConditionValue(key, player);
                if (!resolved.isEmpty() || emptyMissing) {
                    out.append(escapeMarkup ? MiniMessage.miniMessage().escapeTags(resolved) : resolved);
                } else {
                    out.append(template, open, close + 1);
                }
            } else {
                out.append(template, open, close + 1);
            }
            cursor = close + 1;
        }
        return out.toString();
    }

    static TagResolver[] mergePlayer(Player player, TagResolver[] extra) {
        TagResolver playerTag = Placeholder.unparsed("player", player.getName());
        if (extra == null || extra.length == 0) return new TagResolver[]{playerTag};
        TagResolver[] merged = new TagResolver[extra.length + 1];
        merged[0] = playerTag;
        System.arraycopy(extra, 0, merged, 1, extra.length);
        return merged;
    }
}
