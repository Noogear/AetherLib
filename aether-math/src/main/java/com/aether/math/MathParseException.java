package com.aether.math;

/**
 * Exception thrown when a mathematical expression cannot be parsed or bound to variables,
 * carrying the offending column offset and a visual caret pointer.
 */
public final class MathParseException extends IllegalArgumentException {

    private final String expression;
    private final int offset;

    public MathParseException(String expression, int offset, String message) {
        super(formatMessage(expression, offset, message));
        this.expression = expression != null ? expression : "";
        this.offset = Math.max(0, offset);
    }

    public String expression() {
        return expression;
    }

    public int offset() {
        return offset;
    }

    private static String formatMessage(String expr, int offset, String message) {
        if (expr == null || expr.isEmpty()) {
            return message;
        }
        int clamped = Math.max(0, Math.min(offset, expr.length()));
        return message + " (at column " + (clamped + 1) + ")\n  " + expr + "\n  " + " ".repeat(clamped) + "^";
    }
}
