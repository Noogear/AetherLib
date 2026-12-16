package com.aether.dialog;

import com.aether.action.ActionResult;
import com.aether.action.EvalContext;
import com.aether.action.UiActionHost;
import com.aether.dialog.ast.DialogSpec;
import com.aether.runtime.TypedKey;
import com.aether.text.TagArgs;
import org.bukkit.Bukkit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

public final class DialogActionContext implements EvalContext, UiActionHost {
    final DialogSessionManager manager;
    final DialogSessionManager.Session session;
    final CompiledDialog compiled;
    final Map<String, Object> row;
    private final Player player;
    private final DialogSubmission submission;
    private Consumer<ActionResult> onDeferredReactionComplete;
    private Map<String, Object> staging;

    DialogActionContext(DialogSessionManager manager, DialogSessionManager.Session session, CompiledDialog compiled,
                        Player player, DialogSubmission submission, Map<String, Object> row) {
        this.manager = manager;
        this.session = session;
        this.compiled = compiled;
        this.player = player;
        this.submission = submission;
        this.row = row;
    }

    @Override public Player player() { return player; }
    @Override public Plugin plugin() { return manager == null ? null : manager.scheduler().plugin(); }
    @Override public Locale locale() { return player == null ? Locale.ROOT : player.locale(); }
    public DialogSubmission submission() { return submission; }

    @Override public String variable(String key) {
        Object value = value(key);
        return value == null ? null : value.toString();
    }

    @Override public Map<String, String> variables() {
        Map<String, String> merged = new LinkedHashMap<>();
        if (session != null) {
            (staging == null ? session.variables : staging).forEach((k, v) -> { if (v != null) merged.put(k, v.toString()); });
            session.liveValues.forEach((k, v) -> { if (v != null) merged.put(k, v.toString()); });
        }
        row.forEach((k, v) -> {
            if (v != null) {
                merged.put("row." + k, v.toString());
                merged.putIfAbsent(k, v.toString());
            }
        });
        submission.values().forEach((k, v) -> {
            if (v == null) return;
            Object formatted = formatInputValue(k, v);
            if (formatted != null) merged.put("input." + k, formatted.toString());
            Object text = formatInputText(k, v);
            if (text != null) merged.put("input." + k + ".text", text.toString());
            Object label = formatInputLabel(k, v);
            if (label != null) merged.put("input." + k + ".label", label.toString());
            if (v instanceof List<?> list) merged.put("input." + k + ".count", Integer.toString(list.size()));
        });
        if (player != null) {
            merged.put("player", player.getName());
            merged.put("uuid", player.getUniqueId().toString());
        }
        return Map.copyOf(merged);
    }

    @Override public TagResolver tagResolver() {
        TagResolver base = EvalContext.super.tagResolver();
        var messages = manager == null ? null : manager.registry().messages();
        if (messages == null) return base;
        TagResolver lang = messages.asLangTagResolver(locale(), base);
        return base == TagResolver.empty() ? lang : TagResolver.resolver(base, lang);
    }

    @Override public Component resolveLangKey(String key, TagResolver... resolvers) {
        var messages = manager == null ? null : manager.registry().messages();
        if (messages == null || !messages.hasKey(locale(), key)) return null;
        return messages.render(locale(), key, resolvers);
    }

    public Object value(String key) {
        if (key.startsWith("row.")) return row.get(key.substring(4));
        if (key.startsWith("input.")) {
            String input = key.substring(6);
            if (input.endsWith(".count")) {
                Object value = submission.values().get(input.substring(0, input.length() - 6).replace('-', '_'));
                return value instanceof List<?> list ? list.size() : null;
            }
            if (input.endsWith(".text")) {
                String normalized = input.substring(0, input.length() - 5).replace('-', '_');
                Object raw = submission.values().get(normalized);
                return raw == null ? null : formatInputText(normalized, raw);
            }
            if (input.endsWith(".label")) {
                String normalized = input.substring(0, input.length() - 6).replace('-', '_');
                Object raw = submission.values().get(normalized);
                return raw == null ? null : formatInputLabel(normalized, raw);
            }
            String normalized = input.replace('-', '_');
            Object raw = submission.values().get(normalized);
            return raw == null ? null : formatInputValue(normalized, raw);
        }
        if (player != null) {
            if (key.equals("player")) return player.getName();
            if (key.equals("uuid")) return player.getUniqueId().toString();
        }
        return session == null ? null : session.liveValues.getOrDefault(key,
                (staging == null ? session.variables : staging).get(key));
    }

    private Object formatInputValue(String key, Object raw) {
        if (raw instanceof List<?> list) {
            String sep = multiOptionSeparator(key);
            var sb = new StringBuilder();
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) sb.append(sep);
                sb.append(list.get(i));
            }
            return sb.toString();
        }
        return raw;
    }

    private Object formatInputText(String key, Object raw) {
        if (raw instanceof Boolean bool) {
            DialogSpec.Toggle toggle = findToggle(key);
            if (toggle != null) return bool ? toggle.onTrue() : toggle.onFalse();
        }
        return formatInputValue(key, raw);
    }

    private Object formatInputLabel(String key, Object raw) {
        if (session != null) {
            Map<String, Component> labels = session.optionLabels.get(key);
            if (labels != null) {
                Component component = labels.get(raw.toString());
                if (component != null) return PlainTextComponentSerializer.plainText().serialize(component);
            }
        }
        return raw.toString();
    }

    private DialogSpec.Toggle findToggle(String key) {
        return compiled == null ? null : compiled.toggle(key);
    }

    private String multiOptionSeparator(String key) {
        return compiled == null ? ", " : compiled.multiSeparator(key);
    }

    @Override public String expand(String input) {
        var messages = manager == null ? null : manager.registry().messages();
        return DialogTemplate.cached(input == null ? "" : input).plain(player, locale(), messages, this::value);
    }

    void onDeferredComplete(Consumer<ActionResult> handler) { onDeferredReactionComplete = handler; }

    @Override public void scheduleReactionContinuation(long ticks, Runnable resume) {
        manager.resume(session, compiled, ticks, resume);
    }

    @Override public boolean handleTrailingReactionDelay() { return onDeferredReactionComplete != null; }

    @Override public void onDeferredReactionComplete(ActionResult result) {
        if (onDeferredReactionComplete != null) onDeferredReactionComplete.accept(result);
    }

    DialogActionContext withRow(Map<String, Object> values) {
        return new DialogActionContext(manager, session, compiled, player, submission, values);
    }

    @Override public <T> T attachment(TypedKey<T> key) {
        return key == UiActionHost.KEY ? key.type().cast(this) : null;
    }

    @Override public ActionResult open(String target) {
        manager.openScreen(session, expand(target));
        return ActionResult.CONTINUE;
    }

    @Override public ActionResult page(String arg) {
        manager.page(session, expand(arg));
        return ActionResult.CONTINUE;
    }

    @Override public ActionResult refresh() {
        redraw();
        return ActionResult.CONTINUE;
    }

    @Override public ActionResult call(String payload) {
        var pieces = expand(payload).split("\\s+", 2);
        var action = manager.registry().action(pieces[0]);
        if (action == null) {
            return ActionResult.fail("UNKNOWN_ACTION", DialogMessages.KEY_UNKNOWN_ACTION);
        }
        return action.apply(pieces.length == 1 ? this : withRow(DialogActionEngine.withArgument(row, pieces[1])));
    }

    @Override public ActionResult dispatchCommand(String rawPayload, boolean console) {
        String value;
        try {
            value = DialogTaintGuard.command(rawPayload, player, this::value);
        } catch (IllegalArgumentException unsafe) {
            return ActionResult.fail("INVALID_COMMAND", DialogMessages.KEY_INVALID_COMMAND);
        }
        return executeCheckedCommand(value, console);
    }

    ActionResult executeCheckedCommand(String value, boolean console) {
        if (manager != null && session != null) {
            manager.dismissBeforeCommand(session, compiled);
        }
        if (console) {
            if (Bukkit.isGlobalTickThread()) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), value);
            } else {
                return manager.dispatchConsole(session, compiled, value);
            }
        } else {
            player.performCommand(value);
        }
        return ActionResult.CONTINUE;
    }

    public void open(String id, Map<String, ?> values) { manager.openChild(session, id, values); }
    @Override public ActionResult back() { manager.back(session); return ActionResult.CONTINUE; }
    @Override public ActionResult close() { manager.close(session, false); return ActionResult.CONTINUE; }
    public void redraw() { manager.redrawFromAction(session); }
    public void set(String key, Object value) {
        var target = staging == null ? session.variables : staging;
        if (value == null) target.remove(key);
        else target.put(key, value);
    }

    DialogActionContext staging() {
        var copy = withRow(row);
        copy.staging = session == null ? new LinkedHashMap<>() : new LinkedHashMap<>(session.variables);
        return copy;
    }
    public void error(String message) { manager.error(session, message); }

    public <T> void submitAsync(Callable<T> work, BiConsumer<? super T, ? super Exception> completion) {
        manager.submitAsync(session, work, completion);
    }
}
