package com.aether.dialog;

import com.aether.dialog.DialogPresenter.BooleanField;
import com.aether.dialog.DialogPresenter.DialogOptions;
import com.aether.dialog.DialogPresenter.FormField;
import com.aether.dialog.DialogPresenter.NumberRangeField;
import com.aether.dialog.DialogPresenter.SelectField;
import com.aether.dialog.DialogPresenter.SelectOption;
import com.aether.dialog.DialogPresenter.TextField;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput;
import net.kyori.adventure.text.Component;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Form input construction, response extraction, slider validation, and body-preview helpers
 * extracted from {@link QuickDialogs}.
 */
final class QuickDialogFormHelper {

    private QuickDialogFormHelper() {}

    static FormField restore(FormField field, @Nullable Object value) {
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

    static List<DialogBody> buildBodies(@Nullable Component body, DialogOptions opts) {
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
            } catch (IllegalArgumentException | IllegalStateException ignored) {}
        }
        if (body != null) bodies.add(DialogBody.plainMessage(body));
        return bodies;
    }

    static List<DialogInput> buildFormInputs(List<FormField> fields) {
        List<DialogInput> inputs = new ArrayList<>(fields.size());
        var wires = new HashSet<String>();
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
                if (nf.min() >= nf.max()) continue;
                var nb = DialogInput.numberRange(wire, nf.label(), nf.min(), nf.max())
                        .initial(Math.max(nf.min(), Math.min(nf.max(), nf.initial())));
                if (nf.step() > 0.0f) nb.step(nf.step());
                inputs.add(nb.build());
            } else if (field instanceof BooleanField bf) {
                inputs.add(DialogInput.bool(wire, bf.label()).initial(bf.initial()).build());
            } else if (field instanceof SelectField sf && !sf.options().isEmpty()) {
                List<SingleOptionDialogInput.OptionEntry> entries = new ArrayList<>(sf.options().size());
                String initial = sf.options().stream().filter(SelectOption::initial).findFirst().orElse(sf.options().getFirst()).id();
                var ids = new HashSet<String>();
                for (SelectOption opt : sf.options()) {
                    if (!ids.add(opt.id())) throw new IllegalArgumentException("Duplicate choice ID " + opt.id());
                    entries.add(SingleOptionDialogInput.OptionEntry.create(opt.id(), opt.label(), opt.id().equals(initial)));
                }
                inputs.add(DialogInput.singleOption(wire, sf.label(), entries).build());
            }
        }
        return inputs;
    }

    static @Nullable Map<String, Object> extractFormValues(List<FormField> fields, DialogResponseView view) {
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
                if (v != null && sf.options().stream().noneMatch(o -> o.id().equals(v))) return null;
                String fallback = sf.options().stream()
                        .filter(SelectOption::initial).map(SelectOption::id).findFirst()
                        .orElse(sf.options().isEmpty() ? "" : sf.options().getFirst().id());
                values.put(sf.key(), v != null ? v : fallback);
            }
        }
        return values;
    }

    static Map<String, Object> extractPartialValues(List<FormField> fields, DialogResponseView view) {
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

    static @Nullable Float validateSlider(float raw, float min, float max, @Nullable Float step) {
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

    static String clamp(@Nullable String value, int maxLength) {
        if (value == null) return "";
        if (value.length() <= maxLength) return value;
        int end = Character.isHighSurrogate(value.charAt(maxLength - 1)) ? maxLength - 1 : maxLength;
        return value.substring(0, end);
    }
}
