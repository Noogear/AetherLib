package com.aether.text.placeholder;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Scope-local collector deduplicating identical PlaceholderAPI references to dense integer slot indices.
 */
public final class PapiSlotCollector {
    private final Map<String, Integer> dedup = new LinkedHashMap<>(4);
    private final List<CompiledPapiSlot> slots = new ArrayList<>(4);

    public int register(byte subjectKind, String tokenPercentWrapped, double defaultValue) {
        String key = subjectKind + "\0" + tokenPercentWrapped + "\0" + Double.doubleToLongBits(defaultValue);
        Integer existing = dedup.get(key);
        if (existing != null) return existing;
        CompiledPlaceholderTemplate tpl = CompiledPlaceholderTemplate.compileCached(tokenPercentWrapped);
        int idx = slots.size();
        slots.add(new CompiledPapiSlot(tokenPercentWrapped, tpl, defaultValue, subjectKind));
        dedup.put(key, idx);
        return idx;
    }

    public CompiledPapiSlot[] toArray() {
        return slots.isEmpty() ? CompiledPapiSlot.EMPTY_ARRAY : slots.toArray(CompiledPapiSlot[]::new);
    }

    public int size() {
        return slots.size();
    }
}
