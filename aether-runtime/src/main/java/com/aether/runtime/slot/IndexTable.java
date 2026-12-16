package com.aether.runtime.slot;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Immutable bidirectional {@code String <-> dense int slot} lookup table eliminating
 * hot-path string hashing and map lookups after compile/reload time.
 */
public final class IndexTable {

    public static final IndexTable EMPTY = new IndexTable(Map.of(), new String[0]);

    private final Map<String, Integer> toSlot;
    private final String[] bySlot;

    private IndexTable(Map<String, Integer> toSlot, String[] bySlot) {
        this.toSlot = toSlot;
        this.bySlot = bySlot;
    }

    public static IndexTable of(Collection<String> keys) {
        if (keys == null || keys.isEmpty()) return EMPTY;
        Map<String, Integer> map = new LinkedHashMap<>(keys.size() * 2);
        List<String> list = new ArrayList<>(keys.size());
        for (String raw : keys) {
            if (raw == null || raw.isBlank()) continue;
            String norm = raw.trim().toLowerCase(Locale.ROOT).replace('-', '_');
            if (!map.containsKey(norm)) {
                map.put(norm, list.size());
                list.add(norm);
            }
        }
        return list.isEmpty() ? EMPTY : new IndexTable(Map.copyOf(map), list.toArray(String[]::new));
    }

    public int slotOf(@Nullable String key) {
        if (key == null || bySlot.length == 0) return -1;
        Integer direct = toSlot.get(key);
        if (direct != null) return direct;
        Integer v = toSlot.get(key.trim().toLowerCase(Locale.ROOT).replace('-', '_'));
        return v != null ? v : -1;
    }

    public String keyAt(int slot) {
        return bySlot[slot];
    }

    public int size() {
        return bySlot.length;
    }
}
