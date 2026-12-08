package com.aether.dialog;

import com.aether.text.AetherText;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.google.gson.Gson;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.bukkit.entity.Player;

final class DialogTaintGuard {
    private static final Gson JSON = new Gson();
    private static final Pattern WORD = Pattern.compile("[A-Za-z0-9_.-]+");
    private static final Pattern TOKEN = Pattern.compile("\\{([a-zA-Z0-9_.:-]+)(?:\\|(json|snbt|raw))?}");

    private DialogTaintGuard() {}

    static String command(String template, Function<String, ?> variables) {
        return command(template, null, variables);
    }

    static String command(String template, Player player, Function<String, ?> variables) {
        var matcher = TOKEN.matcher(template);
        StringBuilder out = new StringBuilder(template.length());
        int end = 0;
        while (matcher.find()) {
            out.append(expandLiteralPlaceholders(template.substring(end, matcher.start()), player));
            Object value = variables.apply(matcher.group(1));
            if (value == null) throw new IllegalArgumentException("Missing command argument " + matcher.group(1));
            String raw = value.toString();
            if (raw.codePoints().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("Invalid control character in command argument");
            }
            switch (matcher.group(2) == null ? "" : matcher.group(2)) {
                case "json" -> out.append(JSON.toJson(raw));
                case "snbt" -> out.append('"').append(raw.replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
                case "raw" -> out.append(raw);
                default -> {
                    if (!WORD.matcher(raw).matches()) throw new IllegalArgumentException("Unsafe command argument " + matcher.group(1));
                    out.append(raw);
                }
            }
            end = matcher.end();
        }
        out.append(expandLiteralPlaceholders(template.substring(end), player));
        String result = out.toString().strip();
        if (result.startsWith("/")) result = result.substring(1).stripLeading();
        if (result.isEmpty() || result.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid command");
        }
        return result;
    }

    private static String expandLiteralPlaceholders(String segment, Player player) {
        if (player == null || !CompiledPlaceholderTemplate.hasPotentialToken(segment)) return segment;
        var backend = AetherText.externalPlaceholderBackend();
        if (backend == null || !backend.isAvailable()) return segment;
        StringBuilder out = new StringBuilder(segment.length());
        int i = 0;
        int len = segment.length();
        while (i < len) {
            if (segment.charAt(i) == '%') {
                int close = CompiledPlaceholderTemplate.externalTokenEnd(segment, i);
                if (close > i) {
                    String token = segment.substring(i, close + 1);
                    String evaluated = CompiledPlaceholderTemplate.compileCached(token).evaluatePlain(backend, player, player);
                    if (evaluated.codePoints().anyMatch(Character::isISOControl)) {
                        throw new IllegalArgumentException("Invalid control character in placeholder command argument");
                    }
                    if (!evaluated.equals(token) && !WORD.matcher(evaluated).matches()) {
                        throw new IllegalArgumentException("Unsafe placeholder command argument " + token);
                    }
                    out.append(evaluated);
                    i = close + 1;
                    continue;
                }
            }
            out.append(segment.charAt(i++));
        }
        return out.toString();
    }
}
