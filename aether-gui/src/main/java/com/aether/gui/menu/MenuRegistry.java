package com.aether.gui.menu;

import com.aether.config.view.ConfigSection;
import com.aether.gui.item.GuiItemSpec;
import com.aether.gui.item.GuiItems;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.state.KeyedSignal;
import net.momirealms.sparrow.ui.state.Signal;
import java.util.UUID;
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
 * Central registry compiling and caching declarative menus, globally shared static {@link Item}s,
 * shared sub-{@link Pane}s, reactive {@link Signal} bindings, custom conditions, and click handlers.
 */
public final class MenuRegistry {

    private final java.util.concurrent.atomic.AtomicLong generation = new java.util.concurrent.atomic.AtomicLong();
    private final ConcurrentHashMap<String, CompiledMenu> menus = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<GuiItemSpec, Item> sharedStaticItems = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Character, Pane> sharedSubPanes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, BiConsumer<ItemClick, MenuSession>> actionHandlers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, BiPredicate<Player, String>> conditionEvaluators = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Signal<?>[]> symbolSignals = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, KeyedSignal<UUID, ?>[]> viewerSignals = new ConcurrentHashMap<>();

    public MenuRegistry registerAction(String id, BiConsumer<ItemClick, MenuSession> handler) {
        actionHandlers.put(id.trim().toLowerCase(Locale.ROOT), Objects.requireNonNull(handler, "handler"));
        return this;
    }

    public MenuRegistry registerCondition(String name, BiPredicate<Player, String> evaluator) {
        conditionEvaluators.put(name.trim().toLowerCase(Locale.ROOT), Objects.requireNonNull(evaluator, "evaluator"));
        return this;
    }

    public MenuRegistry registerSharedSubPane(char symbol, Pane sharedPane) {
        sharedSubPanes.put(symbol, Objects.requireNonNull(sharedPane, "sharedPane"));
        return this;
    }

    public MenuRegistry bindSignals(String menuId, char symbol, Signal<?>... signals) {
        symbolSignals.put(signalKey(menuId, symbol), signals != null ? signals : new Signal<?>[0]);
        return this;
    }

    @SafeVarargs
    public final MenuRegistry bindViewerSignals(String menuId, char symbol, KeyedSignal<UUID, ?>... signals) {
        @SuppressWarnings("unchecked")
        KeyedSignal<UUID, ?>[] safeSignals = signals != null ? signals : (KeyedSignal<UUID, ?>[]) new KeyedSignal<?, ?>[0];
        viewerSignals.put(signalKey(menuId, symbol), safeSignals);
        return this;
    }

    public CompiledMenu loadAndCompile(String id, ConfigSection section) {
        return compile(MenuParser.parse(id, section));
    }

    public CompiledMenu compile(MenuSpec spec) {
        CompiledMenu compiled = new CompiledMenu(spec, this);
        menus.put(spec.id().toLowerCase(Locale.ROOT), compiled);
        generation.incrementAndGet();
        return compiled;
    }

    public @Nullable CompiledMenu menu(String id) {
        if (id == null) return null;
        return menus.get(id.trim().toLowerCase(Locale.ROOT));
    }

    public boolean open(String menuId, Player player) {
        return open(menuId, player, MenuSession.EMPTY);
    }

    public boolean open(String menuId, Player player, MenuSession session) {
        CompiledMenu menu = menu(menuId);
        if (menu == null) {
            return false;
        }
        menu.open(player, session);
        return true;
    }

    public void clearMenus() {
        menus.clear();
        sharedStaticItems.clear();
        generation.incrementAndGet();
    }

    long generation() {
        return generation.get();
    }

    @Nullable CompiledMenu menuNormalized(String normalizedId) {
        return menus.get(normalizedId);
    }

    @Nullable BiConsumer<ItemClick, MenuSession> findHandlerNormalized(String normalizedId) {
        return actionHandlers.get(normalizedId);
    }

    void invokeHandlerNormalized(String normalizedId, ItemClick click, MenuSession session) {
        BiConsumer<ItemClick, MenuSession> handler = actionHandlers.get(normalizedId);
        if (handler != null) {
            handler.accept(click, session);
        }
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

    @SuppressWarnings("unchecked")
    KeyedSignal<UUID, ?>[] viewerSignalsForSymbol(String menuId, char symbol) {
        KeyedSignal<UUID, ?>[] found = viewerSignals.get(signalKey(menuId, symbol));
        return found != null ? found : (KeyedSignal<UUID, ?>[]) new KeyedSignal<?, ?>[0];
    }

    void invokeHandler(String id, ItemClick click, MenuSession session) {
        BiConsumer<ItemClick, MenuSession> handler = actionHandlers.get(id.trim().toLowerCase(Locale.ROOT));
        if (handler != null) {
            handler.accept(click, session);
        }
    }

    private static String signalKey(String menuId, char symbol) {
        return menuId.toLowerCase(Locale.ROOT) + ":" + symbol;
    }
}
