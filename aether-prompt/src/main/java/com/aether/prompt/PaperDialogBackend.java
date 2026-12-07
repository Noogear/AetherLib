package com.aether.prompt;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Paper 26.3+ native {@link Dialog} implementation of {@link DialogAdapter}.
 */
public final class PaperDialogBackend implements DialogAdapter {

    private static final String INPUT_KEY = "input";

    @Override
    public List<net.kyori.adventure.text.event.ClickEvent> choiceClicks(Plugin plugin, Player player, int count,
            Duration lifetime, java.util.function.IntConsumer callback) {
        return PaperCustomClickRouter.forPlugin(plugin).choices(plugin, player, count, lifetime, callback);
    }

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
        showConfirm(plugin, player, title, body, yesLabel, noLabel, DialogOptions.DEFAULT, onConfirm);
    }

    @Override
    public void showConfirm(
            Plugin plugin,
            Player player,
            Component title,
            Component body,
            Component yesLabel,
            Component noLabel,
            DialogOptions options,
            Runnable onConfirm
    ) {
        DialogOptions opts = options != null ? options : DialogOptions.DEFAULT;
        ActionButton yesButton = ActionButton.builder(yesLabel)
                .action(DialogAction.customClick((view, audience) -> runOnEntity(plugin, player, onConfirm), oneShotOptions(opts)))
                .build();
        ActionButton noButton = buildCancelButton(plugin, player, noLabel, opts);
        DialogBase base = DialogBase.builder(title)
                .canCloseWithEscape(opts.canCloseWithEscape())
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
        showTextInput(plugin, player, title, prompt, initial, submitLabel, cancelLabel, DialogOptions.DEFAULT, onSubmit);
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
            DialogOptions options,
            Consumer<String> onSubmit
    ) {
        DialogOptions opts = options != null ? options : DialogOptions.DEFAULT;
        DialogBase base = DialogBase.builder(title)
                .canCloseWithEscape(opts.canCloseWithEscape())
                .pause(false)
                .afterAction(DialogBase.DialogAfterAction.CLOSE)
                .inputs(List.of(DialogInput.text(INPUT_KEY, prompt)
                        .initial(initial != null ? initial : "")
                        .maxLength(opts.maxLength())
                        .build()))
                .build();
        ActionButton submitBtn = ActionButton.builder(submitLabel)
                .action(DialogAction.customClick((view, audience) -> {
                    String value = view.getText(INPUT_KEY);
                    String clean = value != null ? value : "";
                    runOnEntity(plugin, player, () -> onSubmit.accept(clean));
                }, oneShotOptions(opts)))
                .build();
        ActionButton cancelBtn = buildCancelButton(plugin, player, cancelLabel, opts);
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
        showChoiceList(plugin, player, title, body, options, DialogOptions.DEFAULT, onSelect);
    }

    @Override
    public void showChoiceList(
            Plugin plugin,
            Player player,
            Component title,
            Component body,
            List<ChoiceOption> options,
            DialogOptions dialogOptions,
            Consumer<String> onSelect
    ) {
        if (options.isEmpty()) {
            return;
        }
        DialogOptions opts = dialogOptions != null ? dialogOptions : DialogOptions.DEFAULT;
        List<ActionButton> buttons = new ArrayList<>(options.size());
        List<ChoiceOption> choices = List.copyOf(options);
        var clicks = choiceClicks(plugin, player, choices.size(),
                opts.lifetime() == null ? Duration.ofMinutes(5) : opts.lifetime(),
                index -> onSelect.accept(choices.get(index).id()));
        for (int i = 0; i < choices.size(); i++) {
            buttons.add(ActionButton.builder(choices.get(i).label())
                    .action(DialogAction.staticAction(clicks.get(i))).build());
        }
        DialogBase base = DialogBase.builder(title)
                .canCloseWithEscape(opts.canCloseWithEscape())
                .pause(false)
                .afterAction(DialogBase.DialogAfterAction.CLOSE)
                .body(List.of(DialogBody.plainMessage(body)))
                .build();
        int cols = opts.columns() > 0 ? opts.columns() : (buttons.size() <= 4 ? 1 : 2);
        var multiBuilder = DialogType.multiAction(buttons).columns(cols);
        if (opts.onCancel() != null) {
            multiBuilder.exitAction(buildCancelButton(plugin, player, Component.text("Cancel"), opts));
        }
        Dialog dialog = Dialog.create(factory -> factory.empty()
                .base(base)
                .type(multiBuilder.build()));
        player.showDialog(dialog);
    }

    @Override
    public void showNumberInput(
            Plugin plugin,
            Player player,
            Component title,
            Component prompt,
            float min,
            float max,
            float initial,
            float step,
            Component submitLabel,
            Component cancelLabel,
            DialogOptions options,
            Consumer<Float> onSubmit
    ) {
        DialogOptions opts = options != null ? options : DialogOptions.DEFAULT;
        float clampedInit = Math.max(min, Math.min(max, initial));
        var inputBuilder = DialogInput.numberRange(INPUT_KEY, prompt, min, max).initial(clampedInit);
        if (step > 0.0f) {
            inputBuilder.step(step);
        }
        DialogBase base = DialogBase.builder(title)
                .canCloseWithEscape(opts.canCloseWithEscape())
                .pause(false)
                .afterAction(DialogBase.DialogAfterAction.CLOSE)
                .inputs(List.of(inputBuilder.build()))
                .build();
        ActionButton submitBtn = ActionButton.builder(submitLabel)
                .action(DialogAction.customClick((view, audience) -> {
                    Float val = view.getFloat(INPUT_KEY);
                    float resolved = val != null ? val : clampedInit;
                    runOnEntity(plugin, player, () -> onSubmit.accept(resolved));
                }, oneShotOptions(opts)))
                .build();
        ActionButton cancelBtn = buildCancelButton(plugin, player, cancelLabel, opts);
        Dialog dialog = Dialog.create(factory -> factory.empty().base(base).type(DialogType.confirmation(submitBtn, cancelBtn)));
        player.showDialog(dialog);
    }

    @Override
    public void showBooleanInput(
            Plugin plugin,
            Player player,
            Component title,
            Component prompt,
            boolean initial,
            Component submitLabel,
            Component cancelLabel,
            DialogOptions options,
            Consumer<Boolean> onSubmit
    ) {
        DialogOptions opts = options != null ? options : DialogOptions.DEFAULT;
        DialogBase base = DialogBase.builder(title)
                .canCloseWithEscape(opts.canCloseWithEscape())
                .pause(false)
                .afterAction(DialogBase.DialogAfterAction.CLOSE)
                .inputs(List.of(DialogInput.bool(INPUT_KEY, prompt).initial(initial).build()))
                .build();
        ActionButton submitBtn = ActionButton.builder(submitLabel)
                .action(DialogAction.customClick((view, audience) -> {
                    Boolean val = view.getBoolean(INPUT_KEY);
                    boolean resolved = val != null ? val : initial;
                    runOnEntity(plugin, player, () -> onSubmit.accept(resolved));
                }, oneShotOptions(opts)))
                .build();
        ActionButton cancelBtn = buildCancelButton(plugin, player, cancelLabel, opts);
        Dialog dialog = Dialog.create(factory -> factory.empty().base(base).type(DialogType.confirmation(submitBtn, cancelBtn)));
        player.showDialog(dialog);
    }

    @Override
    public void showForm(
            Plugin plugin,
            Player player,
            Component title,
            @Nullable Component body,
            List<FormField> fields,
            Component submitLabel,
            Component cancelLabel,
            DialogOptions options,
            Consumer<Map<String, Object>> onSubmit
    ) {
        DialogOptions opts = options != null ? options : DialogOptions.DEFAULT;
        List<DialogInput> inputs = new ArrayList<>(fields.size());
        for (FormField field : fields) {
            if (field instanceof TextField tf) {
                inputs.add(DialogInput.text(tf.key(), tf.label())
                        .initial(tf.initial() != null ? tf.initial() : "")
                        .maxLength(Math.max(1, tf.maxLength()))
                        .build());
            } else if (field instanceof NumberRangeField nf) {
                var nb = DialogInput.numberRange(nf.key(), nf.label(), nf.min(), nf.max())
                        .initial(Math.max(nf.min(), Math.min(nf.max(), nf.initial())));
                if (nf.step() > 0.0f) {
                    nb.step(nf.step());
                }
                inputs.add(nb.build());
            } else if (field instanceof BooleanField bf) {
                inputs.add(DialogInput.bool(bf.key(), bf.label()).initial(bf.initial()).build());
            } else if (field instanceof SelectField sf && !sf.options().isEmpty()) {
                List<SingleOptionDialogInput.OptionEntry> entries = new ArrayList<>(sf.options().size());
                boolean anyInitial = sf.options().stream().anyMatch(SelectOption::initial);
                for (int i = 0; i < sf.options().size(); i++) {
                    SelectOption opt = sf.options().get(i);
                    boolean init = opt.initial() || (!anyInitial && i == 0);
                    entries.add(SingleOptionDialogInput.OptionEntry.create(opt.id(), opt.label(), init));
                }
                inputs.add(DialogInput.singleOption(sf.key(), sf.label(), entries).build());
            }
        }
        DialogBase.Builder baseBuilder = DialogBase.builder(title)
                .canCloseWithEscape(opts.canCloseWithEscape())
                .pause(false)
                .afterAction(DialogBase.DialogAfterAction.CLOSE)
                .inputs(inputs);
        if (body != null) {
            baseBuilder.body(List.of(DialogBody.plainMessage(body)));
        }
        ActionButton submitBtn = ActionButton.builder(submitLabel)
                .action(DialogAction.customClick((view, audience) -> {
                    Map<String, Object> values = new LinkedHashMap<>();
                    for (FormField field : fields) {
                        if (field instanceof TextField tf) {
                            String v = view.getText(tf.key());
                            values.put(tf.key(), v != null ? v : (tf.initial() != null ? tf.initial() : ""));
                        } else if (field instanceof NumberRangeField nf) {
                            Float v = view.getFloat(nf.key());
                            values.put(nf.key(), v != null ? v : nf.initial());
                        } else if (field instanceof BooleanField bf) {
                            Boolean v = view.getBoolean(bf.key());
                            values.put(bf.key(), v != null ? v : bf.initial());
                        } else if (field instanceof SelectField sf) {
                            String v = view.getText(sf.key());
                            String fallback = sf.options().stream()
                                    .filter(SelectOption::initial)
                                    .map(SelectOption::id)
                                    .findFirst()
                                    .orElse(sf.options().isEmpty() ? "" : sf.options().getFirst().id());
                            values.put(sf.key(), v != null ? v : fallback);
                        }
                    }
                    runOnEntity(plugin, player, () -> onSubmit.accept(values));
                }, oneShotOptions(opts)))
                .build();
        ActionButton cancelBtn = buildCancelButton(plugin, player, cancelLabel, opts);
        Dialog dialog = Dialog.create(factory -> factory.empty().base(baseBuilder.build()).type(DialogType.confirmation(submitBtn, cancelBtn)));
        player.showDialog(dialog);
    }

    private static ActionButton buildCancelButton(Plugin plugin, Player player, Component label, DialogOptions opts) {
        ActionButton.Builder builder = ActionButton.builder(label);
        if (opts.onCancel() != null) {
            builder.action(DialogAction.customClick((view, audience) -> runOnEntity(plugin, player, opts.onCancel()), oneShotOptions(opts)));
        }
        return builder.build();
    }

    private static ClickCallback.Options oneShotOptions(DialogOptions opts) {
        Duration lifetime = opts != null && opts.lifetime() != null ? opts.lifetime() : Duration.ofMinutes(5);
        return ClickCallback.Options.builder()
                .uses(1)
                .lifetime(lifetime)
                .build();
    }

    private static void runOnEntity(Plugin plugin, Player player, Runnable task) {
        if (!plugin.isEnabled()) {
            return;
        }
        player.getScheduler().run(plugin, _ -> {
            if (plugin.isEnabled() && player.isOnline()) {
                task.run();
            }
        }, null);
    }
}
