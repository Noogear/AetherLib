package com.aether.dialog;

import com.aether.action.ReactionSpec;
import com.aether.config.diagnostic.DiagnosticCategory;
import com.aether.config.node.SourceSpan;
import com.aether.dialog.ast.DialogSpec.*;
import com.aether.text.MiniMessageLinter;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.bukkit.Material;

final class DialogValidatorEngine {
    private static final Pattern LANGUAGE = Pattern.compile("<lang:([a-zA-Z0-9_.:-]+)>");
    private static final Pattern INLINE_CLICK_STRIP = Pattern.compile("</?dialog_click(?::[^>]*)?>");
    private final DialogRegistry registry;
    private final DialogDirectoryLoader.Result result;
    private final SourceSpan source;
    private final boolean bootstrapOnly;

    DialogValidatorEngine(DialogRegistry registry, DialogDirectoryLoader.Result result, Path directory) {
        this(registry, result, directory, false);
    }

    DialogValidatorEngine(DialogRegistry registry, DialogDirectoryLoader.Result result, Path directory, boolean bootstrapOnly) {
        this.registry = registry;
        this.result = result;
        this.source = SourceSpan.ofSource(directory.toString());
        this.bootstrapOnly = bootstrapOnly;
    }

    void validate() {
        for (var template : result.templates().entrySet()) {
            validateBody("_templates/" + template.getKey(), template.getValue(), new HashSet<>(), bootstrapOnly);
        }
        for (var spec : result.dialogs().values()) {
            validateSingle(spec);
        }
    }

    void validateSingle(com.aether.dialog.ast.DialogSpec spec) {
        boolean ignoreUnknownExt = bootstrapOnly && spec.options().quickAction() == QuickAction.DISABLED;
        validateLinks(spec.id(), spec.id(), new HashSet<>());
        text(spec.id(), spec.title(), spec.externalTitle(), spec.options().errorFormat(), spec.options().launcherLabel());
        validateFallbackMenu(spec.id(), spec.options().fallbackMenu());
        Set<String> pageIds = spec.pages().keySet();
        spec.events().forEach((event, reactions) -> validateReactions(spec.id() + ".events." + event, reactions, pageIds));
        java.util.Map<String, Input> declaredInputs = new java.util.HashMap<>();
        for (var entry : spec.pages().entrySet()) {
            String path = spec.id() + ".pages." + entry.getKey();
            var page = entry.getValue();
            validateBody(path, page.body(), new HashSet<>(), ignoreUnknownExt);
            for (var input : page.inputs()) {
                declaredInputs.put(input.field().key(), input);
                text(path, input.field().label(), input.field().error());
                switch (input) {
                    case Select select when select.source() != null -> validateOptionSource(path, select.source().id());
                    case MultiOption multi when multi.source() != null -> validateOptionSource(path, multi.source().id());
                    default -> {}
                }
            }
            for (var button : CompiledDialog.buttons(page)) validateButton(path, button, pageIds);
            if (result.diagnostics().hasErrors()) continue;
            var allButtons = new java.util.ArrayList<Button>();
            for (var b : CompiledDialog.buttons(page)) {
                allButtons.add(b);
                for (var v : b.variants()) allButtons.add(v.node());
            }
            long callbackCount = allButtons.stream().filter(button -> DialogActionEngine.nativeAction(button.actions()) == null).count();
            if (callbackCount > 0 && callbackCount < allButtons.size() && spec.options().after() == After.WAIT_FOR_RESPONSE) {
                warn(path, "Mixed native and callback actions use NONE to keep the screen responsive");
            }
        }
        var probe = registry.recordProbes().get(spec.id());
        if (probe != null) {
            for (var entry : probe.values().entrySet()) {
                String wire = WireKeyNormalizer.normalize(entry.getKey());
                Input declared = declaredInputs.get(wire);
                if (declared == null) {
                    error(spec.id(), "Record validator expects input key '" + wire + "' which is missing from dialog");
                } else if (entry.getValue() != null && !matchesInputType(declared, entry.getValue())) {
                    error(spec.id(), "Record validator probe for '" + wire + "' has incompatible type "
                            + entry.getValue().getClass().getSimpleName());
                }
            }
        }
    }

    private static boolean matchesInputType(Input input, Object sample) {
        return switch (input) {
            case TextInput t -> switch (t.format()) {
                case null -> sample instanceof String;
                case INTEGER, MONEY -> sample instanceof Long;
                case DECIMAL -> sample instanceof java.math.BigDecimal;
            };
            case Toggle _ -> sample instanceof Boolean;
            case Slider _ -> sample instanceof Double || sample instanceof Float || sample instanceof Number;
            case Select _ -> sample instanceof String;
            case MultiOption _ -> sample instanceof List<?>;
        };
    }

    private void validateFallbackMenu(String path, String fallbackMenu) {
        if (fallbackMenu == null || fallbackMenu.isBlank()) return;
        var plugin = registry.boundPlugin();
        if (plugin != null && !ScreenOpener.Registry.forPlugin(plugin).exists(plugin, "menu", fallbackMenu)) {
            warn(path, "Unknown fallback-menu target " + fallbackMenu);
        }
    }

    private void validateLinks(String root, String id, Set<String> stack) {
        var spec = result.dialogs().get(id);
        if (spec == null) {
            error(root, "Unknown dialog reference " + id);
            return;
        }
        if (!stack.add(id)) {
            error(root, "Cyclic dialog list or fallback at " + id);
            return;
        }
        if (spec.options().fallbackDialog() != null) validateLinks(root, spec.options().fallbackDialog(), stack);
        for (var page : spec.pages().values()) {
            for (var reference : page.dialogs()) {
                if (reference.type() == ReferenceType.DIALOG) validateLinks(root, reference.id(), stack);
            }
        }
        stack.remove(id);
    }

    private void validateBody(String path, List<Body> body, Set<String> stack, boolean ignoreUnknownExt) {
        for (var node : body) {
            switch (node) {
                case Include include -> {
                    var template = result.templates().get(include.id());
                    if (template == null) error(path, "Unknown template " + include.id());
                    else if (stack.add(include.id())) {
                        validateBody(path, template, stack, ignoreUnknownExt);
                        stack.remove(include.id());
                    } else error(path, "Cyclic template " + include.id());
                }
                case TextBody text -> {
                    text(path, text.content(), text.template(), text.emptyText());
                    if (text.source() != null) validateDataSource(path, text.source().id());
                    for (var variant : text.variants()) {
                        text(path, variant.node().content(), variant.node().template());
                        if (variant.node().source() != null) validateDataSource(path, variant.node().source().id());
                    }
                }
                case ItemBody item -> {
                    text(path, item.description());
                    if (!Set.of("", "mainhand", "offhand").contains(item.slot())) error(path, "Unknown item slot " + item.slot());
                    if (!item.emptyFallback().equalsIgnoreCase("hide")) {
                        Material material = Material.matchMaterial(item.emptyFallback());
                        if (material == null || !material.isItem() || material.isAir()) error(path, "Invalid item fallback " + item.emptyFallback());
                    }
                }
                case ExtensionBody extension -> {
                    if (!ignoreUnknownExt && registry.contributor(extension.type()) == null) {
                        error(path, "Unknown body type " + extension.type());
                    }
                }
            }
        }
    }

    private void validateButton(String path, Button button, Set<String> pageIds) {
        text(path, button.label(), button.tooltip());
        if (button.source() != null) validateDataSource(path, button.source().id());
        validateReactions(path, button.actions(), pageIds);
        try {
            DialogActionEngine.nativeAction(button.actions());
        } catch (IllegalArgumentException e) {
            error(path, e.getMessage());
        }
        button.variants().forEach(variant -> validateButton(path, variant.node(), pageIds));
    }

    private void validateReactions(String path, List<ReactionSpec> reactions, Set<String> pageIds) {
        for (var reaction : reactions) {
            switch (reaction) {
                case ReactionSpec.WeightedRandom random -> random.entries().forEach(entry ->
                        validateReactions(path, entry.actions(), pageIds));
                case ReactionSpec.Targeted target -> validateReactions(path, target.actions(), pageIds);
                case ReactionSpec.Conditional branch -> {
                    validateReactions(path, branch.actions(), pageIds);
                    validateReactions(path, branch.deny(), pageIds);
                }
                case ReactionSpec.ActionLine line -> {
                    String raw = line.raw().strip();
                    if (raw.contains("|raw}")) {
                        warn(path, "Raw command substitution passes arguments directly to the command");
                    }
                    int colon = raw.indexOf(':');
                    if (colon <= 0) continue;
                    String prefix = raw.substring(0, colon).strip().toLowerCase(Locale.ROOT);
                    String payload = raw.substring(colon + 1).strip();
                    if (prefix.equals("call")) {
                        String actionId = payload.split("\\s+", 2)[0];
                        if (!actionId.contains("{") && !actionId.contains("%") && !registry.hasAction(actionId)) {
                            warn(path, "Unregistered dialog call target " + actionId);
                        }
                    } else if (prefix.equals("page") && !payload.contains("{") && !payload.contains("%")) {
                        String[] parts = payload.split("\\s+", 2);
                        String dir = parts[0];
                        if (parts.length == 2) {
                            if (!dir.equals("next") && !dir.equals("prev")) {
                                try {
                                    if (Integer.parseInt(dir) < 1) error(path, "Invalid page index " + dir);
                                } catch (NumberFormatException ignored) {
                                    error(path, "Invalid page index " + dir);
                                }
                            }
                        } else if (!dir.equals("next") && !dir.equals("prev") && !pageIds.contains(dir)) {
                            error(path, "Unknown page target " + dir);
                        }
                    } else if (prefix.equals("open") && !payload.contains("{") && !payload.contains("%")) {
                        String head = payload.split("\\s+", 2)[0];
                        int sep = head.indexOf(':');
                        String channel = sep < 0 ? "dialog" : head.substring(0, sep);
                        String target = sep < 0 ? head : head.substring(sep + 1);
                        if (channel.equals("dialog")) {
                            if (!result.dialogs().containsKey(target)) {
                                error(path, "Unknown open dialog target " + target);
                            }
                        } else {
                            var plugin = registry.boundPlugin();
                            if (plugin != null && !ScreenOpener.Registry.forPlugin(plugin).exists(plugin, channel, target)) {
                                warn(path, "Unknown open screen target " + payload);
                            }
                        }
                    }
                }
            }
        }
    }

    private void validateDataSource(String path, String sourceId) {
        if (!registry.hasDataSource(sourceId)) {
            warn(path, "Unregistered dialog data source " + sourceId);
        }
    }

    private void validateOptionSource(String path, String sourceId) {
        if (!registry.hasOptionSource(sourceId)) {
            warn(path, "Unregistered dialog option source " + sourceId);
        }
    }

    private void text(String path, DialogTemplate... values) {
        for (var template : values) {
            if (template == null) continue;
            if (DialogMessages.DEFAULT_INVALID_VALUE.equals(template.raw())) continue;
            if (!template.raw().contains("<dialog_click:")) {
                for (var issue : MiniMessageLinter.lint(template.raw())) warn(path, issue.message());
            } else {
                String stripped = INLINE_CLICK_STRIP.matcher(InlineClickTagResolver.prepare(template.raw())).replaceAll("");
                for (var issue : MiniMessageLinter.lint(stripped)) warn(path, issue.message());
                for (String actionId : InlineClickTagResolver.extractActionIds(template.raw())) {
                    if (!actionId.contains("{") && !actionId.contains("%") && !registry.hasAction(actionId)) {
                        warn(path, "Unregistered inline dialog_click target " + actionId);
                    }
                }
            }
            var matcher = LANGUAGE.matcher(template.raw());
            while (matcher.find()) {
                String key = matcher.group(1);
                var messages = registry.messages();
                if (messages == null) {
                    if (!key.startsWith("gui.") && !key.startsWith("options.") && !key.startsWith("aether.dialog.")) {
                        warn(path, "Missing translation " + key);
                    }
                } else if (messages.rawOrNull(null, key) == null) {
                    if (!key.startsWith("gui.") && !key.startsWith("options.") && !key.startsWith("aether.dialog.")) {
                        warn(path, "Missing translation " + key);
                    }
                } else {
                    var missing = messages.missingLocales(key);
                    if (!missing.isEmpty()) {
                        warn(path, "Translation " + key + " is missing in locales " + missing);
                    }
                }
            }
        }
    }

    private void error(String path, String message) {
        result.diagnostics().error(DiagnosticCategory.SCHEMA, source, path, message);
    }

    private void warn(String path, String message) {
        result.diagnostics().warn(DiagnosticCategory.SCHEMA, source, path, message);
    }
}
