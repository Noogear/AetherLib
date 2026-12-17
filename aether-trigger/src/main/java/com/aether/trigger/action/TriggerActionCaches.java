package com.aether.trigger.action;

import com.aether.item.ItemMatcher;
import com.aether.trigger.scope.ScopeRegistry;
import com.aether.trigger.scope.ScopeType;
import com.aether.trigger.state.ScopedStateStore;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.world.MoonPhase;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.DoublePredicate;
import java.util.function.LongPredicate;
import java.util.function.Predicate;

/**
 * Shared compile-time caches and constraint parsers extracted from {@link TriggerActionLibrary}.
 */
public final class TriggerActionCaches {

    private static final int COMPILE_CACHE_LIMIT = 2_048;
    private static final Map<String, ScopeType> EXPLICIT_SCOPES = Map.of(
            "server", ScopeType.SERVER,
            "player", ScopeType.PLAYER,
            "island", ScopeType.ISLAND,
            "team", ScopeType.TEAM
    );
    private static final Map<Character, Long> TTL_UNITS = Map.of(
            't', 50L,
            's', 1_000L,
            'm', 60_000L,
            'h', 3_600_000L,
            'd', 86_400_000L
    );

    public record ParsedStateKey(@Nullable ScopeType explicitScope, String key) {
        public static ParsedStateKey parse(String raw) {
            String trimmed = raw.trim();
            int separator = trimmed.indexOf(':');
            if (separator > 0) {
                String prefix = trimmed.substring(0, separator).toLowerCase(Locale.ROOT);
                ScopeType explicit = EXPLICIT_SCOPES.get(prefix);
                if (explicit != null) {
                    return new ParsedStateKey(explicit, normalizeStateKey(trimmed.substring(separator + 1)));
                }
            }
            return new ParsedStateKey(null, normalizeStateKey(trimmed));
        }

        public ScopedStateStore.Address resolve(@Nullable Player player, ScopeRegistry scopes) {
            ScopeType scope = explicitScope != null ? explicitScope : (player == null ? ScopeType.SERVER : ScopeType.PLAYER);
            Object owner = switch (scope) {
                case SERVER -> ScopedStateStore.SERVER_SCOPE_KEY;
                case PLAYER -> player == null ? null : player.getUniqueId();
                case ISLAND, TEAM -> player == null ? null : scopes.resolveScopeKey(scope, player.getUniqueId());
            };
            if (owner == null) throw new IllegalArgumentException("No membership for " + scope);
            return new ScopedStateStore.Address(scope, owner, key);
        }

        private static String normalizeStateKey(String key) {
            String lower = key.toLowerCase(Locale.ROOT);
            int len = lower.length();
            if (len == 0 || len > 96) throw new IllegalArgumentException("Invalid state key: " + key);
            for (int i = 0; i < len; i++) {
                char c = lower.charAt(i);
                if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                        || c == '_' || c == '.' || c == ':' || c == '/' || c == '-')) {
                    throw new IllegalArgumentException("Invalid state key: " + key);
                }
            }
            return lower;
        }
    }

    private final Cache<String, ItemMatcher> itemMatcherCache = Caffeine.newBuilder().maximumSize(COMPILE_CACHE_LIMIT).build();
    private final Cache<String, Optional<PotionEffectType>> effectTypeCache = Caffeine.newBuilder().maximumSize(512).build();
    private final Cache<String, Optional<ParsedStateKey>> stateKeyCache = Caffeine.newBuilder().maximumSize(COMPILE_CACHE_LIMIT).build();
    private final Cache<String, Optional<DoublePredicate>> numericCache = Caffeine.newBuilder().maximumSize(COMPILE_CACHE_LIMIT).build();
    private final Cache<String, Optional<DoublePredicate>> nonNegNumericCache = Caffeine.newBuilder().maximumSize(COMPILE_CACHE_LIMIT).build();
    private final Cache<String, Optional<LongPredicate>> timeCache = Caffeine.newBuilder().maximumSize(512).build();
    private final Cache<String, Optional<Predicate<MoonPhase>>> moonPhaseCache = Caffeine.newBuilder().maximumSize(64).build();
    private final Cache<String, Optional<NamespacedKey>> keyCache = Caffeine.newBuilder().maximumSize(COMPILE_CACHE_LIMIT).build();

    public ItemMatcher cachedMatcher(String arg) {
        return itemMatcherCache.get(arg, ItemMatcher::parse);
    }

    public @Nullable PotionEffectType cachedEffectType(String arg) {
        if (Bukkit.getServer() == null) return null;
        return effectTypeCache.get(arg.trim().toLowerCase(Locale.ROOT), key -> {
            NamespacedKey nk = NamespacedKey.fromString(key);
            return Optional.ofNullable(nk == null ? null : RegistryAccess.registryAccess().getRegistry(RegistryKey.MOB_EFFECT).get(nk));
        }).orElse(null);
    }

    public @Nullable ParsedStateKey cachedStateKey(String arg) {
        return stateKeyCache.get(arg, raw -> {
            try { return Optional.of(ParsedStateKey.parse(raw)); }
            catch (IllegalArgumentException invalid) { return Optional.empty(); }
        }).orElse(null);
    }

    public @Nullable DoublePredicate cachedNumeric(String arg, boolean nonNegativeOnly) {
        var cache = nonNegativeOnly ? nonNegNumericCache : numericCache;
        return cache.get(arg, raw -> {
            try { return Optional.of(parseNumericConstraint(raw, nonNegativeOnly)); }
            catch (IllegalArgumentException invalid) { return Optional.empty(); }
        }).orElse(null);
    }

    public @Nullable LongPredicate cachedTime(String arg) {
        return timeCache.get(arg, raw -> {
            try { return Optional.of(parseTimeConstraint(raw)); }
            catch (IllegalArgumentException invalid) { return Optional.empty(); }
        }).orElse(null);
    }

    public @Nullable Predicate<MoonPhase> cachedMoonPhase(String arg) {
        return moonPhaseCache.get(arg, raw -> {
            try { return Optional.of(parseMoonPhase(raw)); }
            catch (IllegalArgumentException invalid) { return Optional.empty(); }
        }).orElse(null);
    }

    public @Nullable NamespacedKey cachedKey(String arg) {
        return keyCache.get(arg.trim().toLowerCase(Locale.ROOT), key -> Optional.ofNullable(NamespacedKey.fromString(key)))
                .orElse(null);
    }

    public static DoublePredicate parseNumericConstraint(String raw, boolean nonNegativeOnly) {
        String text = raw.trim();
        if (text.isEmpty()) throw new IllegalArgumentException("Empty numeric constraint");
        int dots = text.indexOf("..");
        if (dots >= 0) {
            String left = text.substring(0, dots).trim();
            String right = text.substring(dots + 2).trim();
            if (left.isEmpty() && right.isEmpty()) throw new IllegalArgumentException("Empty numeric range");
            double min = left.isEmpty() ? Double.NEGATIVE_INFINITY : parseFinite(left, nonNegativeOnly);
            double max = right.isEmpty() ? Double.POSITIVE_INFINITY : parseFinite(right, nonNegativeOnly);
            if (min > max) throw new IllegalArgumentException("Range min exceeds max");
            return value -> value >= min && value <= max;
        }
        if (text.startsWith(">=")) { double b = parseFinite(text.substring(2), nonNegativeOnly); return v -> v >= b; }
        if (text.startsWith("<=")) { double b = parseFinite(text.substring(2), nonNegativeOnly); return v -> v <= b; }
        if (text.startsWith("==")) { double b = parseFinite(text.substring(2), nonNegativeOnly); return v -> Double.compare(v, b) == 0; }
        if (text.startsWith(">")) { double b = parseFinite(text.substring(1), nonNegativeOnly); return v -> v > b; }
        if (text.startsWith("<")) { double b = parseFinite(text.substring(1), nonNegativeOnly); return v -> v < b; }
        double bound = parseFinite(text, nonNegativeOnly);
        return value -> value >= bound;
    }

    public static LongPredicate parseTimeConstraint(String raw) {
        String text = raw.trim().toLowerCase(Locale.ROOT);
        if ("day".equals(text)) return time -> time < 13_000L || time >= 23_000L;
        if ("night".equals(text)) return time -> time >= 13_000L && time < 23_000L;
        int dots = text.indexOf("..");
        if (dots >= 0) {
            String left = text.substring(0, dots).trim();
            String right = text.substring(dots + 2).trim();
            if (left.isEmpty() && right.isEmpty()) throw new IllegalArgumentException("Empty time range");
            long min = left.isEmpty() ? Long.MIN_VALUE : Long.parseLong(left);
            long max = right.isEmpty() ? Long.MAX_VALUE : Long.parseLong(right);
            if (!left.isEmpty() && !right.isEmpty() && min > max) {
                return time -> time >= min || time <= max;
            }
            return time -> time >= min && time <= max;
        }
        if (text.startsWith(">=")) { long b = Long.parseLong(text.substring(2).trim()); return t -> t >= b; }
        if (text.startsWith("<=")) { long b = Long.parseLong(text.substring(2).trim()); return t -> t <= b; }
        if (text.startsWith("==")) { long b = Long.parseLong(text.substring(2).trim()); return t -> t == b; }
        if (text.startsWith(">")) { long b = Long.parseLong(text.substring(1).trim()); return t -> t > b; }
        if (text.startsWith("<")) { long b = Long.parseLong(text.substring(1).trim()); return t -> t < b; }
        long exact = Long.parseLong(text);
        return time -> time == exact;
    }

    public static Predicate<MoonPhase> parseMoonPhase(String raw) {
        String text = raw.trim();
        if (text.isEmpty()) throw new IllegalArgumentException("Empty moon phase");
        if (text.length() == 1 && text.charAt(0) >= '0' && text.charAt(0) <= '7') {
            int index = text.charAt(0) - '0';
            MoonPhase[] phases = MoonPhase.values();
            if (index >= phases.length) throw new IllegalArgumentException("Invalid moon phase: " + raw);
            MoonPhase expected = phases[index];
            return actual -> actual == expected;
        }
        MoonPhase expected = MoonPhase.valueOf(text.replace('-', '_').toUpperCase(Locale.ROOT));
        return actual -> actual == expected;
    }

    public static long ttlMillis(String text) {
        String ttl = text.trim().toLowerCase(Locale.ROOT);
        if (!ttl.matches("[0-9]+[tsmhd]?")) throw new IllegalArgumentException("Invalid TTL: " + text);
        char last = ttl.charAt(ttl.length() - 1);
        if (Character.isDigit(last)) return Math.multiplyExact(Long.parseLong(ttl), 1_000L);
        long unit = TTL_UNITS.getOrDefault(last, 1_000L);
        return Math.multiplyExact(Long.parseLong(ttl.substring(0, ttl.length() - 1)), unit);
    }

    public static ScopedStateStore.Kind stateKind(String text) {
        if (text.equalsIgnoreCase("true") || text.equalsIgnoreCase("false")) return ScopedStateStore.Kind.FLAG;
        try {
            return Double.isFinite(Double.parseDouble(text)) ? ScopedStateStore.Kind.NUMBER : ScopedStateStore.Kind.STRING;
        } catch (NumberFormatException invalid) {
            return ScopedStateStore.Kind.STRING;
        }
    }

    public static boolean matchesNamespacedCsv(String actual, String expectedCsv) {
        String normActual = actual.trim().toLowerCase(Locale.ROOT);
        int actualColon = normActual.indexOf(':');
        String shortActual = actualColon > 0 ? normActual.substring(actualColon + 1) : normActual;
        for (String token : expectedCsv.split("[,;]")) {
            String exp = token.trim().toLowerCase(Locale.ROOT);
            if (exp.isEmpty()) continue;
            if ("*".equals(exp) || "all".equals(exp) || exp.equals(normActual)) return true;
            if (exp.indexOf(':') < 0 && exp.equals(shortActual)) return true;
            if (actualColon < 0 && exp.equals("minecraft:" + normActual)) return true;
        }
        return false;
    }

    public static boolean parseStrictBoolean(String v) {
        if ("true".equalsIgnoreCase(v)) return true;
        if ("false".equalsIgnoreCase(v)) return false;
        throw new IllegalArgumentException("Expected boolean: " + v);
    }

    public static int nonNegative(String text) {
        int value = Integer.parseInt(text.trim());
        if (value < 0) throw new IllegalArgumentException("Expected a nonnegative number");
        return value;
    }

    public static double finiteDouble(String text) {
        double value = Double.parseDouble(text.trim());
        if (!Double.isFinite(value)) throw new IllegalArgumentException("Expected a finite number");
        return value;
    }

    public static double nonNegativeDouble(String text) {
        double value = finiteDouble(text);
        if (value < 0.0) throw new IllegalArgumentException("Expected a nonnegative number");
        return value;
    }

    public static double parsePositiveDouble(String text) {
        double value = finiteDouble(text);
        if (value <= 0.0) throw new IllegalArgumentException("Expected a positive finite number");
        return value;
    }

    private static double parseFinite(String text, boolean nonNegativeOnly) {
        double value = Double.parseDouble(text.trim());
        if (!Double.isFinite(value) || (nonNegativeOnly && value < 0.0)) {
            throw new IllegalArgumentException("Invalid numeric bound: " + text);
        }
        return value;
    }
}
