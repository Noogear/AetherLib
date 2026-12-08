package com.aether.dialog;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;

public record DialogSession(Map<String, Object> variables, Runnable back, Consumer<VarSink> liveVars) {
    public DialogSession { variables = Map.copyOf(variables); }

    public DialogSession(Map<String, Object> variables, Runnable back) { this(variables, back, null); }

    @FunctionalInterface
    public interface VarSink {
        void var(String key, Object value);

        default void componentVar(String key, Component value) { var(key, value); }
    }

    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private final Map<String, Object> variables = new LinkedHashMap<>();
        private Runnable back;
        private Consumer<VarSink> liveVars;

        public Builder args(Object... args) {
            for (int index = 0; index < args.length; index++) variables.put(Integer.toString(index), args[index]);
            return this;
        }

        public Builder var(String key, Object value) { variables.put(key, value); return this; }
        public Builder componentVar(String key, Component value) { return var(key, value); }
        public Builder back(Runnable action) { back = action; return this; }
        public Builder liveVars(Consumer<VarSink> provider) { liveVars = provider; return this; }
        public DialogSession build() { return new DialogSession(variables, back, liveVars); }
    }
}
