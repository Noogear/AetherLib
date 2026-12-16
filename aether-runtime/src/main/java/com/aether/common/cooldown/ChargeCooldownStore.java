package com.aether.common.cooldown;

import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Per-owner multi-charge rechargeable cooldown bucket store supporting zero-allocation
 * transactional reserve/restore via {@link CostTransaction}.
 */
public final class ChargeCooldownStore {

    static final class Bucket {
        int charges;
        int maxCharges;
        long rechargeMs;
        long nextRechargeAtMs;

        void refresh(long nowMs, int max, long recharge) {
            this.maxCharges = Math.max(1, max);
            this.rechargeMs = Math.max(0L, recharge);
            if (this.charges >= this.maxCharges) {
                this.charges = this.maxCharges;
                this.nextRechargeAtMs = 0L;
                return;
            }
            if (this.rechargeMs == 0L) {
                this.charges = this.maxCharges;
                this.nextRechargeAtMs = 0L;
                return;
            }
            if (this.nextRechargeAtMs > 0L && nowMs >= this.nextRechargeAtMs) {
                long gained = 1L + (nowMs - this.nextRechargeAtMs) / this.rechargeMs;
                int next = (int) Math.min(this.maxCharges, this.charges + gained);
                this.charges = next;
                this.nextRechargeAtMs = next < this.maxCharges ? this.nextRechargeAtMs + gained * this.rechargeMs : 0L;
            }
        }
    }

    record Snapshot(int charges, int maxCharges, long rechargeMs, long nextRechargeAtMs) {}

    private final Map<String, Bucket> buckets = new LinkedHashMap<>();

    public long remainingMs(String key, int maxCharges, long rechargeMs, long nowMs) {
        Bucket b = buckets.get(key);
        if (b == null) return 0L;
        b.refresh(nowMs, maxCharges, rechargeMs);
        if (b.charges > 0) return 0L;
        return Math.max(0L, b.nextRechargeAtMs - nowMs);
    }

    public int availableCharges(String key, int maxCharges, long rechargeMs, long nowMs) {
        Bucket b = buckets.get(key);
        if (b == null) return Math.max(1, maxCharges);
        b.refresh(nowMs, maxCharges, rechargeMs);
        return b.charges;
    }

    /** Computes the lowest applicable cooldown multiplier from a permission -> multiplier map. */
    public static double privilegeMultiplier(Map<String, Double> privileges, Predicate<String> hasPermission) {
        if (privileges == null || privileges.isEmpty() || hasPermission == null) return 1.0;
        double best = 1.0;
        for (var e : privileges.entrySet()) {
            if (e.getValue() > 0.0 && e.getValue() < best && hasPermission.test(e.getKey())) {
                best = e.getValue();
            }
        }
        return best;
    }

    @Nullable Bucket prepareBucket(String key, int maxCharges, long rechargeMs, long nowMs) {
        int safeMax = Math.max(1, maxCharges);
        Bucket b = buckets.get(key);
        if (b != null) {
            b.refresh(nowMs, safeMax, rechargeMs);
            return b;
        }
        return null;
    }

    Bucket getOrCreateBucket(String key, int maxCharges, long rechargeMs) {
        int safeMax = Math.max(1, maxCharges);
        Bucket b = buckets.get(key);
        if (b != null) return b;
        Bucket nb = new Bucket();
        nb.charges = safeMax;
        nb.maxCharges = safeMax;
        nb.rechargeMs = rechargeMs;
        buckets.put(key, nb);
        return nb;
    }

    Snapshot consumePrepared(String key, @Nullable Bucket existing, int maxCharges, long rechargeMs, long nowMs) {
        int safeMax = Math.max(1, maxCharges);
        Bucket b = existing != null ? existing : buckets.computeIfAbsent(key, _ -> {
            Bucket nb = new Bucket();
            nb.charges = safeMax;
            nb.maxCharges = safeMax;
            nb.rechargeMs = rechargeMs;
            return nb;
        });
        Snapshot snap = new Snapshot(b.charges, b.maxCharges, b.rechargeMs, b.nextRechargeAtMs);
        b.charges--;
        if (b.nextRechargeAtMs == 0L) {
            b.nextRechargeAtMs = nowMs + rechargeMs;
        }
        return snap;
    }

    void restore(String key, Snapshot snap) {
        Bucket b = buckets.computeIfAbsent(key, _ -> new Bucket());
        b.charges = snap.charges();
        b.maxCharges = snap.maxCharges();
        b.rechargeMs = snap.rechargeMs();
        b.nextRechargeAtMs = snap.nextRechargeAtMs();
    }

    public void clear(String key) { buckets.remove(key); }
    public void clearAll() { buckets.clear(); }
}
