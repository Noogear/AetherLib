package com.aether.trigger.debug;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ExecutionTraceRecorderTest {

    private record Entry(UUID target, String key, int seq) {}

    @Test
    void fastExitsWhenIdleAndFiltersSubscribers() {
        var recorder = new ExecutionTraceRecorder<String, Entry>(16, Entry::target, Entry::key);
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID obs = UUID.randomUUID();

        assertFalse(recorder.isAnyActive());
        assertFalse(recorder.isTracing(p1));
        recorder.record(new Entry(p1, "a", 0));
        assertTrue(recorder.recent(10).isEmpty());

        List<Entry> seen = new ArrayList<>();
        recorder.subscribe(obs, p1, "skill:fire", seen::add);
        assertTrue(recorder.isAnyActive());
        assertTrue(recorder.isTracing(p1));
        assertFalse(recorder.isTracing(p2));

        recorder.record(new Entry(p1, "skill:ice", 1));
        recorder.record(new Entry(p2, "skill:fire", 2));
        recorder.record(new Entry(p1, "skill:fire", 3));

        assertEquals(1, seen.size());
        assertEquals(3, seen.getFirst().seq());
        assertEquals(3, recorder.recent(10).size());
        assertEquals(3, recorder.recent(10).getFirst().seq());

        // Ring buffer eviction at capacity 16
        for (int i = 4; i <= 25; i++) {
            recorder.record(new Entry(p1, "skill:fire", i));
        }
        List<Entry> recent = recorder.recent(20);
        assertEquals(16, recent.size());
        assertEquals(25, recent.getFirst().seq());
        assertEquals(10, recent.getLast().seq());

        assertTrue(recorder.unsubscribe(obs));
        assertFalse(recorder.isAnyActive());
        assertFalse(recorder.isTracing(p1));
    }
}
