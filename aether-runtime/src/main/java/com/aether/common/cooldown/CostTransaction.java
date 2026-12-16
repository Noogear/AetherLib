package com.aether.common.cooldown;

import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Deferred 3-phase resource-cost &amp; multi-charge cooldown transaction
 * ({@code reserve -> execute -> settle/refund}) with a zero-allocation {@link ThreadLocal}
 * pooled {@link SlotReservation} fast path for dense resource slot arrays.
 */
public final class CostTransaction {

    public enum Status { RESERVED, SETTLED, REFUNDED }

    public record ReserveFailure(Reason reason, String detail, long remainingMs) {
        public enum Reason { ON_COOLDOWN, INSUFFICIENT_RESOURCE }
    }

    public record ReserveOutcome(@Nullable CostTransaction transaction, @Nullable ReserveFailure failure) {
        public boolean ok() { return transaction != null; }
        public static ReserveOutcome success(CostTransaction tx) { return new ReserveOutcome(tx, null); }
        public static ReserveOutcome fail(ReserveFailure failure) { return new ReserveOutcome(null, failure); }
    }

    public static double privilegeMultiplier(Map<String, Double> privileges, Predicate<String> hasPermission) {
        return ChargeCooldownStore.privilegeMultiplier(privileges, hasPermission);
    }

    private final @Nullable Map<String, Double> resourcePool;
    private final Map<String, Double> reservedResources;
    private final double @Nullable [] resourceSlots;
    private final int @Nullable [] reservedSlotIndices;
    private final double @Nullable [] reservedSlotAmounts;
    private final int reservedSlotCount;
    private final ChargeCooldownStore cooldownStore;
    private final @Nullable String cooldownKey;
    private final @Nullable ChargeCooldownStore.Snapshot cooldownBackup;
    private final boolean refundOnMiss;
    private Status status = Status.RESERVED;

    private CostTransaction(
            @Nullable Map<String, Double> resourcePool,
            Map<String, Double> reservedResources,
            double @Nullable [] resourceSlots,
            int @Nullable [] reservedSlotIndices,
            double @Nullable [] reservedSlotAmounts,
            int reservedSlotCount,
            ChargeCooldownStore cooldownStore,
            @Nullable String cooldownKey,
            @Nullable ChargeCooldownStore.Snapshot cooldownBackup,
            boolean refundOnMiss
    ) {
        this.resourcePool = resourcePool;
        this.reservedResources = reservedResources;
        this.resourceSlots = resourceSlots;
        this.reservedSlotIndices = reservedSlotIndices;
        this.reservedSlotAmounts = reservedSlotAmounts;
        this.reservedSlotCount = reservedSlotCount;
        this.cooldownStore = cooldownStore;
        this.cooldownKey = cooldownKey;
        this.cooldownBackup = cooldownBackup;
        this.refundOnMiss = refundOnMiss;
    }

    /** Zero-map overload backed directly by a dense resource slot array. */
    public static <S> ReserveOutcome reserveSlots(
            double[] resourceSlots,
            SlotCostSpec<S>[] costs,
            double[] evaluatedAmounts,
            ChargeCooldownStore cooldownStore,
            @Nullable String cooldownKey,
            int maxCharges,
            long rechargeMs,
            long nowMs,
            boolean refundOnMiss
    ) {
        ChargeCooldownStore.Bucket bucket = null;
        boolean hasCd = cooldownKey != null && rechargeMs > 0L;
        if (hasCd) {
            bucket = cooldownStore.prepareBucket(cooldownKey, maxCharges, rechargeMs, nowMs);
            if (bucket != null && bucket.charges <= 0) {
                return ReserveOutcome.fail(new ReserveFailure(ReserveFailure.Reason.ON_COOLDOWN, cooldownKey, Math.max(0L, bucket.nextRechargeAtMs - nowMs)));
            }
        }
        int len = costs.length;
        int[] indices = null;
        double[] amounts = null;
        int count = 0;
        if (len > 0) {
            for (int i = 0; i < len; i++) {
                double needed = evaluatedAmounts[i];
                if (needed <= 0.0) continue;
                int slot = costs[i].slot();
                double have = (slot >= 0 && slot < resourceSlots.length) ? resourceSlots[slot] : 0.0;
                if (have + 1e-9 < needed) {
                    return ReserveOutcome.fail(new ReserveFailure(ReserveFailure.Reason.INSUFFICIENT_RESOURCE, costs[i].resourceId(), 0L));
                }
            }
            for (int i = 0; i < len; i++) {
                double needed = evaluatedAmounts[i];
                if (needed <= 0.0) continue;
                int slot = costs[i].slot();
                if (slot < 0 || slot >= resourceSlots.length) continue;
                if (indices == null) {
                    indices = new int[len];
                    amounts = new double[len];
                }
                resourceSlots[slot] = Math.max(0.0, resourceSlots[slot] - needed);
                indices[count] = slot;
                amounts[count] = needed;
                count++;
            }
        }
        ChargeCooldownStore.Snapshot backup = hasCd
                ? cooldownStore.consumePrepared(cooldownKey, bucket, maxCharges, rechargeMs, nowMs)
                : null;
        return ReserveOutcome.success(new CostTransaction(
                null, Map.of(), resourceSlots, indices, amounts, count, cooldownStore, cooldownKey, backup, refundOnMiss
        ));
    }

    public static ReserveOutcome reserve(
            Map<String, Double> resourcePool,
            Map<String, Double> requiredResources,
            ChargeCooldownStore cooldownStore,
            @Nullable String cooldownKey,
            int maxCharges,
            long rechargeMs,
            long nowMs,
            boolean refundOnMiss
    ) {
        ChargeCooldownStore.Bucket bucket = null;
        boolean hasCd = cooldownKey != null && rechargeMs > 0L;
        if (hasCd) {
            bucket = cooldownStore.prepareBucket(cooldownKey, maxCharges, rechargeMs, nowMs);
            if (bucket != null && bucket.charges <= 0) {
                return ReserveOutcome.fail(new ReserveFailure(ReserveFailure.Reason.ON_COOLDOWN, cooldownKey, Math.max(0L, bucket.nextRechargeAtMs - nowMs)));
            }
        }
        Map<String, Double> deducted = Map.of();
        if (!requiredResources.isEmpty()) {
            for (var req : requiredResources.entrySet()) {
                double needed = req.getValue();
                if (needed <= 0.0) continue;
                double have = resourcePool.getOrDefault(req.getKey(), 0.0);
                if (have + 1e-9 < needed) {
                    return ReserveOutcome.fail(new ReserveFailure(ReserveFailure.Reason.INSUFFICIENT_RESOURCE, req.getKey(), 0L));
                }
            }
            deducted = new LinkedHashMap<>(requiredResources.size() * 2);
            for (var req : requiredResources.entrySet()) {
                double needed = req.getValue();
                if (needed <= 0.0) continue;
                double have = resourcePool.getOrDefault(req.getKey(), 0.0);
                resourcePool.put(req.getKey(), Math.max(0.0, have - needed));
                deducted.put(req.getKey(), needed);
            }
        }
        ChargeCooldownStore.Snapshot backup = hasCd
                ? cooldownStore.consumePrepared(cooldownKey, bucket, maxCharges, rechargeMs, nowMs)
                : null;
        return ReserveOutcome.success(new CostTransaction(
                resourcePool, deducted, null, null, null, 0, cooldownStore, cooldownKey, backup, refundOnMiss
        ));
    }

    public Status complete(int affectedCount, boolean cancelled) {
        if (status != Status.RESERVED) return status;
        if (cancelled || (refundOnMiss && affectedCount <= 0)) {
            refund();
        } else {
            settle();
        }
        return status;
    }

    public void settle() {
        if (status == Status.RESERVED) {
            status = Status.SETTLED;
        }
    }

    public void refund() {
        if (status != Status.RESERVED) return;
        status = Status.REFUNDED;
        if (resourceSlots != null && reservedSlotIndices != null && reservedSlotAmounts != null) {
            for (int i = 0; i < reservedSlotCount; i++) {
                int slot = reservedSlotIndices[i];
                if (slot >= 0 && slot < resourceSlots.length) {
                    resourceSlots[slot] += reservedSlotAmounts[i];
                }
            }
        } else if (resourcePool != null) {
            for (var e : reservedResources.entrySet()) {
                resourcePool.merge(e.getKey(), e.getValue(), Double::sum);
            }
        }
        if (cooldownKey != null && cooldownBackup != null) {
            cooldownStore.restore(cooldownKey, cooldownBackup);
        }
    }

    public Status status() { return status; }

    /**
     * Reusable per-thread pooled reservation frame providing 0-allocation {@code reserve -> execute -> settle/refund}
     * for dense resource slots and multi-charge cooldown buckets (safe under synchronous nested casts).
     */
    public static final class SlotReservation {
        private static final int POOL_CAPACITY = 4;

        private static final class Pool {
            final SlotReservation[] stack = new SlotReservation[POOL_CAPACITY];
            int depth;

            Pool() {
                for (int i = 0; i < POOL_CAPACITY; i++) stack[i] = new SlotReservation(true);
            }
        }

        private static final ThreadLocal<Pool> POOL = ThreadLocal.withInitial(Pool::new);

        private final boolean pooled;
        private Status status = Status.SETTLED;
        private @Nullable ReserveFailure.Reason failReason;
        private @Nullable String failDetail;
        private long failRemainingMs;
        private double @Nullable [] resourceSlots;
        private int reservedCount;
        private int slot0;
        private int slot1;
        private double amt0;
        private double amt1;
        private int @Nullable [] extraSlots;
        private double @Nullable [] extraAmts;
        private boolean usedExtra;
        private @Nullable ChargeCooldownStore.Bucket cooldownBucket;
        private boolean hasCooldownBackup;
        private int bkCharges;
        private int bkMaxCharges;
        private long bkRechargeMs;
        private long bkNextRechargeAtMs;
        private boolean refundOnMiss;

        private SlotReservation(boolean pooled) {
            this.pooled = pooled;
        }

        public static SlotReservation borrow() {
            Pool p = POOL.get();
            if (p.depth < POOL_CAPACITY) {
                return p.stack[p.depth++];
            }
            return new SlotReservation(false);
        }

        public void release() {
            this.status = Status.SETTLED;
            this.failReason = null;
            this.failDetail = null;
            this.failRemainingMs = 0L;
            this.resourceSlots = null;
            this.reservedCount = 0;
            this.usedExtra = false;
            this.cooldownBucket = null;
            this.hasCooldownBackup = false;
            if (pooled) {
                Pool p = POOL.get();
                if (p.depth > 0 && p.stack[p.depth - 1] == this) {
                    p.depth--;
                }
            }
        }

        /**
         * Attempts to atomically reserve resource slot costs and a cooldown charge with zero heap allocations
         * on the common 0..2 resource path.
         */
        public <S> boolean reserve(
                double[] resourceSlots,
                SlotCostSpec<S>[] costs,
                S scope,
                ChargeCooldownStore cooldownStore,
                @Nullable String cooldownKey,
                int maxCharges,
                long rechargeMs,
                long nowMs,
                boolean refundOnMiss
        ) {
            this.failReason = null;
            this.failDetail = null;
            this.failRemainingMs = 0L;
            this.reservedCount = 0;
            this.usedExtra = false;
            this.cooldownBucket = null;
            this.hasCooldownBackup = false;
            this.refundOnMiss = refundOnMiss;
            this.resourceSlots = resourceSlots;

            ChargeCooldownStore.Bucket bucket = null;
            boolean hasCd = cooldownKey != null && rechargeMs > 0L;
            if (hasCd) {
                bucket = cooldownStore.prepareBucket(cooldownKey, maxCharges, rechargeMs, nowMs);
                if (bucket != null && bucket.charges <= 0) {
                    this.status = Status.REFUNDED;
                    this.failReason = ReserveFailure.Reason.ON_COOLDOWN;
                    this.failDetail = cooldownKey;
                    this.failRemainingMs = Math.max(0L, bucket.nextRechargeAtMs - nowMs);
                    return false;
                }
            }

            int len = costs.length;
            if (len == 1) {
                SlotCostSpec<S> c0 = costs[0];
                double a0 = Math.max(0.0, c0.evalAmount(scope));
                if (a0 > 0.0) {
                    int s0 = c0.slot();
                    double have = (s0 >= 0 && s0 < resourceSlots.length) ? resourceSlots[s0] : 0.0;
                    if (have + 1e-9 < a0) {
                        this.status = Status.REFUNDED;
                        this.failReason = ReserveFailure.Reason.INSUFFICIENT_RESOURCE;
                        this.failDetail = c0.resourceId();
                        return false;
                    }
                    if (s0 >= 0 && s0 < resourceSlots.length) {
                        resourceSlots[s0] = Math.max(0.0, have - a0);
                        this.slot0 = s0;
                        this.amt0 = a0;
                        this.reservedCount = 1;
                    }
                }
            } else if (len == 2) {
                SlotCostSpec<S> c0 = costs[0];
                SlotCostSpec<S> c1 = costs[1];
                double a0 = Math.max(0.0, c0.evalAmount(scope));
                double a1 = Math.max(0.0, c1.evalAmount(scope));
                int s0 = c0.slot();
                int s1 = c1.slot();
                if (a0 > 0.0) {
                    double have0 = (s0 >= 0 && s0 < resourceSlots.length) ? resourceSlots[s0] : 0.0;
                    if (have0 + 1e-9 < a0) {
                        this.status = Status.REFUNDED;
                        this.failReason = ReserveFailure.Reason.INSUFFICIENT_RESOURCE;
                        this.failDetail = c0.resourceId();
                        return false;
                    }
                }
                if (a1 > 0.0) {
                    double have1 = (s1 >= 0 && s1 < resourceSlots.length) ? resourceSlots[s1] : 0.0;
                    if (s1 == s0 && a0 > 0.0) have1 = Math.max(0.0, have1 - a0);
                    if (have1 + 1e-9 < a1) {
                        this.status = Status.REFUNDED;
                        this.failReason = ReserveFailure.Reason.INSUFFICIENT_RESOURCE;
                        this.failDetail = c1.resourceId();
                        return false;
                    }
                }
                int count = 0;
                if (a0 > 0.0 && s0 >= 0 && s0 < resourceSlots.length) {
                    resourceSlots[s0] = Math.max(0.0, resourceSlots[s0] - a0);
                    this.slot0 = s0;
                    this.amt0 = a0;
                    count = 1;
                }
                if (a1 > 0.0 && s1 >= 0 && s1 < resourceSlots.length) {
                    resourceSlots[s1] = Math.max(0.0, resourceSlots[s1] - a1);
                    if (count == 0) {
                        this.slot0 = s1;
                        this.amt0 = a1;
                    } else {
                        this.slot1 = s1;
                        this.amt1 = a1;
                    }
                    count++;
                }
                this.reservedCount = count;
            } else if (len > 2) {
                if (this.extraSlots == null || this.extraSlots.length < len) {
                    this.extraSlots = new int[len];
                    this.extraAmts = new double[len];
                }
                for (int i = 0; i < len; i++) {
                    double needed = Math.max(0.0, costs[i].evalAmount(scope));
                    this.extraAmts[i] = needed;
                    if (needed <= 0.0) continue;
                    int slot = costs[i].slot();
                    double have = (slot >= 0 && slot < resourceSlots.length) ? resourceSlots[slot] : 0.0;
                    if (have + 1e-9 < needed) {
                        this.status = Status.REFUNDED;
                        this.failReason = ReserveFailure.Reason.INSUFFICIENT_RESOURCE;
                        this.failDetail = costs[i].resourceId();
                        return false;
                    }
                }
                int count = 0;
                for (int i = 0; i < len; i++) {
                    double needed = this.extraAmts[i];
                    if (needed <= 0.0) continue;
                    int slot = costs[i].slot();
                    if (slot < 0 || slot >= resourceSlots.length) continue;
                    resourceSlots[slot] = Math.max(0.0, resourceSlots[slot] - needed);
                    this.extraSlots[count] = slot;
                    this.extraAmts[count] = needed;
                    count++;
                }
                this.reservedCount = count;
                this.usedExtra = true;
            }

            if (hasCd) {
                ChargeCooldownStore.Bucket b = bucket != null ? bucket : cooldownStore.getOrCreateBucket(cooldownKey, maxCharges, rechargeMs);
                this.bkCharges = b.charges;
                this.bkMaxCharges = b.maxCharges;
                this.bkRechargeMs = b.rechargeMs;
                this.bkNextRechargeAtMs = b.nextRechargeAtMs;
                this.cooldownBucket = b;
                this.hasCooldownBackup = true;
                b.charges--;
                if (b.nextRechargeAtMs == 0L) {
                    b.nextRechargeAtMs = nowMs + rechargeMs;
                }
            }

            this.status = Status.RESERVED;
            return true;
        }

        public Status complete(int affectedCount, boolean cancelled) {
            if (status != Status.RESERVED) return status;
            if (cancelled || (refundOnMiss && affectedCount <= 0)) {
                refund();
            } else {
                status = Status.SETTLED;
            }
            return status;
        }

        public void settle() {
            if (status == Status.RESERVED) {
                status = Status.SETTLED;
            }
        }

        public void refund() {
            if (status != Status.RESERVED) return;
            status = Status.REFUNDED;
            double[] slots = this.resourceSlots;
            int count = this.reservedCount;
            if (slots != null && count > 0) {
                if (this.usedExtra && this.extraSlots != null && this.extraAmts != null) {
                    for (int i = 0; i < count; i++) {
                        int s = extraSlots[i];
                        if (s >= 0 && s < slots.length) slots[s] += extraAmts[i];
                    }
                } else {
                    if (slot0 >= 0 && slot0 < slots.length) slots[slot0] += amt0;
                    if (count == 2 && slot1 >= 0 && slot1 < slots.length) slots[slot1] += amt1;
                }
            }
            if (hasCooldownBackup && cooldownBucket != null) {
                cooldownBucket.charges = bkCharges;
                cooldownBucket.maxCharges = bkMaxCharges;
                cooldownBucket.rechargeMs = bkRechargeMs;
                cooldownBucket.nextRechargeAtMs = bkNextRechargeAtMs;
            }
        }

        public Status status() { return status; }
        public @Nullable ReserveFailure.Reason failReason() { return failReason; }
        public @Nullable String failDetail() { return failDetail; }
        public long failRemainingMs() { return failRemainingMs; }
    }
}
