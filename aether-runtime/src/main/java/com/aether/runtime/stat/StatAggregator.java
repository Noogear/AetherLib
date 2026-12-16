package com.aether.runtime.stat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Aggregates base stat values, passive modifiers, and timed buff/debuff modifiers into a dense
 * {@code double[]} slot array using configurable {@link StackingPolicy} rules and zero-allocation
 * {@link ThreadLocal} scratch buffers.
 */
public final class StatAggregator {

    public enum StackingPolicy { REFRESH, STACK_N, MAX_ONLY, INDEPENDENT }

    public record StatModifier(
            String sourceId,
            int statSlot,
            StatOperation operation,
            double amount,
            int stacks,
            int maxStacks,
            StackingPolicy policy,
            long expiresAtTick
    ) {
        public boolean isExpired(long currentTick) {
            return expiresAtTick > 0L && currentTick >= expiresAtTick;
        }

        public double effectiveAmount() {
            return amount * Math.max(1, stacks);
        }
    }

    private static final double[] EMPTY_STATS = new double[0];

    private static final class ComputeScratch {
        double[] addPct = new double[16];
        double[] mul = new double[16];

        void ensureCapacity(int count) {
            if (addPct.length < count) {
                addPct = new double[count];
                mul = new double[count];
            }
        }
    }

    private static final ThreadLocal<ComputeScratch> SCRATCH = ThreadLocal.withInitial(ComputeScratch::new);

    private record TimedKey(String sourceId, int statSlot, StatOperation operation) {}

    private final List<StatModifier> passive = new ArrayList<>();
    private final Map<TimedKey, StatModifier> keyedTimed = new HashMap<>();
    private final List<StatModifier> independentTimed = new ArrayList<>();

    public void setPassiveModifiers(List<StatModifier> modifiers) {
        passive.clear();
        passive.addAll(modifiers);
    }

    public void applyTimed(StatModifier mod, long currentTick) {
        if (mod.policy() == StackingPolicy.INDEPENDENT) {
            independentTimed.add(mod);
            return;
        }
        TimedKey key = new TimedKey(mod.sourceId(), mod.statSlot(), mod.operation());
        StatModifier existing = keyedTimed.get(key);
        if (existing == null || existing.isExpired(currentTick)) {
            keyedTimed.put(key, mod);
            return;
        }
        StatModifier merged = switch (mod.policy()) {
            case REFRESH -> new StatModifier(
                    mod.sourceId(), mod.statSlot(), mod.operation(), mod.amount(),
                    mod.stacks(), mod.maxStacks(), mod.policy(), mod.expiresAtTick());
            case STACK_N -> {
                int cap = mod.maxStacks() > 0 ? mod.maxStacks() : Integer.MAX_VALUE;
                int nextStacks = Math.min(cap, existing.stacks() + Math.max(1, mod.stacks()));
                yield new StatModifier(
                        mod.sourceId(), mod.statSlot(), mod.operation(), mod.amount(),
                        nextStacks, mod.maxStacks(), mod.policy(),
                        Math.max(existing.expiresAtTick(), mod.expiresAtTick()));
            }
            case MAX_ONLY -> Math.abs(mod.effectiveAmount()) >= Math.abs(existing.effectiveAmount()) ? mod : existing;
            case INDEPENDENT -> mod;
        };
        keyedTimed.put(key, merged);
    }

    public boolean purgeExpired(long currentTick) {
        boolean changed = false;
        Iterator<Map.Entry<TimedKey, StatModifier>> it = keyedTimed.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().isExpired(currentTick)) {
                it.remove();
                changed = true;
            }
        }
        changed |= independentTimed.removeIf(m -> m.isExpired(currentTick));
        return changed;
    }

    public boolean hasTimedModifiers() {
        return !keyedTimed.isEmpty() || !independentTimed.isEmpty();
    }

    /** Computes aggregated stat values into a freshly allocated array cloned from {@code baseValues}. */
    public double[] compute(double[] baseValues, double[] minValues, double[] maxValues, long currentTick) {
        int count = baseValues.length;
        if (count == 0) return EMPTY_STATS;
        double[] out = baseValues.clone();
        computeInPlace(out, minValues, maxValues, currentTick);
        return out;
    }

    /** Computes aggregated stat values directly into {@code out} (pre-populated with {@code baseValues}). */
    public void computeInto(double[] baseValues, double[] minValues, double[] maxValues, double[] out, long currentTick) {
        int count = baseValues.length;
        if (count == 0) return;
        System.arraycopy(baseValues, 0, out, 0, count);
        computeInPlace(out, minValues, maxValues, currentTick);
    }

    private void computeInPlace(double[] flat, double[] minValues, double[] maxValues, long currentTick) {
        int count = flat.length;
        ComputeScratch scratch = SCRATCH.get();
        scratch.ensureCapacity(count);
        double[] addPct = scratch.addPct;
        double[] mul = scratch.mul;
        Arrays.fill(addPct, 0, count, 0.0);
        Arrays.fill(mul, 0, count, 1.0);

        if (!passive.isEmpty()) accumulateList(passive, flat, addPct, mul, currentTick);
        if (!keyedTimed.isEmpty()) accumulate(keyedTimed.values(), flat, addPct, mul, currentTick);
        if (!independentTimed.isEmpty()) accumulateList(independentTimed, flat, addPct, mul, currentTick);

        for (int i = 0; i < count; i++) {
            double v = flat[i] * (1.0 + addPct[i]) * mul[i];
            double lo = minValues[i];
            double hi = maxValues[i];
            if (v < lo) v = lo;
            else if (v > hi) v = hi;
            flat[i] = v;
        }
    }

    private static void accumulateList(
            List<StatModifier> mods,
            double[] flat,
            double[] addPct,
            double[] mul,
            long currentTick
    ) {
        for (int i = 0, len = mods.size(); i < len; i++) {
            StatModifier m = mods.get(i);
            int slot = m.statSlot();
            if (slot < 0 || slot >= flat.length || m.isExpired(currentTick)) continue;
            double v = m.effectiveAmount();
            switch (m.operation()) {
                case ADD_FLAT -> flat[slot] += v;
                case ADD_PERCENT -> addPct[slot] += v;
                case MULTIPLY_FINAL -> mul[slot] *= (1.0 + v);
            }
        }
    }

    private static void accumulate(
            Iterable<StatModifier> mods,
            double[] flat,
            double[] addPct,
            double[] mul,
            long currentTick
    ) {
        for (StatModifier m : mods) {
            int slot = m.statSlot();
            if (slot < 0 || slot >= flat.length || m.isExpired(currentTick)) continue;
            double v = m.effectiveAmount();
            switch (m.operation()) {
                case ADD_FLAT -> flat[slot] += v;
                case ADD_PERCENT -> addPct[slot] += v;
                case MULTIPLY_FINAL -> mul[slot] *= (1.0 + v);
            }
        }
    }

    public void clearAll() {
        passive.clear();
        keyedTimed.clear();
        independentTimed.clear();
    }
}
