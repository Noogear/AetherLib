package com.aether.dialog;

import com.aether.dialog.FormValidationPipeline.InputLimits;
import com.aether.dialog.FormValidationPipeline.Kind;
import com.aether.dialog.FormValidationPipeline.Wire;
import com.aether.dialog.ast.DialogSpec.*;
import com.aether.text.TagArgs;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput.OptionEntry;
import io.papermc.paper.registry.data.dialog.input.TextDialogInput.MultilineOptions;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Input widget and item-body rendering helper extracted from {@link PaperDialogRenderer}.
 */
final class PaperDialogInputRenderer {

    private record Choice(String id, Component label, boolean initial) {}

    private final PaperDialogRenderer renderer;
    private final Map<String, List<DialogRegistry.Option>> choices = new HashMap<>();

    PaperDialogInputRenderer(PaperDialogRenderer renderer) {
        this.renderer = renderer;
    }

    DialogBody renderItem(ItemBody item, Map<String, Object> values) {
        String reference = item.itemRef() == null ? "" : item.itemRef().raw();
        Object candidate = renderer.resolve(reference.startsWith("{") && reference.endsWith("}")
                ? reference.substring(1, reference.length() - 1) : reference, values);
        ItemStack stack = candidate instanceof ItemStack supplied ? supplied : null;
        var ctx = renderer.context();
        if (stack == null && ctx.player() != null) {
            stack = switch (item.slot()) {
                case "mainhand" -> ctx.player().getInventory().getItemInMainHand();
                case "offhand" -> ctx.player().getInventory().getItemInOffHand();
                default -> null;
            };
        }
        if ((stack == null || stack.isEmpty()) && item.display() != null) {
            var messages = renderer.registry().messages();
            java.util.function.UnaryOperator<String> expander = messages == null ? null
                    : raw -> DialogTemplate.expandLang(raw, renderer.locale(), messages, 0);
            var vars = new LinkedHashMap<String, String>(renderer.withRow(values).variables());
            TagResolver resolver = vars.isEmpty() ? TagResolver.empty() : TagArgs.fromMap(vars);
            stack = ctx.compiled.item(item).renderLocalized(ctx.player(), ctx.player(), renderer.locale(), null, expander, resolver);
        }
        if (stack != null && !stack.isEmpty()) {
            try { return itemBody(item, stack.clone(), values); }
            catch (IllegalArgumentException | IllegalStateException ignored) {}
        }
        if (item.emptyFallback().equalsIgnoreCase("hide")) return null;
        Material fallback = Material.matchMaterial(item.emptyFallback());
        if (fallback == null || fallback.isAir()) return null;
        try { return itemBody(item, ItemStack.of(fallback), values); }
        catch (IllegalArgumentException | IllegalStateException ignored) { return null; }
    }

    private DialogBody itemBody(ItemBody item, ItemStack stack, Map<String, Object> row) {
        var builder = DialogBody.item(stack).showDecorations(item.decorations()).showTooltip(item.tooltip())
                .width(item.width()).height(item.height());
        if (item.description() != null) builder.description(DialogBody.plainMessage(renderer.text(item.description(), row)));
        return builder.build();
    }

    void renderInput(Input input) {
        var field = input.field();
        var ctx = renderer.context();
        if (!PaperDialogRenderer.allows(field.gate(), ctx)) return;
        String key = field.key();
        Component label = renderer.text(field.label(), Map.of());
        switch (input) {
            case TextInput node -> {
                String initial = initial(key, node.initial());
                int maxLength = node.maxLength();
                if (node.lengthOverride() != null) {
                    try { maxLength = Math.clamp(Integer.parseInt(renderer.plain(node.lengthOverride())), Math.max(1, node.minLength()), 32767); }
                    catch (NumberFormatException ignored) {}
                }
                if (initial.length() > maxLength) {
                    int end = maxLength;
                    if (Character.isHighSurrogate(initial.charAt(end - 1))) end--;
                    initial = initial.substring(0, end);
                }
                var builder = DialogInput.text(key, label).width(field.width()).labelVisible(field.labelVisible())
                        .initial(initial).maxLength(maxLength);
                if (node.lines() != null || node.height() != null) builder.multiline(MultilineOptions.create(node.lines(), node.height()));
                renderer.inputs().add(builder.build());
                Object scale = node.scaleInput() == null ? null : ctx.value(unwrapToken(node.scale().raw()));
                renderer.limits().add(FormValidationPipeline.text(node, maxLength, renderer.plain(node.expected()),
                        renderer.plain(node.min()), renderer.plain(node.max()), renderer.plain(node.available()),
                        node.scaleInput() == null ? renderer.plain(node.scale()) : null,
                        scale instanceof Map<?, ?> table ? Map.copyOf(table) : Map.of()));
                renderer.markTextInput();
            }
            case Toggle node -> {
                renderer.inputs().add(DialogInput.bool(key, label).initial(Boolean.parseBoolean(initial(key, node.initial())))
                        .onTrue(node.onTrue()).onFalse(node.onFalse()).build());
                renderer.limits().add(FormValidationPipeline.toggle(field));
            }
            case Slider node -> {
                Float min = number(renderer.plain(node.min()));
                Float max = number(renderer.plain(node.max()));
                if (min == null || max == null || min >= max) return;
                Float initial = number(initial(key, node.initial()));
                Float step = number(renderer.plain(node.step()));
                if (step != null && step <= 0) step = null;
                renderer.inputs().add(DialogInput.numberRange(key, label, min, max).width(field.width()).labelFormat(node.labelFormat())
                        .initial(initial == null ? null : Math.clamp(initial, min, max)).step(step).build());
                renderer.limits().add(FormValidationPipeline.slider(field, min, max, step));
            }
            case Select node -> {
                var available = optionValues(node.options(), node.source());
                if (available.isEmpty()) {
                    if (node.errorOnEmpty()) {
                        renderer.body().add(DialogBody.plainMessage(DialogMessages.resolveError(
                                renderer.registry().messages(), ctx.player(), renderer.locale(), field.error(),
                                k -> renderer.resolve(k, Map.of())), 200));
                        renderer.limits().add(new InputLimits(field, List.of(), _ -> {
                            throw new IllegalArgumentException(DialogMessages.KEY_EMPTY_OPTIONS);
                        }));
                    }
                    return;
                }
                if (ctx.session != null) {
                    Map<String, Component> labelMap = new LinkedHashMap<>();
                    available.forEach((id, choice) -> labelMap.put(id, choice.label()));
                    ctx.session.optionLabels.put(key, Map.copyOf(labelMap));
                }
                var configured = initial(key, node.initial());
                if (configured == null || !available.containsKey(configured)) {
                    configured = available.values().stream().filter(Choice::initial).findFirst().map(Choice::id).orElse(null);
                }
                List<OptionEntry> entries = new ArrayList<>();
                for (var choice : available.values()) entries.add(OptionEntry.create(choice.id(), choice.label(), choice.id().equals(configured)));
                renderer.inputs().add(DialogInput.singleOption(key, label, entries).width(field.width()).labelVisible(field.labelVisible()).build());
                renderer.limits().add(FormValidationPipeline.select(field, Set.copyOf(available.keySet())));
            }
            case MultiOption node -> {
                var available = optionValues(node.options(), node.source());
                if (available.isEmpty()) {
                    if (node.min() > 0) {
                        renderer.body().add(DialogBody.plainMessage(DialogMessages.resolveError(
                                renderer.registry().messages(), ctx.player(), renderer.locale(), field.error(),
                                k -> renderer.resolve(k, Map.of())), 200));
                        renderer.limits().add(new InputLimits(field, List.of(), _ -> {
                            throw new IllegalArgumentException(DialogMessages.KEY_EMPTY_OPTIONS);
                        }));
                    }
                    return;
                }
                List<Wire> wires = new ArrayList<>();
                Object saved = renderer.draft().get(key);
                int index = 0;
                for (var option : available.values()) {
                    String wire;
                    do wire = key + "__" + index++;
                    while (renderer.wireKeys().contains(wire));
                    renderer.wireKeys().add(wire);
                    wires.add(new Wire(wire, Kind.BOOLEAN));
                    boolean initial = saved instanceof List<?> selected ? selected.contains(option.id()) : option.initial();
                    renderer.inputs().add(DialogInput.bool(wire, option.label()).initial(initial).build());
                }
                renderer.limits().add(FormValidationPipeline.multi(field, List.copyOf(wires), List.copyOf(available.keySet()), node.min(), node.max()));
            }
        }
        renderer.wireKeys().add(key);
    }

    private Map<String, Choice> optionValues(List<Option> constants, Source source) {
        Map<String, Choice> result = new LinkedHashMap<>();
        for (var option : constants) result.put(option.id(), new Choice(option.id(), renderer.text(option.label(), Map.of()), option.initial()));
        if (source != null) {
            for (var option : choices.computeIfAbsent(source.id(), id -> renderer.registry().options(id, renderer.context()))) {
                result.putIfAbsent(option.id(), new Choice(option.id(), option.label(), option.initial()));
            }
        }
        return result;
    }

    private String initial(String key, DialogTemplate fallback) {
        var value = renderer.draft().get(key);
        return value == null ? renderer.plain(fallback) : value.toString();
    }

    private static String unwrapToken(String raw) {
        return raw.length() >= 3 && raw.charAt(0) == '{' && raw.charAt(raw.length() - 1) == '}'
                ? raw.substring(1, raw.length() - 1) : raw;
    }

    private static Float number(String raw) {
        if (raw == null) return null;
        try {
            float result = Float.parseFloat(raw);
            return Float.isFinite(result) ? result : null;
        } catch (NumberFormatException ignored) { return null; }
    }
}
