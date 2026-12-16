package com.aether.trigger.filter;

import java.util.HashMap;
import java.util.Map;

/**
 * Shared {@code count} + {@code count-every} batch accumulator preserving fractional remainders.
 * Mutates per-bucket remainder boxes in place to avoid boxing on repeated increments.
 */
public final class BatchCounterTracker {

    public record StepResult(int triggers, double consumedAmount, double remainder) {
        public static final StepResult ZERO = new StepResult(0, 0.0, 0.0);

        public boolean triggered() {
            return triggers > 0;
        }
    }

    private static final class Remainder {
        double value;

        Remainder(double value) {
            this.value = value;
        }
    }

    private final Map<String, Remainder> remainders = new HashMap<>();

    public StepResult record(String bucketKey, double delta, double every, boolean carryRemainder) {
        Remainder box = remainders.get(bucketKey);
        if (delta <= 0.0 || every <= 0.0) {
            return box == null ? StepResult.ZERO : new StepResult(0, 0.0, box.value);
        }
        double total = (box != null ? box.value : 0.0) + delta;
        int triggers = (int) Math.floor(total / every);
        if (triggers <= 0) {
            if (box != null) {
                box.value = total;
            } else {
                remainders.put(bucketKey, new Remainder(total));
            }
            return new StepResult(0, 0.0, total);
        }
        double consumed = triggers * every;
        double rem = carryRemainder ? Math.max(0.0, total - consumed) : 0.0;
        if (rem < 1e-9) {
            if (box != null) remainders.remove(bucketKey);
            rem = 0.0;
        } else if (box != null) {
            box.value = rem;
        } else {
            remainders.put(bucketKey, new Remainder(rem));
        }
        return new StepResult(triggers, consumed, rem);
    }

    public double peekRemainder(String bucketKey) {
        Remainder box = remainders.get(bucketKey);
        return box != null ? box.value : 0.0;
    }

    public void clear(String bucketKey) {
        remainders.remove(bucketKey);
    }

    public void clearAll() {
        remainders.clear();
    }
}
