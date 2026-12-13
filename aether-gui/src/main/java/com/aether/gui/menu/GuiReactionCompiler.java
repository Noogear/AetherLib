package com.aether.gui.menu;

import com.aether.action.Action;
import com.aether.action.ActionResult;
import com.aether.action.ConditionExpr;
import com.aether.action.EvalContext;
import com.aether.action.ReactionPlan;
import com.aether.action.ReactionSpec;
import com.aether.action.TargetResolver;
import com.aether.item.GuiItems;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.text.placeholder.PlaceholderEvalScope;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.title.Title;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.pane.page.Page;
import net.momirealms.sparrow.ui.pane.page.Tab;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;

/**
 * Compiles declarative GUI reaction lists and click tables directly onto {@code aether-action}'s
 * unified {@link ReactionPlan} and {@link ActionResult} engine (zero duplicate action runtime).
 */
final class GuiReactionCompiler {

    private static final ClickType[] CLICKS = ClickType.values();

    private GuiReactionCompiler() {
    }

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
                MenuCondition condition = MenuCondition.compile(expression, registry.conditionEvaluators());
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
        String trimmed = raw.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);

        if ("close".equals(lower)) {
            return ctx -> {
                if (ctx instanceof GuiEvalContext gui && gui.click != null) gui.click.window().close();
                return ActionResult.CONTINUE;
            };
        }
        if ("back".equals(lower)) {
            return ctx -> {
                if (!(ctx instanceof GuiEvalContext gui)) return ActionResult.CONTINUE;
                Runnable back = gui.session.get(MenuSession.BACK_HANDLER);
                if (back != null) {
                    back.run();
                    return ActionResult.CONTINUE;
                }
                if (gui.click != null) {
                    ItemClick currentClick = gui.click;
                    gui.click = null;
                    return new ActionResult.Pending(
                            currentClick.window().backOrClose().thenApply(_ -> ActionResult.CONTINUE)
                    );
                }
                return ActionResult.CONTINUE;
            };
        }
        if ("refresh".equals(lower)) {
            return ctx -> {
                if (ctx instanceof GuiEvalContext gui && gui.click != null) {
                    gui.click.window().notifyUpdate(gui.click.windowSlot());
                }
                return ActionResult.CONTINUE;
            };
        }
        if ("return".equals(lower) || "break".equals(lower)) {
            return _ -> ActionResult.STOP;
        }
        if ("clear-state".equals(lower)) {
            return ctx -> {
                if (ctx instanceof GuiEvalContext gui) clearState(gui.click);
                return ActionResult.CONTINUE;
            };
        }

        int colon = trimmed.indexOf(':');
        if (colon <= 0) {
            return compileCallAction(trimmed);
        }

        String prefix = trimmed.substring(0, colon).trim().toLowerCase(Locale.ROOT);
        String payload = trimmed.substring(colon + 1).trim();

        return switch (prefix) {
            case "sound" -> compileSoundAction(payload);
            case "tell" -> compileTextAction(payload, Player::sendMessage);
            case "actionbar" -> compileTextAction(payload, Player::sendActionBar);
            case "title" -> compileTitleAction(payload);
            case "open" -> compileOpenAction(payload);
            case "state" -> compileStateAction(payload);
            case "page" -> compilePageAction(payload);
            case "tab", "layout", "shape" -> compileTabAction(payload);
            case "delay" -> compileDelayAction(payload);
            case "command" -> compilePlayerCommandAction(payload);
            case "console" -> compileConsoleCommandAction(payload);
            case "call" -> compileCallAction(payload);
            default -> {
                BiFunction<String, MenuRegistry, Action> customPrefix =
                        registry != null ? registry.findActionPrefix(prefix) : null;
                if (customPrefix != null) {
                    Action compiled = customPrefix.apply(payload, registry);
                    yield compiled != null ? compiled : Action.NOOP;
                }
                yield compileCallAction(trimmed);
            }
        };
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

    private static Action compileOpenAction(String payload) {
        List<String> tokens = splitTokens(payload);
        if (tokens.isEmpty()) return Action.NOOP;
        String targetMenuId = tokens.getFirst().toLowerCase(Locale.ROOT);
        String handlerKey = "open:" + targetMenuId;
        List<String> args = tokens.subList(1, tokens.size());
        return ctx -> {
            if (!(ctx instanceof GuiEvalContext gui) || gui.player == null) return ActionResult.SKIPPED;
            Player player = gui.player;
            MenuSession session = gui.session;
            MenuRegistry reg = gui.registry;
            ItemClick click = gui.click;
            if (targetMenuId.startsWith("dialog:") && reg.plugin() != null) {
                var values = new LinkedHashMap<String, Object>(session.exportVariables(player));
                var expanded = expandArguments(args, player, session, reg);
                for (int index = 0; index < expanded.size(); index++) values.put(Integer.toString(index), expanded.get(index));
                Runnable back = click == null ? session.get(MenuSession.BACK_HANDLER) : () -> {
                    if (player.isOnline()) click.window().open();
                };
                return com.aether.dialog.ScreenOpener.Registry.forPlugin(reg.plugin())
                        .open(reg.plugin(), player, "dialog", targetMenuId.substring(7), values, back)
                        ? ActionResult.CONTINUE : ActionResult.SKIPPED;
            }
            if (reg.findActionEntryNormalized(handlerKey) != null) {
                List<String> expanded = expandArguments(args, player, session, reg);
                return reg.invokeActionNormalized(handlerKey, expanded, click, player, session);
            }
            MenuSession target = PlaceholderEvalScope.call(() -> {
                List<String> expanded = new ArrayList<>(args.size());
                List<String> formatted = new ArrayList<>(args.size());
                for (String arg : args) {
                    String localized = MenuLocalization.expand(arg, player, reg);
                    expanded.add(expandTokens(localized, player, session, true, false));
                    formatted.add(expandTokens(localized, player, session, true, true));
                }
                return session.child().args(expanded, formatted).build();
            });
            if (targetMenuId.equals("confirm") && reg.openDialogConfirmationRaw(click != null ? click.window() : null, click, player, target)) {
                return ActionResult.CONTINUE;
            }
            return reg.openOrNavigateRaw(targetMenuId, click != null ? click.window() : null, player, target)
                    ? ActionResult.CONTINUE : ActionResult.SKIPPED;
        };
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

    private static Action compileStateAction(String payload) {
        List<String> tokens = splitTokens(payload);
        if (tokens.isEmpty() || tokens.size() > 2 || tokens.getFirst().isBlank()) return Action.NOOP;
        String name = tokens.getFirst();
        int timeout = -1;
        if (tokens.size() == 2) {
            try {
                timeout = "persist".equalsIgnoreCase(tokens.get(1)) ? 0 : Integer.parseInt(tokens.get(1));
                if (timeout < 0) return Action.NOOP;
            } catch (NumberFormatException ignored) {
                return Action.NOOP;
            }
        }
        int seconds = timeout;
        return ctx -> {
            if (!(ctx instanceof GuiEvalContext gui) || gui.click == null
                    || gui.click.window() == null || !gui.click.window().isOpen()) {
                return ActionResult.SKIPPED;
            }
            var window = gui.click.window();
            MenuSession owner = window.data(MenuSession.class);
            if (owner == null || window.frozenAt(gui.click.windowSlot())) return ActionResult.SKIPPED;
            int ttl = seconds < 0 ? gui.registry.promptTheme().defaultSlotStateTimeoutSeconds() : seconds;
            return owner.slotState(window, gui.registry.plugin()).set(gui.click.windowSlot(), name, ttl,
                    window.rememberedAt(gui.click.windowSlot()))
                    ? ActionResult.CONTINUE : ActionResult.SKIPPED;
        };
    }

    private static void clearState(@Nullable ItemClick click) {
        SlotStateController controller = SlotStateController.from(click);
        if (controller != null) controller.clear();
    }

    private static Action compilePageAction(String payload) {
        List<String> tokens = splitTokens(payload);
        if (tokens.isEmpty()) return Action.NOOP;
        String dir = tokens.getFirst().toLowerCase(Locale.ROOT);
        String sourceId = tokens.size() > 1 ? tokens.get(1).toLowerCase(Locale.ROOT) : null;
        int delta = switch (dir) {
            case "prev", "previous", "back" -> -1;
            case "next", "forward" -> 1;
            default -> 0;
        };
        if (delta == 0) {
            return compileTabAction(payload);
        }
        return ctx -> {
            if (!(ctx instanceof GuiEvalContext gui)) return ActionResult.SKIPPED;
            Page<?> page = gui.session.page(sourceId);
            if (page == null) return ActionResult.SKIPPED;
            int cur = page.page().get();
            int total = Math.max(1, page.count().get());
            if ((delta < 0 && cur <= 0) || (delta > 0 && cur + 1 >= total)) {
                return ActionResult.FAIL;
            }
            clearState(gui.click);
            page.advance(delta);
            if (delta > 0 && cur + 2 < total) {
                try {
                    page.prefetch(cur + 2);
                } catch (Throwable ignored) {
                }
            }
            return ActionResult.CONTINUE;
        };
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Action compileTabAction(String payload) {
        List<String> tokens = splitTokens(payload);
        if (tokens.isEmpty()) return Action.NOOP;
        String tabId = tokens.size() > 1 ? tokens.get(0) : null;
        String targetKey = tokens.size() > 1 ? tokens.get(1) : tokens.get(0);
        return ctx -> {
            if (!(ctx instanceof GuiEvalContext gui)) return ActionResult.SKIPPED;
            Tab raw = gui.session.tab(tabId);
            if (raw == null) return ActionResult.SKIPPED;
            Object cur = raw.selected().get();
            clearState(gui.click);
            if (cur instanceof Enum<?> enumVal) {
                for (Enum<?> c : enumVal.getDeclaringClass().getEnumConstants()) {
                    if (c.name().equalsIgnoreCase(targetKey)) {
                        raw.select(c);
                        return ActionResult.CONTINUE;
                    }
                }
                return ActionResult.FAIL;
            }
            raw.select(targetKey.trim().toLowerCase(Locale.ROOT));
            return ActionResult.CONTINUE;
        };
    }

    private static Action compileDelayAction(String payload) {
        try {
            long ticks = Long.parseLong(payload.trim());
            return ticks > 0L ? _ -> ActionResult.delay(ticks) : Action.NOOP;
        } catch (NumberFormatException ex) {
            return Action.NOOP;
        }
    }

    private static Action compileSoundAction(String payload) {
        if (payload == null || payload.isBlank()) return Action.NOOP;
        String trimmed = payload.trim();
        if (trimmed.regionMatches(true, 0, "preset:", 0, 7)) {
            String presetKey = trimmed.substring(7).trim();
            if (presetKey.isEmpty()) return Action.NOOP;
            return ctx -> {
                if (ctx instanceof GuiEvalContext gui && gui.player != null) {
                    gui.registry.playSoundPreset(gui.player, presetKey);
                }
                return ActionResult.CONTINUE;
            };
        }
        Sound compiled = GuiItems.parseSound(trimmed);
        if (compiled == null) return Action.NOOP;
        return ctx -> {
            if (ctx.player() != null) ctx.player().playSound(compiled);
            return ActionResult.CONTINUE;
        };
    }

    private static Action compileTextAction(String payload, BiConsumer<Player, Component> sink) {
        if (payload.isEmpty()) return Action.NOOP;
        if (!GuiItems.containsDynamicToken(payload)) {
            Component precompiled = GuiItems.mm(payload);
            return ctx -> {
                if (ctx.player() != null) sink.accept(ctx.player(), precompiled);
                return ActionResult.CONTINUE;
            };
        }
        return ctx -> {
            if (ctx instanceof GuiEvalContext gui && gui.player != null) {
                String expanded = MenuLocalization.expand(payload, gui.player, gui.registry);
                sink.accept(gui.player, GuiItems.mmWithPlaceholders(
                        gui.player, gui.player, expanded, mergePlayer(gui.player, gui.session.resolveResolvers(gui.player))));
            }
            return ActionResult.CONTINUE;
        };
    }

    private static Action compileTitleAction(String payload) {
        if (payload.isEmpty()) return Action.NOOP;
        String[] parts = payload.split("\\|", -1);
        String rawTitle = parts[0].trim();
        String rawSub = parts.length > 1 ? parts[1].trim() : "";
        Title.Times times = null;
        if (parts.length > 2) {
            long fadeInTicks = parseTicks(parts[2], 10L);
            long stayTicks = parts.length > 3 ? parseTicks(parts[3], 70L) : 70L;
            long fadeOutTicks = parts.length > 4 ? parseTicks(parts[4], 20L) : 20L;
            times = Title.Times.times(
                    Duration.ofMillis(fadeInTicks * 50L),
                    Duration.ofMillis(stayTicks * 50L),
                    Duration.ofMillis(fadeOutTicks * 50L)
            );
        }
        Title.Times finalTimes = times;
        if (!GuiItems.containsDynamicToken(rawTitle) && !GuiItems.containsDynamicToken(rawSub)) {
            Title precompiled = finalTimes != null
                    ? Title.title(GuiItems.mm(rawTitle), GuiItems.mm(rawSub), finalTimes)
                    : Title.title(GuiItems.mm(rawTitle), GuiItems.mm(rawSub));
            return ctx -> {
                if (ctx.player() != null) ctx.player().showTitle(precompiled);
                return ActionResult.CONTINUE;
            };
        }
        return ctx -> {
            if (ctx instanceof GuiEvalContext gui && gui.player != null) {
                PlaceholderEvalScope.run(() -> {
                    TagResolver[] merged = mergePlayer(gui.player, gui.session.resolveResolvers(gui.player));
                    String expTitle = MenuLocalization.expand(rawTitle, gui.player, gui.registry);
                    String expSub = MenuLocalization.expand(rawSub, gui.player, gui.registry);
                    Component titleComp = GuiItems.mmWithPlaceholders(gui.player, gui.player, expTitle, merged);
                    Component subComp = GuiItems.mmWithPlaceholders(gui.player, gui.player, expSub, merged);
                    Title title = finalTimes != null
                            ? Title.title(titleComp, subComp, finalTimes)
                            : Title.title(titleComp, subComp);
                    gui.player.showTitle(title);
                });
            }
            return ActionResult.CONTINUE;
        };
    }

    private static long parseTicks(String raw, long fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            return Math.max(0L, Long.parseLong(raw.trim()));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static Action compilePlayerCommandAction(String payload) {
        if (payload.isEmpty()) return Action.NOOP;
        boolean hasBrace = payload.indexOf('{') >= 0;
        CompiledPlaceholderTemplate papi = CompiledPlaceholderTemplate.compile(payload);
        boolean hasPapi = papi.hasPercentTokens();
        return ctx -> {
            if (ctx instanceof GuiEvalContext gui && gui.player != null) {
                String cmd = hasPapi ? papi.evaluatePlain(GuiItems.externalPlaceholderBackend(), gui.player, gui.player) : payload;
                if (hasBrace) cmd = expandTokens(cmd, gui.player, gui.session, false, false);
                gui.player.performCommand(cmd);
            }
            return ActionResult.CONTINUE;
        };
    }

    private static Action compileConsoleCommandAction(String payload) {
        if (payload.isEmpty()) return Action.NOOP;
        boolean hasBrace = payload.indexOf('{') >= 0;
        CompiledPlaceholderTemplate papi = CompiledPlaceholderTemplate.compile(payload);
        boolean hasPapi = papi.hasPercentTokens();
        return ctx -> {
            if (ctx instanceof GuiEvalContext gui && gui.player != null && Bukkit.getServer() != null) {
                String cmd = hasPapi ? papi.evaluatePlain(GuiItems.externalPlaceholderBackend(), gui.player, gui.player) : payload;
                if (hasBrace) cmd = expandTokens(cmd, gui.player, gui.session, false, false);
                String finalCmd = cmd;
                Plugin owner = gui.registry.plugin();
                if (owner == null || !owner.isEnabled()) {
                    owner = Bukkit.getPluginManager().getPlugin("AetherLib");
                }
                if (owner != null && owner.isEnabled()) {
                    Bukkit.getGlobalRegionScheduler().execute(owner, () ->
                            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), finalCmd));
                } else if (Bukkit.isGlobalTickThread()) {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), finalCmd);
                }
            }
            return ActionResult.CONTINUE;
        };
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

    private static Action compileCallAction(String payload) {
        List<String> tokens = splitTokens(payload);
        if (tokens.isEmpty()) return Action.NOOP;
        if (tokens.getFirst().indexOf('{') >= 0) {
            return ctx -> {
                if (!(ctx instanceof GuiEvalContext gui) || gui.player == null) return ActionResult.SKIPPED;
                List<String> expanded = splitTokens(expandTokens(tokens.getFirst(), gui.player, gui.session, true, false));
                if (expanded.isEmpty()) return ActionResult.SKIPPED;
                List<String> args = new ArrayList<>(expanded.subList(1, expanded.size()));
                args.addAll(expandArguments(tokens.subList(1, tokens.size()), gui.player, gui.session, gui.registry));
                return gui.registry.invokeActionNormalized(expanded.getFirst().toLowerCase(Locale.ROOT), args, gui.click, gui.player, gui.session);
            };
        }
        String actionId = tokens.getFirst().toLowerCase(Locale.ROOT);
        List<String> args = List.copyOf(tokens.subList(1, tokens.size()));
        boolean dynamic = args.stream().anyMatch(arg -> arg.indexOf('{') >= 0 || MenuLocalization.containsLangToken(arg));
        return ctx -> {
            if (!(ctx instanceof GuiEvalContext gui)) return ActionResult.SKIPPED;
            return gui.registry.invokeActionNormalized(actionId,
                    dynamic && gui.player != null ? expandArguments(args, gui.player, gui.session, gui.registry) : args,
                    gui.click, gui.player, gui.session);
        };
    }

    private static TagResolver[] mergePlayer(Player player, TagResolver[] extra) {
        TagResolver playerTag = Placeholder.unparsed("player", player.getName());
        if (extra == null || extra.length == 0) return new TagResolver[]{playerTag};
        TagResolver[] merged = new TagResolver[extra.length + 1];
        merged[0] = playerTag;
        System.arraycopy(extra, 0, merged, 1, extra.length);
        return merged;
    }

    static final class GuiEvalContext implements EvalContext {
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
