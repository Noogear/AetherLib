package com.aether.gui.trmenu;

import com.aether.config.view.ConfigSection;
import com.aether.gui.config.GuiItemSpec;
import com.aether.gui.item.GuiItems;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.state.Signal;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;

/**
 * Central registry compiling and caching TrMenu-style menus, globally shared static {@link Item}s,
 * globally shared Sparrow-UI sub-{@link Pane}s, reactive {@link Signal} bindings, custom condition
 * evaluators, and custom click handlers.
 */
public final class TrMenuRegistry {

    private final ConcurrentHashMap<String, CompiledTrMenu> menus = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<GuiItemSpec, Item> sharedStaticItems = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Character, Pane> sharedSubPanes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, BiConsumer<ItemClick, MenuSessionData>> actionHandlers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, BiPredicate<Player, String>> conditionEvaluators = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Signal<?>[]> symbolSignals = new ConcurrentHashMap<>();

    public TrMenuRegistry registerAction(String id, BiConsumer<ItemClick, MenuSessionData> handler) {
        actionHandlers.put(id.trim().toLowerCase(Locale.ROOT), Objects.requireNonNull(handler, "handler"));
        return this;
    }

    public TrMenuRegistry registerCondition(String name, BiPredicate<Player, String> evaluator) {
        conditionEvaluators.put(name.trim().toLowerCase(Locale.ROOT), Objects.requireNonNull(evaluator, "evaluator"));
        return this;
    }

    /**
     * Registers a globally shared Sparrow-UI sub-{@link Pane} (such as a navigation bar or header)
     * that is automatically embedded into any menu layout containing {@code symbol}.
     */
    public TrMenuRegistry registerSharedSubPane(char symbol, Pane sharedPane) {
        sharedSubPanes.put(symbol, Objects.requireNonNull(sharedPane, "sharedPane"));
        return this;
    }

    /**
     * Binds one or more Sparrow-UI {@link Signal}s to a specific {@code (menuId, symbol)} slot
     * before compiling the menu so only that slot re-renders when any signal changes.
     */
    public TrMenuRegistry bindSignals(String menuId, char symbol, Signal<?>... signals) {
        symbolSignals.put(signalKey(menuId, symbol), signals != null ? signals : new Signal<?>[0]);
        return this;
    }

    public CompiledTrMenu loadAndCompile(String id, ConfigSection section) {
        TrMenuSpec spec = TrMenuParser.parse(id, section);
        return compile(spec);
    }

    public CompiledTrMenu compile(TrMenuSpec spec) {
        CompiledTrMenu compiled = new CompiledTrMenu(spec, this);
        menus.put(spec.id().toLowerCase(Locale.ROOT), compiled);
        return compiled;
    }

    public @Nullable CompiledTrMenu menu(String id) {
        if (id == null) return null;
        return menus.get(id.trim().toLowerCase(Locale.ROOT));
    }

    public boolean open(String menuId, Player player) {
        return open(menuId, player, MenuSessionData.EMPTY);
    }

    public boolean open(String menuId, Player player, MenuSessionData session) {
        CompiledTrMenu menu = menu(menuId);
        if (menu == null) {
            return false;
        }
        menu.open(player, session);
        return true;
    }

    public void clearMenus() {
        menus.clear();
        sharedStaticItems.clear();
    }

    Item sharedStaticItem(@Nullable GuiItemSpec spec) {
        if (spec == null) {
            return Item.EMPTY;
        }
        return sharedStaticItems.computeIfAbsent(spec, s ->
                Item.simple(GuiItems.fromSpec(s, Material.GRAY_STAINED_GLASS_PANE, null, List.of(), false, null))
        );
    }

    @Nullable Pane sharedSubPane(char symbol) {
        return sharedSubPanes.get(symbol);
    }

    Map<Character, Pane> sharedSubPanes() {
        return Collections.unmodifiableMap(sharedSubPanes);
    }

    Map<String, BiPredicate<Player, String>> conditionEvaluators() {
        return Collections.unmodifiableMap(conditionEvaluators);
    }

    Signal<?>[] signalsForSymbol(String menuId, char symbol) {
        Signal<?>[] found = symbolSignals.get(signalKey(menuId, symbol));
        return found != null ? found : new Signal<?>[0];
    }

    void invokeHandler(String id, ItemClick click, MenuSessionData session) {
        BiConsumer<ItemClick, MenuSessionData> handler = actionHandlers.get(id.trim().toLowerCase(Locale.ROOT));
        if (handler != null) {
            handler.accept(click, session);
        }
    }

    private static String signalKey(String menuId, char symbol) {
        return menuId.toLowerCase(Locale.ROOT) + ":" + symbol;
    }
}
