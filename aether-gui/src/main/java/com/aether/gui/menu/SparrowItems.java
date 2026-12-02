package com.aether.gui.menu;

import com.aether.item.GuiItemSpec;
import com.aether.item.GuiItems;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.ItemBuilder;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.item.guard.ItemGuards;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.state.KeyedSignal;
import net.momirealms.sparrow.ui.state.MutableKeyedSignal;
import net.momirealms.sparrow.ui.state.MutableSignal;
import net.momirealms.sparrow.ui.state.Signal;
import net.momirealms.sparrow.ui.window.NormalWindow;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * SparrowUI-specific reactive {@link ItemBuilder}, window-lifecycle signal binding, and per-viewer
 * revision tracking helpers, cleanly decoupled from Sparrow-free {@link GuiItems}.
 */
public final class SparrowItems {

    private SparrowItems() {
    }

    public static <T> ItemBuilder reactiveButton(
            Player viewer,
            @Nullable GuiItemSpec spec,
            Material fallbackMaterial,
            Signal<T> signal,
            Function<T, TagResolver[]> resolverFn,
            @Nullable Consumer<ItemClick> onClick
    ) {
        return reactiveButton(viewer, spec, fallbackMaterial, signal, resolverFn, 0L, onClick);
    }

    public static <T> ItemBuilder reactiveButton(
            Player viewer,
            @Nullable GuiItemSpec spec,
            Material fallbackMaterial,
            Signal<T> signal,
            Function<T, TagResolver[]> resolverFn,
            long throttleMs,
            @Nullable Consumer<ItemClick> onClick
    ) {
        ItemBuilder builder = Item.builder()
                .dependsOn(signal)
                .setItemProvider(ctx -> GuiItems.fromSpec(
                        spec,
                        fallbackMaterial,
                        null,
                        List.of(),
                        false,
                        viewer,
                        resolverFn.apply(signal.get())
                ));
        if (throttleMs > 0L && onClick != null) {
            builder.addClickGuard(ItemGuards.throttle(throttleMs));
        }
        if (onClick != null) {
            builder.addClickHandler(onClick);
        }
        return builder;
    }

    /**
     * Binds all action-bearing icons in {@code spec} (excluding {@code skipSymbols}) to a reactive
     * {@link Signal}, respecting {@code permission}, {@code condition}, and {@code throttle} /
     * {@code min-click-delay}. Returns the set of bound symbols so callers can pass it to
     * {@link MenuAction#bindStandardNavigation}.
     */
    public static <T> Set<Character> bindReactiveIcons(
            Pane.Builder<NormalPane, ?> pane,
            MenuSpec spec,
            Player viewer,
            Signal<T> signal,
            Function<T, TagResolver[]> resolverFn,
            MenuSession session,
            MenuRegistry registry,
            Set<Character> skipSymbols,
            Material fallbackFiller,
            long defaultThrottleMs
    ) {
        Set<Character> bound = new HashSet<>();
        long menuThrottle = spec.clickThrottleMs(defaultThrottleMs);
        for (Map.Entry<Character, MenuIconSpec> entry : spec.icons().entrySet()) {
            char sym = entry.getKey();
            MenuIconSpec rawIcon = entry.getValue();
            if ((skipSymbols != null && skipSymbols.contains(sym))
                    || rawIcon.display() == null
                    || !rawIcon.hasActions()) {
                continue;
            }
            bound.add(sym);
            boolean visible = rawIcon.isVisibleFor(viewer)
                    && registry.evaluateCondition(rawIcon.condition(), viewer, session);
            if (!visible) {
                pane.addIngredient(sym, MenuAction.resolveFillerItem(spec, registry.sharedCache(), fallbackFiller));
                continue;
            }
            long throttle = rawIcon.throttleMs() >= 0L ? rawIcon.throttleMs() : menuThrottle;
            pane.addIngredient(sym, reactiveButton(
                    viewer,
                    rawIcon.display(),
                    Material.STONE,
                    signal,
                    resolverFn,
                    throttle,
                    click -> MenuAction.executeIconActions(rawIcon, click, session, registry)
            ));
        }
        return bound;
    }

    /**
     * Creates a {@link NormalWindow.Builder} customizer that attaches a domain listener on window
     * open, dispatches signal updates onto {@code viewer}'s Folia entity scheduler, and detaches on
     * window close.
     */
    public static <T> Consumer<NormalWindow.Builder> bindWindowSignal(
            Plugin plugin,
            Player viewer,
            MutableSignal<T> signal,
            Supplier<T> snapshotSupplier,
            Consumer<Runnable> attachListener,
            Consumer<Runnable> detachListener
    ) {
        Objects.requireNonNull(plugin, "plugin");
        Objects.requireNonNull(viewer, "viewer");
        Objects.requireNonNull(signal, "signal");
        return builder -> {
            Runnable listener = () -> viewer.getScheduler().run(plugin, task -> {
                if (viewer.isOnline()) {
                    signal.set(snapshotSupplier.get());
                }
            }, null);
            builder.addOpenHandler(w -> attachListener.accept(listener));
            builder.addCloseHandler((w, reason) -> detachListener.accept(listener));
        };
    }

    /**
     * Reusable per-viewer reactive invalidation tracker backed by a SparrowUI
     * {@link MutableKeyedSignal} for zero-flicker in-place item refreshes.
     */
    public static final class ViewerRevisionTracker {

        private final ConcurrentHashMap<UUID, AtomicLong> revisions = new ConcurrentHashMap<>();
        private final MutableKeyedSignal<UUID, Long> signal = KeyedSignal.of(uuid ->
                revisions.computeIfAbsent(uuid, k -> new AtomicLong(0L)).get()
        );

        public KeyedSignal<UUID, Long> signal() {
            return signal;
        }

        public void markDirty(UUID viewerId) {
            if (viewerId == null) {
                return;
            }
            revisions.computeIfAbsent(viewerId, k -> new AtomicLong(0L)).incrementAndGet();
            signal.dirty(viewerId);
        }

        public void clear(UUID viewerId) {
            if (viewerId != null) {
                revisions.remove(viewerId);
                signal.remove(viewerId);
            }
        }

        public void clearAll() {
            for (UUID id : revisions.keySet()) {
                signal.remove(id);
            }
            revisions.clear();
        }
    }
}
