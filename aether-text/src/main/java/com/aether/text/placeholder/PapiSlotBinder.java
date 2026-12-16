package com.aether.text.placeholder;

import com.aether.common.math.FastNumberParser;
import com.aether.text.AetherText;
import net.kyori.adventure.text.Component;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;
import java.util.Map;

/**
 * Compile-once, zero-regex PlaceholderAPI formula &amp; text slot binder backed by
 * {@link CompiledPlaceholderTemplate} and {@link AetherText#externalPlaceholderBackend()}.
 *
 * <p>Supports standard actor tokens ({@code %id_params%}, {@code %owner:id_params%}),
 * target tokens ({@code %target:id_params%}), relational tokens ({@code %rel_id_params%}),
 * and inline numeric defaults using {@code :-} (e.g. {@code %vault_eco_balance:-0%}).
 */
public final class PapiSlotBinder {

    private static final ThreadLocal<DecimalFormat> COMPACT_NUM = ThreadLocal.withInitial(() -> {
        DecimalFormat df = new DecimalFormat("0.##", DecimalFormatSymbols.getInstance(Locale.ROOT));
        df.setGroupingUsed(false);
        return df;
    });

    /** Host MiniMessage / locale renderer hook for compile-time static vs dynamic text binding. */
    public interface TextRenderer {
        @Nullable Component renderStatic(String markup);
        @Nullable Component renderForPlayer(Player player, @Nullable LivingEntity target, String markup);
        @Nullable String resolveLang(Player player, String key);
    }

    private PapiSlotBinder() {}

    /**
     * Scans a raw math formula for {@code %...%} placeholder tokens without confusing arithmetic modulo
     * operators ({@code a % b}) or percentage literals ({@code 15%}). Replaces each token with
     * {@code __papi_<slot>} so it passes untouched through math normalization and simplification.
     */
    public static String extractFormulaTokens(String expr, @Nullable PapiSlotCollector collector) {
        if (collector == null || expr == null || expr.length() < 4 || expr.indexOf('%') < 0) {
            return expr;
        }
        int len = expr.length();
        StringBuilder sb = null;
        int i = 0;
        while (i < len) {
            char c = expr.charAt(i);
            if (c == '%' && i + 3 < len && isTokenStart(expr.charAt(i + 1))) {
                int close = findFormulaTokenEnd(expr, i + 1);
                if (close > i + 2) {
                    String inner = expr.substring(i + 1, close);
                    if (sb == null) {
                        sb = new StringBuilder(len);
                        sb.append(expr, 0, i);
                    }
                    int slot = parseAndRegister(inner, collector);
                    sb.append("__papi_").append(slot);
                    i = close + 1;
                    continue;
                }
            }
            if (sb != null) sb.append(c);
            i++;
        }
        return sb != null ? sb.toString() : expr;
    }

    /** Precise formula-context check recognizing {@code %id_params%} without matching percentage literals. */
    public static boolean hasFormulaTokens(@Nullable String expr) {
        if (expr == null || expr.length() < 4 || expr.indexOf('%') < 0) return false;
        int len = expr.length();
        for (int i = 0; i + 3 < len; i++) {
            if (expr.charAt(i) == '%' && isTokenStart(expr.charAt(i + 1)) && findFormulaTokenEnd(expr, i + 1) > i + 2) {
                return true;
            }
        }
        return false;
    }

    /** Fast inline token check distinguishing plain constants from PAPI or {@code lang:} templates. */
    public static boolean hasDynamicMarkers(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) return false;
        return raw.startsWith("lang:") || CompiledPlaceholderTemplate.hasPotentialToken(raw);
    }

    public static String applyStaticVars(String raw, @Nullable Map<String, Double> constantVars) {
        if (raw.indexOf('{') < 0 || constantVars == null || constantVars.isEmpty()) return raw;
        String out = raw;
        DecimalFormat df = COMPACT_NUM.get();
        for (var e : constantVars.entrySet()) {
            String key = e.getKey();
            String token = "{" + key + "}";
            if (out.contains(token)) {
                out = out.replace(token, df.format(e.getValue()));
            }
            if (key.indexOf('_') >= 0) {
                String kebab = "{" + key.replace('_', '-') + "}";
                if (out.contains(kebab)) {
                    out = out.replace(kebab, df.format(e.getValue()));
                }
            }
        }
        return out;
    }

    /** Evaluates {@code %target:id_params%} spans cleanly against {@code target}. */
    public static String rewriteTargetTokens(String raw, @Nullable Player actor, @Nullable LivingEntity target) {
        if (!raw.contains("%target:")) return raw;
        ExternalPlaceholderBackend backend = AetherText.externalPlaceholderBackend();
        OfflinePlayer targetOp = target instanceof OfflinePlayer op ? op : null;
        int len = raw.length();
        StringBuilder sb = new StringBuilder(len);
        int i = 0;
        while (i < len) {
            if (raw.startsWith("%target:", i)) {
                int close = raw.indexOf('%', i + 8);
                if (close > i + 8) {
                    String unwrapped = "%" + raw.substring(i + 8, close) + "%";
                    if (backend != null && backend.isAvailable() && targetOp != null) {
                        String val = CompiledPlaceholderTemplate.compileCached(unwrapped).evaluatePlain(backend, targetOp, actor);
                        sb.append(val != null ? val : "");
                    }
                    i = close + 1;
                    continue;
                }
            }
            sb.append(raw.charAt(i));
            i++;
        }
        return sb.toString();
    }

    public static String evaluateTemplateString(
            CompiledPlaceholderTemplate tpl,
            @Nullable Player actor,
            @Nullable LivingEntity target
    ) {
        ExternalPlaceholderBackend backend = AetherText.externalPlaceholderBackend();
        if (backend == null || !backend.isAvailable() || !tpl.hasPercentTokens()) {
            return tpl.evaluatePlain(null, null, null);
        }
        OfflinePlayer owner = (tpl.requiresViewer() && target instanceof OfflinePlayer op) ? op : actor;
        return tpl.evaluatePlain(backend, owner, actor);
    }

    private static int parseAndRegister(String inner, PapiSlotCollector collector) {
        double defVal = 0.0;
        int defIdx = inner.indexOf(":-");
        String body = inner;
        if (defIdx > 0) {
            defVal = FastNumberParser.parseDouble(inner.substring(defIdx + 2), 0.0);
            body = inner.substring(0, defIdx);
        }
        byte subject = CompiledPapiSlot.SUBJECT_ACTOR;
        String wrapped;
        if (body.regionMatches(true, 0, "target:", 0, 7)) {
            subject = CompiledPapiSlot.SUBJECT_TARGET;
            wrapped = "%" + body.substring(7) + "%";
        } else if (body.regionMatches(true, 0, "owner:", 0, 6)) {
            wrapped = "%" + body.substring(6) + "%";
        } else if (body.regionMatches(true, 0, "rel_", 0, 4)) {
            subject = CompiledPapiSlot.SUBJECT_RELATIONAL;
            wrapped = "%" + body + "%";
        } else {
            wrapped = "%" + body + "%";
        }
        return collector.register(subject, wrapped, defVal);
    }

    private static boolean isTokenStart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static int findFormulaTokenEnd(String expr, int start) {
        int len = expr.length();
        int braceDepth = 0;
        boolean seenUnderscore = false;
        for (int i = start; i < len; i++) {
            char c = expr.charAt(i);
            if (c == '{') braceDepth++;
            else if (c == '}' && braceDepth > 0) braceDepth--;
            else if (c == '_' && braceDepth == 0) seenUnderscore = true;
            else if (c == '%' && braceDepth == 0) return seenUnderscore ? i : -1;
            else if (c <= ' ' || c == '(' || c == ')' || c == '+' || c == '*' || c == '/' || c == ',' || c == '?') {
                if (braceDepth == 0) return -1;
            }
        }
        return -1;
    }
}
