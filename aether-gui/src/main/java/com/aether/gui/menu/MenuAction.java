package com.aether.gui.menu;

import com.aether.config.paper.MessageBundle;
import com.aether.economy.ledger.AccountId;
import com.aether.economy.ledger.CurrencySpec;
import com.aether.economy.ledger.EconomyLedgerService;
import com.aether.economy.ledger.LedgerLeg;
import com.aether.economy.ledger.MultiLegTransfer;
import com.aether.economy.ledger.TxChannel;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.text.placeholder.PlaceholderEvalScope;
import com.aether.item.GuiItemSpec;
import com.aether.item.GuiItems;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.title.Title;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.item.guard.ItemGuards;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.pane.Structure;
import net.momirealms.sparrow.ui.pane.page.Page;
import net.momirealms.sparrow.ui.pane.page.Scroll;
import net.momirealms.sparrow.ui.pane.page.Tab;
import net.momirealms.sparrow.ui.window.NormalWindow;
import net.momirealms.sparrow.ui.window.Window;
import net.momirealms.sparrow.ui.window.WindowSession;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;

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
            case "scroll" -> compileScrollAction(payload);
            case "cost" -> compileCostAction(payload);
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

    /**
     * Resolves a localized menu title: prefers a non-blank custom title from YAML {@code menuSpec},
     * otherwise renders {@code fallbackLangKey} from {@code messages}.
     */
    static Component resolveLocalizedTitle(
            @Nullable MenuSpec menuSpec,
            MessageBundle messages,
            @Nullable Locale locale,
            String fallbackLangKey,
            TagResolver... resolvers
    ) {
        String custom = menuSpec != null ? menuSpec.customTitle() : null;
        if (custom != null) {
            return GuiItems.mm(custom, resolvers);
        }
        return messages.render(locale, fallbackLangKey, resolvers);
    }

    /**
     * Builds a declarative Sparrow {@link Item} using a {@link MenuIconSpec}'s display/actions with
     * pre-compiled action execution and throttling.
     */
    static Item declarativeButton(
            @Nullable MenuIconSpec iconSpec,
            Material fallbackMaterial,
            @Nullable Component fallbackName,
            List<Component> fallbackLore,
            boolean fallbackGlow,
            @Nullable OfflinePlayer skullOwner,
            long throttleMs,
            @Nullable MenuSession session,
            @Nullable MenuRegistry registry,
            TagResolver... resolvers
    ) {
        GuiItemSpec display = iconSpec != null ? iconSpec.display() : null;
        ItemStack stack = GuiItems.fromSpec(display, fallbackMaterial, fallbackName, fallbackLore, fallbackGlow, skullOwner, resolvers);
        var builder = Item.builder().setItemProviderConstant(stack);
        if (throttleMs > 0L) {
            builder.addClickGuard(ItemGuards.throttle(throttleMs));
        }
        if (iconSpec != null && !iconSpec.actions().isEmpty()) {
            builder.addClickHandler(bindIconActions(iconSpec, session, registry));
        }
        return builder.build();
    }

    static Pane.Builder<NormalPane, ?> createPaneBuilder(
            MenuSpec menu,
            GuiSharedCache sharedCache,
            Material defaultFiller,
            List<String> fallbackRows
    ) {
        Structure struct = sharedCache.structure(menu.sanitizedLayout(fallbackRows));
        Pane.Builder<NormalPane, ?> pane = Pane.builder(struct);
        MenuIconSpec hashIcon = menu.icon('#');
        if (struct.contains("#") && (hashIcon == null || !hashIcon.hasActions())) {
            pane.addIngredient('#', resolveFillerItem(menu, sharedCache, defaultFiller));
        }
        return pane;
    }

    static Item resolveFillerItem(MenuSpec menu, Material defaultFiller) {
        return resolveFillerItem(menu, null, defaultFiller);
    }

    static Item resolveFillerItem(MenuSpec menu, @Nullable GuiSharedCache sharedCache, Material defaultFiller) {
        GuiItemSpec fillerSpec = menu.iconDisplay('#');
        if (fillerSpec == null) {
            return sharedCache != null ? sharedCache.filler(defaultFiller) : Item.simple(GuiItems.filler(defaultFiller));
        }
        if (MenuIconSpec.isDisplayStatic(fillerSpec)) {
            if (sharedCache != null) {
                Item cached = sharedCache.staticItem(fillerSpec, defaultFiller);
                if (cached != null) return cached;
            }
            return Item.simple(GuiItems.fromSpec(fillerSpec, defaultFiller, Component.text(" "), List.of(), false, null));
        }
        return Item.builder()
                .setItemProvider(ctx -> GuiItems.fromSpec(fillerSpec, defaultFiller, Component.text(" "), List.of(), false, ctx.player()))
                .build();
    }

    static void bindStandardNavigation(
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
                        .setItemProvider(ctx -> {
                            String curStr = String.valueOf(page.page().get() + 1);
                            String totalStr = String.valueOf(Math.max(1, page.count().get()));
                            return GuiItems.fromSpec(
                                    rawIcon.display(),
                                    Material.ARROW,
                                    null,
                                    List.of(),
                                    false,
                                    viewer,
                                    Placeholder.unparsed("page", curStr),
                                    Placeholder.unparsed("total_pages", totalStr),
                                    Placeholder.unparsed("current", curStr),
                                    Placeholder.unparsed("total", totalStr)
                            );
                        })
                        .addClickHandler(bindIconActions(rawIcon, session, registry)));
                continue;
            }
            ItemStack icon = GuiItems.fromSpec(rawIcon.display(), Material.STONE, null, List.of(), false, viewer, titleResolvers);
            pane.addIngredient(sym, Item.builder()
                    .setItemProviderConstant(icon)
                    .addClickGuard(ItemGuards.throttle(throttleMs))
                    .addClickHandler(bindIconActions(rawIcon, session, registry)));
        }
    }

    static void openOrNavigate(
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
                .setSessionKind(session != null ? session.sessionKind() : WindowSession.Kind.RETAINED_STACK);
        if (session == null || session.offhandFrozen()) {
            builder.addModifier(w -> w.offhandFrozen(true));
        }
        if (session != null) {
            builder.setData(session.forWindow());
        }
        if (menuSpec != null) {
            builder.setBackOnPlayerClose(menuSpec.backOnClose());
        }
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
            CompiledReaction[] open = CompiledReactionPlan.compile(spec.openActions(), reg);
            builder.addOpenHandler(w -> CompiledReactionPlan.execute(open, null, player, ses, reg));
        }
        CompiledReaction[] close = CompiledReactionPlan.compile(spec.closeActions(), reg);
        builder.addCloseHandler((w, reason) -> {
            SlotStateController state = SlotStateController.fromWindow(w);
            if (state != null) state.dispose();
            if (close.length > 0) CompiledReactionPlan.execute(close, null, player, ses, reg);
        });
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
        long defaultThrottleMs = spec.clickThrottleMs(0L);
        for (Map.Entry<Character, MenuIconSpec> entry : spec.icons().entrySet()) {
            char sym = entry.getKey();
            if (handledSymbols != null && handledSymbols.contains(sym)) {
                continue;
            }
            MenuIconSpec iconSpec = entry.getValue();
            long iconThrottle = iconSpec.throttleMs() >= 0L ? iconSpec.throttleMs() : defaultThrottleMs;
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
            if (iconThrottle > 0L && !iconSpec.actions().isEmpty()) {
                itemBuilder.addClickGuard(ItemGuards.throttle(iconThrottle));
            }
            if (!iconSpec.actions().isEmpty()) {
                itemBuilder.addClickHandler(bindIconActions(iconSpec, ses, reg));
            }
            paneBuilder.addIngredient(sym, itemBuilder.build());
        }
    }

    static Consumer<ItemClick> bindIconActions(MenuIconSpec icon, @Nullable MenuSession session, @Nullable MenuRegistry registry) {
        MenuRegistry reg = registry != null ? registry : new MenuRegistry();
        MenuSession ses = session != null ? session : MenuSession.EMPTY;
        CompiledReactionPlan plan = new CompiledReactionPlan(icon.actions(), reg);
        return click -> {
            SlotStateController.clearOther(click);
            if (icon.display() != null && icon.display().clickSound() != null) {
                GuiItems.playClickSound(click.player(), icon.display());
            }
            CompiledReactionPlan.execute(plan.actions(click.clickType()), click, click.player(), ses, reg);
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
            return reg.openOrNavigate(targetMenuId, click != null ? click.window() : null, player, target)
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
            Window window = click.window();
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

    private static MenuAction compileScrollAction(String payload) {
        List<String> tokens = splitTokens(payload);
        if (tokens.isEmpty()) return NOOP;
        String dir = tokens.getFirst().toLowerCase(Locale.ROOT);
        int steps = 1;
        String scrollId = null;
        if (tokens.size() > 1) {
            try {
                steps = Math.max(1, Integer.parseInt(tokens.get(1)));
                if (tokens.size() > 2) scrollId = tokens.get(2);
            } catch (NumberFormatException ignored) {
                scrollId = tokens.get(1);
            }
        }
        int delta = switch (dir) {
            case "up", "left", "prev", "back" -> -steps;
            case "down", "right", "next", "forward" -> steps;
            default -> 0;
        };
        String finalScrollId = scrollId;
        return new ResultAwareAction() {
            @Override
            public ActionResult executeWithResult(@Nullable ItemClick click, @Nullable Player player, MenuSession session, MenuRegistry reg) {
                Scroll<?> scroll = session.scroll(finalScrollId);
                if (scroll == null || delta == 0) return ActionResult.SKIPPED;
                clearState(click);
                scroll.advance(delta);
                return ActionResult.OK;
            }
        };
    }

    private static MenuAction compileCostAction(String payload) {
        List<String> tokens = splitTokens(payload);
        if (tokens.isEmpty()) return NOOP;
        java.math.BigDecimal amount;
        try {
            amount = new java.math.BigDecimal(tokens.getFirst());
        } catch (NumberFormatException ex) {
            return (ResultAwareAction) (click, player, session, reg) -> ActionResult.FAIL;
        }
        if (amount.signum() <= 0) {
            return (ResultAwareAction) (click, player, session, reg) -> ActionResult.FAIL;
        }
        com.aether.economy.ledger.FundingPolicy policy = com.aether.economy.ledger.FundingPolicy.TREASURY_FIRST;
        if (tokens.size() > 1) {
            try {
                policy = com.aether.economy.ledger.FundingPolicy.valueOf(tokens.get(1).trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException invalidPolicy) {
                return (ResultAwareAction) (click, player, session, reg) -> ActionResult.FAIL;
            }
        }
        final com.aether.economy.ledger.FundingPolicy resolvedPolicy = policy;
        return (ResultAwareAction) (click, player, session, reg) -> {
            if (player == null) return ActionResult.FAIL;
            var ledger = org.bukkit.Bukkit.getServicesManager().load(EconomyLedgerService.class);
            if (ledger == null) return ActionResult.FAIL;
            var currency = ledger.currencies().primary();
            long units;
            try {
                units = amount.movePointRight(currency.scale()).longValueExact();
            } catch (ArithmeticException invalid) {
                return ActionResult.FAIL;
            }
            var actor = player.getUniqueId();
            var loc = player.getLocation();
            var anchor = loc.getWorld() != null
                    ? new com.aether.economy.ledger.AnchorLocation(loc.getWorld().getName(), loc.getBlockX(), loc.getBlockY(), loc.getBlockZ())
                    : null;
            var req = new com.aether.economy.ledger.ExpenseRequest(
                    java.util.UUID.randomUUID(),
                    TxChannel.MANUAL_GUI,
                    reg.plugin() != null ? reg.plugin().getName() : "AetherGUI",
                    currency.id(),
                    actor,
                    actor,
                    null,
                    anchor,
                    units,
                    resolvedPolicy,
                    true,
                    AccountId.taxSink("menu_cost"),
                    false,
                    "menu-cost"
            );
            return ledger.routeExpense(req).success() ? ActionResult.OK : ActionResult.FAIL;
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

    private static MenuAction compileTellAction(String payload) {
        if (payload.isEmpty()) return NOOP;
        if (!GuiItems.containsDynamicToken(payload)) {
            Component precompiled = GuiItems.mm(payload);
            return new PlayerAwareAction() {
                @Override
                public void run(Player player, @Nullable ItemClick click, MenuSession session, MenuRegistry registry) {
                    player.sendMessage(precompiled);
                }
            };
        }
        return new PlayerAwareAction() {
            @Override
            public void run(Player player, @Nullable ItemClick click, MenuSession session, MenuRegistry registry) {
                String expanded = MenuLocalization.expand(payload, player, registry);
                player.sendMessage(GuiItems.mmWithPlaceholders(player, player, expanded, mergePlayer(player, session.resolveResolvers(player))));
            }
        };
    }

    private static MenuAction compileActionBarAction(String payload) {
        if (payload.isEmpty()) return NOOP;
        if (!GuiItems.containsDynamicToken(payload)) {
            Component precompiled = GuiItems.mm(payload);
            return new PlayerAwareAction() {
                @Override
                public void run(Player player, @Nullable ItemClick click, MenuSession session, MenuRegistry registry) {
                    player.sendActionBar(precompiled);
                }
            };
        }
        return new PlayerAwareAction() {
            @Override
            public void run(Player player, @Nullable ItemClick click, MenuSession session, MenuRegistry registry) {
                String expanded = MenuLocalization.expand(payload, player, registry);
                player.sendActionBar(GuiItems.mmWithPlaceholders(player, player, expanded, mergePlayer(player, session.resolveResolvers(player))));
            }
        };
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
