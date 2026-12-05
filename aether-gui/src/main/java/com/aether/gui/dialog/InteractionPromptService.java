package com.aether.gui.dialog;

import com.aether.item.GuiItems;
import com.aether.prompt.DialogAdapter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.window.AnvilWindow;
import net.momirealms.sparrow.ui.window.Window;
import net.momirealms.sparrow.ui.window.WindowSession;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

/**
 * Unified confirmation and text-input prompt router (ADR-3):
 * Paper &ge; 1.21.7 uses native Dialog; Paper 1.21.4-1.21.6 automatically falls back to
 * Sparrow {@link AnvilWindow} sharing the exact same text, presets, validation, and callbacks.
 * Zero chest-confirmation menus and zero Bedrock/Geyser branches.
 */
public final class InteractionPromptService {

    public record QuickPreset(String value, Component label) {}

    public record TextPromptSpec(
            Component title,
            Component prompt,
            String initial,
            Component submit,
            Component cancel,
            List<QuickPreset> presets,
            Predicate<String> onSubmit,
            @Nullable Runnable onCancel
    ) {
        public TextPromptSpec {
            presets = presets != null ? List.copyOf(presets) : List.of();
        }

        public TextPromptSpec(
                Component title, Component prompt, String initial, Component submit, Component cancel,
                Predicate<String> onSubmit, @Nullable Runnable onCancel
        ) {
            this(title, prompt, initial, submit, cancel, List.of(), onSubmit, onCancel);
        }
    }

    public record ConfirmPromptSpec(
            Component title,
            Component body,
            Component yes,
            Component no,
            boolean destructive,
            Runnable onConfirm,
            @Nullable Runnable onCancel
    ) {
        public ConfirmPromptSpec(
                Component title, Component body, Component yes, Component no,
                Runnable onConfirm, @Nullable Runnable onCancel
        ) {
            this(title, body, yes, no, false, onConfirm, onCancel);
        }
    }

    private final Plugin plugin;
    private final @Nullable DialogAdapter dialog;

    public InteractionPromptService(Plugin plugin, @Nullable DialogAdapter dialog) {
        this.plugin = plugin;
        this.dialog = dialog;
    }

    public void openText(@Nullable Window parent, Player viewer, TextPromptSpec spec) {
        if (dialog != null) {
            showTextDialog(parent, viewer, spec, spec.initial());
            return;
        }
        AtomicBoolean accepted = new AtomicBoolean();
        List<Component> lore = new ArrayList<>();
        lore.add(spec.prompt());
        if (!spec.presets().isEmpty()) {
            lore.add(Component.empty());
            for (QuickPreset preset : spec.presets()) {
                lore.add(Component.text("• ", NamedTextColor.GRAY)
                        .append(preset.label())
                        .append(Component.text(" (" + preset.value() + ")", NamedTextColor.DARK_GRAY)));
            }
        }
        var input = GuiItems.button(Material.NAME_TAG, Component.text(spec.initial()), lore, false);
        var submit = GuiItems.button(Material.LIME_CONCRETE, spec.submit(), lore, false);
        var pane = Pane.builder("lro")
                .addIngredient('l', Item.simple(input))
                .addIngredient('o', Item.builder().setItemProviderConstant(submit).addClickHandler(click -> {
                    var window = (AnvilWindow) click.window();
                    String inputText = window.getRenameText();
                    if (accepted.get() || !spec.onSubmit().test(normalize(inputText == null ? spec.initial() : inputText))) {
                        return;
                    }
                    accepted.set(true);
                    if (parent != null) window.backOrClose();
                    else window.close();
                })).build();
        var builder = AnvilWindow.builder().setTitle(spec.title()).setUpperPane(pane)
                .setResultAlwaysValid(true).setTextFieldAlwaysEnabled(true).setEnchantmentCost(0)
                .setSessionKind(WindowSession.Kind.RETAINED_STACK)
                .addModifier(w -> w.offhandFrozen(true))
                .addCloseHandler((window, reason) -> {
                    if (!accepted.get() && spec.onCancel() != null) spec.onCancel().run();
                });
        if (parent != null) parent.navigate(builder);
        else builder.open(viewer);
    }

    private void showTextDialog(@Nullable Window parent, Player viewer, TextPromptSpec spec, String initial) {
        Component effectivePrompt = spec.prompt();
        if (!spec.presets().isEmpty()) {
            Component hint = Component.newline();
            for (int i = 0; i < spec.presets().size(); i++) {
                QuickPreset p = spec.presets().get(i);
                if (i > 0) hint = hint.append(Component.text("  |  ", NamedTextColor.DARK_GRAY));
                hint = hint.append(p.label()).append(Component.text(" (" + p.value() + ")", NamedTextColor.GRAY));
            }
            effectivePrompt = effectivePrompt.append(hint);
        }
        dialog.showTextInput(plugin, viewer, spec.title(), effectivePrompt, initial, spec.submit(), spec.cancel(),
                options(spec.onCancel()), typed -> {
                    if (!spec.onSubmit().test(normalize(typed))) {
                        viewer.getScheduler().run(plugin, task -> showTextDialog(parent, viewer, spec, typed), null);
                    }
                });
    }

    public void openConfirm(@Nullable Window parent, Player viewer, ConfirmPromptSpec spec) {
        if (dialog != null) {
            dialog.showConfirm(plugin, viewer, spec.title(), spec.body(), spec.yes(), spec.no(),
                    options(spec.onCancel()), spec.onConfirm());
            return;
        }
        AtomicBoolean accepted = new AtomicBoolean();
        Material infoMat = spec.destructive() ? Material.REDSTONE_TORCH : Material.PAPER;
        Material confirmMat = spec.destructive() ? Material.TNT : Material.LIME_CONCRETE;
        var input = GuiItems.button(infoMat, spec.title(), List.of(spec.body()), spec.destructive());
        var submit = GuiItems.button(confirmMat, spec.yes(), List.of(spec.body()), spec.destructive());
        var pane = Pane.builder("lro")
                .addIngredient('l', Item.simple(input))
                .addIngredient('r', Item.builder()
                        .setItemProviderConstant(GuiItems.button(Material.RED_CONCRETE, spec.no()))
                        .addClickHandler(click -> click.window().backOrClose()))
                .addIngredient('o', Item.builder().setItemProviderConstant(submit).addClickHandler(click -> {
                    if (accepted.compareAndSet(false, true)) {
                        click.window().close();
                        spec.onConfirm().run();
                    }
                })).build();
        var builder = AnvilWindow.builder().setTitle(spec.title()).setUpperPane(pane)
                .setResultAlwaysValid(true).setEnchantmentCost(0)
                .setSessionKind(WindowSession.Kind.RETAINED_STACK)
                .addModifier(w -> w.offhandFrozen(true))
                .addCloseHandler((window, reason) -> {
                    if (!accepted.get() && spec.onCancel() != null) spec.onCancel().run();
                });
        if (parent != null) parent.navigate(builder);
        else builder.open(viewer);
    }

    private static DialogAdapter.DialogOptions options(@Nullable Runnable onCancel) {
        return DialogAdapter.DialogOptions.DEFAULT.withOnCancel(onCancel)
                .withCanCloseWithEscape(onCancel == null);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }
}
