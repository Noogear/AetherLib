package com.aether.dialog;

import com.aether.dialog.FormValidationPipeline.InputLimits;
import com.aether.dialog.FormValidationPipeline.Kind;
import com.aether.dialog.FormValidationPipeline.Wire;
import com.aether.dialog.ast.DialogSpec.*;
import com.aether.text.TagArgs;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.DialogBase.DialogAfterAction;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput.OptionEntry;
import io.papermc.paper.registry.data.dialog.input.TextDialogInput.MultilineOptions;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import io.papermc.paper.registry.keys.tags.DialogTagKeys;
import io.papermc.paper.registry.set.RegistrySet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

final class PaperDialogRenderer {
    record Rendered(DialogBase base, DialogType type, boolean hasTextInput) {
        Dialog dialog() { return Dialog.create(factory -> factory.empty().base(base).type(type)); }
    }

    private final DialogRegistry registry;
    private final DialogRegistry.Snapshot snapshot;
    private final DialogActionContext context;
    private final Locale locale;
    private final DialogSessionManager.View view;
    private final boolean nested;
    private final ClickCallback.Options cachedCallbackOptions;
    private final List<DialogInput> inputs = new ArrayList<>();
    private final List<InputLimits> limits = new ArrayList<>();
    private final List<DialogBody> body = new ArrayList<>();
    private final Set<String> wireKeys = new HashSet<>();
    private final Map<String, List<Map<String, Object>>> rows = new HashMap<>();
    private final Map<String, List<DialogRegistry.Option>> choices = new HashMap<>();
    private final Map<String, Object> pagination = new HashMap<>();
    private final Map<String, Object> draft;
    private boolean textInput;
    private boolean hasNative;
    private boolean hasCallback;

    PaperDialogRenderer(DialogRegistry registry, DialogRegistry.Snapshot snapshot, DialogActionContext context,
                        Locale locale, DialogSessionManager.View view) {
        this(registry, snapshot, context, locale, view, false);
    }

    PaperDialogRenderer(DialogRegistry registry, DialogRegistry.Snapshot snapshot, DialogActionContext context,
                        Locale locale, DialogSessionManager.View view, boolean nested) {
        this.registry = registry;
        this.snapshot = snapshot;
        this.context = context;
        this.locale = locale;
        this.view = view;
        this.nested = nested;
        this.cachedCallbackOptions = view == null ? null : ClickCallback.Options.builder()
                .uses(1).lifetime(context.compiled.spec().options().lifetime()).build();
        this.draft = context.session == null ? Map.of() : context.session.draft;
    }

    Rendered render(String pageId) {
        var spec = context.compiled.spec();
        var options = spec.options();
        var page = spec.pages().get(pageId);
        if (context.session != null && !nested) context.session.optionLabels.clear();
        preloadPagination(page);
        page.inputs().forEach(input -> wireKeys.add(input.field().key()));
        page.inputs().forEach(this::input);
        if (context.session != null && context.session.error != null) {
            body.add(DialogBody.plainMessage(text(options.errorFormat(), Map.of("error", context.session.error)), 200));
        }
        append(page.body(), Map.of());
        var type = type(page, options);
        var base = DialogBase.create(text(spec.title(), Map.of()), nullableText(spec.externalTitle(), Map.of()),
                options.escape() && !options.atomic(), options.pause(), after(options.after()), body, inputs);
        return new Rendered(base, type, textInput);
    }

    private void preloadPagination(Page page) {
        if (context.session == null) return;
        preloadBodySources(page.body());
        for (var candidate : page.buttons()) {
            var selected = variant(candidate, candidate.variants(), Map.of());
            if (selected.source() != null) pageRows(selected.source());
        }
    }

    private void preloadBodySources(List<Body> nodes) {
        for (var node : nodes) {
            if (!allows(node.gate(), context)) continue;
            switch (node) {
                case TextBody text -> {
                    var selected = variant(text, text.variants(), Map.of());
                    if (selected.source() != null) pageRows(selected.source());
                }
                case Include include -> {
                    var tpl = snapshot.templates().get(include.id());
                    if (tpl != null) preloadBodySources(tpl);
                }
                case ExtensionBody ext -> preloadExtensionSources(context.compiled.extension(ext));
                case ItemBody _ -> {}
            }
        }
    }

    private <T> void preloadExtensionSources(CompiledDialog.Extension<T> extension) {
        if (extension == null) return;
        for (var source : extension.contributor().dataSources(extension.layout())) {
            pageRows(source);
        }
    }

    private DialogAfterAction after(After requested) {
        if (context.session != null && context.session.forceClose) return DialogAfterAction.CLOSE;
        if (requested == After.CLOSE) return DialogAfterAction.CLOSE;
        if (!hasCallback && !hasNative) return DialogAfterAction.CLOSE;
        if (requested == After.NONE) return DialogAfterAction.NONE;
        if (!hasCallback) return DialogAfterAction.CLOSE;
        if (requested == After.WAIT_FOR_RESPONSE && !hasNative) return DialogAfterAction.WAIT_FOR_RESPONSE;
        return DialogAfterAction.NONE;
    }

    private static DialogType noticeOf(ActionButton action) {
        return action == null ? DialogType.notice() : DialogType.notice(action);
    }

    private DialogType type(Page page, Options options) {
        var exit = button(page.exit(), Map.of());
        return switch (page.type()) {
            case NOTICE -> noticeOf(button(page.action(), Map.of()));
            case CONFIRMATION -> {
                var yes = button(page.yes(), Map.of());
                var no = button(page.no(), Map.of());
                if (yes == null || no == null) yield noticeOf(yes == null ? no : yes);
                yield DialogType.confirmation(yes, no);
            }
            case MULTI_ACTION -> {
                List<ActionButton> actions = new ArrayList<>();
                for (var candidate : page.buttons()) {
                    var selected = variant(candidate, candidate.variants(), Map.of());
                    if (selected.source() == null) {
                        var button = button(candidate, Map.of());
                        if (button != null) actions.add(button);
                    } else {
                        for (var row : pageRows(selected.source())) {
                            var button = button(candidate, row);
                            if (button != null) actions.add(button);
                        }
                    }
                }
                yield actions.isEmpty() ? noticeOf(exit) : DialogType.multiAction(actions, exit, options.columns());
            }
            case SERVER_LINKS -> DialogType.serverLinks(exit, options.columns(), options.buttonWidth());
            case DIALOG_LIST -> {
                var set = references(page.dialogs());
                yield set.isEmpty() ? noticeOf(exit)
                        : DialogType.dialogList(set, exit, options.columns(), options.buttonWidth());
            }
        };
    }

    private RegistrySet<Dialog> references(List<Reference> references) {
        var dialogs = new ArrayList<Dialog>();
        var paperRegistry = RegistryAccess.registryAccess().getRegistry(RegistryKey.DIALOG);
        for (var reference : references) {
            switch (reference.type()) {
                case REGISTRY -> {
                    var dialog = paperRegistry.get(Key.key(reference.id()));
                    if (dialog != null) dialogs.add(dialog);
                }
                case TAG -> {
                    var tag = paperRegistry.getTag(DialogTagKeys.create(Key.key(reference.id())));
                    if (references.size() == 1) return tag;
                    dialogs.addAll(tag.resolve(paperRegistry));
                }
                case DIALOG -> {
                    var nested = snapshot.dialogs().get(reference.id());
                    var nestedContext = new DialogActionContext(context.manager, context.session, nested,
                            context.player(), context.submission(), Map.of());
                    if (allows(nested.spec().gate(), nestedContext)) {
                        dialogs.add(new PaperDialogRenderer(registry, snapshot, nestedContext, locale, view, true)
                                .render(nested.spec().options().defaultPage()).dialog());
                    }
                }
            }
        }
        return RegistrySet.valueSet(RegistryKey.DIALOG, dialogs);
    }

    static Dialog lookup(String key) {
        return RegistryAccess.registryAccess().getRegistry(RegistryKey.DIALOG).getOrThrow(Key.key(key));
    }

    private ActionButton button(Button original, Map<String, Object> row) {
        if (original == null || !allows(original.gate(), withRow(row))) return null;
        var node = variant(original, original.variants(), row);
        if (!allows(node.gate(), withRow(row))) return null;
        var plan = context.compiled.button(node);
        var button = ActionButton.builder(text(node.label(), row)).width(node.width());
        if (node.tooltip() != null) button.tooltip(text(node.tooltip(), row));
        if (plan.nativeAction() != null) {
            hasNative = true;
            button.action(plan.nativeAction().create(context.player(), locale, registry.messages(), key -> resolve(key, row)));
        } else if (view != null) {
            hasCallback = true;
            button.action(DialogAction.customClick((response, audience) -> click(response, audience, node.validate(),
                            node.cancel(), original.gate(), node.gate(), plan, row, null, null),
                    callbackOptions()));
        }
        return button.build();
    }

    private ClickCallback.Options callbackOptions() {
        return cachedCallbackOptions != null ? cachedCallbackOptions
                : ClickCallback.Options.builder().uses(1).lifetime(context.compiled.spec().options().lifetime()).build();
    }

    private void click(DialogResponseView response, Audience audience, boolean validate, boolean cancel,
                       Gate original, Gate gate, CompiledDialog.ButtonPlan plan,
                       Map<String, Object> row, String binding, String argument) {
        context.manager.click(view, context.compiled, audience, response, limits, validate, cancel,
                original, gate, plan, row, binding, argument);
    }

    private ClickEvent<?> inlineClick(Map<String, Object> row, String action, String argument) {
        if (view == null || action.isBlank()) return null;
        return ClickEvent.callback(audience -> click(null, audience, false, false, null, null, null, row,
                action, argument), callbackOptions());
    }

    private void append(List<Body> nodes, Map<String, Object> values) {
        for (var node : nodes) {
            if (!allows(node.gate(), withRow(values))) continue;
            switch (node) {
                case TextBody original -> {
                    var resolved = variant(original, original.variants(), values);
                    if (!allows(resolved.gate(), withRow(values))) continue;
                    if (resolved.source() == null) {
                        body.add(DialogBody.plainMessage(text(resolved.content(), values), resolved.width()));
                    } else {
                        var visible = pageRows(resolved.source());
                        var content = Component.text();
                        if (visible.isEmpty()) content.append(text(resolved.emptyText(), values));
                        for (int index = 0; index < visible.size(); index++) {
                            if (index > 0) content.append(Component.text(resolved.join()));
                            content.append(text(resolved.template(), visible.get(index)));
                        }
                        body.add(DialogBody.plainMessage(content.build(), resolved.width()));
                    }
                }
                case Include include -> {
                    Map<String, Object> parameters = new LinkedHashMap<>(values);
                    include.params().forEach((key, template) -> parameters.put(key, plain(template, values)));
                    append(snapshot.templates().get(include.id()), parameters);
                }
                case ItemBody item -> {
                    var rendered = item(item, values);
                    if (rendered != null) body.add(rendered);
                }
                case ExtensionBody extension -> body.addAll(renderExtension(context.compiled.extension(extension), values));
            }
        }
    }

    private <T> List<DialogBody> renderExtension(CompiledDialog.Extension<T> extension, Map<String, Object> values) {
        return extension.contributor().render(extension.layout(), new ExtensionContext(values));
    }

    private final class ExtensionContext implements DialogBodyContributor.Context {
        private final Map<String, Object> row;
        ExtensionContext(Map<String, Object> row) { this.row = row; }
        @Override public Component text(DialogTemplate template) { return PaperDialogRenderer.this.text(template, row); }
        @Override public List<Map<String, Object>> rows(Source source) { return pageRows(source); }
        @Override public Object variable(String key) { return resolve(key, row); }
        @Override public ClickEvent<?> click(String action, String argument) { return inlineClick(row, action, argument); }
        @Override public ClickEvent<?> clickReactions(List<com.aether.action.ReactionSpec> reactions) {
            if (view == null || reactions == null || reactions.isEmpty()) return null;
            var compiledPlan = new CompiledDialog.ButtonPlan(null, registry.actionEngine().compile(reactions));
            return ClickEvent.callback(audience -> PaperDialogRenderer.this.click(
                    null, audience, false, false, null, null, compiledPlan, row, null, null), callbackOptions());
        }
        @Override public <R> R row(Map<String, Object> row, Function<DialogBodyContributor.Context, R> render) {
            return render.apply(new ExtensionContext(row));
        }
        @Override public org.bukkit.entity.Player player() { return context.player(); }
        @Override public Locale locale() { return locale; }
        @Override public String plain(DialogTemplate template) { return PaperDialogRenderer.this.plain(template, row); }
        @Override public boolean allows(String permission, String condition) {
            return allowsCondition(permission, condition);
        }
        @Override public boolean allowsCondition(String permission, Object conditionSpec) {
            if (permission != null && !permission.isEmpty() && (context.player() == null || !context.player().hasPermission(permission))) {
                return false;
            }
            if (conditionSpec == null) return true;
            var ctx = withRow(row);
            if (conditionSpec instanceof String expr) {
                if (expr.isBlank()) return true;
                var registered = registry.condition(expr);
                return registered != null ? registered.test(ctx) : registry.compiledCondition(expr).test(ctx);
            }
            return registry.actionEngine().actions().compileCondition(conditionSpec).test(ctx);
        }
    }

    private DialogBody item(ItemBody item, Map<String, Object> values) {
        String reference = item.itemRef() == null ? "" : item.itemRef().raw();
        Object candidate = resolve(reference.startsWith("{") && reference.endsWith("}")
                ? reference.substring(1, reference.length() - 1) : reference, values);
        ItemStack stack = candidate instanceof ItemStack supplied ? supplied : null;
        if (stack == null && context.player() != null) {
            stack = switch (item.slot()) {
                case "mainhand" -> context.player().getInventory().getItemInMainHand();
                case "offhand" -> context.player().getInventory().getItemInOffHand();
                default -> null;
            };
        }
        if ((stack == null || stack.isEmpty()) && item.display() != null) {
            var messages = registry.messages();
            java.util.function.UnaryOperator<String> expander = messages == null ? null
                    : raw -> DialogTemplate.expandLang(raw, locale, messages, 0);
            var vars = new LinkedHashMap<String, String>(withRow(values).variables());
            TagResolver resolver = vars.isEmpty() ? TagResolver.empty() : TagArgs.fromMap(vars);
            stack = context.compiled.item(item).renderLocalized(context.player(), context.player(), locale, null, expander, resolver);
        }
        if (stack != null && !stack.isEmpty()) {
            try {
                return itemBody(item, stack.clone(), values);
            } catch (IllegalArgumentException | IllegalStateException invalid) {
                // Strict Paper validation can reject server-supplied stacks.
            }
        }
        if (item.emptyFallback().equalsIgnoreCase("hide")) return null;
        Material fallback = Material.matchMaterial(item.emptyFallback());
        if (fallback == null || fallback.isAir()) return null;
        try {
            return itemBody(item, ItemStack.of(fallback), values);
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            return null;
        }
    }

    private DialogBody itemBody(ItemBody item, ItemStack stack, Map<String, Object> row) {
        var builder = DialogBody.item(stack).showDecorations(item.decorations()).showTooltip(item.tooltip())
                .width(item.width()).height(item.height());
        if (item.description() != null) builder.description(DialogBody.plainMessage(text(item.description(), row)));
        return builder.build();
    }

    private void input(Input input) {
        var field = input.field();
        if (!allows(field.gate(), context)) return;
        String key = field.key();
        Component label = text(field.label(), Map.of());
        switch (input) {
            case TextInput node -> {
                String initial = initial(key, node.initial());
                int maxLength = node.maxLength();
                if (node.lengthOverride() != null) {
                    try {
                        maxLength = Math.clamp(Integer.parseInt(plain(node.lengthOverride())), Math.max(1, node.minLength()), 32767);
                    } catch (NumberFormatException ignored) {
                        // Use the compiled default when a runtime provider has no length.
                    }
                }
                if (initial.length() > maxLength) {
                    int end = maxLength;
                    if (Character.isHighSurrogate(initial.charAt(end - 1))) end--;
                    initial = initial.substring(0, end);
                }
                var builder = DialogInput.text(key, label).width(field.width()).labelVisible(field.labelVisible())
                        .initial(initial).maxLength(maxLength);
                if (node.lines() != null || node.height() != null) builder.multiline(MultilineOptions.create(node.lines(), node.height()));
                inputs.add(builder.build());
                Object scale = node.scaleInput() == null ? null : context.value(unwrapToken(node.scale().raw()));
                limits.add(FormValidationPipeline.text(node, maxLength, plain(node.expected()), plain(node.min()), plain(node.max()),
                        plain(node.available()), node.scaleInput() == null ? plain(node.scale()) : null,
                        scale instanceof Map<?, ?> table ? Map.copyOf(table) : Map.of()));
                textInput = true;
            }
            case Toggle node -> {
                inputs.add(DialogInput.bool(key, label).initial(Boolean.parseBoolean(initial(key, node.initial())))
                        .onTrue(node.onTrue()).onFalse(node.onFalse()).build());
                limits.add(FormValidationPipeline.toggle(field));
            }
            case Slider node -> {
                Float min = number(plain(node.min()));
                Float max = number(plain(node.max()));
                if (min == null || max == null || min >= max) return;
                Float initial = number(initial(key, node.initial()));
                Float step = number(plain(node.step()));
                if (step != null && step <= 0) step = null;
                inputs.add(DialogInput.numberRange(key, label, min, max).width(field.width()).labelFormat(node.labelFormat())
                        .initial(initial == null ? null : Math.clamp(initial, min, max)).step(step).build());
                limits.add(FormValidationPipeline.slider(field, min, max, step));
            }
            case Select node -> {
                var available = optionValues(node.options(), node.source());
                if (available.isEmpty()) {
                    if (node.errorOnEmpty()) {
                        body.add(DialogBody.plainMessage(DialogMessages.resolveError(
                                registry.messages(), context.player(), locale, field.error(), k -> resolve(k, Map.of())), 200));
                        limits.add(new InputLimits(field, List.of(), _ -> {
                            throw new IllegalArgumentException(DialogMessages.KEY_EMPTY_OPTIONS);
                        }));
                    }
                    return;
                }
                if (context.session != null) {
                    Map<String, Component> labelMap = new LinkedHashMap<>();
                    available.forEach((id, choice) -> labelMap.put(id, choice.label()));
                    context.session.optionLabels.put(key, Map.copyOf(labelMap));
                }
                var configured = initial(key, node.initial());
                if (configured == null || !available.containsKey(configured)) {
                    configured = available.values().stream().filter(Choice::initial).findFirst().map(Choice::id).orElse(null);
                }
                List<OptionEntry> entries = new ArrayList<>();
                for (var choice : available.values()) entries.add(OptionEntry.create(choice.id(), choice.label(), choice.id().equals(configured)));
                inputs.add(DialogInput.singleOption(key, label, entries).width(field.width()).labelVisible(field.labelVisible()).build());
                limits.add(FormValidationPipeline.select(field, Set.copyOf(available.keySet())));
            }
            case MultiOption node -> {
                var available = optionValues(node.options(), node.source());
                if (available.isEmpty()) {
                    if (node.min() > 0) {
                        body.add(DialogBody.plainMessage(DialogMessages.resolveError(
                                registry.messages(), context.player(), locale, field.error(), k -> resolve(k, Map.of())), 200));
                        limits.add(new InputLimits(field, List.of(), _ -> {
                            throw new IllegalArgumentException(DialogMessages.KEY_EMPTY_OPTIONS);
                        }));
                    }
                    return;
                }
                List<Wire> wires = new ArrayList<>();
                Object saved = draft.get(key);
                int index = 0;
                for (var option : available.values()) {
                    String wire;
                    do wire = key + "__" + index++;
                    while (wireKeys.contains(wire));
                    wireKeys.add(wire);
                    wires.add(new Wire(wire, Kind.BOOLEAN));
                    boolean initial = saved instanceof List<?> selected ? selected.contains(option.id()) : option.initial();
                    inputs.add(DialogInput.bool(wire, option.label()).initial(initial).build());
                }
                limits.add(FormValidationPipeline.multi(field, List.copyOf(wires), List.copyOf(available.keySet()), node.min(), node.max()));
            }
        }
        wireKeys.add(key);
    }

    private record Choice(String id, Component label, boolean initial) {}

    private Map<String, Choice> optionValues(List<Option> constants, Source source) {
        Map<String, Choice> result = new LinkedHashMap<>();
        for (var option : constants) result.put(option.id(), new Choice(option.id(), text(option.label(), Map.of()), option.initial()));
        if (source != null) {
            for (var option : choices.computeIfAbsent(source.id(), id -> registry.options(id, context))) {
                result.putIfAbsent(option.id(), new Choice(option.id(), option.label(), option.initial()));
            }
        }
        return result;
    }

    private String initial(String key, DialogTemplate fallback) {
        var value = draft.get(key);
        return value == null ? plain(fallback) : value.toString();
    }

    private static String unwrapToken(String raw) {
        if (raw.length() >= 3 && raw.charAt(0) == '{' && raw.charAt(raw.length() - 1) == '}') {
            return raw.substring(1, raw.length() - 1);
        }
        return raw;
    }

    private static Float number(String raw) {
        if (raw == null) return null;
        try {
            float result = Float.parseFloat(raw);
            return Float.isFinite(result) ? result : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private List<Map<String, Object>> pageRows(Source source) {
        var all = rows.computeIfAbsent(source.id(), id -> registry.rows(id, context));
        int requested = context.session == null ? 0 : context.session.pages.getOrDefault(source.id(), 0);
        var page = DialogPagination.project(all, source.perPage(), requested);
        if (context.session != null && page.page() != requested) context.session.pages.put(source.id(), page.page());
        pagination.put("page:" + source.id(), page.page() + 1);
        pagination.put("total_pages:" + source.id(), page.total());
        return page.rows();
    }

    private <T> T variant(T fallback, List<Variant<T>> variants, Map<String, Object> values) {
        var ctx = withRow(values);
        for (var variant : variants) if (allows(variant.gate(), ctx)) return variant.node();
        return fallback;
    }

    static boolean allows(Gate gate, DialogActionContext context) {
        if (gate == null) return true;
        if (!gate.permission().isEmpty() && (context.player() == null || !context.player().hasPermission(gate.permission()))) return false;
        var test = context.manager == null ? null : context.manager.registry().condition(gate.expression());
        return test == null ? gate.condition().test(context) : test.test(context);
    }

    private DialogActionContext withRow(Map<String, Object> row) { return row.isEmpty() ? context : context.withRow(row); }

    private Object resolve(String key, Map<String, Object> values) {
        if (values.containsKey(key)) return values.get(key);
        if (key.startsWith("row.")) return values.get(key.substring(4));
        var pageValue = pagination.get(key);
        return pageValue == null ? context.value(key) : pageValue;
    }

    private String plain(DialogTemplate template) { return plain(template, Map.of()); }
    private String plain(DialogTemplate template, Map<String, Object> row) {
        return template == null ? null : template.plain(context.player(), locale, registry.messages(), key -> resolve(key, row));
    }

    private Component nullableText(DialogTemplate template, Map<String, Object> row) {
        return template == null ? null : text(template, row);
    }

    private record InlineBinding(String action, String argument, String label) {}

    private TagResolver inlineResolver(Map<String, Object> row) {
        Map<InlineBinding, Tag> resolved = new HashMap<>();
        return TagResolver.resolver("dialog_click", (args, ctx) -> {
            String action = args.popOr("Expected dialog action").value();
            String argument = args.hasNext() ? args.pop().value() : "";
            String label = args.hasNext() ? args.pop().value() : null;
            return resolved.computeIfAbsent(new InlineBinding(action, argument, label), binding -> {
                var click = inlineClick(row, binding.action(), plain(DialogTemplate.cached(binding.argument()), row));
                if (binding.label() == null) {
                    return Tag.styling(style -> {
                        if (click != null) style.clickEvent(click);
                    });
                }
                Component renderedLabel = text(DialogTemplate.cached(binding.label()), row);
                return Tag.inserting(click == null ? renderedLabel : renderedLabel.clickEvent(click));
            });
        });
    }

    private Component text(DialogTemplate template, Map<String, Object> row) {
        var inline = template.raw().contains("<dialog_click:") ? inlineResolver(row) : TagResolver.empty();
        var text = template.component(context.player(), locale, registry.messages(), key -> resolve(key, row), inline);
        var decorator = registry.decorator(context.compiled.spec().id());
        return decorator == null ? text : decorator.decorate(withRow(row), text);
    }
}
