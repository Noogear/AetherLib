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
import java.util.concurrent.atomic.AtomicBoolean;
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
        AtomicBoolean fired = new AtomicBoolean();
        ActionButton yesButton = ActionButton.builder(yesLabel)
                .action(DialogAction.customClick((view, audience) -> runOnceOnEntity(fired, plugin, player, onConfirm), oneShotOptions(opts)))
                .build();
        ActionButton noButton = buildCancelButton(fired, plugin, player, noLabel, opts);
        DialogBase base = DialogBase.builder(title)
                .canCloseWithEscape(opts.canCloseWithEscape())
                .pause(false)
                .afterAction(DialogBase.DialogAfterAction.CLOSE)
                .body(buildBodies(body, opts))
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
                .body(buildBodies(null, opts))
                .inputs(List.of(DialogInput.text(INPUT_KEY, prompt)
                        .initial(initial != null ? initial : "")
                        .maxLength(opts.maxLength())
                        .build()))
                .build();
        AtomicBoolean fired = new AtomicBoolean();
        ActionButton submitBtn = ActionButton.builder(submitLabel)
                .action(DialogAction.customClick((view, audience) -> {
                    String value = view.getText(INPUT_KEY);
                    String clean = value != null ? value : "";
                    runOnceOnEntity(fired, plugin, player, () -> onSubmit.accept(clean));
                }, oneShotOptions(opts)))
                .build();
        ActionButton cancelBtn = buildCancelButton(fired, plugin, player, cancelLabel, opts);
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
        AtomicBoolean fired = new AtomicBoolean();
        List<ChoiceOption> choices = List.copyOf(options);
        var clicks = choiceClicks(plugin, player, choices.size(),
                opts.lifetime() == null ? Duration.ofMinutes(5) : opts.lifetime(),
                index -> {
                    if (fired.compareAndSet(false, true)) {
                        onSelect.accept(choices.get(index).id());
                    }
                });
        for (int i = 0; i < choices.size(); i++) {
            buttons.add(ActionButton.builder(choices.get(i).label())
                    .action(DialogAction.staticAction(clicks.get(i))).build());
        }
        DialogBase base = DialogBase.builder(title)
                .canCloseWithEscape(opts.canCloseWithEscape())
                .pause(false)
                .afterAction(DialogBase.DialogAfterAction.CLOSE)
                .body(buildBodies(body, opts))
                .build();
        int cols = opts.columns() > 0 ? opts.columns() : (buttons.size() <= 4 ? 1 : 2);
        var multiBuilder = DialogType.multiAction(buttons).columns(cols);
        if (opts.onCancel() != null) {
            multiBuilder.exitAction(buildCancelButton(fired, plugin, player, Component.translatable("gui.cancel"), opts));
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
        if (min >= max) {
            showConfirm(plugin, player, title, prompt, submitLabel, cancelLabel, opts, () -> onSubmit.accept(min));
            return;
        }
        float clampedInit = Math.max(min, Math.min(max, initial));
        var inputBuilder = DialogInput.numberRange(INPUT_KEY, prompt, min, max).initial(clampedInit);
        if (step > 0.0f) {
            inputBuilder.step(step);
        }
        DialogBase base = DialogBase.builder(title)
                .canCloseWithEscape(opts.canCloseWithEscape())
                .pause(false)
                .afterAction(DialogBase.DialogAfterAction.CLOSE)
                .body(buildBodies(null, opts))
                .inputs(List.of(inputBuilder.build()))
                .build();
        AtomicBoolean fired = new AtomicBoolean();
        ActionButton submitBtn = ActionButton.builder(submitLabel)
                .action(DialogAction.customClick((view, audience) -> {
                    Float val = view.getFloat(INPUT_KEY);
                    float resolved = val != null ? val : clampedInit;
                    runOnceOnEntity(fired, plugin, player, () -> onSubmit.accept(resolved));
                }, oneShotOptions(opts)))
                .build();
        ActionButton cancelBtn = buildCancelButton(fired, plugin, player, cancelLabel, opts);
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
                .body(buildBodies(null, opts))
                .inputs(List.of(DialogInput.bool(INPUT_KEY, prompt).initial(initial).build()))
                .build();
        AtomicBoolean fired = new AtomicBoolean();
        ActionButton submitBtn = ActionButton.builder(submitLabel)
                .action(DialogAction.customClick((view, audience) -> {
                    Boolean val = view.getBoolean(INPUT_KEY);
                    boolean resolved = val != null ? val : initial;
                    runOnceOnEntity(fired, plugin, player, () -> onSubmit.accept(resolved));
                }, oneShotOptions(opts)))
                .build();
        ActionButton cancelBtn = buildCancelButton(fired, plugin, player, cancelLabel, opts);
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
        List<DialogInput> inputs = buildFormInputs(fields);
        DialogBase.Builder baseBuilder = DialogBase.builder(title)
                .canCloseWithEscape(opts.canCloseWithEscape())
                .pause(false)
                .afterAction(DialogBase.DialogAfterAction.CLOSE)
                .body(buildBodies(body, opts))
                .inputs(inputs);
        AtomicBoolean fired = new AtomicBoolean();
        ActionButton submitBtn = ActionButton.builder(submitLabel)
                .action(DialogAction.customClick((view, audience) -> {
                    Map<String, Object> values = extractFormValues(fields, view);
                    runOnceOnEntity(fired, plugin, player, () -> onSubmit.accept(values));
                }, oneShotOptions(opts)))
                .build();
        ActionButton cancelBtn = buildCancelButton(fired, plugin, player, cancelLabel, opts);
        Dialog dialog = Dialog.create(factory -> factory.empty().base(baseBuilder.build()).type(DialogType.confirmation(submitBtn, cancelBtn)));
        player.showDialog(dialog);
    }

    @Override
    public void showActionForm(
            Plugin plugin,
            Player player,
            Component title,
            @Nullable Component body,
            List<FormField> fields,
            List<QuickAction> quickActions,
            Component submitLabel,
            Component cancelLabel,
            DialogOptions options,
            java.util.function.BiConsumer<String, Map<String, Object>> onAction
    ) {
        DialogOptions opts = options != null ? options : DialogOptions.DEFAULT;
        List<DialogInput> inputs = buildFormInputs(fields);
        DialogBase base = DialogBase.builder(title)
                .canCloseWithEscape(opts.canCloseWithEscape())
                .pause(false)
                .afterAction(DialogBase.DialogAfterAction.CLOSE)
                .body(buildBodies(body, opts))
                .inputs(inputs)
                .build();
        AtomicBoolean fired = new AtomicBoolean();
        List<ActionButton> buttons = new ArrayList<>((quickActions != null ? quickActions.size() : 0) + 1);
        if (quickActions != null) {
            for (QuickAction qa : quickActions) {
                buttons.add(ActionButton.builder(qa.label())
                        .action(DialogAction.customClick((view, audience) -> {
                            Map<String, Object> values = extractFormValues(fields, view);
                            runOnceOnEntity(fired, plugin, player, () -> onAction.accept(qa.id(), values));
                        }, oneShotOptions(opts)))
                        .build());
            }
        }
        buttons.add(ActionButton.builder(submitLabel)
                .action(DialogAction.customClick((view, audience) -> {
                    Map<String, Object> values = extractFormValues(fields, view);
                    runOnceOnEntity(fired, plugin, player, () -> onAction.accept("submit", values));
                }, oneShotOptions(opts)))
                .build());
        int cols = opts.columns() > 0 ? opts.columns() : Math.min(3, Math.max(1, buttons.size()));
        var multi = DialogType.multiAction(buttons)
                .columns(cols)
                .exitAction(buildCancelButton(fired, plugin, player, cancelLabel, opts))
                .build();
        Dialog dialog = Dialog.create(factory -> factory.empty().base(base).type(multi));
        player.showDialog(dialog);
    }

    private static List<DialogBody> buildBodies(@Nullable Component body, DialogOptions opts) {
        List<DialogBody> bodies = new ArrayList<>(2);
        if (opts.itemPreview() != null) {
            var preview = opts.itemPreview();
            var itemBuilder = DialogBody.item(preview.item())
                    .showDecorations(preview.showDecorations())
                    .showTooltip(preview.showTooltip());
            if (preview.description() != null) {
                itemBuilder.description(DialogBody.plainMessage(preview.description()));
            }
            bodies.add(itemBuilder.build());
        }
        if (body != null) {
            bodies.add(DialogBody.plainMessage(body));
        }
        return bodies;
    }

    private static List<DialogInput> buildFormInputs(List<FormField> fields) {
        List<DialogInput> inputs = new ArrayList<>(fields.size());
        for (FormField field : fields) {
            if (field instanceof TextField tf) {
                inputs.add(DialogInput.text(tf.key(), tf.label())
                        .initial(tf.initial() != null ? tf.initial() : "")
                        .maxLength(Math.max(1, tf.maxLength()))
                        .build());
            } else if (field instanceof NumberRangeField nf) {
                if (nf.min() >= nf.max()) {
                    inputs.add(DialogInput.text(nf.key(), nf.label())
                            .initial(Float.toString(nf.min()))
                            .maxLength(32)
                            .build());
                } else {
                    var nb = DialogInput.numberRange(nf.key(), nf.label(), nf.min(), nf.max())
                            .initial(Math.max(nf.min(), Math.min(nf.max(), nf.initial())));
                    if (nf.step() > 0.0f) {
                        nb.step(nf.step());
                    }
                    inputs.add(nb.build());
                }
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
        return inputs;
    }

    private static Map<String, Object> extractFormValues(
            List<FormField> fields,
            io.papermc.paper.dialog.DialogResponseView view
    ) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (FormField field : fields) {
            if (field instanceof TextField tf) {
                String v = view.getText(tf.key());
                values.put(tf.key(), v != null ? v : (tf.initial() != null ? tf.initial() : ""));
            } else if (field instanceof NumberRangeField nf) {
                Float v = nf.min() >= nf.max() ? null : view.getFloat(nf.key());
                if (v == null && nf.min() >= nf.max()) {
                    String raw = view.getText(nf.key());
                    try {
                        v = raw != null ? Float.parseFloat(raw.trim()) : nf.min();
                    } catch (NumberFormatException ignored) {
                        v = nf.min();
                    }
                }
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
        return values;
    }

    private static ActionButton buildCancelButton(AtomicBoolean fired, Plugin plugin, Player player, Component label, DialogOptions opts) {
        ActionButton.Builder builder = ActionButton.builder(label);
        if (opts.onCancel() != null) {
            builder.action(DialogAction.customClick((view, audience) -> runOnceOnEntity(fired, plugin, player, opts.onCancel()), oneShotOptions(opts)));
        }
        return builder.build();
    }

    private static void runOnceOnEntity(AtomicBoolean fired, Plugin plugin, Player player, Runnable task) {
        if (fired.compareAndSet(false, true)) {
            runOnEntity(plugin, player, task);
        }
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
