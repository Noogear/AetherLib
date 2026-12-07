package com.aether.text.placeholder.registry;

import java.util.ArrayList;
import java.util.List;

final class PrefixPattern {
    private final String[] literals;
    private final Type[] types;
    private final String documented;

    private enum Type { STRING, INT, LONG }

    PrefixPattern(String pattern) {
        List<String> parts = new ArrayList<>();
        List<Type> parameters = new ArrayList<>();
        StringBuilder documentation = new StringBuilder();
        int position = 0;
        int open;
        while ((open = pattern.indexOf('{', position)) >= 0) {
            int close = pattern.indexOf('}', open + 1);
            String literal = pattern.substring(position, open);
            if (close <= open + 1 || literal.isEmpty() || literal.indexOf('}') >= 0) {
                throw new IllegalArgumentException("Invalid placeholder pattern: " + pattern);
            }
            String parameter = pattern.substring(open + 1, close);
            int colon = parameter.indexOf(':');
            String name = colon < 0 ? parameter : parameter.substring(0, colon);
            if (name.isEmpty() || !name.chars().allMatch(c -> Character.isLetterOrDigit(c) || c == '_')) {
                throw new IllegalArgumentException("Invalid placeholder parameter: " + parameter);
            }
            parameters.add(colon < 0 ? Type.STRING : Type.valueOf(parameter.substring(colon + 1).toUpperCase(java.util.Locale.ROOT)));
            parts.add(literal);
            documentation.append(literal).append('<').append(name).append('>');
            position = close + 1;
        }
        String suffix = pattern.substring(position);
        if (parameters.isEmpty() || suffix.indexOf('}') >= 0) {
            throw new IllegalArgumentException("Invalid placeholder pattern: " + pattern);
        }
        parts.add(suffix);
        this.literals = parts.toArray(String[]::new);
        this.types = parameters.toArray(Type[]::new);
        this.documented = documentation.append(suffix).toString();
    }

    String prefix() { return literals[0]; }
    String documented() { return documented; }

    ParsedArgs match(String input) {
        String suffix = literals[types.length];
        if (!input.endsWith(suffix)) {
            return null;
        }
        int start = prefix().length();
        int limit = input.length() - suffix.length();
        Object[] args = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            int end = i == types.length - 1 ? limit : input.indexOf(literals[i + 1], start);
            if (end <= start || end > limit) {
                return null;
            }
            if (types[i] == Type.STRING) {
                args[i] = input.substring(start, end);
            } else {
                if (!parseNumber(input, start, end, types[i], args, i)) return null;
            }
            start = end + literals[i + 1].length();
        }
        return new ParsedArgs(args);
    }

    private static boolean parseNumber(String value, int start, int end, Type type, Object[] args, int index) {
        boolean negative = value.charAt(start) == '-';
        if (negative || value.charAt(start) == '+') start++;
        if (start == end) return false;

        long limit = type == Type.INT ? (negative ? Integer.MIN_VALUE : -Integer.MAX_VALUE)
                : negative ? Long.MIN_VALUE : -Long.MAX_VALUE;
        long result = 0;
        for (int i = start; i < end; i++) {
            int digit = value.charAt(i) - '0';
            if (digit < 0 || digit > 9 || result < limit / 10) return false;
            result *= 10;
            if (result < limit + digit) return false;
            result -= digit;
        }
        args[index] = negative ? result : -result;
        return true;
    }
}
