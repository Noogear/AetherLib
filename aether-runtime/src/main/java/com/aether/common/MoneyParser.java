package com.aether.common;

import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;

/** Parses user-facing amounts (including k/m/b/t/q, Chinese 万/亿, %, all, half) into integer minor units. */
public final class MoneyParser {
    private static final long[] POW10 = {
            1L, 10L, 100L, 1_000L, 10_000L, 100_000L, 1_000_000L,
            10_000_000L, 100_000_000L, 1_000_000_000L, 10_000_000_000L,
            100_000_000_000L, 1_000_000_000_000L, 10_000_000_000_000L,
            100_000_000_000_000L, 1_000_000_000_000_000L, 10_000_000_000_000_000L,
            100_000_000_000_000_000L, 1_000_000_000_000_000_000L
    };
    private static final Result ERR_INVALID = new Result(0, Error.INVALID_SYNTAX);
    private static final Result ERR_DECIMALS = new Result(0, Error.TOO_MANY_DECIMALS);
    private static final Result ERR_MIN = new Result(0, Error.BELOW_MINIMUM);
    private static final Result ERR_CAPACITY = new Result(0, Error.EXCEEDS_CAPACITY);

    public enum Error { INVALID_SYNTAX, TOO_MANY_DECIMALS, BELOW_MINIMUM, EXCEEDS_CAPACITY }

    public record Result(long amount, @Nullable Error error) {
        public boolean valid() { return error == null; }
    }

    private static final java.util.Map<Character, Integer> SUFFIX_SHIFTS = java.util.Map.of(
            'k', 3, '万', 4, 'm', 6, '亿', 8, 'b', 9, 't', 12, 'q', 15);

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
            int len = value.length();
            if (len == 0 || len > 64) return ERR_INVALID;
            char last = value.charAt(len - 1);
            int numEnd = (last == 'k' || last == 'm' || last == 'b' || last == 't'
                    || last == 'q' || last == '%' || last == '万' || last == '亿') ? len - 1 : len;
            char suffix = numEnd < len ? last : '\0';
            if (numEnd == 0) return ERR_INVALID;
            int dotPos = -1;
            int digits = 0;
            long mantissa = 0L;
            boolean overflow = false;
            int fracDigits = 0;
            for (int i = 0; i < numEnd; i++) {
                char c = value.charAt(i);
                if (c >= '0' && c <= '9') {
                    digits++;
                    if (dotPos >= 0) fracDigits++;
                    if (!overflow) {
                        int d = c - '0';
                        if (mantissa > (Long.MAX_VALUE - d) / 10L) {
                            overflow = true;
                        } else {
                            mantissa = mantissa * 10L + d;
                        }
                    }
                } else if (c == '.' && dotPos < 0) {
                    dotPos = i;
                } else {
                    return ERR_INVALID;
                }
            }
            if (digits == 0) return ERR_INVALID;
            if (!overflow && suffix != '%') {
                int shift = scale + SUFFIX_SHIFTS.getOrDefault(suffix, 0) - fracDigits;
                if (mantissa == 0L) {
                    amount = 0L;
                } else if (shift >= 0) {
                    if (shift >= POW10.length || mantissa > capacity / POW10[shift]) {
                        return ERR_CAPACITY;
                    }
                    amount = mantissa * POW10[shift];
                } else {
                    int drop = -shift;
                    if (drop >= POW10.length || mantissa % POW10[drop] != 0L) {
                        return ERR_DECIMALS;
                    }
                    amount = mantissa / POW10[drop];
                }
            } else {
                BigDecimal parsed = new BigDecimal(value.substring(0, numEnd));
                BigDecimal minor;
                if (suffix == '%') {
                    minor = parsed.compareTo(BigDecimal.valueOf(100)) > 0
                            ? null
                            : parsed.multiply(BigDecimal.valueOf(available)).movePointLeft(2).setScale(0, RoundingMode.DOWN);
                } else {
                    minor = parsed.movePointRight(scale + SUFFIX_SHIFTS.getOrDefault(suffix, 0));
                }
                if (minor == null) return ERR_INVALID;
                minor = minor.stripTrailingZeros();
                if (minor.scale() > 0) return ERR_DECIMALS;
                if (minor.compareTo(BigDecimal.valueOf(capacity)) > 0) return ERR_CAPACITY;
                try {
                    amount = minor.longValueExact();
                } catch (ArithmeticException ex) {
                    return ERR_CAPACITY;
                }
            }
        }
        if (amount < minimum) return ERR_MIN;
        if (amount > capacity) return ERR_CAPACITY;
        return new Result(amount, null);
    }

    private static Result error(Error type) {
        return switch (type) {
            case INVALID_SYNTAX -> ERR_INVALID;
            case TOO_MANY_DECIMALS -> ERR_DECIMALS;
            case BELOW_MINIMUM -> ERR_MIN;
            case EXCEEDS_CAPACITY -> ERR_CAPACITY;
        };
    }
}
