package com.aether.gui.trmenu;

import com.aether.gui.config.GuiItemSpec;
import com.aether.gui.item.GuiItems;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.ItemBuilder;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.item.guard.ItemGuards;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.pane.Structure;
import net.momirealms.sparrow.ui.state.Signal;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Pre-compiled TrMenu-style menu engineered for extreme runtime performance on Sparrow-UI:
 * <ul>
 *   <li><b>Shared {@link Structure}</b>: layout string matrix is compiled once at load time.</li>
 *   <li><b>Shared {@link Item} graph</b>: pure-static icons become shared {@link Item#simple(ItemStack)}
 *       constants; dynamic/conditional icons read {@code RenderContext#player()} and
 *       {@code Window#data(MenuSessionData.class)}, allowing a single {@link Item} instance to serve
 *       all concurrent viewers.</li>
 *   <li><b>Shared frozen {@link Pane}</b>: when {@code Options.Shared-Pane: true} (default), the
 *       entire {@link NormalPane} is built once, frozen, and shared across all viewers — opening
 *       a menu allocates zero {@code Structure}, zero {@code Pane}, and zero {@code Item} objects.</li>
 *   <li><b>O(1) template cloning</b>: for per-viewer reactive overrides or pagination,
 *       {@link #copyPaneBuilder()} clones the pre-populated {@link Pane.Builder} in O(1).</li>
 *   <li><b>Zero-parsing clicks</b>: all conditions and click-type action lists are pre-compiled
 *       at load time into lambdas and {@link EnumMap}s.</li>
 * </ul>
 */
public final class CompiledTrMenu {

    private final TrMenuSpec spec;
    private final TrMenuRegistry registry;
    private final Structure sharedStructure;
    private final Pane.Builder<NormalPane, ?> templatePaneBuilder;
    private final @Nullable NormalPane sharedPane;
    private final @Nullable Component staticTitle;

    CompiledTrMenu(TrMenuSpec spec, TrMenuRegistry registry) {
        this.spec = Objects.requireNonNull(spec, "spec");
        this.registry = Objects.requireNonNull(registry, "registry");
        if (spec.layout().isEmpty()) {
            throw new IllegalArgumentException("Menu '" + spec.id() + "' has an empty Layout");
        }
        this.sharedStructure = Structure.of(spec.layout().toArray(String[]::new));
        this.staticTitle = (!spec.hasAnimatedTitle() && spec.primaryTitle().indexOf('{') < 0)
                ? GuiItems.mm(spec.primaryTitle())
                : null;

        Pane.Builder<NormalPane, ?> builder = Pane.builder(sharedStructure);
        for (Map.Entry<Character, TrIconSpec> entry : spec.icons().entrySet()) {
            char symbol = entry.getKey();
            if (!sharedStructure.contains(String.valueOf(symbol))) {
                continue;
            }
            // Allow globally shared Sparrow-UI sub-panes (e.g. shared navbar/header)
            Pane sharedSubPane = registry.sharedSubPane(symbol);
            if (sharedSubPane != null) {
                builder.addIngredient(symbol, sharedSubPane);
                continue;
            }
            Item compiledItem = compileIcon(entry.getValue());
            builder.addIngredient(symbol, compiledItem);
        }

        // Bind any shared sub-panes declared on registry whose symbol appears in layout but not in Icons
        for (Map.Entry<Character, Pane> subEntry : registry.sharedSubPanes().entrySet()) {
            char symbol = subEntry.getKey();
            if (!spec.icons().containsKey(symbol) && sharedStructure.contains(String.valueOf(symbol))) {
                builder.addIngredient(symbol, subEntry.getValue());
            }
        }

        this.templatePaneBuilder = builder;
        this.sharedPane = spec.sharedPane() ? builder.copy().setFrozen(true).build() : null;
    }

    public TrMenuSpec spec() {
        return spec;
    }

    public Structure structure() {
        return sharedStructure;
    }

    public @Nullable NormalPane sharedPane() {
        return sharedPane;
    }

    /**
     * Clones the pre-populated template {@link Pane.Builder} in O(1) so callers can inject
     * per-viewer {@code Page}, {@code Scroll}, or {@code Signal}-bound ingredients without
     * rebuilding static borders or icons.
     */
    public Pane.Builder<NormalPane, ?> copyPaneBuilder() {
        return templatePaneBuilder.copy();
    }

    /**
     * Fast-path open using the globally shared {@link NormalPane} (zero Pane/Item allocation).
     */
    public void open(Player player) {
        open(player, MenuSessionData.EMPTY);
    }

    /**
     * Fast-path open with per-viewer {@link MenuSessionData} stored in {@code Window#data()}.
     */
    public void open(Player player, MenuSessionData session) {
        Pane pane = sharedPane != null ? sharedPane : templatePaneBuilder.copy().setFrozen(true).build();
        buildWindow(pane, player, session).open(player);
    }

    /**
     * Navigates from an existing Sparrow-UI {@link Window} into this menu (enabling native {@code back} stack).
     */
    public void navigateFrom(Window currentWindow, Player player, MenuSessionData session) {
        Pane pane = sharedPane != null ? sharedPane : templatePaneBuilder.copy().setFrozen(true).build();
        currentWindow.navigate(buildWindow(pane, player, session));
    }

    /**
     * Opens with a customized per-viewer {@link Pane} (typically created via {@link #copyPaneBuilder()}).
     */
    public void openCustomPane(Player player, Pane customPane, MenuSessionData session) {
        buildWindow(customPane, player, session).open(player);
    }

    private Window.Builder<?, ?> buildWindow(Pane pane, Player player, MenuSessionData session) {
        MenuSessionData safeSession = session != null ? session : MenuSessionData.EMPTY;
        Component title = resolveTitle(player, safeSession);
        return Window.builder(pane)
                .setTitle(title)
                .setBackOnPlayerClose(spec.backOnClose())
                .setData(safeSession);
    }

    private Component resolveTitle(Player player, MenuSessionData session) {
        if (staticTitle != null) {
            return staticTitle;
        }
        TagResolver[] merged = mergePlayerResolver(player, session.resolvers());
        return GuiItems.mm(spec.primaryTitle(), merged);
    }

    private Item compileIcon(TrIconSpec iconSpec) {
        // Ultra-fast path: pure static icon -> globally shared constant Item.simple(...)
        if (iconSpec.isPureStaticDisplay()) {
            return registry.sharedStaticItem(iconSpec.display());
        }

        CompiledVariant primary = compileVariant(iconSpec);
        List<CompiledVariant> variants = new ArrayList<>(iconSpec.subIcons().size() + 1);
        for (TrIconSpec sub : iconSpec.subIcons()) {
            variants.add(compileVariant(sub));
        }
        variants.add(primary);

        ItemBuilder builder = Item.builder();

        // Check if display is completely constant (only actions are interactive, no conditions/sub-icons/placeholders)
        if (variants.size() == 1
                && primary.condition == TrCondition.ALWAYS_TRUE
                && TrIconSpec.isDisplayStatic(primary.display)
                && iconSpec.updateTicks() == 0
                && !iconSpec.refreshOnClick()) {
            ItemStack constant = primary.staticStack != null
                    ? primary.staticStack
                    : GuiItems.fromSpec(primary.display, Material.STONE, null, List.of(), false, null);
            builder.setItemProviderConstant(constant);
        } else {
            builder.setItemProvider(ctx -> {
                Player viewer = ctx.player();
                MenuSessionData session = extractSession(ctx.window);
                CompiledVariant active = selectVariant(variants, viewer, session);
                if (active == null || active.display == null) {
                    return ItemStack.empty();
                }
                if (active.staticStack != null) {
                    return active.staticStack;
                }
                TagResolver[] merged = mergePlayerResolver(viewer, session.resolvers());
                return GuiItems.fromSpec(active.display, Material.STONE, null, List.of(), false, viewer, merged);
            });
        }

        if (iconSpec.updateTicks() > 0) {
            builder.updatePeriodically(iconSpec.updateTicks());
        }
        if (iconSpec.refreshOnClick()) {
            builder.updateOnClick();
        }

        Signal<?>[] boundSignals = registry.signalsForSymbol(spec.id(), iconSpec.symbol());
        if (boundSignals.length > 0) {
            builder.dependsOn(boundSignals);
        }

        long throttle = iconSpec.throttleMs() >= 0L ? iconSpec.throttleMs() : spec.minClickDelayMs();
        if (throttle > 0L && iconSpec.hasActions()) {
            builder.addClickGuard(ItemGuards.throttle(throttle));
        }

        if (iconSpec.hasActions()) {
            builder.addClickHandler(click -> {
                MenuSessionData session = extractSession(click.window());
                CompiledVariant active = selectVariant(variants, click.player(), session);
                if (active != null) {
                    active.dispatchClick(click, session, registry);
                }
            });
        }

        return builder.build();
    }

    private CompiledVariant compileVariant(TrIconSpec iconSpec) {
        TrCondition cond = TrCondition.compile(iconSpec.condition(), registry.conditionEvaluators());
        ItemStack staticStack = (iconSpec.display() != null && TrIconSpec.isDisplayStatic(iconSpec.display()))
                ? GuiItems.fromSpec(iconSpec.display(), Material.STONE, null, List.of(), false, null)
                : null;

        List<TrAction> allActions = compileActionList(iconSpec.actions().get("all"));
        EnumMap<ClickType, List<TrAction>> byClick = new EnumMap<>(ClickType.class);
        for (Map.Entry<String, List<String>> e : iconSpec.actions().entrySet()) {
            if ("all".equalsIgnoreCase(e.getKey())) continue;
            List<TrAction> compiled = compileActionList(e.getValue());
            if (compiled.isEmpty()) continue;
            for (ClickType ct : mapClickTypes(e.getKey())) {
                byClick.merge(ct, compiled, (a, b) -> {
                    List<TrAction> merged = new ArrayList<>(a.size() + b.size());
                    merged.addAll(a);
                    merged.addAll(b);
                    return merged;
                });
            }
        }
        return new CompiledVariant(cond, iconSpec.display(), staticStack, allActions, byClick);
    }

    private static List<TrAction> compileActionList(@Nullable List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<TrAction> out = new ArrayList<>(raw.size());
        for (String line : raw) {
            TrAction action = TrAction.compile(line);
            if (action != TrAction.NOOP) {
                out.add(action);
            }
        }
        return List.copyOf(out);
    }

    private static List<ClickType> mapClickTypes(String key) {
        return switch (key.toLowerCase(Locale.ROOT).replace('-', '_')) {
            case "left" -> List.of(ClickType.LEFT);
            case "right" -> List.of(ClickType.RIGHT);
            case "shift_left" -> List.of(ClickType.SHIFT_LEFT);
            case "shift_right" -> List.of(ClickType.SHIFT_RIGHT);
            case "middle" -> List.of(ClickType.MIDDLE);
            case "drop" -> List.of(ClickType.DROP, ClickType.CONTROL_DROP);
            case "offhand", "swap" -> List.of(ClickType.SWAP_OFFHAND);
            case "number", "hotbar" -> List.of(ClickType.NUMBER_KEY);
            case "double" -> List.of(ClickType.DOUBLE_CLICK);
            default -> List.of();
        };
    }

    private static @Nullable CompiledVariant selectVariant(
            List<CompiledVariant> variants,
            @Nullable Player player,
            MenuSessionData session
    ) {
        for (int i = 0, n = variants.size(); i < n; i++) {
            CompiledVariant v = variants.get(i);
            if (v.condition.test(player, session)) {
                return v;
            }
        }
        return null;
    }

    private static MenuSessionData extractSession(@Nullable Window window) {
        if (window == null) {
            return MenuSessionData.EMPTY;
        }
        MenuSessionData data = window.data(MenuSessionData.class);
        return data != null ? data : MenuSessionData.EMPTY;
    }

    private static TagResolver[] mergePlayerResolver(@Nullable Player player, TagResolver[] extra) {
        if (player == null) {
            return extra;
        }
        TagResolver playerTag = Placeholder.unparsed("player", player.getName());
        if (extra == null || extra.length == 0) {
            return new TagResolver[]{playerTag};
        }
        TagResolver[] merged = new TagResolver[extra.length + 1];
        merged[0] = playerTag;
        System.arraycopy(extra, 0, merged, 1, extra.length);
        return merged;
    }

    private record CompiledVariant(
            TrCondition condition,
            @Nullable GuiItemSpec display,
            @Nullable ItemStack staticStack,
            List<TrAction> allActions,
            EnumMap<ClickType, List<TrAction>> byClickType
    ) {
        void dispatchClick(ItemClick click, MenuSessionData session, TrMenuRegistry registry) {
            if (display != null && display.clickSound() != null) {
                GuiItems.playClickSound(click.player(), display.clickSound());
            }
            for (int i = 0, n = allActions.size(); i < n; i++) {
                allActions.get(i).execute(click, session, registry);
            }
            List<TrAction> specific = byClickType.get(click.clickType());
            if (specific != null) {
                for (int i = 0, n = specific.size(); i < n; i++) {
                    specific.get(i).execute(click, session, registry);
                }
            }
        }
    }
}
