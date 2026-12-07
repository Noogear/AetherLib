package com.aether.text.placeholder.registry;

public final class ParsedArgs {
    static final ParsedArgs EMPTY = new ParsedArgs(new Object[0]);
    private final Object[] values;

    ParsedArgs(Object[] values) {
        this.values = values;
    }

    public int intAt(int index) { return Math.toIntExact(longAt(index)); }
    public long longAt(int index) { return (long) values[index]; }
    public String stringAt(int index) { return (String) values[index]; }
}
