package com.aether.gui.menu;

import com.aether.config.paper.MessageBundle;
import com.aether.gui.item.GuiItemSpec;
import com.aether.gui.item.GuiItems;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.ItemBuilder;
import net.momirealms.sparrow.ui.item.guard.ItemGuards;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.pane.Structure;
import net.momirealms.sparrow.ui.pane.page.Page;
import org.bukkit.inventory.ItemStack;
import com.aether.config.paper.MessageBundle;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.window.NormalWindow;
import net.momirealms.sparrow.ui.window.Window;
import net.momirealms.sparrow.ui.window.WindowSession;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import com.aether.gui.item.GuiItems;
import org.bukkit.Material;
import java.util.Map;
import java.util.Set;
import java.util.Locale;
import java.util.function.BiConsumer;

/**
 * Startup-compiled Aether declarative menu action executed with zero runtime string parsing:
 * <ul>
 *   <li>{@code close} / {@code back} / {@code refresh}</li>
 *   <li>{@code sound: <key>} — pre-parsed {@link Sound}</li>
 *   <li>{@code tell: <text>} / {@code actionbar: <text>} / {@code title: <title>|<subtitle>}</li>
 *   <li>{@code command: <cmd>} / {@code console: <cmd>} — pre-split around {@code {player}}</li>
 *   <li>{@code open: <menu>} — generation-cached {@link CompiledMenu} reference</li>
 *   <li>{@code page: next|prev} — delegates to page handler</li>
 *   <li>{@code delay: <ticks>} — marker pausing subsequent actions in a chain</li>
 *   <li>{@code call: <id>} — direct {@link BiConsumer} handler binding</li>
 * </ul>
 */
@FunctionalInterface
public interface MenuAction {

    MenuAction NOOP = (click, session, registry) -> {};
    MenuAction CLOSE = (click, session, registry) -> { if (click != null) click.window().close(); };
    MenuAction BACK = (click, session, registry) -> { if (click != null) click.window().backOrClose(); };
    MenuAction REFRESH = (click, session, registry) -> { if (click != null) click.window().notifyUpdate(click.windowSlot()); };

    void execute(@Nullable ItemClick click, MenuSession session, MenuRegistry registry);

    default void executeForPlayer(Player player, MenuSession session, MenuRegistry registry) {
        execute(null, session, registry);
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

        int colon = trimmed.indexOf(':');
        if (colon <= 0) {
            return compileHandlerAction(lower, registry);
        }

        String prefix = trimmed.substring(0, colon).trim().toLowerCase(Locale.ROOT);
        String payload = trimmed.substring(colon + 1).trim();

        return switch (prefix) {
            case "sound" -> compileSoundAction(payload);
            case "tell" -> compileTellAction(payload);
            case "actionbar" -> compileActionBarAction(payload);
            case "title" -> compileTitleAction(payload);
            case "open" -> compileHandlerAction("open:" + payload.toLowerCase(Locale.ROOT), registry);
            case "page" -> compileHandlerAction("page:" + payload.toLowerCase(Locale.ROOT), registry);
            case "delay" -> compileDelayAction(payload);
            case "command" -> compilePlayerCommandAction(payload);
            case "console" -> compileConsoleCommandAction(payload);
            case "call" -> compileHandlerAction(payload.toLowerCase(Locale.ROOT), registry);
            default -> compileHandlerAction(lower, registry);
        };
    }


    public static Pane.Builder<NormalPane, ?> createPaneBuilder(
            MenuSpec menu,
            GuiSharedCache sharedCache,
            Material defaultFiller,
            List<String> fallbackRows
    ) {
        Structure struct = sharedCache.structure(menu.sanitizedLayout(fallbackRows));
        Pane.Builder<NormalPane, ?> pane = Pane.builder(struct);
        MenuIconSpec hashIcon = menu.icon('#');
        if (struct.contains("#") && (hashIcon == null || !hashIcon.hasActions())) {
            pane.addIngredient('#', resolveFillerItem(menu, defaultFiller));
        }
        return pane;
    }

    public static Item resolveFillerItem(MenuSpec menu, Material defaultFiller) {
        GuiItemSpec fillerSpec = menu.iconDisplay('#');
        if (fillerSpec == null) {
            return Item.simple(GuiItems.filler(defaultFiller));
        }
        if (MenuIconSpec.isDisplayStatic(fillerSpec)) {
            return Item.simple(GuiItems.fromSpec(fillerSpec, defaultFiller, Component.text(" "), List.of(), false, null));
        }
        return Item.builder()
                .setItemProvider(ctx -> GuiItems.fromSpec(fillerSpec, defaultFiller, Component.text(" "), List.of(), false, ctx.player()))
                .build();
    }

    public static void bindStandardNavigation(
            Pane.Builder<NormalPane, ?> pane,
            MenuSpec menu,
            Player viewer,
            @Nullable Page<?> page,
            MenuRegistry registry,
            MenuSession session,
            Set<Character> skipSymbols,
            long defaultThrottleMs,
            TagResolver... titleResolvers
    ) {
        long throttleMs = menu.clickThrottleMs(defaultThrottleMs);
        for (Map.Entry<Character, MenuIconSpec> entry : menu.icons().entrySet()) {
            char sym = entry.getKey();
            if (skipSymbols.contains(sym)) continue;
            MenuIconSpec rawIcon = entry.getValue();
            if (rawIcon.display() == null || rawIcon.actions().isEmpty()) {
                continue;
            }
            if (page != null && (sym == '<' || sym == '>')) {
                pane.addIngredient(sym, Item.builder()
                        .dependsOn(page.page(), page.count())
                        .addClickGuard(ItemGuards.throttle(throttleMs))
                        .setItemProvider(ctx -> GuiItems.fromSpec(
                                rawIcon.display(),
                                Material.ARROW,
                                null,
                                List.of(),
                                false,
                                viewer,
                                MessageBundle.unparsed("page", String.valueOf(page.page().get() + 1)),
                                MessageBundle.unparsed("total_pages", String.valueOf(Math.max(1, page.count().get())))
                        ))
                        .addClickHandler(click -> executeIconActions(rawIcon, click, session, registry)));
                continue;
            }
            ItemStack icon = GuiItems.fromSpec(rawIcon.display(), Material.STONE, null, List.of(), false, viewer, titleResolvers);
            pane.addIngredient(sym, Item.builder()
                    .setItemProviderConstant(icon)
                    .addClickGuard(ItemGuards.throttle(throttleMs))
                    .addClickHandler(click -> executeIconActions(rawIcon, click, session, registry)));
        }
    }

    public static void openOrNavigate(
            @Nullable Window parentWindow,
            Player viewer,
            Component title,
            Pane pane,
            @Nullable MenuSpec menuSpec,
            MenuSession session,
            MenuRegistry registry,
            @Nullable Consumer<NormalWindow.Builder> customizer
    ) {
        NormalWindow.Builder builder = NormalWindow.builder()
                .setTitle(title)
                .setUpperPane(pane)
                .setSessionKind(WindowSession.Kind.TREE);
        applyWindowEvents(builder, menuSpec, viewer, session, registry);
        if (customizer != null) {
            customizer.accept(builder);
        }
        if (parentWindow != null) {
            parentWindow.navigate(builder);
        } else {
            builder.open(viewer);
        }
    }

    static void applyWindowEvents(
            Window.Builder<?, ?> builder,
            @Nullable MenuSpec spec,
            Player player,
            @Nullable MenuSession session,
            @Nullable MenuRegistry registry
    ) {
        if (builder == null || spec == null) {
            return;
        }
        MenuRegistry reg = registry != null ? registry : new MenuRegistry();
        MenuSession ses = session != null ? session : MenuSession.EMPTY;
        if (!spec.openActions().isEmpty()) {
            List<MenuAction> open = spec.openActions().stream().map(line -> compile(line, reg)).toList();
            builder.addOpenHandler(w -> executeChain(open, null, player, ses, reg));
        }
        if (!spec.closeActions().isEmpty()) {
            List<MenuAction> close = spec.closeActions().stream().map(line -> compile(line, reg)).toList();
            builder.addCloseHandler((w, reason) -> executeChain(close, null, player, ses, reg));
        }
    }

    static void populateExtraIcons(
            Pane.Builder<?, ?> paneBuilder,
            @Nullable MenuSpec spec,
            Set<Character> handledSymbols,
            @Nullable MenuSession session,
            @Nullable MenuRegistry registry
    ) {
        if (paneBuilder == null || spec == null || spec.icons().isEmpty()) {
            return;
        }
        MenuRegistry reg = registry != null ? registry : new MenuRegistry();
        MenuSession ses = session != null ? session : MenuSession.EMPTY;
        for (Map.Entry<Character, MenuIconSpec> entry : spec.icons().entrySet()) {
            char sym = entry.getKey();
            if (handledSymbols != null && handledSymbols.contains(sym)) {
                continue;
            }
            MenuIconSpec iconSpec = entry.getValue();
            var itemBuilder = Item.builder()
                    .setItemProvider(ctx -> GuiItems.fromSpec(
                            iconSpec.display(),
                            Material.STONE,
                            null,
                            List.of(),
                            false,
                            ctx.player(),
                            ses.resolvers()
                    ));
            if (!iconSpec.actions().isEmpty()) {
                itemBuilder.addClickHandler(click -> executeIconActions(iconSpec, click, ses, reg));
            }
            paneBuilder.addIngredient(sym, itemBuilder.build());
        }
    }

    static void executeIconActions(@Nullable MenuIconSpec icon, @Nullable ItemClick click, @Nullable MenuSession session, @Nullable MenuRegistry registry) {
        if (icon == null || icon.actions().isEmpty() || click == null) {
            return;
        }
        MenuRegistry reg = registry != null ? registry : new MenuRegistry();
        MenuSession ses = session != null ? session : MenuSession.EMPTY;
        List<MenuAction> compiled = new ArrayList<>();
        List<String> allLines = icon.actions().get("all");
        if (allLines != null) {
            for (String line : allLines) {
                compiled.add(compile(line, reg));
            }
        }
        String clickKey = mapClickKey(click.clickType());
        if (clickKey != null) {
            List<String> specificLines = icon.actions().get(clickKey);
            if (specificLines != null) {
                for (String line : specificLines) {
                    compiled.add(compile(line, reg));
                }
            }
        }
        executeChain(compiled, click, click.player(), ses, reg);
    }

    private static @Nullable String mapClickKey(@Nullable ClickType type) {
        if (type == null) return null;
        return switch (type) {
            case LEFT -> "left";
            case RIGHT -> "right";
            case SHIFT_LEFT -> "shift-left";
            case SHIFT_RIGHT -> "shift-right";
            case MIDDLE -> "middle";
            default -> null;
        };
    }

    static void executeChain(List<MenuAction> actions, @Nullable ItemClick click, @Nullable Player player, MenuSession session, MenuRegistry registry) {
        if (actions == null || actions.isEmpty()) {
            return;
        }
        Player target = player != null ? player : (click != null ? click.player() : null);
        executeChainFrom(actions, 0, click, target, session, registry);
    }

    private static void executeChainFrom(List<MenuAction> actions, int index, @Nullable ItemClick click, @Nullable Player player, MenuSession session, MenuRegistry registry) {
        for (int i = index, n = actions.size(); i < n; i++) {
            MenuAction action = actions.get(i);
            if (action instanceof DelayAction delay) {
                int nextIdx = i + 1;
                if (nextIdx < n && player != null && Bukkit.getServer() != null) {
                    var plugin = Bukkit.getPluginManager().getPlugins().length > 0 ? Bukkit.getPluginManager().getPlugins()[0] : null;
                    if (plugin != null && plugin.isEnabled()) {
                        player.getScheduler().runDelayed(plugin, t -> executeChainFrom(actions, nextIdx, click, player, session, registry), null, delay.ticks());
                        return;
                    }
                }
                continue;
            }
            if (click != null) {
                action.execute(click, session, registry);
            } else if (player != null) {
                action.executeForPlayer(player, session, registry);
            }
        }
    }

    private static MenuAction compileDelayAction(String payload) {
        try {
            long ticks = Long.parseLong(payload.trim());
            return ticks > 0L ? new DelayAction(ticks) : NOOP;
        } catch (NumberFormatException ex) {
            return NOOP;
        }
    }

    private static MenuAction compileSoundAction(String payload) {
        Sound compiled = GuiItems.parseSound(payload);
        if (compiled == null) return NOOP;
        return new PlayerAwareAction() {
            @Override
            public void run(Player player, @Nullable ItemClick click, MenuSession session, MenuRegistry registry) {
                player.playSound(compiled);
            }
        };
    }

    private static MenuAction compileTellAction(String payload) {
        if (payload.isEmpty()) return NOOP;
        if (!hasDynamicTokens(payload)) {
            Component precompiled = GuiItems.mm(payload);
            return new PlayerAwareAction() {
                @Override
                public void run(Player player, @Nullable ItemClick click, MenuSession session, MenuRegistry registry) {
                    player.sendMessage(precompiled);
                }
            };
        }
        String normalized = MessageBundle.normalizePlaceholders(payload);
        return new PlayerAwareAction() {
            @Override
            public void run(Player player, @Nullable ItemClick click, MenuSession session, MenuRegistry registry) {
                player.sendMessage(GuiItems.mm(normalized, session.resolvers()));
            }
        };
    }

    private static MenuAction compileActionBarAction(String payload) {
        if (payload.isEmpty()) return NOOP;
        if (!hasDynamicTokens(payload)) {
            Component precompiled = GuiItems.mm(payload);
            return new PlayerAwareAction() {
                @Override
                public void run(Player player, @Nullable ItemClick click, MenuSession session, MenuRegistry registry) {
                    player.sendActionBar(precompiled);
                }
            };
        }
        String normalized = MessageBundle.normalizePlaceholders(payload);
        return new PlayerAwareAction() {
            @Override
            public void run(Player player, @Nullable ItemClick click, MenuSession session, MenuRegistry registry) {
                player.sendActionBar(GuiItems.mm(normalized, session.resolvers()));
            }
        };
    }

    private static MenuAction compileTitleAction(String payload) {
        if (payload.isEmpty()) return NOOP;
        int sep = payload.indexOf('|');
        String rawTitle = sep >= 0 ? payload.substring(0, sep).trim() : payload;
        String rawSub = sep >= 0 ? payload.substring(sep + 1).trim() : "";
        if (!hasDynamicTokens(rawTitle) && !hasDynamicTokens(rawSub)) {
            Title precompiled = Title.title(GuiItems.mm(rawTitle), GuiItems.mm(rawSub));
            return new PlayerAwareAction() {
                @Override
                public void run(Player player, @Nullable ItemClick click, MenuSession session, MenuRegistry registry) {
                    player.showTitle(precompiled);
                }
            };
        }
        String normTitle = MessageBundle.normalizePlaceholders(rawTitle);
        String normSub = MessageBundle.normalizePlaceholders(rawSub);
        return new PlayerAwareAction() {
            @Override
            public void run(Player player, @Nullable ItemClick click, MenuSession session, MenuRegistry registry) {
                player.showTitle(Title.title(GuiItems.mm(normTitle, session.resolvers()), GuiItems.mm(normSub, session.resolvers())));
            }
        };
    }

    private static MenuAction compilePlayerCommandAction(String payload) {
        if (payload.isEmpty()) return NOOP;
        String[] segments = splitPlayerToken(payload);
        return new PlayerAwareAction() {
            @Override
            public void run(Player player, @Nullable ItemClick click, MenuSession session, MenuRegistry registry) {
                player.performCommand(segments == null ? payload : joinSegments(segments, player.getName()));
            }
        };
    }

    private static MenuAction compileConsoleCommandAction(String payload) {
        if (payload.isEmpty()) return NOOP;
        String[] segments = splitPlayerToken(payload);
        return new PlayerAwareAction() {
            @Override
            public void run(Player player, @Nullable ItemClick click, MenuSession session, MenuRegistry registry) {
                if (Bukkit.getServer() != null) {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), segments == null ? payload : joinSegments(segments, player.getName()));
                }
            }
        };
    }

    private static MenuAction compileHandlerAction(String normalizedId, @Nullable MenuRegistry registry) {
        if (registry != null) {
            BiConsumer<ItemClick, MenuSession> direct = registry.findHandlerNormalized(normalizedId);
            if (direct != null) {
                return (click, session, reg) -> {
                    if (click != null) direct.accept(click, session);
                };
            }
        }
        return (click, session, reg) -> {
            if (click != null) reg.invokeHandlerNormalized(normalizedId, click, session);
        };
    }

    private static boolean hasDynamicTokens(String text) {
        if (text.indexOf('{') >= 0) return true;
        int pct = text.indexOf('%');
        return pct >= 0 && text.indexOf('%', pct + 1) > pct;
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
