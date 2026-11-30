package com.aether.runtime.loop;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * O(1) 256-slot hashed timing wheel executing on each {@link ShardedEventLoop} thread at 50ms resolution.
 */
public final class TickWheel {

    private static final int WHEEL_SIZE = 256;
    private static final int WHEEL_MASK = WHEEL_SIZE - 1;

    @SuppressWarnings("unchecked")
    private final List<WheelEntry>[] buckets = new List[WHEEL_SIZE];
    private final List<WheelEntry> overflow = new ArrayList<>();
    private long currentTick = 0L;
    private int activeEntries = 0;

    public TickWheel() {
        for (int i = 0; i < WHEEL_SIZE; i++) {
            buckets[i] = new ArrayList<>(4);
        }
    }

    public TimerHandle schedule(Runnable task, long delayTicks) {
        if (task == null) {
            return TimerHandle.NOOP;
        }
        long clamped = Math.max(1L, delayTicks);
        long deadline = currentTick + clamped;
        WheelEntry entry = new WheelEntry(task, deadline);
        if (clamped < WHEEL_SIZE) {
            buckets[(int) (deadline & WHEEL_MASK)].add(entry);
        } else {
            overflow.add(entry);
        }
        activeEntries++;
        return entry;
    }

    public int advanceBy(long ticks, Consumer<Throwable> errorHandler) {
        int count = 0;
        long steps = Math.max(0L, ticks);
        for (long i = 0L; i < steps; i++) {
            count += advanceOneTick(errorHandler);
        }
        return count;
    }

    public int advanceOneTick(Consumer<Throwable> errorHandler) {
        currentTick++;
        if (!overflow.isEmpty()) {
            long maxWheelDeadline = currentTick + WHEEL_SIZE - 1L;
            for (int i = overflow.size() - 1; i >= 0; i--) {
                WheelEntry entry = overflow.get(i);
                if (entry.cancelled) {
                    overflow.remove(i);
                    activeEntries = Math.max(0, activeEntries - 1);
                } else if (entry.deadlineTick <= maxWheelDeadline) {
                    overflow.remove(i);
                    long slotTick = Math.max(currentTick, entry.deadlineTick);
                    buckets[(int) (slotTick & WHEEL_MASK)].add(entry);
                }
            }
        }

        List<WheelEntry> bucket = buckets[(int) (currentTick & WHEEL_MASK)];
        if (bucket.isEmpty()) {
            return 0;
        }
        List<WheelEntry> due = new ArrayList<>(bucket);
        bucket.clear();

        int executed = 0;
        for (WheelEntry entry : due) {
            activeEntries = Math.max(0, activeEntries - 1);
            if (entry.cancelled) {
                continue;
            }
            entry.executed = true;
            executed++;
            try {
                entry.task.run();
            } catch (Throwable ex) {
                if (errorHandler != null) {
                    errorHandler.accept(ex);
                }
            }
        }
        return executed;
    }

    public void clear() {
        for (List<WheelEntry> bucket : buckets) {
            bucket.clear();
        }
        overflow.clear();
        activeEntries = 0;
    }

    public long currentTick() {
        return currentTick;
    }

    public int activeEntries() {
        return activeEntries;
    }

    public int size() {
        return activeEntries;
    }

    public long ticksUntilNextDue() {
        if (activeEntries <= 0) {
            return Long.MAX_VALUE;
        }
        long min = Long.MAX_VALUE;
        for (int offset = 1; offset <= WHEEL_SIZE; offset++) {
            List<WheelEntry> bucket = buckets[(int) ((currentTick + offset) & WHEEL_MASK)];
            for (int i = 0, sz = bucket.size(); i < sz; i++) {
                WheelEntry entry = bucket.get(i);
                if (!entry.cancelled) {
                    long delta = Math.max(1L, entry.deadlineTick - currentTick);
                    if (delta < min) {
                        min = delta;
                        if (min == 1L) {
                            return 1L;
                        }
                    }
                }
            }
        }
        if (min == Long.MAX_VALUE && !overflow.isEmpty()) {
            for (int i = 0, sz = overflow.size(); i < sz; i++) {
                WheelEntry entry = overflow.get(i);
                if (!entry.cancelled) {
                    long delta = Math.max(1L, entry.deadlineTick - currentTick);
                    if (delta < min) {
                        min = delta;
                    }
                }
            }
        }
        return min;
    }

    public boolean isEmpty() {
        return activeEntries <= 0;
    }

    public interface TimerHandle {
        TimerHandle NOOP = new TimerHandle() {
            @Override
            public void cancel() {
            }

            @Override
            public boolean isCancelled() {
                return true;
            }

            @Override
            public boolean isDone() {
                return true;
            }
        };

        void cancel();

        boolean isCancelled();

        boolean isDone();
    }

    private static final class WheelEntry implements TimerHandle {
        final Runnable task;
        final long deadlineTick;
        boolean cancelled;
        boolean executed;

        WheelEntry(Runnable task, long deadlineTick) {
            this.task = task;
            this.deadlineTick = deadlineTick;
        }

        @Override
        public void cancel() {
            this.cancelled = true;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public boolean isDone() {
            return executed || cancelled;
        }
    }
}
