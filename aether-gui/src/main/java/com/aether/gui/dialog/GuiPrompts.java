package com.aether.gui.dialog;

import com.aether.item.GuiItemSpec;
import com.aether.item.GuiItems;
import com.aether.gui.menu.GuiSharedCache;
import com.aether.gui.menu.MenuAction;
import com.aether.gui.menu.MenuIconSpec;
import com.aether.gui.menu.MenuRegistry;
import com.aether.gui.menu.MenuSession;
import com.aether.gui.menu.MenuSpec;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.guard.ItemGuards;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.window.AnvilWindow;
import net.momirealms.sparrow.ui.window.Window;
import net.momirealms.sparrow.ui.window.WindowSession;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Shared interactive GUI prompt helpers: Paper 1.21.8+ native Dialog loader, SparrowUI Anvil input,
 * and declarative chest confirmation menus.
 */
public final class GuiPrompts {

    private static final String DIALOG_CLASS = "io.papermc.paper.dialog.Dialog";
    private static final String DIALOG_BACKEND_CLASS = "com.aether.gui.dialog.PaperDialogBackend";
    private static final List<String> DEFAULT_CONFIRM_LAYOUT = List.of("#########", "##Y###N##", "#########");

    private GuiPrompts() {
    }

    public static @Nullable DialogAdapter loadPaperDialogAdapter() {
        try {
            Class.forName(DIALOG_CLASS);
            Class<?> impl = Class.forName(DIALOG_BACKEND_CLASS);
            return (DialogAdapter) impl.getDeclaredConstructor().newInstance();
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void openTextInput(
            Plugin plugin,
            @Nullable DialogAdapter dialogAdapter,
            ChatPromptManager chatPrompts,
            boolean preferDialog,
            Player player,
            Component title,
            Component prompt,
            String initial,
            Component submitLabel,
            Component cancelLabel,
            Component chatPromptMessage,
            Component chatCancelledMessage,
            Consumer<String> onSubmit
    ) {
        openTextInput(
                plugin, dialogAdapter, chatPrompts, preferDialog, player,
                title, prompt, initial, submitLabel, cancelLabel,
                chatPromptMessage, chatCancelledMessage, null, onSubmit
        );
    }

    public static void openTextInput(
            Plugin plugin,
            @Nullable DialogAdapter dialogAdapter,
            ChatPromptManager chatPrompts,
            boolean preferDialog,
            Player player,
            Component title,
            Component prompt,
            String initial,
            Component submitLabel,
            Component cancelLabel,
            Component chatPromptMessage,
            Component chatCancelledMessage,
            @Nullable Runnable onCancel,
            Consumer<String> onSubmit
    ) {
        if (dialogAdapter != null && preferDialog) {
            DialogAdapter.DialogOptions opts = onCancel != null
                    ? DialogAdapter.DialogOptions.DEFAULT.withOnCancel(onCancel)
                    : DialogAdapter.DialogOptions.DEFAULT;
            dialogAdapter.showTextInput(plugin, player, title, prompt, initial, submitLabel, cancelLabel, opts, onSubmit);
            return;
        }
        chatPrompts.prompt(player, chatPromptMessage, chatCancelledMessage, onCancel, onSubmit);
    }

    public static void openAnvilInput(
            @Nullable Window parentWindow,
            Player viewer,
            Component title,
            @Nullable String initialText,
            Component confirmName,
            List<Component> confirmLore,
            @Nullable Runnable onConfirmClick,
            Consumer<String> onConfirm
    ) {
        AtomicReference<String> latestInput = new AtomicReference<>(initialText != null ? initialText : "");

        ItemStack leftPaper = GuiItems.button(Material.NAME_TAG, Component.text(latestInput.get()));
        ItemStack confirmItem = GuiItems.button(Material.LIME_CONCRETE, confirmName, confirmLore, false);

        NormalPane anvilPane = Pane.builder("lro")
                .addIngredient('l', Item.simple(leftPaper))
                .addIngredient('o', Item.builder()
                        .setItemProviderConstant(confirmItem)
                        .addClickHandler(click -> {
                            if (onConfirmClick != null) {
                                onConfirmClick.run();
                            }
                            String typed = click.window() instanceof AnvilWindow aw
                                    ? aw.getRenameText()
                                    : latestInput.get();
                            if (typed == null || typed.isBlank()) {
                                typed = latestInput.get();
                            }
                            onConfirm.accept(typed.trim());
                        }))
                .build();

        AnvilWindow.Builder builder = AnvilWindow.builder()
                .setTitle(title)
                .setUpperPane(anvilPane)
                .setResultAlwaysValid(true)
                .setTextFieldAlwaysEnabled(true)
                .setEnchantmentCost(0)
                .setSessionKind(WindowSession.Kind.TREE)
                .addRenameHandler(text -> {
                    if (text != null) {
                        latestInput.set(text);
                    }
                });

        if (parentWindow != null) {
            parentWindow.navigate(builder);
        } else {
            builder.open(viewer);
        }
    }

    /**
     * Unified confirmation entry point dispatching to Paper 1.21.8+ native Dialog when available
     * and preferred, otherwise falling back to {@link #openConfirmMenu}.
     */
    public static void openConfirm(
            Plugin plugin,
            @Nullable DialogAdapter dialogAdapter,
            boolean preferDialog,
            Player viewer,
            @Nullable MenuSpec confirmMenu,
            GuiSharedCache sharedCache,
            MenuRegistry menuRegistry,
            Material defaultFiller,
            long clickThrottleMs,
            Component title,
            Component body,
            Component yesLabel,
            Component noLabel,
            Runnable onConfirm
    ) {
        if (dialogAdapter != null && preferDialog) {
            dialogAdapter.showConfirm(plugin, viewer, title, body, yesLabel, noLabel, onConfirm);
            return;
        }
        openConfirmMenu(viewer, confirmMenu, sharedCache, menuRegistry, defaultFiller,
                clickThrottleMs, title, body, yesLabel, noLabel, onConfirm);
    }

    public static void openConfirmMenu(
            Player viewer,
            @Nullable MenuSpec confirmMenu,
            GuiSharedCache sharedCache,
            MenuRegistry menuRegistry,
            Material defaultFiller,
            long clickThrottleMs,
            Component title,
            Component body,
            Component yesLabel,
            Component noLabel,
            Runnable onConfirm
    ) {
        GuiItemSpec fillerSpec = confirmMenu != null ? confirmMenu.iconDisplay('#') : null;
        Item filler = Item.simple(GuiItems.fromSpec(fillerSpec, defaultFiller, Component.text(" "), List.of(), false, null));
        MenuSession confirmSession = new MenuSession("confirm", new TagResolver[0], Map.of("onConfirm", onConfirm));

        MenuIconSpec yesIcon = confirmMenu != null ? confirmMenu.icon('Y') : null;
        MenuIconSpec noIcon = confirmMenu != null ? confirmMenu.icon('N') : null;

        Item yesBtn = Item.builder()
                .setItemProviderConstant(GuiItems.fromSpec(
                        yesIcon != null ? yesIcon.display() : null,
                        Material.LIME_WOOL, yesLabel, List.of(body), true, null))
                .addClickGuard(ItemGuards.throttle(clickThrottleMs))
                .addClickHandler(click -> {
                    if (yesIcon != null && !yesIcon.actions().isEmpty()) {
                        MenuAction.executeIconActions(yesIcon, click, confirmSession, menuRegistry);
                    } else {
                        click.window().close();
                        onConfirm.run();
                    }
                })
                .build();
        Item noBtn = Item.builder()
                .setItemProviderConstant(GuiItems.fromSpec(
                        noIcon != null ? noIcon.display() : null,
                        Material.RED_WOOL, noLabel, List.of(), false, null))
                .addClickGuard(ItemGuards.throttle(clickThrottleMs))
                .addClickHandler(click -> {
                    if (noIcon != null && !noIcon.actions().isEmpty()) {
                        MenuAction.executeIconActions(noIcon, click, confirmSession, menuRegistry);
                    } else {
                        click.window().close();
                    }
                })
                .build();

        String[] layout = confirmMenu != null
                ? confirmMenu.sanitizedLayout(DEFAULT_CONFIRM_LAYOUT)
                : DEFAULT_CONFIRM_LAYOUT.toArray(String[]::new);
        Pane.Builder<NormalPane, ?> paneBuilder = Pane.builder(sharedCache.structure(layout))
                .addIngredient('#', filler)
                .addIngredient('Y', yesBtn)
                .addIngredient('N', noBtn);
        MenuAction.populateExtraIcons(paneBuilder, confirmMenu, Set.of('#', 'Y', 'N'), MenuSession.EMPTY, menuRegistry);

        String customTitle = confirmMenu != null ? confirmMenu.customTitle() : null;
        Component resolvedTitle = customTitle != null
                ? GuiItems.mm(customTitle, Placeholder.component("title", title))
                : title;
        Window.Builder<?, ?> windowBuilder = Window.builder(paneBuilder.build()).setTitle(resolvedTitle);
        MenuAction.applyWindowEvents(windowBuilder, confirmMenu, viewer, MenuSession.EMPTY, menuRegistry);
        windowBuilder.open(viewer);
    }
}
