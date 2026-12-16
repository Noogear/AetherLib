package com.aether.trigger.filter;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Positive "Inspiration / Novelty" XP multiplier rewarding diverse gameplay
 * (changing chunks, alternating categories, or mixing triggers) instead of relying solely on punitive farm caps.
 */
public final class NoveltyXpTracker {

    private static final int DEFAULT_RING_SIZE = 8;
    private static final double DEFAULT_MIN_MULT = 1.00;
    private static final double DEFAULT_MAX_MULT = 1.50;
    private static final long DEFAULT_IDLE_DECAY_MS = 90_000L;

    private final int ringSize;
    private final double minMult;
    private final double maxMult;
    private final long idleDecayMs;

    private static final class PlayerFlow {
        final long[] chunks;
        final String[] categories;
        final String[] triggers;
        int cursor;
        int filled;
        volatile double inspiration;
        long lastActionMs;

        PlayerFlow(int ringSize, double initial) {
            this.chunks = new long[ringSize];
            this.categories = new String[ringSize];
            this.triggers = new String[ringSize];
            this.inspiration = initial;
        }
    }

    private final ConcurrentHashMap<UUID, PlayerFlow> flows = new ConcurrentHashMap<>();

    public NoveltyXpTracker() {
        this(DEFAULT_RING_SIZE, DEFAULT_MIN_MULT, DEFAULT_MAX_MULT, DEFAULT_IDLE_DECAY_MS);
    }

    public NoveltyXpTracker(int ringSize, double minMultiplier, double maxMultiplier, long idleDecayMs) {
        this.ringSize = Math.max(2, ringSize);
        this.minMult = Math.max(0.1, minMultiplier);
        this.maxMult = Math.max(this.minMult, maxMultiplier);
        this.idleDecayMs = Math.max(1_000L, idleDecayMs);
    }

    public double currentMultiplier(UUID playerId) {
        PlayerFlow f = flows.get(playerId);
        return f != null ? f.inspiration : minMult;
    }

    /** Records an XP-earning action and returns the resulting Inspiration multiplier rounded to 2 decimal places. */
    public double recordAndScale(UUID playerId, String categoryKey, String triggerKey, long chunkKey, long nowMs) {
        PlayerFlow f = flows.computeIfAbsent(playerId, _ -> new PlayerFlow(ringSize, minMult));
        synchronized (f) {
            double insp = f.inspiration;
            if (f.lastActionMs > 0L && nowMs - f.lastActionMs > idleDecayMs) {
                insp = Math.max(minMult, insp - 0.15);
            }
            boolean seenChunk = false;
            boolean seenCategory = false;
            boolean seenTrigger = false;
            for (int i = 0; i < f.filled; i++) {
                if (f.chunks[i] == chunkKey) seenChunk = true;
                if (categoryKey.equals(f.categories[i])) seenCategory = true;
                if (triggerKey.equals(f.triggers[i])) seenTrigger = true;
            }
            if (f.filled > 0) {
                double delta = 0.0;
                if (!seenCategory) delta += 0.12;
                if (!seenChunk) delta += 0.06;
                if (!seenTrigger) delta += 0.05;
                if (delta > 0.0) {
                    insp = Math.min(maxMult, insp + delta);
                } else {
                    insp = Math.max(minMult, insp - 0.03);
                }
            }
            f.inspiration = insp;
            f.chunks[f.cursor] = chunkKey;
            f.categories[f.cursor] = categoryKey;
            f.triggers[f.cursor] = triggerKey;
            f.cursor = (f.cursor + 1) % ringSize;
            if (f.filled < ringSize) f.filled++;
            f.lastActionMs = nowMs;
            return Math.round(insp * 100.0) / 100.0;
        }
    }

    public void forgetPlayer(UUID playerId) {
        flows.remove(playerId);
    }

    public void clearAll() {
        flows.clear();
    }
}
