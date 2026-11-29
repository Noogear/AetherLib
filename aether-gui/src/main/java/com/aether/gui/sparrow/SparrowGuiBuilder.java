package com.aether.gui.sparrow;

import com.aether.gui.config.GuiButtonSpec;
import com.aether.gui.config.GuiItemSpec;
import com.aether.gui.config.GuiLayoutConfig;
import com.aether.gui.item.GuiItems;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.ItemBuilder;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.item.guard.ItemGuards;
import net.momirealms.sparrow.ui.item.provider.ItemProvider;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.state.Signal;
import net.momirealms.sparrow.ui.window.Window;
import net.momirealms.sparrow.ui.window.WindowCloseReason;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * High-performance declarative Sparrow-UI chest menu builder backed by {@link GuiLayoutConfig}.
 *
 * <p>Built-in Sparrow-UI optimizations:
 * <ul>
 *   <li><b>Static item sharing</b>: placeholder-free borders and decorative items are cached as
 *       shared {@link Item#simple(ItemStack)} instances across viewers (zero per-open allocation).</li>
 *   <li><b>Fine-grained reactive slots</b>: {@link #reactiveButton} binds a single YAML slot to
 *       Sparrow-UI {@link Signal}s via {@link ItemBuilder#dependsOn(Signal[])}, re-rendering only
 *       the affected slot when state changes.</li>
 *   <li><b>Async item rendering</b>: {@link #asyncButton} renders a placeholder immediately and
 *       swaps in the off-thread {@link ItemProvider} result without blocking the region thread.</li>
 *   <li><b>Click throttling &amp; guards</b>: honors YAML {@code click-throttle-ms} and
 *       {@code permission} via {@link ItemGuards#throttle(long)} and {@link ItemGuards#permission(String)}.</li>
 *   <li><b>Opt-in refresh</b>: honors YAML {@code update-ticks} ({@link ItemBuilder#updatePeriodically(int)})
 *       and {@code update-on-click} ({@link ItemBuilder#updateOnClick()}).</li>
 * </ul>
 */
public final class SparrowGuiBuilder {

    private static final int MAX_STATIC_CACHE = 512;
    private static final ConcurrentHashMap<GuiItemSpec, Item> STATIC_ITEM_CACHE = new ConcurrentHashMap<>();

    private final GuiLayoutConfig layout;
    private final Map<Character, Item> explicitIngredients = new LinkedHashMap<>();
    private final Map<Character, ReactiveBinding> reactiveBindings = new LinkedHashMap<>();
    private final Map<String, BiConsumer<Player, String>> actionHandlers = new LinkedHashMap<>();
    private @Nullable Component titleOverride;
    private @Nullable Supplier<? extends Component> titleSupplier;
    private @Nullable String contextTag;
    private Material fallbackFiller = Material.GRAY_STAINED_GLASS_PANE;
    private TagResolver[] resolvers = new TagResolver[0];
    private boolean backOnPlayerClose = false;
    private @Nullable BiConsumer<Window, WindowCloseReason> closeHandler;

    public SparrowGuiBuilder(GuiLayoutConfig layout) {
        this.layout = Objects.requireNonNull(layout, "layout");
    }

    public SparrowGuiBuilder title(Component title) {
        this.titleOverride = title;
        this.titleSupplier = null;
        return this;
    }

    public SparrowGuiBuilder titleSupplier(Supplier<? extends Component> supplier) {
        this.titleSupplier = supplier;
        this.titleOverride = null;
        return this;
    }

    public SparrowGuiBuilder placeholders(TagResolver... resolvers) {
        this.resolvers = resolvers != null ? resolvers : new TagResolver[0];
        return this;
    }

    public SparrowGuiBuilder contextTag(@Nullable String contextTag) {
        this.contextTag = contextTag;
        return this;
    }

    public SparrowGuiBuilder fallbackFiller(Material material) {
        this.fallbackFiller = material != null ? material : Material.GRAY_STAINED_GLASS_PANE;
        return this;
    }

    public SparrowGuiBuilder backOnPlayerClose(boolean enabled) {
        this.backOnPlayerClose = enabled;
        return this;
    }

    public SparrowGuiBuilder onClose(BiConsumer<Window, WindowCloseReason> handler) {
        this.closeHandler = handler;
        return this;
    }

    public SparrowGuiBuilder ingredient(char symbol, Item item) {
        explicitIngredients.put(symbol, item);
        return this;
    }

    /**
     * Binds a YAML-declared button symbol to Sparrow-UI reactive {@link Signal}s so only this slot
     * re-renders when any signal updates.
     */
    public SparrowGuiBuilder reactiveButton(
            char symbol,
            Supplier<TagResolver[]> resolverSupplier,
            Signal<?>... signals
    ) {
        reactiveBindings.put(symbol, new ReactiveBinding(resolverSupplier, signals != null ? signals : new Signal<?>[0]));
        return this;
    }

    /**
     * Binds a slot to an asynchronous Sparrow-UI {@link ItemProvider} with an immediate placeholder
     * stack, avoiding main/region thread stalls for skin or database lookups.
     */
    public SparrowGuiBuilder asyncButton(
            char symbol,
            ItemProvider asyncProvider,
            ItemStack placeholder,
            @Nullable Consumer<ItemClick> onClick,
            long throttleMs
    ) {
        ItemBuilder builder = Item.builder().setItemProviderAsync(asyncProvider, placeholder);
        if (throttleMs > 0L) {
            builder.addClickGuard(ItemGuards.throttle(throttleMs));
        }
        if (onClick != null) {
            builder.addClickHandler(onClick);
        }
        explicitIngredients.put(symbol, builder.build());
        return this;
    }

    public SparrowGuiBuilder onAction(String actionId, BiConsumer<Player, String> handler) {
        actionHandlers.put(actionId, handler);
        return this;
    }

    public static void clearStaticCache() {
        STATIC_ITEM_CACHE.clear();
    }

    public void open(Player player) {
        Objects.requireNonNull(player, "player");
        List<String> rows = layout.layout();
        if (rows.isEmpty()) {
            throw new IllegalStateException("GuiLayoutConfig has no layout rows");
        }

        Item filler = resolveStaticItem(layout.fillerItem(), fallbackFiller);

        Pane.Builder<NormalPane, ?> pane = Pane.builder(rows.toArray(String[]::new));
        if (layout.containsSymbol('#')) {
            pane.addIngredient('#', filler);
        }

        // Bind declared buttons from YAML
        for (Map.Entry<Character, GuiButtonSpec> entry : layout.buttons().entrySet()) {
            char symbol = entry.getKey();
            if (explicitIngredients.containsKey(symbol) || !layout.containsSymbol(symbol)) {
                continue;
            }
            GuiButtonSpec btn = entry.getValue();
            if (!btn.isVisibleFor(player, contextTag)) {
                pane.addIngredient(symbol, filler);
                continue;
            }
            pane.addIngredient(symbol, buildButtonItem(player, btn, reactiveBindings.get(symbol)));
        }

        // Bind static decorative items from items map (shared cached Item when placeholder-free)
        for (Map.Entry<String, GuiItemSpec> entry : layout.items().entrySet()) {
            if (entry.getKey().length() != 1) {
                continue;
            }
            char symbol = entry.getKey().charAt(0);
            if (symbol == '#' || explicitIngredients.containsKey(symbol) || layout.buttons().containsKey(symbol)) {
                continue;
            }
            if (!layout.containsSymbol(symbol)) {
                continue;
            }
            GuiItemSpec spec = entry.getValue();
            Item item = isStaticShareable(spec)
                    ? resolveStaticItem(spec, fallbackFiller)
                    : Item.simple(GuiItems.fromSpec(spec, fallbackFiller, null, List.of(), false, player, resolvers));
            pane.addIngredient(symbol, item);
        }

        // Bind explicit programmatic overrides
        for (Map.Entry<Character, Item> entry : explicitIngredients.entrySet()) {
            if (layout.containsSymbol(entry.getKey())) {
                pane.addIngredient(entry.getKey(), entry.getValue());
            }
        }

        var windowBuilder = Window.builder(pane.build())
                .setBackOnPlayerClose(backOnPlayerClose);

        if (titleSupplier != null) {
            windowBuilder.setTitleSupplier(titleSupplier);
        } else {
            Component title = titleOverride != null
                    ? titleOverride
                    : GuiItems.mm(layout.title() != null ? layout.title() : "", resolvers);
            windowBuilder.setTitle(title);
        }

        if (closeHandler != null) {
            windowBuilder.addCloseHandler(closeHandler);
        }

        windowBuilder.open(player);
    }

    private Item buildButtonItem(Player player, GuiButtonSpec btn, @Nullable ReactiveBinding reactive) {
        ItemBuilder builder = Item.builder();

        if (reactive != null) {
            builder.setItemProvider(ctx -> {
                TagResolver[] dyn = reactive.resolverSupplier.get();
                return GuiItems.fromSpec(
                        btn.item(),
                        Material.STONE,
                        null,
                        List.of(),
                        false,
                        player,
                        dyn != null ? dyn : resolvers
                );
            });
            if (reactive.signals.length > 0) {
                builder.dependsOn(reactive.signals);
            }
        } else if (btn.updateTicks() > 0 || btn.updateOnClick()) {
            builder.setItemProvider(ctx -> GuiItems.fromSpec(
                    btn.item(), Material.STONE, null, List.of(), false, player, resolvers
            ));
        } else {
            builder.setItemProviderConstant(GuiItems.fromSpec(
                    btn.item(), Material.STONE, null, List.of(), false, player, resolvers
            ));
        }

        if (btn.updateTicks() > 0) {
            builder.updatePeriodically(btn.updateTicks());
        }
        if (btn.updateOnClick()) {
            builder.updateOnClick();
        }
        if (btn.clickThrottleMs() > 0L) {
            builder.addClickGuard(ItemGuards.throttle(btn.clickThrottleMs()));
        }
        if (btn.permission() != null && !btn.permission().isBlank()) {
            builder.addClickGuard(ItemGuards.permission(btn.permission()));
        }

        builder.addClickHandler(click -> {
            GuiItems.playClickSound(click.player(), btn.resolvedClickSound());
            String act = btn.action();
            if (act != null && !act.isBlank()) {
                if ("close".equalsIgnoreCase(act)) {
                    click.window().close();
                    return;
                }
                BiConsumer<Player, String> handler = actionHandlers.get(act);
                if (handler != null) {
                    handler.accept(click.player(), act);
                }
            }
        });
        return builder.build();
    }

    private Item resolveStaticItem(@Nullable GuiItemSpec spec, Material fallback) {
        if (spec == null) {
            return Item.simple(GuiItems.filler(fallback));
        }
        if (!isStaticShareable(spec)) {
            return Item.simple(GuiItems.fromSpec(spec, fallback, Component.text(" "), List.of(), false, null, resolvers));
        }
        if (STATIC_ITEM_CACHE.size() >= MAX_STATIC_CACHE) {
            STATIC_ITEM_CACHE.clear();
        }
        return STATIC_ITEM_CACHE.computeIfAbsent(spec, s ->
                Item.simple(GuiItems.fromSpec(s, fallback, Component.text(" "), List.of(), false, null))
        );
    }

    private static boolean isStaticShareable(@Nullable GuiItemSpec spec) {
        if (spec == null) {
            return true;
        }
        if (spec.head() != null && spec.head().contains("{")) {
            return false;
        }
        if (spec.name() != null && (spec.name().contains("{") || spec.name().contains("<"))) {
            // Contains tags/placeholders only if dynamic placeholders could exist; allow pure static formatting
            if (spec.name().indexOf('{') >= 0) {
                return false;
            }
        }
        for (String line : spec.lore()) {
            if (line != null && line.indexOf('{') >= 0) {
                return false;
            }
        }
        return true;
    }

    private record ReactiveBinding(Supplier<TagResolver[]> resolverSupplier, Signal<?>[] signals) {
    }
}
