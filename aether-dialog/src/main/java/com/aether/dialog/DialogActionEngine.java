package com.aether.dialog;

import com.aether.action.Action;
import com.aether.action.ActionResult;
import com.aether.action.ReactionPlan;
import com.aether.action.ReactionSpec;
import com.aether.config.paper.MessageBundle;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.nbt.api.BinaryTagHolder;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

final class DialogActionEngine {
    private static final Set<String> NATIVE = Set.of("url", "copy", "suggest", "show-dialog", "command-template", "custom-click");
    private static final Pattern COMMAND_MACRO = Pattern.compile("\\$\\(([^)]*)\\)");
    private static final Pattern VALID_MACRO_KEY = Pattern.compile("[a-zA-Z0-9_]+");
    private final Action.Registry actions = Action.Registry.core().child();

    DialogActionEngine() {
        handler("open", (context, value) -> context.manager.openScreen(context.session, value));
        actions.registerPrefixCompiler("call", raw -> {
            var template = new DialogTemplate(raw);
            return ctx -> {
                var context = (DialogActionContext) ctx;
                var messages = context.manager == null ? null : context.manager.registry().messages();
                var pieces = template.plain(context.player(), context.locale(), messages, context::value).split("\\s+", 2);
                var action = context.manager.registry().action(pieces[0]);
                if (action == null) {
                    return ActionResult.fail("UNKNOWN_ACTION", DialogMessages.KEY_UNKNOWN_ACTION);
                }
                return action.apply(pieces.length == 1 ? context : context.withRow(withArgument(context.row, pieces[1])));
            };
        });
        handler("back", (context, _) -> context.back());
        handler("close", (context, _) -> context.close());
        handler("page", (context, value) -> context.manager.page(context.session, value));
        handler("refresh", (context, _) -> context.redraw());
        handler("redraw", (context, _) -> context.redraw());
        actions.registerPrefixCompiler("set", raw -> new VariableAction(new DialogTemplate(raw), false));
        actions.registerPrefixCompiler("clear", raw -> new VariableAction(new DialogTemplate(raw), true));
        handler("error", DialogActionContext::error);
        actions.registerPrefixCompiler("command", payload -> new CommandAction(payload, false));
        actions.registerPrefixCompiler("console", payload -> new CommandAction(payload, true));
    }

    Action.Registry actions() { return actions; }

    private void handler(String prefix, BiConsumer<DialogActionContext, String> handler) {
        actions.registerPrefixCompiler(prefix, raw -> {
            var template = new DialogTemplate(raw);
            return context -> {
                var dialog = (DialogActionContext) context;
                var messages = dialog.manager == null ? null : dialog.manager.registry().messages();
                handler.accept(dialog, template.plain(dialog.player(), dialog.locale(), messages, dialog::value));
                return ActionResult.CONTINUE;
            };
        });
    }

    private static final class InvalidVariableException extends IllegalArgumentException {
        InvalidVariableException(String message) { super(message); }
    }

    private record CommandAction(String payload, boolean console) implements Action {
        Action prepare(DialogActionContext preview) {
            String value = DialogTaintGuard.command(payload, preview.player(), preview::value);
            return context -> command((DialogActionContext) context, value, console);
        }

        @Override public ActionResult execute(com.aether.action.EvalContext context) {
            var dialog = (DialogActionContext) context;
            String value;
            try {
                value = DialogTaintGuard.command(payload, dialog.player(), dialog::value);
            } catch (IllegalArgumentException unsafe) {
                return ActionResult.fail("INVALID_COMMAND", DialogMessages.KEY_INVALID_COMMAND);
            }
            return command(dialog, value, console);
        }
    }

    private record VariableAction(DialogTemplate template, boolean clear) implements Action {
        Action prepare(DialogActionContext preview) {
            var messages = preview.manager == null ? null : preview.manager.registry().messages();
            String value = template.plain(preview.player(), preview.locale(), messages, preview::value);
            var pair = value.split("\\s+", 2);
            if (value.isBlank() || !clear && pair.length != 2) {
                throw new InvalidVariableException("Invalid variable action: " + value);
            }
            String key = clear ? value : pair[0];
            String next = clear ? null : pair[1];
            return context -> {
                ((DialogActionContext) context).set(key, next);
                return ActionResult.CONTINUE;
            };
        }

        @Override public ActionResult execute(com.aether.action.EvalContext context) {
            try {
                return prepare((DialogActionContext) context).execute(context);
            } catch (InvalidVariableException invalid) {
                return ActionResult.fail("INVALID_VARIABLE", DialogMessages.KEY_ACTION_FAILED);
            }
        }
    }

    private static ActionResult command(DialogActionContext context, String value, boolean console) {
        if (context.manager != null && context.session != null) {
            context.manager.dismissBeforeCommand(context.session, context.compiled);
        }
        if (console) {
            if (Bukkit.isGlobalTickThread()) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), value);
            } else {
                return context.manager.dispatchConsole(context.session, context.compiled, value);
            }
        } else {
            context.player().performCommand(value);
        }
        return ActionResult.CONTINUE;
    }

    Plan compile(List<ReactionSpec> reactions) {
        inspect(reactions, false);
        boolean hasCmd = containsCommand(reactions);
        boolean preflight = hasCmd && !containsDynamicStep(reactions);
        return new Plan(actions.compilePlan(reactions), preflight);
    }

    private boolean containsCommand(List<ReactionSpec> reactions) {
        for (var reaction : reactions) {
            if (reaction instanceof ReactionSpec.ActionLine line && actions.compile(line.raw()) instanceof CommandAction) return true;
            if (reaction instanceof ReactionSpec.WeightedRandom random
                    && random.entries().stream().anyMatch(entry -> containsCommand(entry.actions()))) return true;
            if (reaction instanceof ReactionSpec.Targeted target && containsCommand(target.actions())) return true;
            if (reaction instanceof ReactionSpec.Conditional branch
                    && (containsCommand(branch.actions()) || containsCommand(branch.deny()))) return true;
        }
        return false;
    }

    private static boolean containsDynamicStep(List<ReactionSpec> reactions) {
        for (var reaction : reactions) {
            if (reaction instanceof ReactionSpec.ActionLine line) {
                String raw = line.raw().strip();
                int colon = raw.indexOf(':');
                if (colon > 0) {
                    String prefix = raw.substring(0, colon).strip().toLowerCase(Locale.ROOT);
                    if (prefix.equals("call") || prefix.equals("delay")) return true;
                }
            } else if (reaction instanceof ReactionSpec.Targeted) {
                return true;
            } else if (reaction instanceof ReactionSpec.WeightedRandom random
                    && random.entries().stream().anyMatch(entry -> containsDynamicStep(entry.actions()))) {
                return true;
            } else if (reaction instanceof ReactionSpec.Conditional branch
                    && (containsDynamicStep(branch.actions()) || containsDynamicStep(branch.deny()))) {
                return true;
            }
        }
        return false;
    }

    record Plan(ReactionPlan plan, boolean preflight) {
        ActionResult execute(DialogActionContext context) {
            if (!preflight) return plan.execute(context);
            var preview = context.staging();
            ReactionPlan checked;
            try {
                checked = plan.prepare(preview, action -> switch (action) {
                    case CommandAction command -> command.prepare(preview);
                    case VariableAction variable -> {
                        Action prepared = variable.prepare(preview);
                        prepared.execute(preview);
                        yield prepared;
                    }
                    default -> action;
                });
            } catch (InvalidVariableException invalid) {
                return ActionResult.fail("INVALID_VARIABLE", DialogMessages.KEY_ACTION_FAILED);
            } catch (IllegalArgumentException unsafe) {
                return ActionResult.fail("INVALID_COMMAND", DialogMessages.KEY_INVALID_COMMAND);
            }
            return checked.execute(context);
        }
    }

    private void inspect(List<ReactionSpec> reactions, boolean remote) {
        for (var reaction : reactions) {
            switch (reaction) {
                case ReactionSpec.WeightedRandom random -> random.entries().forEach(entry -> inspect(entry.actions(), remote));
                case ReactionSpec.Targeted target -> inspect(target.actions(), remote || !target.selector().equalsIgnoreCase("self"));
                case ReactionSpec.Conditional branch -> {
                    inspect(branch.actions(), remote);
                    inspect(branch.deny(), remote);
                }
                case ReactionSpec.ActionLine line -> {
                    var raw = line.raw().strip();
                    if (raw.isEmpty()) continue;
                    int colon = raw.indexOf(':');
                    String prefix = colon < 0 ? "" : raw.substring(0, colon).strip().toLowerCase(Locale.ROOT);
                    if (remote && Set.of("open", "close", "close-inv", "call", "back", "page", "refresh", "redraw", "set",
                            "clear", "error", "command", "player", "cmd", "console").contains(colon < 0 ? raw.toLowerCase(Locale.ROOT) : prefix)) {
                        throw new IllegalArgumentException("Dialog session actions require target self: " + raw);
                    }
                    if (prefix.equals("command") || prefix.equals("player") || prefix.equals("cmd") || prefix.equals("console")) {
                        continue;
                    }
                    if (colon < 0 && !Set.of("return", "break", "back", "close", "close-inv", "redraw", "refresh").contains(raw.toLowerCase(Locale.ROOT))) {
                        throw new IllegalArgumentException("Unknown bare dialog action '" + raw + "' (use 'command: " + raw + "' for player commands)");
                    }
                    if (actions.compile(raw) == Action.NOOP) {
                        throw new IllegalArgumentException("Unknown dialog action " + raw);
                    }
                }
            }
        }
    }

    record Native(String prefix, DialogTemplate template) {
        boolean isStatic(MessageBundle messages) {
            return template.playerIndependent(messages);
        }

        DialogAction create(Player player, Locale locale, MessageBundle messages, Function<String, ?> variables) {
            String value = template.plain(player, locale, messages, variables).strip();
            if (value.isBlank()) throw new IllegalArgumentException("Native action " + prefix + " resolved to blank value");
            return switch (prefix) {
                case "url" -> DialogAction.staticAction(ClickEvent.openUrl(url(value)));
                case "copy" -> DialogAction.staticAction(ClickEvent.copyToClipboard(value));
                case "suggest" -> DialogAction.staticAction(ClickEvent.suggestCommand(value));
                case "show-dialog" -> DialogAction.staticAction(ClickEvent.showDialog(PaperDialogRenderer.lookup(value)));
                case "command-template" -> {
                    validateCommandTemplate(value);
                    yield DialogAction.commandTemplate(value);
                }
                case "custom-click" -> {
                    String[] parts = value.split("\\s+", 2);
                    yield DialogAction.customClick(Key.key(parts[0]), parts.length == 2 ? BinaryTagHolder.binaryTagHolder(parts[1]) : null);
                }
                default -> throw new IllegalArgumentException("Unknown native action " + prefix);
            };
        }
    }

    static Native nativeAction(List<ReactionSpec> reactions) {
        if (reactions.size() != 1 || !(reactions.getFirst() instanceof ReactionSpec.ActionLine line)) return null;
        int colon = line.raw().indexOf(':');
        if (colon < 0) return null;
        String prefix = line.raw().substring(0, colon).strip().toLowerCase(Locale.ROOT);
        if (!NATIVE.contains(prefix)) return null;
        String value = line.raw().substring(colon + 1).strip();
        if (value.isBlank()) {
            throw new IllegalArgumentException("Native action " + prefix + " requires a non-blank argument");
        }
        DialogTemplate template = new DialogTemplate(value);
        if (template.playerIndependent()) {
            if (prefix.equals("url")) url(value);
            if (prefix.equals("show-dialog") || prefix.equals("custom-click")) Key.key(value.split("\\s+", 2)[0]);
            if (prefix.equals("command-template")) validateCommandTemplate(value);
        } else if (prefix.equals("command-template")) {
            validateCommandTemplate(value);
        }
        return new Native(prefix, template);
    }

    private static void validateCommandTemplate(String raw) {
        if (raw.isBlank() || raw.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid command-template: " + raw);
        }
        var matcher = COMMAND_MACRO.matcher(raw);
        while (matcher.find()) {
            String key = matcher.group(1);
            if (!VALID_MACRO_KEY.matcher(key).matches()) {
                throw new IllegalArgumentException("Invalid command-template macro $(" + key + ")");
            }
        }
    }

    private static String url(String raw) {
        String scheme = URI.create(raw).getScheme();
        if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException("Dialog URL requires HTTP or HTTPS");
        }
        return raw;
    }

    static Map<String, Object> withArgument(Map<String, Object> row, String argument) {
        Map<String, Object> copy = new LinkedHashMap<>(row);
        copy.put("argument", argument);
        return Map.copyOf(copy);
    }
}
