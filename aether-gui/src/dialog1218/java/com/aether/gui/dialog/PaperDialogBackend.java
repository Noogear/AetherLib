package com.aether.gui.dialog;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Paper 1.21.8+ native {@link Dialog} implementation of {@link DialogAdapter}.
 * Compiled in the isolated {@code dialog1218} source set against Paper 1.21.8 so the rest of
 * {@code aether-gui} remains strictly compile-checked against Paper 1.21.4.
 */
public final class PaperDialogBackend implements DialogAdapter {

    private static final String INPUT_KEY = "input";

    @Override
    public void showConfirm(
            Plugin plugin,
            Player player,
            Component title,
            Component body,
            Component yesLabel,
            Component noLabel,
            Runnable onConfirm
    ) {
        ActionButton yesButton = ActionButton.builder(yesLabel)
                .action(DialogAction.customClick((view, audience) -> runOnEntity(plugin, player, onConfirm), oneShotOptions()))
                .build();
        ActionButton noButton = ActionButton.builder(noLabel).build();
        DialogBase base = DialogBase.builder(title)
                .canCloseWithEscape(true)
                .pause(false)
                .afterAction(DialogBase.DialogAfterAction.CLOSE)
                .body(List.of(DialogBody.plainMessage(body)))
                .build();
        Dialog dialog = Dialog.create(factory -> factory.empty().base(base).type(DialogType.confirmation(yesButton, noButton)));
        player.showDialog(dialog);
    }

    @Override
    public void showTextInput(
            Plugin plugin,
            Player player,
            Component title,
            Component prompt,
            String initial,
            Component submitLabel,
            Component cancelLabel,
            Consumer<String> onSubmit
    ) {
        DialogBase base = DialogBase.builder(title)
                .canCloseWithEscape(true)
                .pause(false)
                .afterAction(DialogBase.DialogAfterAction.CLOSE)
                .inputs(List.of(DialogInput.text(INPUT_KEY, prompt)
                        .initial(initial != null ? initial : "")
                        .maxLength(128)
                        .build()))
                .build();
        ActionButton submitBtn = ActionButton.builder(submitLabel)
                .action(DialogAction.customClick((view, audience) -> {
                    String value = view.getText(INPUT_KEY);
                    String clean = value != null ? value : "";
                    runOnEntity(plugin, player, () -> onSubmit.accept(clean));
                }, oneShotOptions()))
                .build();
        ActionButton cancelBtn = ActionButton.builder(cancelLabel).build();
        Dialog dialog = Dialog.create(factory -> factory.empty().base(base).type(DialogType.confirmation(submitBtn, cancelBtn)));
        player.showDialog(dialog);
    }

    @Override
    public void showChoiceList(
            Plugin plugin,
            Player player,
            Component title,
            Component body,
            List<ChoiceOption> options,
            Consumer<String> onSelect
    ) {
        if (options.isEmpty()) {
            return;
        }
        List<ActionButton> buttons = new ArrayList<>(options.size());
        for (ChoiceOption opt : options) {
            buttons.add(ActionButton.builder(opt.label())
                    .action(DialogAction.customClick((view, audience) ->
                            runOnEntity(plugin, player, () -> onSelect.accept(opt.id())), oneShotOptions()))
                    .build());
        }
        DialogBase base = DialogBase.builder(title)
                .canCloseWithEscape(true)
                .pause(false)
                .afterAction(DialogBase.DialogAfterAction.CLOSE)
                .body(List.of(DialogBody.plainMessage(body)))
                .build();
        int cols = buttons.size() <= 4 ? 1 : 2;
        Dialog dialog = Dialog.create(factory -> factory.empty()
                .base(base)
                .type(DialogType.multiAction(buttons).columns(cols).build()));
        player.showDialog(dialog);
    }

    private static ClickCallback.Options oneShotOptions() {
        return ClickCallback.Options.builder()
                .uses(1)
                .lifetime(Duration.ofMinutes(5))
                .build();
    }

    private static void runOnEntity(Plugin plugin, Player player, Runnable task) {
        player.getScheduler().run(plugin, t -> {
            if (player.isOnline()) {
                task.run();
            }
        }, null);
    }
}
