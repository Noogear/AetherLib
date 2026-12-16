package com.aether.runtime.tag;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Hierarchical tag slot index where every tag pre-computes the bitmask containing itself
 * AND all ancestor prefixes (e.g. {@code state.marked.frostbite} sets bits for
 * {@code state}, {@code state.marked}, and {@code state.marked.frostbite}).
 */
public final class TagIndex {

    public static final TagIndex EMPTY = new TagIndex(Map.of(), new String[0], new long[0][], 1);

    private final Map<String, Integer> toSlot;
    private final String[] bySlot;
    private final long[][] expandedMasks;
    private final int wordCount;

    private TagIndex(Map<String, Integer> toSlot, String[] bySlot, long[][] expandedMasks, int wordCount) {
        this.toSlot = toSlot;
        this.bySlot = bySlot;
        this.expandedMasks = expandedMasks;
        this.wordCount = wordCount;
    }

    public static TagIndex build(Collection<HierarchicalTag> tags) {
        if (tags == null || tags.isEmpty()) return EMPTY;
        Map<String, Integer> map = new LinkedHashMap<>();
        List<String> ordered = new ArrayList<>();
        for (HierarchicalTag tag : tags) {
            if (tag == null) continue;
            for (String seg : tag.hierarchy()) {
                if (!map.containsKey(seg)) {
                    map.put(seg, ordered.size());
                    ordered.add(seg);
                }
            }
        }
        if (ordered.isEmpty()) return EMPTY;
        int words = Math.max(1, (ordered.size() + 63) >>> 6);
        long[][] masks = new long[ordered.size()][words];
        for (int i = 0; i < ordered.size(); i++) {
            HierarchicalTag t = HierarchicalTag.of(ordered.get(i));
            for (String ancestor : t.hierarchy()) {
                int bit = map.get(ancestor);
                masks[i][bit >>> 6] |= (1L << (bit & 63));
            }
        }
        return new TagIndex(Map.copyOf(map), ordered.toArray(String[]::new), masks, words);
    }

    public int wordCount() { return wordCount; }
    public int size() { return bySlot.length; }

    public int slotOf(@Nullable String rawTag) {
        if (rawTag == null || rawTag.isBlank() || bySlot.length == 0) return -1;
        Integer direct = toSlot.get(rawTag);
        if (direct != null) return direct;
        Integer v = toSlot.get(rawTag.trim().toLowerCase(Locale.ROOT).replace('-', '_'));
        return v != null ? v : -1;
    }

    public int slotOf(HierarchicalTag tag) {
        return slotOf(tag.value());
    }

    public long[] expandedMask(int slot) {
        return expandedMasks[slot];
    }

    public long[] packSet(Collection<HierarchicalTag> tags) {
        long[] bits = new long[wordCount];
        for (HierarchicalTag t : tags) {
            int slot = slotOf(t);
            if (slot >= 0) {
                long[] m = expandedMasks[slot];
                for (int w = 0; w < wordCount; w++) {
                    bits[w] |= m[w];
                }
            }
        }
        return bits;
    }

    public static boolean hasSlot(long[] bits, int querySlot) {
        if (querySlot < 0) return false;
        int w = querySlot >>> 6;
        return w < bits.length && (bits[w] & (1L << (querySlot & 63))) != 0L;
    }
}
