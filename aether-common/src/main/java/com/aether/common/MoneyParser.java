package com.aether.common;

import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.regex.Pattern;

/** Parses user-facing amounts into integer minor units. */
public final class MoneyParser {
    private static final Pattern AMOUNT = Pattern.compile("(\\d+(?:\\.\\d*)?|\\.\\d+)([kmb%]?)");

    public enum Error { INVALID_SYNTAX, TOO_MANY_DECIMALS, BELOW_MINIMUM, EXCEEDS_CAPACITY }

    public record Result(long amount, @Nullable Error error) {
        public boolean valid() { return error == null; }
    }

    private MoneyParser() {}

    public static boolean isRelative(String input) {
        String value = input.strip().toLowerCase(Locale.ROOT);
        return value.equals("all") || value.equals("half") || value.endsWith("%");
    }

    public static Result parse(String input, long available, long minimum, long capacity) {
        String value = input.strip().toLowerCase(Locale.ROOT);
        long amount;
        if (value.equals("all")) {
            amount = Math.min(available, capacity);
        } else if (value.equals("half")) {
            amount = available / 2;
        } else {
            var matcher = AMOUNT.matcher(value);
            if (value.length() > 64 || !matcher.matches()) return error(Error.INVALID_SYNTAX);
            BigDecimal parsed = new BigDecimal(matcher.group(1));
            String suffix = matcher.group(2);
            BigDecimal minor = switch (suffix) {
                case "k" -> parsed.movePointRight(5);
                case "m" -> parsed.movePointRight(8);
                case "b" -> parsed.movePointRight(11);
                case "%" -> {
                    if (parsed.compareTo(BigDecimal.valueOf(100)) > 0) yield null;
                    yield parsed.multiply(BigDecimal.valueOf(available)).movePointLeft(2).setScale(0, RoundingMode.DOWN);
                }
                default -> parsed.movePointRight(2);
            };
            if (minor == null) return error(Error.INVALID_SYNTAX);
            if (minor.scale() > 0) return error(Error.TOO_MANY_DECIMALS);
            if (minor.compareTo(BigDecimal.valueOf(capacity)) > 0) return error(Error.EXCEEDS_CAPACITY);
            amount = minor.longValueExact();
        }
        if (amount < minimum) return error(Error.BELOW_MINIMUM);
        if (amount > capacity) return error(Error.EXCEEDS_CAPACITY);
        return new Result(amount, null);
    }

    private static Result error(Error type) {
        return new Result(0, type);
    }
}
