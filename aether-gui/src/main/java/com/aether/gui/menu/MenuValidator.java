package com.aether.gui.menu;

import com.aether.action.Action;
import com.aether.action.ReactionSpec;
import com.aether.action.ReactionStaticValidator;
import com.aether.config.paper.MessageBundle;
import com.aether.dialog.ScreenOpener;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Static validator for declarative {@link MenuSpec} definitions, reusing
 * {@link ReactionStaticValidator} for recursive reaction AST walking and MiniMessage linting.
 */
final class MenuValidator {

    private final MenuRegistry registry;

    MenuValidator(MenuRegistry registry) {
        this.registry = registry;
    }

    void validateMenuSpec(MenuSpec spec, Set<String> knownMenuIds, List<String> warnings) {
        if (!spec.hasValidLayout()) warnings.add(spec.layoutError());
        for (String t : spec.titles()) {
            validateLangTokens(spec.id(), "title", t, warnings);
            lintMiniMessage(spec.id(), "title", t, warnings);
        }
        if (spec.renderType() == MenuSpec.RenderType.DIALOG) {
            MenuSpec.DialogSpec dialog = spec.dialog();
            if (dialog == null || !spec.icons().containsKey(dialog.yesIcon()) || !spec.icons().containsKey(dialog.noIcon())) {
                warnings.add("Menu '" + spec.id() + "' is missing dialog button icons");
            } else {
                validateLangTokens(spec.id(), "dialog.body", dialog.body(), warnings);
                lintMiniMessage(spec.id(), "dialog.body", dialog.body(), warnings);
            }
        }
        validateActionLines(spec.id(), "events.open", spec.openActions(), knownMenuIds, warnings);
        validateActionLines(spec.id(), "events.close", spec.closeActions(), knownMenuIds, warnings);
        MenuSpec.DialogSpec dialog = spec.renderType() == MenuSpec.RenderType.DIALOG ? spec.dialog() : null;
        for (MenuIconSpec icon : spec.icons().values()) {
            boolean isDialogButton = dialog != null
                    && (icon.symbol() == dialog.yesIcon() || icon.symbol() == dialog.noIcon());
            if (icon.hasActions() && !isDialogButton && (!spec.hasSymbol(icon.symbol()) || icon.isVirtualInventory()
                    || icon.isPinnedExtension() || icon.isExtensionSource())) {
                warnings.add("Menu '" + spec.id() + "' icon '" + icon.symbol() + "' cannot dispatch actions");
            }
            validateIconSpec(spec.id(), "icons." + icon.symbol(), icon, spec.icons(), knownMenuIds, warnings);
        }
    }

    private void validateIconSpec(
            String menuId,
            String pathPrefix,
            MenuIconSpec icon,
            Map<Character, MenuIconSpec> scopeIcons,
            Set<String> knownMenuIds,
            List<String> warnings
    ) {
        if (icon.display() != null) {
            validateLangTokens(menuId, pathPrefix + ".display.name", icon.display().name(), warnings);
            lintMiniMessage(menuId, pathPrefix + ".display.name", icon.display().name(), warnings);
            for (String line : icon.display().lore()) {
                validateLangTokens(menuId, pathPrefix + ".display.lore", line, warnings);
                lintMiniMessage(menuId, pathPrefix + ".display.lore", line, warnings);
            }
        }
        if (icon.source() != null && !registry.hasDataSource(icon.source())) {
            warnings.add("Menu '" + menuId + "' (" + pathPrefix + ") references unregistered source '" + icon.source() + "'");
        }
        if (icon.emptyIcon() != null && !scopeIcons.containsKey(icon.emptyIcon())) {
            warnings.add("Menu '" + menuId + "' (" + pathPrefix + ") references undefined empty-icon '" + icon.emptyIcon() + "'");
        }
        for (Map.Entry<String, List<ReactionSpec>> e : icon.actions().entrySet()) {
            if (!"all".equalsIgnoreCase(e.getKey()) && GuiReactionCompiler.mapClickTypes(e.getKey()).isEmpty()) {
                warnings.add("Menu '" + menuId + "' (" + pathPrefix + ") has invalid click key '" + e.getKey() + "'");
            }
            validateActionLines(menuId, pathPrefix + "." + e.getKey(), e.getValue(), knownMenuIds, warnings);
        }
        for (MenuIconSpec sub : icon.subIcons()) {
            validateIconSpec(menuId, pathPrefix, sub, scopeIcons, knownMenuIds, warnings);
        }
    }

    private static void lintMiniMessage(String menuId, String location, @Nullable String text, List<String> warnings) {
        if (text == null || text.isEmpty() || text.indexOf('<') < 0) {
            return;
        }
        String stripped = text.replaceAll("(?i)<lang:[^>]+>", "placeholder");
        ReactionStaticValidator.lintMiniMessage(stripped, msg ->
                warnings.add("Menu '" + menuId + "' (" + location + ") invalid MiniMessage markup: " + msg));
    }

    private void validateLangTokens(String menuId, String location, @Nullable String text, List<String> warnings) {
        MessageBundle bundle = registry.messages();
        if (bundle == null || text == null || !MenuLocalization.containsLangToken(text)) {
            return;
        }
        int len = text.length();
        int i = 0;
        while (i < len) {
            char open = text.charAt(i);
            if ((open == '<' || open == '{') && i + 6 < len && text.regionMatches(true, i + 1, "lang:", 0, 5)) {
                char close = open == '<' ? '>' : '}';
                int keyStart = i + 6;
                int keyEnd = text.indexOf(close, keyStart);
                if (keyEnd > keyStart) {
                    String key = text.substring(keyStart, keyEnd).trim();
                    if (!key.isEmpty() && !key.contains("{") && !key.contains("<")) {
                        List<Locale> missing = bundle.missingLocales(key);
                        if (!missing.isEmpty()) {
                            warnings.add("Menu '" + menuId + "' (" + location + ") references missing lang key '"
                                    + key + "' in " + missing);
                        }
                    }
                    i = keyEnd + 1;
                    continue;
                }
            }
            i++;
        }
    }

    private void validateActionLines(
            String menuId,
            String location,
            List<ReactionSpec> lines,
            Set<String> knownMenuIds,
            List<String> warnings
    ) {
        String origin = "Menu '" + menuId + "' (" + location + ")";
        Plugin plugin = registry.plugin();
        ReactionStaticValidator.walkActionLines(lines, line -> {
            String raw = line.raw();
            validateLangTokens(menuId, location, raw, warnings);
            int colon = raw.indexOf(':');
            String prefix = (colon > 0 ? raw.substring(0, colon) : raw).trim().toLowerCase(Locale.ROOT);
            String payload = colon > 0 ? raw.substring(colon + 1).trim() : "";
            switch (prefix) {
                case "call" -> validateActionTarget(origin, payload, warnings);
                case "open" -> validateOpenTarget(origin, payload, plugin, knownMenuIds, warnings);
                case "state" -> {
                    if (GuiReactionCompiler.compileAction(raw, registry) == Action.NOOP) {
                        warnings.add(origin + " has invalid state action");
                    }
                }
                default -> {
                    if (!registry.actionRegistry().hasAction(prefix)) {
                        validateActionTarget(origin, raw, warnings);
                    }
                }
            }
        });
    }

    private void validateOpenTarget(
            String origin,
            String payload,
            @Nullable Plugin plugin,
            Set<String> knownMenuIds,
            List<String> warnings
    ) {
        List<String> tokens = GuiReactionCompiler.splitTokens(payload);
        String target = tokens.isEmpty() ? "" : tokens.getFirst().toLowerCase(Locale.ROOT);
        if (target.startsWith("dialog:")) {
            if (plugin != null) {
                var openerRegistry = ScreenOpener.Registry.forPlugin(plugin);
                if (openerRegistry.hasChannel(plugin, "dialog")
                        && !openerRegistry.exists(plugin, "dialog", target.substring(7))) {
                    warnings.add(origin + " opens unknown dialog '" + target.substring(7) + "'");
                }
            }
            return;
        }
        boolean mountedConfirm = "confirm".equals(target) && (plugin == null
                || ScreenOpener.Registry.forPlugin(plugin).exists(plugin, "dialog", "confirm"));
        if (!mountedConfirm && !registry.hasAction("open:" + target) && !knownMenuIds.contains(target)) {
            warnings.add(origin + " opens unknown menu '" + target + "'");
        }
        if ("confirm".equals(target)) {
            if (tokens.size() < 4) warnings.add(origin + " requires confirm action, title and body arguments");
            else validateActionTarget(origin, tokens.get(1), warnings);
        }
    }

    private void validateActionTarget(String origin, String expression, List<String> warnings) {
        List<String> tokens = GuiReactionCompiler.splitTokens(expression);
        String action = tokens.isEmpty() ? "" : tokens.getFirst().toLowerCase(Locale.ROOT);
        if (!action.contains("{") && !registry.hasAction(action)) {
            warnings.add(origin + " calls unregistered action '" + action + "'");
        }
    }
}
