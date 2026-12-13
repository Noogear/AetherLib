package com.aether.gui.menu;

import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.text.placeholder.PlaceholderEvalScope;
import com.aether.item.GuiItems;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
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
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;

/**
 * Startup-compiled Aether declarative menu action executed with zero runtime string parsing:
 * <ul>
 *   <li>{@code close} / {@code back} / {@code refresh}</li>
 *   <li>{@code sound: <key>} — pre-parsed {@link Sound}</li>
 *   <li>{@code tell: <text>} / {@code actionbar: <text>} / {@code title: <title>|<subtitle>}</li>
 *   <li>{@code command: <cmd>} / {@code console: <cmd>} — pre-split around {@code {player}}</li>
 *   <li>{@code open: <menu>} — custom {@code open:<id>} handler or direct {@link MenuRegistry#openOrNavigate}</li>
 *   <li>{@code page: next|prev} — delegates to page handler</li>
 *   <li>{@code delay: <ticks>} — schedules subsequent actions on the bound plugin's entity scheduler</li>
 *   <li>{@code call: <id>} — direct {@link BiConsumer} handler binding</li>
 * </ul>
 */
@FunctionalInterface
public interface MenuAction {

    MenuAction NOOP = (click, session, registry) -> {};
    MenuAction CLOSE = (click, session, registry) -> { if (click != null) click.window().close(); };
    ContextKey<Runnable> BACK_HANDLER = ContextKey.of("aether:back-handler", Runnable.class);
    MenuAction BACK = (click, session, registry) -> {
        Runnable back = session.get(BACK_HANDLER);
        if (back != null) back.run();
        else if (click != null) click.window().backOrClose();
    };
    MenuAction REFRESH = (click, session, registry) -> { if (click != null) click.window().notifyUpdate(click.windowSlot()); };

    void execute(@Nullable ItemClick click, MenuSession session, MenuRegistry registry);

    default void executeForPlayer(Player player, MenuSession session, MenuRegistry registry) {
        execute(null, session, registry);
    }

    default ActionResult executeWithResult(@Nullable ItemClick click, @Nullable Player player, MenuSession session, MenuRegistry registry) {
        if (click != null) {
            execute(click, session, registry);
        } else if (player != null) {
            executeForPlayer(player, session, registry);
        }
        return ActionResult.OK;
    }

    static MenuAction compile(String raw) {
        return compile(raw, null);
    }

    static MenuAction compile(String raw, @Nullable MenuRegistry registry) {
        if (raw == null || raw.isBlank()) {
            return NOOP;
        }
        String trimmed = raw.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);

        if ("close".equals(lower)) return CLOSE;
        if ("back".equals(lower)) return BACK;
        if ("refresh".equals(lower)) return REFRESH;
        if ("return".equals(lower) || "break".equals(lower)) {
            return (ResultAwareAction) (click, player, session, reg) -> ActionResult.RETURN;
        }
        if ("clear-state".equals(lower)) return (click, session, reg) -> clearState(click);

        int colon = trimmed.indexOf(':');
        if (colon <= 0) {
            return compileCallAction(trimmed);
        }

        String prefix = trimmed.substring(0, colon).trim().toLowerCase(Locale.ROOT);
        String payload = trimmed.substring(colon + 1).trim();

        return switch (prefix) {
            case "sound" -> compileSoundAction(payload, registry);
            case "tell" -> compileTellAction(payload);
            case "actionbar" -> compileActionBarAction(payload);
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
                BiFunction<String, MenuRegistry, MenuAction> customPrefix =
                        registry != null ? registry.findActionPrefix(prefix) : null;
                if (customPrefix != null) {
                    MenuAction compiled = customPrefix.apply(payload, registry);
                    yield compiled != null ? compiled : NOOP;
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

    private static MenuAction compileOpenAction(String payload) {
        List<String> tokens = splitTokens(payload);
        if (tokens.isEmpty()) return NOOP;
        String targetMenuId = tokens.getFirst().toLowerCase(Locale.ROOT);
        String handlerKey = "open:" + targetMenuId;
        List<String> args = tokens.subList(1, tokens.size());
        return (ResultAwareAction) (click, player, session, reg) -> {
            if (player == null) return ActionResult.SKIPPED;
            if (targetMenuId.startsWith("dialog:") && reg.plugin() != null) {
                var values = new java.util.LinkedHashMap<String, Object>(session.exportVariables(player));
                var expanded = expandArguments(args, player, session, reg);
                for (int index = 0; index < expanded.size(); index++) values.put(Integer.toString(index), expanded.get(index));
                Runnable back = click == null ? session.get(BACK_HANDLER) : () -> {
                    if (player.isOnline()) click.window().open();
                };
                return com.aether.dialog.ScreenOpener.Registry.forPlugin(reg.plugin())
                        .open(reg.plugin(), player, "dialog", targetMenuId.substring(7), values, back)
                        ? ActionResult.OK : ActionResult.SKIPPED;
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
                return ActionResult.OK;
            }
            return reg.openOrNavigateRaw(targetMenuId, click != null ? click.window() : null, player, target)
                    ? ActionResult.OK : ActionResult.SKIPPED;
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

    private static MenuAction compileStateAction(String payload) {
        List<String> tokens = splitTokens(payload);
        if (tokens.isEmpty() || tokens.size() > 2 || tokens.getFirst().isBlank()) return NOOP;
        String name = tokens.getFirst();
        int timeout = -1;
        if (tokens.size() == 2) {
            try {
                timeout = "persist".equalsIgnoreCase(tokens.get(1)) ? 0 : Integer.parseInt(tokens.get(1));
                if (timeout < 0) return NOOP;
            } catch (NumberFormatException ignored) {
                return NOOP;
            }
        }
        int seconds = timeout;
        return (ResultAwareAction) (click, player, session, reg) -> {
            if (click == null || click.window() == null || !click.window().isOpen()) return ActionResult.SKIPPED;
            var window = click.window();
            MenuSession owner = window.data(MenuSession.class);
            if (owner == null || window.frozenAt(click.windowSlot())) return ActionResult.SKIPPED;
            int ttl = seconds < 0 ? reg.promptTheme().defaultSlotStateTimeoutSeconds() : seconds;
            return owner.slotState(window, reg.plugin()).set(click.windowSlot(), name, ttl,
                    window.rememberedAt(click.windowSlot()))
                    ? ActionResult.OK : ActionResult.SKIPPED;
        };
    }

    private static void clearState(@Nullable ItemClick click) {
        SlotStateController controller = SlotStateController.from(click);
        if (controller != null) controller.clear();
    }

    private static MenuAction compilePageAction(String payload) {
        List<String> tokens = splitTokens(payload);
        if (tokens.isEmpty()) return NOOP;
        String dir = tokens.getFirst().toLowerCase(Locale.ROOT);
        String sourceId = tokens.size() > 1 ? tokens.get(1).toLowerCase(Locale.ROOT) : null;
        int delta = switch (dir) {
            case "prev", "previous", "back" -> -1;
            case "next", "forward" -> 1;
            default -> 0;
        };
        if (delta == 0) {
            // 'page: 0' / 'page: 1' / 'page: overview' switches multi-layout page
            return compileTabAction(payload);
        }
        return new ResultAwareAction() {
            @Override
            public ActionResult executeWithResult(@Nullable ItemClick click, @Nullable Player player, MenuSession session, MenuRegistry reg) {
                Page<?> page = session.page(sourceId);
                if (page == null || delta == 0) {
                    return ActionResult.SKIPPED;
                }
                int cur = page.page().get();
                int total = Math.max(1, page.count().get());
                if (delta < 0 && cur <= 0) {
                    return ActionResult.FAIL;
                }
                if (delta > 0 && cur + 1 >= total) {
                    return ActionResult.FAIL;
                }
                clearState(click);
                page.advance(delta);
                if (delta > 0 && cur + 2 < total) {
                    try {
                        page.prefetch(cur + 2);
                    } catch (Throwable ignored) {
                    }
                }
                return ActionResult.OK;
            }
        };
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static MenuAction compileTabAction(String payload) {
        List<String> tokens = splitTokens(payload);
        if (tokens.isEmpty()) return NOOP;
        String tabId = tokens.size() > 1 ? tokens.get(0) : null;
        String targetKey = tokens.size() > 1 ? tokens.get(1) : tokens.get(0);
        return new ResultAwareAction() {
            @Override
            public ActionResult executeWithResult(@Nullable ItemClick click, @Nullable Player player, MenuSession session, MenuRegistry reg) {
                Tab raw = session.tab(tabId);
                if (raw == null) {
                    return ActionResult.SKIPPED;
                }
                Object cur = raw.selected().get();
                clearState(click);
                if (cur instanceof Enum<?> enumVal) {
                    for (Enum<?> c : enumVal.getDeclaringClass().getEnumConstants()) {
                        if (c.name().equalsIgnoreCase(targetKey)) {
                            raw.select(c);
                            return ActionResult.OK;
                        }
                    }
                    return ActionResult.FAIL;
                }
                raw.select(targetKey.trim().toLowerCase(Locale.ROOT));
                return ActionResult.OK;
            }
        };
    }

    private static MenuAction compileDelayAction(String payload) {
        try {
            long ticks = Long.parseLong(payload.trim());
            return ticks > 0L ? new DelayAction(ticks) : NOOP;
        } catch (NumberFormatException ex) {
            return NOOP;
        }
    }

    private static MenuAction compileSoundAction(String payload, @Nullable MenuRegistry registry) {
        if (payload == null || payload.isBlank()) {
            return NOOP;
        }
        String trimmed = payload.trim();
        if (trimmed.regionMatches(true, 0, "preset:", 0, 7)) {
            String presetKey = trimmed.substring(7).trim();
            if (presetKey.isEmpty()) {
                return NOOP;
            }
            return new PlayerAwareAction() {
                @Override
                public void run(Player player, @Nullable ItemClick click, MenuSession session, MenuRegistry reg) {
                    reg.playSoundPreset(player, presetKey);
                }
            };
        }
        Sound compiled = GuiItems.parseSound(trimmed);
        if (compiled == null) {
            return NOOP;
        }
        return new PlayerAwareAction() {
            @Override
            public void run(Player player, @Nullable ItemClick click, MenuSession session, MenuRegistry reg) {
                player.playSound(compiled);
            }
        };
    }

    private static MenuAction compileTextAction(String payload, BiConsumer<Player, Component> sink) {
        if (payload.isEmpty()) return NOOP;
        if (!GuiItems.containsDynamicToken(payload)) {
            Component precompiled = GuiItems.mm(payload);
            return (PlayerAwareAction) (player, click, session, registry) -> sink.accept(player, precompiled);
        }
        return (PlayerAwareAction) (player, click, session, registry) -> {
            String expanded = MenuLocalization.expand(payload, player, registry);
            sink.accept(player, GuiItems.mmWithPlaceholders(player, player, expanded, mergePlayer(player, session.resolveResolvers(player))));
        };
    }

    private static MenuAction compileTellAction(String payload) {
        return compileTextAction(payload, Player::sendMessage);
    }

    private static MenuAction compileActionBarAction(String payload) {
        return compileTextAction(payload, Player::sendActionBar);
    }

    private static MenuAction compileTitleAction(String payload) {
        if (payload.isEmpty()) return NOOP;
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
            return new PlayerAwareAction() {
                @Override
                public void run(Player player, @Nullable ItemClick click, MenuSession session, MenuRegistry registry) {
                    player.showTitle(precompiled);
                }
            };
        }
        return new PlayerAwareAction() {
            @Override
            public void run(Player player, @Nullable ItemClick click, MenuSession session, MenuRegistry registry) {
                PlaceholderEvalScope.run(() -> {
                    TagResolver[] merged = mergePlayer(player, session.resolveResolvers(player));
                    String expTitle = MenuLocalization.expand(rawTitle, player, registry);
                    String expSub = MenuLocalization.expand(rawSub, player, registry);
                    Component titleComp = GuiItems.mmWithPlaceholders(player, player, expTitle, merged);
                    Component subComp = GuiItems.mmWithPlaceholders(player, player, expSub, merged);
                    Title title = finalTimes != null
                            ? Title.title(titleComp, subComp, finalTimes)
                            : Title.title(titleComp, subComp);
                    player.showTitle(title);
                });
            }
        };
    }

    private static long parseTicks(String raw, long fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Math.max(0L, Long.parseLong(raw.trim()));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static MenuAction compilePlayerCommandAction(String payload) {
        if (payload.isEmpty()) return NOOP;
        boolean hasBrace = payload.indexOf('{') >= 0;
        CompiledPlaceholderTemplate papi = CompiledPlaceholderTemplate.compile(payload);
        boolean hasPapi = papi.hasPercentTokens();
        return new PlayerAwareAction() {
            @Override
            public void run(Player player, @Nullable ItemClick click, MenuSession session, MenuRegistry registry) {
                String cmd = hasPapi ? papi.evaluatePlain(GuiItems.externalPlaceholderBackend(), player, player) : payload;
                if (hasBrace) {
                    cmd = expandCommandTokens(cmd, player, session);
                }
                player.performCommand(cmd);
            }
        };
    }

    private static MenuAction compileConsoleCommandAction(String payload) {
        if (payload.isEmpty()) return NOOP;
        boolean hasBrace = payload.indexOf('{') >= 0;
        CompiledPlaceholderTemplate papi = CompiledPlaceholderTemplate.compile(payload);
        boolean hasPapi = papi.hasPercentTokens();
        return new PlayerAwareAction() {
            @Override
            public void run(Player player, @Nullable ItemClick click, MenuSession session, MenuRegistry registry) {
                if (Bukkit.getServer() != null) {
                    String cmd = hasPapi ? papi.evaluatePlain(GuiItems.externalPlaceholderBackend(), player, player) : payload;
                    if (hasBrace) {
                        cmd = expandCommandTokens(cmd, player, session);
                    }
                    String finalCmd = cmd;
                    org.bukkit.plugin.Plugin owner = registry != null ? registry.plugin() : null;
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
            }
        };
    }

    static String expandCommandTokens(String template, Player player, @Nullable MenuSession session) {
        return expandTokens(template, player, session, false, false);
    }

    private static String expandTokens(String template, Player player, @Nullable MenuSession session, boolean emptyMissing, boolean escapeMarkup) {
        if (template.indexOf('{') < 0) {
            return template;
        }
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
                    out.append(escapeMarkup
                            ? net.kyori.adventure.text.minimessage.MiniMessage.miniMessage().escapeTags(resolved)
                            : resolved);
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

    private static MenuAction compileCallAction(String payload) {
        List<String> tokens = splitTokens(payload);
        if (tokens.isEmpty()) return NOOP;
        if (tokens.getFirst().indexOf('{') >= 0) {
            return (ResultAwareAction) (click, player, session, reg) -> {
                if (player == null) return ActionResult.SKIPPED;
                String template = tokens.getFirst();
                List<String> expanded = splitTokens(expandTokens(template, player, session, true, false));
                if (expanded.isEmpty()) return ActionResult.SKIPPED;
                List<String> args = new ArrayList<>(expanded.subList(1, expanded.size()));
                args.addAll(expandArguments(tokens.subList(1, tokens.size()), player, session, reg));
                return reg.invokeActionNormalized(expanded.getFirst().toLowerCase(Locale.ROOT), args, click, player, session);
            };
        }
        String actionId = tokens.getFirst().toLowerCase(Locale.ROOT);
        List<String> args = List.copyOf(tokens.subList(1, tokens.size()));
        boolean dynamic = args.stream().anyMatch(arg -> arg.indexOf('{') >= 0 || MenuLocalization.containsLangToken(arg));
        return (ResultAwareAction) (click, player, session, reg) -> reg.invokeActionNormalized(actionId,
                dynamic && player != null ? expandArguments(args, player, session, reg) : args, click, player, session);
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

    interface ResultAwareAction extends MenuAction {
        @Override
        default void execute(@Nullable ItemClick click, MenuSession session, MenuRegistry registry) {
            executeWithResult(click, click != null ? click.player() : null, session, registry);
        }

        @Override
        default void executeForPlayer(Player player, MenuSession session, MenuRegistry registry) {
            executeWithResult(null, player, session, registry);
        }

        @Override
        ActionResult executeWithResult(@Nullable ItemClick click, @Nullable Player player, MenuSession session, MenuRegistry registry);
    }

    private static TagResolver[] mergePlayer(Player player, TagResolver[] extra) {
        TagResolver playerTag = Placeholder.unparsed("player", player.getName());
        if (extra == null || extra.length == 0) {
            return new TagResolver[]{playerTag};
        }
        TagResolver[] merged = new TagResolver[extra.length + 1];
        merged[0] = playerTag;
        System.arraycopy(extra, 0, merged, 1, extra.length);
        return merged;
    }

    static @Nullable String[] splitPlayerToken(String template) {
        int first = template.indexOf("{player}");
        if (first < 0) return null;
        List<String> parts = new ArrayList<>(3);
        int cursor = 0;
        int idx = first;
        while (idx >= 0) {
            parts.add(template.substring(cursor, idx));
            cursor = idx + 8;
            idx = template.indexOf("{player}", cursor);
        }
        parts.add(template.substring(cursor));
        return parts.toArray(String[]::new);
    }

    static String joinSegments(String[] segments, String playerName) {
        StringBuilder sb = new StringBuilder(64);
        sb.append(segments[0]);
        for (int i = 1; i < segments.length; i++) {
            sb.append(playerName).append(segments[i]);
        }
        return sb.toString();
    }

    interface PlayerAwareAction extends MenuAction {
        void run(Player player, @Nullable ItemClick click, MenuSession session, MenuRegistry registry);

        @Override
        default void execute(@Nullable ItemClick click, MenuSession session, MenuRegistry registry) {
            if (click != null) run(click.player(), click, session, registry);
        }

        @Override
        default void executeForPlayer(Player player, MenuSession session, MenuRegistry registry) {
            run(player, null, session, registry);
        }
    }

    record DelayAction(long ticks) implements MenuAction {
        @Override
        public void execute(@Nullable ItemClick click, MenuSession session, MenuRegistry registry) {
        }
    }
}
