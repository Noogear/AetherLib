package com.aether.advancement.objective;

import com.aether.text.AetherText;
import org.bukkit.entity.Player;

import java.util.Locale;
import java.util.Set;

public final class PapiObjective {
    public static final String ID = "builtin:papi";

    private PapiObjective() {}

    public static double sampleNumeric(Player player, String placeholder) {
        if (player == null || placeholder == null) return Double.NaN;
        String actual = AetherText.applyExternalPlaceholders(player, player, placeholder);
        if (actual == null || actual.equals(placeholder)) return Double.NaN;
        try {
            double parsed = Double.parseDouble(actual.trim());
            return Double.isFinite(parsed) ? parsed : Double.NaN;
        } catch (NumberFormatException invalid) {
            return Double.NaN;
        }
    }

    public record Check(String placeholder, String operator, String target) {
        public Check {
            if (!placeholder.matches("%[^%]+%") || !Set.of(">=", ">", "<=", "<", "==", "!=", "contains").contains(operator)) {
                throw new IllegalArgumentException("Invalid placeholder comparison");
            }
            if (!operator.equals("==") && !operator.equals("!=") && !operator.equals("contains")) {
                if (!Double.isFinite(Double.parseDouble(target))) {
                    throw new IllegalArgumentException("Invalid numeric comparison target");
                }
            }
        }

        public boolean matches(Player player) {
            String actual = AetherText.applyExternalPlaceholders(player, player, placeholder);
            if (actual == null || actual.equals(placeholder)) return false;
            return switch (operator) {
                case "==" -> actual.equalsIgnoreCase(target);
                case "!=" -> !actual.equalsIgnoreCase(target);
                case "contains" -> actual.toLowerCase(Locale.ROOT)
                        .contains(target.toLowerCase(Locale.ROOT));
                default -> compareNumber(actual, Double.parseDouble(target), operator);
            };
        }

        private static boolean compareNumber(String actual, double expected, String operator) {
            try {
                double value = Double.parseDouble(actual.trim());
                if (!Double.isFinite(value)) return false;
                return switch (operator) {
                    case ">=" -> value >= expected;
                    case ">" -> value > expected;
                    case "<=" -> value <= expected;
                    case "<" -> value < expected;
                    default -> false;
                };
            } catch (NumberFormatException invalid) {
                return false;
            }
        }
    }
}
