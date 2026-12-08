package com.aether.dialog;

import com.aether.dialog.ast.DialogSpec;
import com.aether.dialog.ast.DialogSpec.*;
import com.aether.item.CompiledItemTemplate;
import io.papermc.paper.dialog.Dialog;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.bukkit.Material;

public final class CompiledDialog {
    public enum Tier { STATIC_DIALOG, TEMPLATE_DIALOG, DYNAMIC_SOURCE_DIALOG }

    record ButtonPlan(DialogActionEngine.Native nativeAction, DialogActionEngine.Plan reactions) {}
    record Extension<T>(DialogBodyContributor<T> contributor, T layout) {
        boolean usesDataSources() { return contributor.usesDataSources(layout); }
    }

    private final DialogSpec spec;
    private final Tier tier;
    private final Map<Button, ButtonPlan> buttonPlans = new IdentityHashMap<>();
    private final Map<String, DialogActionEngine.Plan> events = new HashMap<>();
    private final Map<ItemBody, CompiledItemTemplate> items = new IdentityHashMap<>();
    private final Map<ExtensionBody, Extension<?>> extensions = new IdentityHashMap<>();
    private final Map<String, Toggle> toggles = new HashMap<>();
    private final Map<String, String> multiSeparators = new HashMap<>();
    private final Map<Locale, Dialog> localized = new ConcurrentHashMap<>();

    CompiledDialog(DialogSpec spec, Map<String, List<Body>> templates, DialogRegistry registry) {
        this.spec = spec;
        var messages = registry.messages();
        boolean dynamic = !literal(messages, spec.title(), spec.externalTitle()) || !unrestricted(spec.gate())
                || spec.options().atomic() || !spec.events().isEmpty() || spec.pages().size() > 1;
        boolean sources = false;
        for (var page : spec.pages().values()) {
            dynamic |= !page.inputs().isEmpty() || page.dialogs().stream().anyMatch(ref -> ref.type() == ReferenceType.DIALOG);
            for (var input : page.inputs()) {
                if (hasSource(input)) sources = true;
                if (input instanceof Toggle toggle) toggles.put(toggle.field().key(), toggle);
                else if (input instanceof MultiOption multi) multiSeparators.put(multi.field().key(), multi.separator());
            }
            for (var body : flatten(page.body(), templates)) {
                dynamic |= !unrestricted(body.gate());
                switch (body) {
                    case TextBody text -> {
                        dynamic |= !literal(messages, text.content()) || !text.variants().isEmpty();
                        sources |= text.source() != null || text.variants().stream().anyMatch(v -> v.node().source() != null);
                    }
                    case ItemBody item -> {
                        dynamic = true;
                        if (item.display() != null) {
                            Material fallback = item.emptyFallback().equalsIgnoreCase("hide")
                                    ? Material.AIR : Material.matchMaterial(item.emptyFallback());
                            items.put(item, CompiledItemTemplate.compile(item.display(), fallback == null ? Material.AIR : fallback));
                        }
                    }
                    case Include include -> dynamic |= include.params().values().stream().anyMatch(value -> !value.playerIndependent(messages));
                    case ExtensionBody extension -> {
                        dynamic = true;
                        var contributor = registry.contributor(extension.type());
                        if (contributor == null) throw new IllegalArgumentException("Unknown body type " + extension.type());
                        var plan = compileExtension(contributor, extension);
                        sources |= plan.usesDataSources();
                        extensions.put(extension, plan);
                    }
                }
            }
            for (var button : buttons(page)) {
                var plan = compileButton(button, registry);
                boolean passiveEmpty = button.actions().isEmpty() && !spec.options().backOnClose();
                boolean staticAction = passiveEmpty || (plan.nativeAction() != null && plan.nativeAction().isStatic(messages));
                dynamic |= !unrestricted(button.gate()) || !literal(messages, button.label(), button.tooltip())
                        || !staticAction || !button.variants().isEmpty();
                sources |= button.source() != null || button.variants().stream().anyMatch(v -> v.node().source() != null);
            }
        }
        spec.events().forEach((name, actions) -> events.put(name, registry.actionEngine().compile(actions)));
        tier = sources ? Tier.DYNAMIC_SOURCE_DIALOG : dynamic ? Tier.TEMPLATE_DIALOG : Tier.STATIC_DIALOG;
        if (spec.options().quickAction() == QuickAction.BOOTSTRAP && tier != Tier.STATIC_DIALOG) {
            throw new IllegalArgumentException("Bootstrap dialog must be static. Use launcher for player-dependent dialogs.");
        }
    }

    public DialogSpec spec() { return spec; }
    public Tier tier() { return tier; }
    ButtonPlan button(Button button) { return buttonPlans.get(button); }
    DialogActionEngine.Plan event(String name) { return events.get(name); }
    CompiledItemTemplate item(ItemBody body) { return items.get(body); }
    Extension<?> extension(ExtensionBody body) { return extensions.get(body); }
    Toggle toggle(String key) { return toggles.get(key); }
    String multiSeparator(String key) { return multiSeparators.getOrDefault(key, ", "); }

    Dialog localized(Locale locale, Supplier<Dialog> bake) {
        var cached = localized.get(locale);
        if (cached != null) return cached;
        synchronized (localized) {
            if (localized.size() >= 32 && !localized.containsKey(locale)) return bake.get();
            return localized.computeIfAbsent(locale, _ -> bake.get());
        }
    }

    void clearLocalizedCache() {
        localized.clear();
        items.values().forEach(CompiledItemTemplate::clearLocalizedCache);
    }

    private ButtonPlan compileButton(Button button, DialogRegistry registry) {
        var nativeAction = DialogActionEngine.nativeAction(button.actions());
        var plan = new ButtonPlan(nativeAction, nativeAction == null ? registry.actionEngine().compile(button.actions()) : null);
        buttonPlans.put(button, plan);
        button.variants().forEach(variant -> compileButton(variant.node(), registry));
        return plan;
    }

    private static <T> Extension<T> compileExtension(DialogBodyContributor<T> contributor, ExtensionBody node) {
        return new Extension<>(contributor, contributor.compile(node.config()));
    }

    static boolean literal(com.aether.config.paper.MessageBundle messages, DialogTemplate... values) {
        for (var value : values) if (value != null && !value.playerIndependent(messages)) return false;
        return true;
    }

    static boolean unrestricted(Gate gate) {
        return gate.permission().isEmpty() && gate.expression().isEmpty();
    }

    static List<Button> buttons(Page page) {
        var buttons = new ArrayList<>(page.buttons());
        for (var special : new Button[]{page.yes(), page.no(), page.action(), page.exit()}) {
            if (special != null) buttons.add(special);
        }
        return buttons;
    }

    private static boolean hasSource(Input input) {
        return switch (input) {
            case Select node -> node.source() != null;
            case MultiOption node -> node.source() != null;
            default -> false;
        };
    }

    static List<Body> flatten(List<Body> nodes, Map<String, List<Body>> templates) {
        List<Body> result = new ArrayList<>();
        var visited = java.util.Collections.newSetFromMap(new IdentityHashMap<Body, Boolean>());
        var expanding = new java.util.HashSet<String>();
        flatten(nodes, templates, visited, expanding, result);
        return result;
    }

    private static void flatten(List<Body> nodes, Map<String, List<Body>> templates, java.util.Set<Body> visited,
                                java.util.Set<String> expanding, List<Body> result) {
        for (var node : nodes) {
            if (node instanceof Include include && expanding.contains(include.id())) {
                throw new IllegalArgumentException("Cyclic dialog template " + include.id());
            }
            if (!visited.add(node)) continue;
            result.add(node);
            if (node instanceof Include include) {
                var template = templates.get(include.id());
                if (template == null) throw new IllegalArgumentException("Unknown dialog template " + include.id());
                expanding.add(include.id());
                flatten(template, templates, visited, expanding, result);
                expanding.remove(include.id());
            }
        }
    }
}
