package com.aether.common;

import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.regex.Pattern;

/** Parses user-facing amounts (including k/m/b/t/q, Chinese 万/亿, %, all, half) into integer minor units. */
public final class MoneyParser {
    private static final Pattern AMOUNT = Pattern.compile("(\\d+(?:\\.\\d*)?|\\.\\d+)([kmbtq%万亿]?)");

    public enum Error { INVALID_SYNTAX, TOO_MANY_DECIMALS, BELOW_MINIMUM, EXCEEDS_CAPACITY }

    public record Result(long amount, @Nullable Error error) {
        public boolean valid() { return error == null; }
    }

    private MoneyParser() {}

    public static boolean isRelative(String input) {
        if (input == null) return false;
        String value = input.strip().toLowerCase(Locale.ROOT);
        return value.equals("all") || value.equals("half") || value.endsWith("%");
    }

    public static Result parse(String input, long available, long minimum, long capacity) {
        return parse(input, 2, available, minimum, capacity);
    }

    public static Result parse(String input, int scale, long available, long minimum, long capacity) {
        if (input == null || scale < 0 || scale > 6) return error(Error.INVALID_SYNTAX);
        String value = input.strip().toLowerCase(Locale.ROOT);
        long amount;
        if (value.equals("all")) {
            amount = Math.min(available, capacity);
        } else if (value.equals("half")) {
            amount = available / 2L;
        } else {
            var matcher = AMOUNT.matcher(value);
            if (value.length() > 64 || !matcher.matches()) return error(Error.INVALID_SYNTAX);
            BigDecimal parsed;
            try {
                parsed = new BigDecimal(matcher.group(1));
            } catch (NumberFormatException ex) {
                return error(Error.INVALID_SYNTAX);
            }
            String suffix = matcher.group(2);
            BigDecimal minor = switch (suffix) {
                case "k" -> parsed.movePointRight(scale + 3);
                case "万" -> parsed.movePointRight(scale + 4);
                case "m" -> parsed.movePointRight(scale + 6);
                case "亿" -> parsed.movePointRight(scale + 8);
                case "b" -> parsed.movePointRight(scale + 9);
                case "t" -> parsed.movePointRight(scale + 12);
                case "q" -> parsed.movePointRight(scale + 15);
                case "%" -> {
                    if (parsed.compareTo(BigDecimal.valueOf(100)) > 0) yield null;
                    yield parsed.multiply(BigDecimal.valueOf(available)).movePointLeft(2).setScale(0, RoundingMode.DOWN);
                }
                default -> parsed.movePointRight(scale);
            };
            if (minor == null) return error(Error.INVALID_SYNTAX);
            minor = minor.stripTrailingZeros();
            if (minor.scale() > 0) return error(Error.TOO_MANY_DECIMALS);
            if (minor.compareTo(BigDecimal.valueOf(capacity)) > 0) return error(Error.EXCEEDS_CAPACITY);
            try {
                amount = minor.longValueExact();
            } catch (ArithmeticException ex) {
                return error(Error.EXCEEDS_CAPACITY);
            }
        }
        if (amount < minimum) return error(Error.BELOW_MINIMUM);
        if (amount > capacity) return error(Error.EXCEEDS_CAPACITY);
        return new Result(amount, null);
    }

    private static Result error(Error type) {
        return new Result(0, type);
    }
}
