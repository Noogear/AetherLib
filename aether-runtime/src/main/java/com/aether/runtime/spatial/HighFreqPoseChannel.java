package com.aether.runtime.spatial;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public final class HighFreqPoseChannel {
    public static final int SNEAKING = 1;
    public static final int SPRINTING = 2;
    public static final int JUMP = 1;

    public static final class PoseOut {
        public UUID worldId;
        public String worldKey;
        public double x, y, z;
        public float yaw, pitch;
        public int flags;
    }

    private final AtomicLong sequence = new AtomicLong();
    private final AtomicInteger clientState = new AtomicInteger();
    private final AtomicInteger pulses = new AtomicInteger();
    private long anchorSequence;
    private UUID worldId;
    private String worldKey;
    private double x, y, z;
    private float yaw, pitch;
    private int flags;

    private long beginWrite() {
        for (;;) {
            long before = sequence.get();
            if ((before & 1) == 0 && sequence.compareAndSet(before, before + 1)) return before;
            Thread.onSpinWait();
        }
    }

    void anchor(PlayerPose pose, long anchorSequence) {
        long before = beginWrite();
        this.anchorSequence = anchorSequence;
        worldId = pose.worldId();
        worldKey = pose.worldKey();
        x = pose.x();
        y = pose.y();
        z = pose.z();
        yaw = pose.yaw();
        pitch = pose.pitch();
        flags = pose.flags();
        sequence.set(before + 2);
    }

    void write(double x, double y, double z, float yaw, float pitch, boolean position, boolean rotation, int flags, long expectedAnchor) {
        long before = beginWrite();
        if (anchorSequence != expectedAnchor) {
            sequence.set(before + 2);
            return;
        }
        if (position) {
            this.x = x;
            this.y = y;
            this.z = z;
        }
        if (rotation) {
            this.yaw = yaw;
            this.pitch = pitch;
        }
        this.flags = flags;
        sequence.set(before + 2);
    }

    public boolean readLatest(PoseOut out) {
        for (int attempt = 0; attempt < 8; attempt++) {
            long before = sequence.get();
            if ((before & 1) != 0) {
                Thread.onSpinWait();
                continue;
            }
            out.worldId = worldId;
            out.worldKey = worldKey;
            out.x = x;
            out.y = y;
            out.z = z;
            out.yaw = yaw;
            out.pitch = pitch;
            out.flags = flags;
            java.lang.invoke.VarHandle.loadLoadFence();
            if (sequence.get() == before) return out.worldId != null;
        }
        return false;
    }

    void updateAction(int set, int clear, int pulse) {
        if ((set | clear) != 0) clientState.getAndUpdate(value -> ((value | set) & ~clear) | ((set | clear) << 16));
        if (pulse != 0) pulses.getAndAccumulate(pulse, (a, b) -> a | b);
    }

    public void setClientState(int mask, boolean active) {
        updateAction(active ? mask : 0, active ? 0 : mask, 0);
    }

    public int mergeClientState(int baseline) {
        int value = clientState.get();
        int known = value >>> 16;
        return (baseline & ~known) | (value & known);
    }
    public int drainPulses() { return pulses.getAndSet(0); }
}
