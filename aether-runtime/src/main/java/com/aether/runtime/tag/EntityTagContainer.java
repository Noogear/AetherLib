package com.aether.runtime.tag;

import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Entity-thread-owned hierarchical tag container backed by pre-expanded {@code long[]} bitmasks.
 * Hot-path {@link #hasTagSlot(int)} compiles down to a single bitwise AND instruction.
 */
public final class EntityTagContainer {

    public record TagInstance(HierarchicalTag tag, int stacks, long expiresAtTick, @Nullable String source) {
        public boolean isExpired(long currentTick) {
            return expiresAtTick > 0L && currentTick >= expiresAtTick;
        }
    }

    private TagIndex index;
    private long[] bits;
    private final Map<HierarchicalTag, TagInstance> active = new HashMap<>();
    private int timedCount;

    public EntityTagContainer(TagIndex index) {
        this.index = index;
        this.bits = new long[index.wordCount()];
    }

    /** Re-indexes active tags after reload without dropping entity state. */
    public void reindex(TagIndex newIndex) {
        this.index = newIndex;
        this.bits = new long[newIndex.wordCount()];
        rebuildBits();
    }

    public TagInstance add(
            HierarchicalTag tag,
            int stacksDelta,
            int maxStacks,
            long durationTicks,
            long currentTick,
            @Nullable String source
    ) {
        TagInstance existing = active.get(tag);
        int baseStacks = (existing != null && !existing.isExpired(currentTick)) ? existing.stacks() : 0;
        int nextStacks = Math.max(1, maxStacks > 0 ? Math.min(maxStacks, baseStacks + stacksDelta) : baseStacks + stacksDelta);
        long expiry = durationTicks > 0L ? currentTick + durationTicks : 0L;
        if (existing != null && existing.expiresAtTick() > 0L) timedCount--;
        TagInstance created = new TagInstance(tag, nextStacks, expiry, source);
        active.put(tag, created);
        if (expiry > 0L) timedCount++;
        applyMask(tag);
        return created;
    }

    public boolean removeIfUnchanged(HierarchicalTag tag, TagInstance expected) {
        TagInstance current = active.get(tag);
        if (current != expected) return false;
        active.remove(tag);
        if (current.expiresAtTick() > 0L) timedCount--;
        rebuildBits();
        return true;
    }

    public boolean remove(HierarchicalTag tag) {
        TagInstance prev = active.remove(tag);
        if (prev == null) return false;
        if (prev.expiresAtTick() > 0L) timedCount--;
        rebuildBits();
        return true;
    }

    /** O(1) single-instruction bitmask check for known tag slots (includes ancestor prefixes). */
    public boolean hasTagSlot(int querySlot) {
        return TagIndex.hasSlot(bits, querySlot);
    }

    public boolean hasTag(HierarchicalTag query) {
        int slot = index.slotOf(query);
        if (slot >= 0) {
            return hasTagSlot(slot);
        }
        for (HierarchicalTag t : active.keySet()) {
            if (t.matches(query)) return true;
        }
        return false;
    }

    public int stacks(HierarchicalTag tag, long currentTick) {
        TagInstance inst = active.get(tag);
        if (inst == null || inst.isExpired(currentTick)) return 0;
        return inst.stacks();
    }

    public boolean hasTimedTags() {
        return timedCount > 0;
    }

    /** Evicts expired timed tags; returns {@code true} if at least one tag was removed. */
    public boolean purgeExpired(long currentTick) {
        if (timedCount <= 0) return false;
        boolean changed = false;
        Iterator<Map.Entry<HierarchicalTag, TagInstance>> it = active.entrySet().iterator();
        while (it.hasNext()) {
            TagInstance inst = it.next().getValue();
            if (inst.isExpired(currentTick)) {
                it.remove();
                timedCount--;
                changed = true;
            }
        }
        if (changed) rebuildBits();
        return changed;
    }

    public void clear() {
        active.clear();
        timedCount = 0;
        Arrays.fill(bits, 0L);
    }

    public Map<HierarchicalTag, TagInstance> snapshot() {
        return Map.copyOf(active);
    }

    private void applyMask(HierarchicalTag tag) {
        int slot = index.slotOf(tag);
        if (slot < 0) return;
        long[] m = index.expandedMask(slot);
        for (int w = 0; w < bits.length; w++) {
            bits[w] |= m[w];
        }
    }

    private void rebuildBits() {
        Arrays.fill(bits, 0L);
        for (HierarchicalTag t : active.keySet()) {
            applyMask(t);
        }
    }
}
