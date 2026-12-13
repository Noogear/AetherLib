package com.aether.advancement.objective;

import java.util.Map;

public record SampleResult(double value, Map<String, String> facts) {
    public SampleResult {
        if (!Double.isFinite(value) || value < 0) throw new IllegalArgumentException("Invalid objective sample");
        facts = facts == null ? Map.of() : Map.copyOf(facts);
    }

    public SampleResult(double value) {
        this(value, Map.of());
    }
}
