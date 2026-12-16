package com.aether.common.math;

import org.jetbrains.annotations.Nullable;

/**
 * Allocation-free, exception-free numeric parser optimized for hot-path placeholder
 * and config scalar decoding (tolerates surrounding whitespace, thousands commas,
 * scientific notation, and trailing {@code '%'}).
 */
public final class FastNumberParser {

    /** Exact IEEE-754 powers of 10 from 10^0 through 10^22. */
    private static final double[] POW10 = {
            1e0, 1e1, 1e2, 1e3, 1e4, 1e5, 1e6, 1e7, 1e8, 1e9, 1e10, 1e11,
            1e12, 1e13, 1e14, 1e15, 1e16, 1e17, 1e18, 1e19, 1e20, 1e21, 1e22
    };

    private FastNumberParser() {}

    public static double parseDouble(@Nullable String raw, double fallback) {
        if (raw == null) return fallback;
        int len = raw.length();
        int i = 0;
        while (i < len && raw.charAt(i) <= ' ') i++;
        while (len > i && raw.charAt(len - 1) <= ' ') len--;
        if (len > i && raw.charAt(len - 1) == '%') len--;
        if (i >= len) return fallback;

        boolean neg = false;
        char first = raw.charAt(i);
        if (first == '-') {
            neg = true;
            i++;
        } else if (first == '+') {
            i++;
        }

        double mantissa = 0.0;
        int digits = 0;
        boolean seenDot = false;
        int fracDigits = 0;
        while (i < len) {
            char c = raw.charAt(i);
            if (c >= '0' && c <= '9') {
                if (digits < 16) {
                    mantissa = mantissa * 10.0 + (c - '0');
                    if (seenDot) fracDigits++;
                } else if (!seenDot) {
                    fracDigits--;
                }
                digits++;
                i++;
            } else if (c == ',' && !seenDot) {
                i++;
            } else if (c == '.' && !seenDot) {
                seenDot = true;
                i++;
            } else if ((c == 'e' || c == 'E') && digits > 0) {
                i++;
                boolean expNeg = false;
                if (i < len && (raw.charAt(i) == '-' || raw.charAt(i) == '+')) {
                    expNeg = raw.charAt(i) == '-';
                    i++;
                }
                int exp = 0;
                int expDigits = 0;
                while (i < len && raw.charAt(i) >= '0' && raw.charAt(i) <= '9') {
                    if (exp < 1000) exp = exp * 10 + (raw.charAt(i) - '0');
                    expDigits++;
                    i++;
                }
                if (expDigits == 0) return fallback;
                fracDigits += expNeg ? exp : -exp;
                break;
            } else {
                return fallback;
            }
        }
        if (digits == 0 || i != len) return fallback;

        double value;
        if (fracDigits == 0) {
            value = mantissa;
        } else if (fracDigits > 0 && fracDigits < POW10.length) {
            value = mantissa / POW10[fracDigits];
        } else if (fracDigits < 0 && -fracDigits < POW10.length) {
            value = mantissa * POW10[-fracDigits];
        } else {
            value = mantissa * Math.pow(10.0, -fracDigits);
        }
        if (!Double.isFinite(value)) return fallback;
        return neg ? -value : value;
    }
}
