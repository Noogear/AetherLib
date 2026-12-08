package com.aether.dialog;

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
 * Paper 26.3+ native {@link Dialog} implementation of {@link DialogPresenter}.
 */
public final class QuickDialogs implements DialogPresenter {

    private static final String INPUT_KEY = "input";
    private static final QuickDialogs PAPER = new QuickDialogs();
    private static final Map<Plugin, com.aether.runtime.scheduler.AetherScheduler> SCHEDULERS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private static com.aether.runtime.scheduler.AetherScheduler scheduler(Plugin plugin) {
        synchronized (SCHEDULERS) {
            return SCHEDULERS.computeIfAbsent(plugin, com.aether.runtime.scheduler.AetherScheduler::new);
        }
    }

    private QuickDialogs() {}

    public static QuickDialogs paper() { return PAPER; }

    public static Builder forPlayer(Plugin plugin, Player player, Component title) {
        return new Builder(plugin, player, title);
    }

    public static final class Builder {
        private final Plugin plugin;
        private final Player player;
        private final Component title;
        private Component body;
        private Component submit = Component.translatable("gui.done");
        private Component cancel = Component.translatable("gui.cancel");
        private Component next = Component.translatable("gui.continue");
        private Component back = Component.translatable("gui.back");
        private DialogOptions options = DialogOptions.DEFAULT;

        private Builder(Plugin plugin, Player player, Component title) {
            this.plugin = plugin;
            this.player = player;
            this.title = title;
        }

        public Builder body(Component body) { this.body = body; return this; }
        public Builder labels(Component submit, Component cancel) { this.submit = submit; this.cancel = cancel; return this; }
        public Builder wizardLabels(Component next, Component back) { this.next = next; this.back = back; return this; }
        public Builder options(DialogOptions options) { this.options = options; return this; }

        public void confirm(Runnable handler) {
            PAPER.showConfirm(plugin, player, title, body, submit, cancel, options, handler);
        }

        public void text(Component label, String initial, Consumer<String> handler) {
            PAPER.showTextInput(plugin, player, title, label, initial, submit, cancel, options, handler);
        }

        public void number(Component label, float min, float max, float initial, float step, Consumer<Float> handler) {
            PAPER.showNumberInput(plugin, player, title, label, min, max, initial, step, submit, cancel, options, handler);
        }

        public void choice(List<ChoiceOption> choices, Consumer<String> handler) {
            PAPER.showChoiceList(plugin, player, title, body, choices, options, handler);
        }

        public void form(List<FormField> fields, Consumer<Map<String, Object>> handler) {
            PAPER.showForm(plugin, player, title, body, fields, submit, cancel, options, handler);
        }

        public void wizard(List<WizardPage> pages, Consumer<Map<String, Object>> handler) {
            List<WizardPage> copy = List.copyOf(pages);
            if (copy.isEmpty()) throw new IllegalArgumentException("Wizard requires at least one page");
            var keys = new java.util.HashSet<String>();
            for (var page : copy) {
                for (var field : page.fields()) {
                    if (!keys.add(WireKeyNormalizer.normalize(field.key()))) {
                        throw new IllegalArgumentException("Duplicate wizard input " + field.key());
                    }
                }
            }
            wizardPage(copy, 0, new LinkedHashMap<>(), handler);
        }

        private void wizardPage(List<WizardPage> pages, int index, Map<String, Object> draft,
                                Consumer<Map<String, Object>> handler) {
            var page = pages.get(index);
            boolean first = index == 0;
            boolean last = index + 1 == pages.size();
            var fields = page.fields().stream()
                    .map(field -> restore(field, draft.get(WireKeyNormalizer.normalize(field.key()))))
                    .toList();
            List<FormField> schema = List.copyOf(fields);
            List<DialogInput> inputs = buildFormInputs(schema);
            DialogBase base = DialogBase.builder(page.title())
                    .canCloseWithEscape(options.canCloseWithEscape())
                    .pause(false)
                    .afterAction(last && first ? DialogBase.DialogAfterAction.CLOSE : DialogBase.DialogAfterAction.NONE)
                    .body(buildBodies(page.body(), options))
                    .inputs(inputs)
                    .build();
            AtomicBoolean fired = new AtomicBoolean();
            ActionButton submitBtn = ActionButton.builder(last ? submit : next)
                    .action(DialogAction.customClick((view, audience) -> {
                        if (!player.equals(audience)) return;
                        Map<String, Object> values = extractFormValues(schema, view);
                        if (values == null) return;
                        runOnceOnEntity(fired, plugin, player, () -> {
                            for (var entry : values.entrySet()) {
                                draft.put(WireKeyNormalizer.normalize(entry.getKey()), entry.getValue());
                            }
                            if (last) {
                                if (!first) player.closeDialog();
                                Map<String, Object> result = new LinkedHashMap<>();
                                for (var p : pages) {
                                    for (var f : p.fields()) {
                                        Object val = draft.get(WireKeyNormalizer.normalize(f.key()));
                                        if (val != null) result.put(f.key(), val);
                                    }
                                }
                                handler.accept(Map.copyOf(result));
                            } else {
                                wizardPage(pages, index + 1, draft, handler);
                            }
                        });
                    }, oneShotOptions(options)))
                    .build();
            ActionButton backOrCancelBtn = ActionButton.builder(first ? cancel : back)
                    .action(DialogAction.customClick((view, audience) -> {
                        if (!player.equals(audience)) return;
                        Map<String, Object> partial = first ? null : extractPartialValues(schema, view);
                        runOnceOnEntity(fired, plugin, player, () -> {
                            if (first) {
                                if (!last) player.closeDialog();
                                if (options.onCancel() != null) options.onCancel().run();
                            } else {
                                if (partial != null) draft.putAll(partial);
                                wizardPage(pages, index - 1, draft, handler);
                            }
                        });
                    }, oneShotOptions(options)))
                    .build();
            Dialog dialog = Dialog.create(factory -> factory.empty().base(base)
                    .type(DialogType.confirmation(submitBtn, backOrCancelBtn)));
            show(plugin, player, dialog, fired, options.lifetime());
        }
    }

    public record WizardPage(Component title, Component body, List<FormField> fields) {
        public WizardPage { fields = List.copyOf(fields); }
    }

    private static FormField restore(FormField field, Object value) {
        if (value == null) return field;
        return switch (field) {
            case TextField text -> new TextField(text.key(), text.label(), value.toString(), text.maxLength());
            case BooleanField toggle -> new BooleanField(toggle.key(), toggle.label(), (Boolean) value);
            case NumberRangeField number -> new NumberRangeField(number.key(), number.label(), number.min(), number.max(),
                    ((Number) value).floatValue(), number.step());
            case SelectField select -> new SelectField(select.key(), select.label(), select.options().stream()
                    .map(option -> new SelectOption(option.id(), option.label(), option.id().equals(value))).toList());
        };
    }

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
                .action(DialogAction.customClick((view, audience) -> {
                    if (player.equals(audience)) runOnceOnEntity(fired, plugin, player, onConfirm);
                }, oneShotOptions(opts)))
                .build();
        ActionButton noButton = buildCancelButton(fired, plugin, player, noLabel, opts);
        DialogBase base = DialogBase.builder(title)
                .canCloseWithEscape(opts.canCloseWithEscape())
                .pause(false)
                .afterAction(DialogBase.DialogAfterAction.CLOSE)
                .body(buildBodies(body, opts))
                .build();
        Dialog dialog = Dialog.create(factory -> factory.empty().base(base).type(DialogType.confirmation(yesButton, noButton)));
        show(plugin, player, dialog, fired, opts.lifetime());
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
                        .initial(clamp(initial, opts.maxLength()))
                        .maxLength(opts.maxLength())
                        .build()))
                .build();
        AtomicBoolean fired = new AtomicBoolean();
        ActionButton submitBtn = ActionButton.builder(submitLabel)
                .action(DialogAction.customClick((view, audience) -> {
                    if (!player.equals(audience)) return;
                    String value = view.getText(INPUT_KEY);
                    String clean = value != null ? value : "";
                    if (clean.length() > opts.maxLength()) return;
                    runOnceOnEntity(fired, plugin, player, () -> onSubmit.accept(clean));
                }, oneShotOptions(opts)))
                .build();
        ActionButton cancelBtn = buildCancelButton(fired, plugin, player, cancelLabel, opts);
        Dialog dialog = Dialog.create(factory -> factory.empty().base(base).type(DialogType.confirmation(submitBtn, cancelBtn)));
        show(plugin, player, dialog, fired, opts.lifetime());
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
                    if (PresentedDialogs.release(player.getUniqueId(), fired) && fired.compareAndSet(false, true)) {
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
        show(plugin, player, dialog, fired, opts.lifetime());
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
        if (!Float.isFinite(min) || !Float.isFinite(max) || !Float.isFinite(initial) || !Float.isFinite(step)) {
            throw new IllegalArgumentException("Quick dialog slider requires finite limits");
        }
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
                    if (!player.equals(audience)) return;
                    Float val = view.getFloat(INPUT_KEY);
                    float resolved = val != null ? val : clampedInit;
                    Float checked = validateSlider(resolved, min, max, step > 0.0f ? step : null);
                    if (checked == null) return;
                    runOnceOnEntity(fired, plugin, player, () -> onSubmit.accept(checked));
                }, oneShotOptions(opts)))
                .build();
        ActionButton cancelBtn = buildCancelButton(fired, plugin, player, cancelLabel, opts);
        Dialog dialog = Dialog.create(factory -> factory.empty().base(base).type(DialogType.confirmation(submitBtn, cancelBtn)));
        show(plugin, player, dialog, fired, opts.lifetime());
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
                    if (!player.equals(audience)) return;
                    Boolean val = view.getBoolean(INPUT_KEY);
                    boolean resolved = val != null ? val : initial;
                    runOnceOnEntity(fired, plugin, player, () -> onSubmit.accept(resolved));
                }, oneShotOptions(opts)))
                .build();
        ActionButton cancelBtn = buildCancelButton(fired, plugin, player, cancelLabel, opts);
        Dialog dialog = Dialog.create(factory -> factory.empty().base(base).type(DialogType.confirmation(submitBtn, cancelBtn)));
        show(plugin, player, dialog, fired, opts.lifetime());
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
        List<FormField> schema = List.copyOf(fields);
        List<DialogInput> inputs = buildFormInputs(schema);
        DialogBase.Builder baseBuilder = DialogBase.builder(title)
                .canCloseWithEscape(opts.canCloseWithEscape())
                .pause(false)
                .afterAction(DialogBase.DialogAfterAction.CLOSE)
                .body(buildBodies(body, opts))
                .inputs(inputs);
        AtomicBoolean fired = new AtomicBoolean();
        ActionButton submitBtn = ActionButton.builder(submitLabel)
                .action(DialogAction.customClick((view, audience) -> {
                    if (!player.equals(audience)) return;
                    Map<String, Object> values = extractFormValues(schema, view);
                    if (values == null) return;
                    runOnceOnEntity(fired, plugin, player, () -> onSubmit.accept(values));
                }, oneShotOptions(opts)))
                .build();
        ActionButton cancelBtn = buildCancelButton(fired, plugin, player, cancelLabel, opts);
        Dialog dialog = Dialog.create(factory -> factory.empty().base(baseBuilder.build()).type(DialogType.confirmation(submitBtn, cancelBtn)));
        show(plugin, player, dialog, fired, opts.lifetime());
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
        List<FormField> schema = List.copyOf(fields);
        List<DialogInput> inputs = buildFormInputs(schema);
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
                            if (!player.equals(audience)) return;
                            Map<String, Object> values = extractFormValues(schema, view);
                            if (values == null) return;
                            runOnceOnEntity(fired, plugin, player, () -> onAction.accept(qa.id(), values));
                        }, oneShotOptions(opts)))
                        .build());
            }
        }
        buttons.add(ActionButton.builder(submitLabel)
                .action(DialogAction.customClick((view, audience) -> {
                    if (!player.equals(audience)) return;
                    Map<String, Object> values = extractFormValues(schema, view);
                    if (values == null) return;
                    runOnceOnEntity(fired, plugin, player, () -> onAction.accept("submit", values));
                }, oneShotOptions(opts)))
                .build());
        int cols = opts.columns() > 0 ? opts.columns() : Math.min(3, Math.max(1, buttons.size()));
        var multi = DialogType.multiAction(buttons)
                .columns(cols)
                .exitAction(buildCancelButton(fired, plugin, player, cancelLabel, opts))
                .build();
        Dialog dialog = Dialog.create(factory -> factory.empty().base(base).type(multi));
        show(plugin, player, dialog, fired, opts.lifetime());
    }

    private static List<DialogBody> buildBodies(@Nullable Component body, DialogOptions opts) {
        List<DialogBody> bodies = new ArrayList<>(2);
        if (opts.itemPreview() != null) {
            var preview = opts.itemPreview();
            try {
                var itemBuilder = DialogBody.item(preview.item())
                        .showDecorations(preview.showDecorations())
                        .showTooltip(preview.showTooltip());
                if (preview.description() != null) {
                    itemBuilder.description(DialogBody.plainMessage(preview.description()));
                }
                bodies.add(itemBuilder.build());
            } catch (IllegalArgumentException | IllegalStateException ignored) {
                // Strict Paper validation can reject server-supplied stacks.
            }
        }
        if (body != null) {
            bodies.add(DialogBody.plainMessage(body));
        }
        return bodies;
    }

    private static List<DialogInput> buildFormInputs(List<FormField> fields) {
        List<DialogInput> inputs = new ArrayList<>(fields.size());
        var wires = new java.util.HashSet<String>();
        for (FormField field : fields) {
            String wire = WireKeyNormalizer.normalize(field.key());
            if (!wires.add(wire)) throw new IllegalArgumentException("Duplicate input key " + wire);
            if (field instanceof TextField tf) {
                inputs.add(DialogInput.text(wire, tf.label())
                        .initial(clamp(tf.initial(), Math.max(1, tf.maxLength())))
                        .maxLength(Math.max(1, tf.maxLength()))
                        .build());
            } else if (field instanceof NumberRangeField nf) {
                if (!Float.isFinite(nf.min()) || !Float.isFinite(nf.max())
                        || !Float.isFinite(nf.initial()) || !Float.isFinite(nf.step())) {
                    throw new IllegalArgumentException("Quick dialog slider requires finite limits: " + nf.key());
                }
                if (nf.min() >= nf.max()) {
                    continue;
                } else {
                    var nb = DialogInput.numberRange(wire, nf.label(), nf.min(), nf.max())
                            .initial(Math.max(nf.min(), Math.min(nf.max(), nf.initial())));
                    if (nf.step() > 0.0f) {
                        nb.step(nf.step());
                    }
                    inputs.add(nb.build());
                }
            } else if (field instanceof BooleanField bf) {
                inputs.add(DialogInput.bool(wire, bf.label()).initial(bf.initial()).build());
            } else if (field instanceof SelectField sf && !sf.options().isEmpty()) {
                List<SingleOptionDialogInput.OptionEntry> entries = new ArrayList<>(sf.options().size());
                String initial = sf.options().stream().filter(SelectOption::initial).findFirst().orElse(sf.options().getFirst()).id();
                var ids = new java.util.HashSet<String>();
                for (int i = 0; i < sf.options().size(); i++) {
                    SelectOption opt = sf.options().get(i);
                    if (!ids.add(opt.id())) throw new IllegalArgumentException("Duplicate choice ID " + opt.id());
                    entries.add(SingleOptionDialogInput.OptionEntry.create(opt.id(), opt.label(), opt.id().equals(initial)));
                }
                inputs.add(DialogInput.singleOption(wire, sf.label(), entries).build());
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
            String wire = WireKeyNormalizer.normalize(field.key());
            if (field instanceof TextField tf) {
                String v = view.getText(wire);
                if (v != null && v.length() > Math.max(1, tf.maxLength())) return null;
                values.put(tf.key(), v != null ? v : clamp(tf.initial(), Math.max(1, tf.maxLength())));
            } else if (field instanceof NumberRangeField nf) {
                if (nf.min() >= nf.max()) {
                    values.put(nf.key(), nf.min());
                } else {
                    Float v = view.getFloat(wire);
                    Float checked = v == null ? null : validateSlider(v, nf.min(), nf.max(), nf.step() > 0.0f ? nf.step() : null);
                    if (checked == null) return null;
                    values.put(nf.key(), checked);
                }
            } else if (field instanceof BooleanField bf) {
                Boolean v = view.getBoolean(wire);
                values.put(bf.key(), v != null ? v : bf.initial());
            } else if (field instanceof SelectField sf) {
                String v = sf.options().isEmpty() ? null : view.getText(wire);
                if (v != null && sf.options().stream().noneMatch(option -> option.id().equals(v))) return null;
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
            builder.action(DialogAction.customClick((view, audience) -> {
                if (player.equals(audience)) runOnceOnEntity(fired, plugin, player, opts.onCancel());
            }, oneShotOptions(opts)));
        }
        return builder.build();
    }

    private static void runOnceOnEntity(AtomicBoolean fired, Plugin plugin, Player player, Runnable task) {
        var id = player.getUniqueId();
        if (!PresentedDialogs.owns(id, fired) || !fired.compareAndSet(false, true)) return;
        runOnEntity(plugin, player, () -> {
            if (PresentedDialogs.release(id, fired)) task.run();
        });
    }
    private static ClickCallback.Options oneShotOptions(DialogOptions opts) {
        Duration lifetime = opts != null && opts.lifetime() != null ? opts.lifetime() : Duration.ofMinutes(5);
        return ClickCallback.Options.builder()
                .uses(1)
                .lifetime(lifetime)
                .build();
    }

    private static @Nullable Float validateSlider(float raw, float min, float max, @Nullable Float step) {
        if (!Float.isFinite(raw)) return null;
        double start = Double.parseDouble(Float.toString(min));
        double end = Double.parseDouble(Float.toString(max));
        double number = Double.parseDouble(Float.toString(raw));
        double epsilon = Math.max(1e-6, Math.ulp(raw));
        if (number < start - epsilon || number > end + epsilon) return null;
        if (step != null && Math.abs(number - end) > epsilon) {
            double spacing = Double.parseDouble(Float.toString(step));
            double count = (number - start) / spacing;
            if (Math.abs(count - Math.rint(count)) * spacing > epsilon) return null;
        }
        return (float) Math.clamp(number, start, end);
    }

    private static Map<String, Object> extractPartialValues(
            List<FormField> fields,
            io.papermc.paper.dialog.DialogResponseView view
    ) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (FormField field : fields) {
            String wire = WireKeyNormalizer.normalize(field.key());
            if (field instanceof TextField tf) {
                String v = view.getText(wire);
                if (v != null) values.put(wire, clamp(v, Math.max(1, tf.maxLength())));
            } else if (field instanceof NumberRangeField nf && nf.min() < nf.max()) {
                Float v = view.getFloat(wire);
                if (v != null && Float.isFinite(v)) values.put(wire, Math.clamp(v, nf.min(), nf.max()));
            } else if (field instanceof BooleanField) {
                Boolean v = view.getBoolean(wire);
                if (v != null) values.put(wire, v);
            } else if (field instanceof SelectField sf && !sf.options().isEmpty()) {
                String v = view.getText(wire);
                if (v != null && sf.options().stream().anyMatch(o -> o.id().equals(v))) values.put(wire, v);
            }
        }
        return values;
    }

    private static void runOnEntity(Plugin plugin, Player player, Runnable task) {
        if (!plugin.isEnabled()) {
            return;
        }
        scheduler(plugin).runForEntity(player, () -> {
            if (plugin.isEnabled() && player.isOnline()) {
                task.run();
            }
        }, null);
    }

    private static String clamp(String value, int maxLength) {
        if (value == null) return "";
        if (value.length() <= maxLength) return value;
        int end = Character.isHighSurrogate(value.charAt(maxLength - 1)) ? maxLength - 1 : maxLength;
        return value.substring(0, end);
    }

    private static void show(Plugin plugin, Player player, Dialog dialog, AtomicBoolean fired, Duration lifetime) {
        var sched = scheduler(plugin);
        Duration effectiveLifetime = lifetime != null ? lifetime : Duration.ofMinutes(5);
        sched.runHereOrForEntity(player, () -> {
            if (!player.isOnline() || !plugin.isEnabled()) return;
            var id = player.getUniqueId();
            PresentedDialogs.show(id, fired);
            sched.runForEntityLater(player, () -> PresentedDialogs.release(id, fired),
                    () -> PresentedDialogs.release(id, fired), Math.max(1L, (effectiveLifetime.toMillis() + 49L) / 50L));
            player.showDialog(dialog);
        }, null);
    }
}
