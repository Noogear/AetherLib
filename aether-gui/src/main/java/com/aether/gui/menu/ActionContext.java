package com.aether.gui.menu;

import com.aether.item.GuiItemSpec;
import com.aether.item.GuiItems;
import com.aether.runtime.tx.TransactionGate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.item.provider.ItemProvider;
import net.momirealms.sparrow.ui.visual.animation.AnimationDefinition;
import net.momirealms.sparrow.ui.visual.animation.AnimationHandle;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Rich invocation context passed to declarative {@code call: <id> [args...]} action handlers,
 * exposing parsed arguments and strongly-typed {@link ContextKey} access over {@link MenuSession}.
 */
public final class ActionContext {

    private final ItemClick click;
    private final Player player;
    private final MenuSession session;
    private final MenuRegistry registry;
    private final List<String> args;

    ActionContext(
            ItemClick click,
            Player player,
            MenuSession session,
            MenuRegistry registry,
            List<String> args
    ) {
        this.click = click;
        this.player = Objects.requireNonNull(player, "player");
        this.session = session != null ? session : MenuSession.EMPTY;
        this.registry = Objects.requireNonNull(registry, "registry");
        this.args = args != null ? List.copyOf(args) : List.of();
    }

    ItemClick rawClick() {
        return click;
    }

    Window rawWindow() {
        return click != null ? click.window() : null;
    }

    public boolean hasClick() {
        return click != null;
    }

    public int clickSlot() {
        return click != null ? click.windowSlot() : -1;
    }

    public @Nullable org.bukkit.event.inventory.ClickType clickType() {
        return click != null ? click.clickType() : null;
    }

    public boolean isShiftClick() {
        return click != null && click.clickType() != null && click.clickType().isShiftClick();
    }

    public @Nullable GuiWindow window() {
        return click != null ? GuiWindow.wrap(click.window()) : null;
    }

    public void playSuccessRipple() {
        if (click != null && click.window() != null) {
            com.aether.gui.window.SparrowWindows.playSuccessRipple(click.window(), new int[]{click.windowSlot()});
        }
    }

    public Player player() {
        return player;
    }

    public MenuSession session() {
        return session;
    }

    public MenuRegistry registry() {
        return registry;
    }

    public List<String> args() {
        return args;
    }

    public boolean hasArg(int index) {
        return index >= 0 && index < args.size();
    }

    public @Nullable String arg(int index) {
        return hasArg(index) ? args.get(index) : null;
    }

    public String arg(int index, String fallback) {
        return hasArg(index) ? args.get(index) : fallback;
    }

    public int argInt(int index, int fallback) {
        String raw = arg(index);
        if (raw == null) return fallback;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    public double argDouble(int index, double fallback) {
        String raw = arg(index);
        if (raw == null) return fallback;
        try {
            return Double.parseDouble(raw.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    public <T> @Nullable T get(ContextKey<T> key) {
        return session.get(key);
    }

    public <T> T require(ContextKey<T> key) {
        return session.require(key);
    }

    public boolean has(ContextKey<?> key) {
        return session.has(key);
    }

    /**
     * Retrieves the exact business snapshot bound via {@code RenderContext#remember(Object)}
     * when this slot was rendered, preventing click-vs-view race conditions.
     */
    public <T> @Nullable T remembered(Class<T> type) {
        Objects.requireNonNull(type, "type");
        if (click == null) {
            return null;
        }
        Window w = click.window();
        if (w == null) {
            return null;
        }
        Object val = w.rememberedAt(click.windowSlot());
        return type.isInstance(val) ? type.cast(val) : null;
    }

    /**
     * Guards an async click transaction using Sparrow UI's native {@link Window#frozenAt(int, boolean)}
     * slot interaction lock and {@link Window#setVisualizerItem(int, Function)} visual overlay.
     * Prevents double-clicks past throttle windows and unconditionally restores visuals &amp; unfreezes
     * on completion or failure.
     */
    public <T> CompletableFuture<T> runSlotGuarded(
            @Nullable ItemStack processingOverlay,
            Supplier<CompletableFuture<T>> asyncTask
    ) {
        Objects.requireNonNull(asyncTask, "asyncTask");
        Window w = rawWindow();
        if (click == null || w == null) {
            return asyncTask.get();
        }
        int slot = click.windowSlot();
        if (w.frozenAt(slot)) {
            return CompletableFuture.failedFuture(new IllegalStateException("Slot " + slot + " is already locked"));
        }
        ItemStack overlay = processingOverlay != null
                ? processingOverlay
                : defaultProcessingOverlay();
        Function<ItemStack, ItemProvider> previousVisualizer = w.visualizerProvider(slot);
        w.frozenAt(slot, true);
        w.setVisualizerItem(slot, raw -> overlay);
        CompletableFuture<T> task;
        try {
            task = asyncTask.get();
        } catch (Throwable ex) {
            restoreSlotLock(w, slot, previousVisualizer);
            return CompletableFuture.failedFuture(ex);
        }
        if (task == null) {
            restoreSlotLock(w, slot, previousVisualizer);
            return CompletableFuture.completedFuture(null);
        }
        return task.whenComplete((res, err) -> restoreSlotLockSafe(w, slot, previousVisualizer));
    }

    /**
     * Combines Sparrow UI slot freezing + overlay with {@link TransactionGate} server-side concurrency
     * gating (blocking concurrent CLI bypasses as well as GUI rapid clicks).
     */
    public <T> CompletableFuture<T> runSlotGuarded(
            TransactionGate gate,
            String gateId,
            String resourceKey,
            Duration lease,
            @Nullable ItemStack processingOverlay,
            Supplier<CompletableFuture<T>> asyncTask,
            Supplier<T> onBusy
    ) {
        Objects.requireNonNull(gate, "gate");
        Window w = rawWindow();
        if (click == null || w == null) {
            return gate.executeGuarded(gateId, resourceKey, lease, asyncTask, onBusy);
        }
        int slot = click.windowSlot();
        if (w.frozenAt(slot)) {
            return CompletableFuture.completedFuture(onBusy.get());
        }
        ItemStack overlay = processingOverlay != null
                ? processingOverlay
                : defaultProcessingOverlay();
        Function<ItemStack, ItemProvider> previousVisualizer = w.visualizerProvider(slot);
        w.frozenAt(slot, true);
        w.setVisualizerItem(slot, raw -> overlay);
        return gate.executeGuarded(gateId, resourceKey, lease, asyncTask, onBusy)
                .whenComplete((res, err) -> restoreSlotLockSafe(w, slot, previousVisualizer));
    }

    AnimationHandle playSlotAnimation(AnimationDefinition animation) {
        Window w = rawWindow();
        return (w != null && animation != null) ? w.visual().play(animation) : null;
    }

    private ItemStack defaultProcessingOverlay() {
        GuiItemSpec procSpec = registry.promptTheme().processingItem();
        Locale locale = registry.resolveLocale(player);
        String expandedName = procSpec.name() != null
                ? MenuLocalization.expand(procSpec.name(), locale, registry.messages())
                : null;
        GuiItemSpec effective = expandedName != null && !expandedName.equals(procSpec.name())
                ? GuiItemSpec.named(procSpec.material() != null ? procSpec.material() : "CLOCK", expandedName, procSpec.lore(), procSpec.glow())
                : procSpec;
        Component fallbackName = (registry.messages() != null && registry.messages().hasKey(locale, "aether.gui.processing"))
                ? registry.messages().render(locale, "aether.gui.processing")
                : Component.translatable("multiplayer.downloadingStats", NamedTextColor.YELLOW);
        return GuiItems.fromSpec(
                effective,
                Material.CLOCK,
                fallbackName,
                List.of(),
                false,
                player
        );
    }

    private void restoreSlotLockSafe(Window window, int slot, Function<ItemStack, ItemProvider> previousVisualizer) {
        if (org.bukkit.Bukkit.getServer() == null || org.bukkit.Bukkit.isOwnedByCurrentRegion(player)) {
            restoreSlotLock(window, slot, previousVisualizer);
            return;
        }
        org.bukkit.plugin.Plugin owner = registry.plugin();
        if (owner == null || !owner.isEnabled()) {
            owner = org.bukkit.Bukkit.getPluginManager().getPlugin("AetherLib");
        }
        if (owner != null && owner.isEnabled()) {
            player.getScheduler().run(owner, _ -> restoreSlotLock(window, slot, previousVisualizer), null);
        } else {
            restoreSlotLock(window, slot, previousVisualizer);
        }
    }

    private static void restoreSlotLock(Window window, int slot, Function<ItemStack, ItemProvider> previousVisualizer) {
        try {
            window.setVisualizerProvider(slot, previousVisualizer);
            window.frozenAt(slot, false);
            window.notifyUpdate(slot);
        } catch (Throwable ignored) {
        }
    }
}
