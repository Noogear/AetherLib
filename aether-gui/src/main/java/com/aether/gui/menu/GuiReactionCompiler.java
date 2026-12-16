package com.aether.gui.menu;

import com.aether.action.Action;
import com.aether.action.ActionResult;
import com.aether.action.ConditionExpr;
import com.aether.action.EvalContext;
import com.aether.action.ReactionPlan;
import com.aether.action.ReactionSpec;
import com.aether.action.TargetResolver;
import com.aether.action.UiActionHost;
import com.aether.item.GuiItems;
import com.aether.runtime.TypedKey;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.text.placeholder.PlaceholderEvalScope;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.pane.page.Page;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

final class GuiReactionCompiler {
    private static final ClickType[] CLICKS = ClickType.values();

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
        if (raw == null || raw.isBlank()) {
            return Action.NOOP;
        }
        if (registry == null) {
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
            EnumSet<ClickType> part = switch (token.trim().toLowerCase(Locale.ROOT).replace('_', '-')) {
                case "left" -> EnumSet.of(ClickType.LEFT);
                case "right" -> EnumSet.of(ClickType.RIGHT);
                case "shift-left" -> EnumSet.of(ClickType.SHIFT_LEFT);
                case "shift-right" -> EnumSet.of(ClickType.SHIFT_RIGHT);
                case "middle" -> EnumSet.of(ClickType.MIDDLE);
                case "drop" -> EnumSet.of(ClickType.DROP, ClickType.CONTROL_DROP);
                case "offhand", "swap" -> EnumSet.of(ClickType.SWAP_OFFHAND);
                case "number", "hotbar" -> EnumSet.of(ClickType.NUMBER_KEY);
                case "double" -> EnumSet.of(ClickType.DOUBLE_CLICK);
                default -> EnumSet.noneOf(ClickType.class);
            };
            if (part.isEmpty()) return part;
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

    private static List<String> expandArguments(List<String> args, Player player, MenuSession session, MenuRegistry registry) {
        if (args.isEmpty()) return List.of();
        List<String> expanded = new ArrayList<>(args.size());
        PlaceholderEvalScope.run(() -> {
            for (String arg : args) {
                expanded.add(expandTokens(MenuLocalization.expand(arg, player, registry), player, session, true, false));
            }
        });
        return expanded;
    }

    private static String expandTokens(String template, Player player, @Nullable MenuSession session, boolean emptyMissing, boolean escapeMarkup) {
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

    private static TagResolver[] mergePlayer(Player player, TagResolver[] extra) {
        TagResolver playerTag = Placeholder.unparsed("player", player.getName());
        if (extra == null || extra.length == 0) return new TagResolver[]{playerTag};
        TagResolver[] merged = new TagResolver[extra.length + 1];
        merged[0] = playerTag;
        System.arraycopy(extra, 0, merged, 1, extra.length);
        return merged;
    }

    static final class GuiEvalContext implements EvalContext, UiActionHost {
        @Nullable ItemClick click;
        final @Nullable Player player;
        final MenuSession session;
        final MenuRegistry registry;

        GuiEvalContext(@Nullable ItemClick click, @Nullable Player player, MenuSession session, MenuRegistry registry) {
            this.click = click;
            this.player = player;
            this.session = session;
            this.registry = registry;
        }

        @Override
        public @Nullable Player player() {
            return player;
        }

        @Override
        public @Nullable Plugin plugin() {
            return registry.plugin();
        }

        @Override
        public @Nullable String variable(String key) {
            return session.findNormalizedConditionValue(key.trim().toLowerCase(Locale.ROOT), player);
        }

        @Override
        public boolean hasContextTag(String tag) {
            String active = session.contextTag();
            return active != null && active.equalsIgnoreCase(tag);
        }

        @Override
        public <T> @Nullable T attachment(TypedKey<T> key) {
            return key == UiActionHost.KEY ? key.type().cast(this) : null;
        }

        @Override
        public String expand(@Nullable String input) {
            if (input == null || input.isEmpty()) return "";
            String text = input;
            if (player != null && text.indexOf('%') >= 0) {
                text = CompiledPlaceholderTemplate.compile(text).evaluatePlain(GuiItems.externalPlaceholderBackend(), player, player);
            }
            if (player != null && text.indexOf('{') >= 0) {
                text = expandTokens(text, player, session, false, false);
            }
            return text;
        }

        @Override
        public @Nullable Component renderComponent(String raw) {
            if (player == null || raw == null || raw.isEmpty()) return Component.empty();
            if (!GuiItems.containsDynamicToken(raw)) {
                return GuiItems.mm(raw);
            }
            String expanded = MenuLocalization.expand(raw, player, registry);
            return GuiItems.mmWithPlaceholders(player, player, expanded, mergePlayer(player, session.resolveResolvers(player)));
        }

        @Override
        public boolean playSound(String rawSpec) {
            if (player == null || rawSpec == null || rawSpec.isBlank()) return true;
            String trimmed = rawSpec.trim();
            if (trimmed.regionMatches(true, 0, "preset:", 0, 7)) {
                String presetKey = trimmed.substring(7).trim();
                if (!presetKey.isEmpty()) registry.playSoundPreset(player, presetKey);
                return true;
            }
            Sound compiled = GuiItems.parseSound(trimmed);
            if (compiled != null) {
                player.playSound(compiled);
            }
            return true;
        }

        @Override
        public ActionResult close() {
            if (click != null) click.window().close();
            return ActionResult.CONTINUE;
        }

        @Override
        public ActionResult back() {
            Runnable back = session.get(MenuSession.BACK_HANDLER);
            if (back != null) {
                back.run();
                return ActionResult.CONTINUE;
            }
            if (click != null) {
                ItemClick currentClick = click;
                click = null;
                return new ActionResult.Pending(
                        currentClick.window().backOrClose().thenApply(_ -> ActionResult.CONTINUE)
                );
            }
            return ActionResult.CONTINUE;
        }

        @Override
        public ActionResult refresh() {
            if (click != null) click.window().notifyUpdate(click.windowSlot());
            return ActionResult.CONTINUE;
        }

        @Override
        public ActionResult open(String payload) {
            List<String> tokens = splitTokens(payload);
            if (tokens.isEmpty() || player == null) return ActionResult.SKIPPED;
            String targetMenuId = tokens.getFirst().toLowerCase(Locale.ROOT);
            String handlerKey = "open:" + targetMenuId;
            List<String> args = tokens.subList(1, tokens.size());
            if (targetMenuId.startsWith("dialog:") && registry.plugin() != null) {
                var values = new LinkedHashMap<String, Object>(session.exportVariables(player));
                var expanded = expandArguments(args, player, session, registry);
                for (int index = 0; index < expanded.size(); index++) values.put(Integer.toString(index), expanded.get(index));
                Runnable back = click == null ? session.get(MenuSession.BACK_HANDLER) : () -> {
                    if (player.isOnline()) click.window().open();
                };
                return com.aether.dialog.ScreenOpener.Registry.forPlugin(registry.plugin())
                        .open(registry.plugin(), player, "dialog", targetMenuId.substring(7), values, back)
                        ? ActionResult.CONTINUE : ActionResult.SKIPPED;
            }
            if (registry.findActionEntryNormalized(handlerKey) != null) {
                List<String> expanded = expandArguments(args, player, session, registry);
                return registry.invokeActionNormalized(handlerKey, expanded, click, player, session);
            }
            MenuSession target = PlaceholderEvalScope.call(() -> {
                List<String> expanded = new ArrayList<>(args.size());
                List<String> formatted = new ArrayList<>(args.size());
                for (String arg : args) {
                    String localized = MenuLocalization.expand(arg, player, registry);
                    expanded.add(expandTokens(localized, player, session, true, false));
                    formatted.add(expandTokens(localized, player, session, true, true));
                }
                return session.child().args(expanded, formatted).build();
            });
            if ("confirm".equals(targetMenuId) && registry.openDialogConfirmationRaw(click != null ? click.window() : null, click, player, target)) {
                return ActionResult.CONTINUE;
            }
            return registry.openOrNavigateRaw(targetMenuId, click != null ? click.window() : null, player, target)
                    ? ActionResult.CONTINUE : ActionResult.SKIPPED;
        }

        @Override
        public ActionResult page(String payload) {
            List<String> tokens = splitTokens(payload);
            if (tokens.isEmpty()) return ActionResult.SKIPPED;
            String dir = tokens.getFirst().toLowerCase(Locale.ROOT);
            String sourceId = tokens.size() > 1 ? tokens.get(1).toLowerCase(Locale.ROOT) : null;
            int delta = switch (dir) {
                case "prev", "previous", "back" -> -1;
                case "next", "forward" -> 1;
                default -> 0;
            };
            if (delta == 0) {
                return GuiActionTypes.compileTab(payload).execute(this);
            }
            Page<?> page = session.page(sourceId);
            if (page == null) return ActionResult.SKIPPED;
            int cur = page.page().get();
            int total = Math.max(1, page.count().get());
            if ((delta < 0 && cur <= 0) || (delta > 0 && cur + 1 >= total)) {
                return ActionResult.FAIL;
            }
            clearState(click);
            page.advance(delta);
            if (delta > 0 && cur + 2 < total) {
                try {
                    page.prefetch(cur + 2);
                } catch (Throwable ignored) {}
            }
            return ActionResult.CONTINUE;
        }

        @Override
        public ActionResult call(String payload) {
            List<String> tokens = splitTokens(payload);
            if (tokens.isEmpty()) return ActionResult.SKIPPED;
            if (tokens.getFirst().indexOf('{') >= 0) {
                if (player == null) return ActionResult.SKIPPED;
                List<String> expanded = splitTokens(expandTokens(tokens.getFirst(), player, session, true, false));
                if (expanded.isEmpty()) return ActionResult.SKIPPED;
                List<String> args = new ArrayList<>(expanded.subList(1, expanded.size()));
                args.addAll(expandArguments(tokens.subList(1, tokens.size()), player, session, registry));
                return registry.invokeActionNormalized(expanded.getFirst().toLowerCase(Locale.ROOT), args, click, player, session);
            }
            String actionId = tokens.getFirst().toLowerCase(Locale.ROOT);
            List<String> args = List.copyOf(tokens.subList(1, tokens.size()));
            boolean dynamic = args.stream().anyMatch(arg -> arg.indexOf('{') >= 0 || MenuLocalization.containsLangToken(arg));
            return registry.invokeActionNormalized(actionId,
                    dynamic && player != null ? expandArguments(args, player, session, registry) : args,
                    click, player, session);
        }

        @Override
        public void scheduleReactionContinuation(long ticks, Runnable resume) {
            Plugin plugin = registry.plugin();
            if (player != null && plugin != null && plugin.isEnabled()) {
                ItemClick capturedClick = this.click;
                player.getScheduler().runDelayed(plugin, _ -> {
                    if (capturedClick == null || capturedClick.window().isOpen()) {
                        try {
                            registry.withPlaceholders(() -> {
                                resume.run();
                                return null;
                            });
                        } finally {
                            session.invalidateRenderFrame();
                        }
                    }
                }, null, Math.max(1L, ticks));
            }
        }

        @Override
        public void onDeferredReactionComplete(ActionResult result) {
            session.invalidateRenderFrame();
        }
    }
}
