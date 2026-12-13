package com.aether.gui.menu;

import net.momirealms.sparrow.ui.state.KeyedSignal;
import net.momirealms.sparrow.ui.state.MutableKeyedSignal;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * SparrowUI per-viewer revision tracking helper.
 */
public final class SparrowItems {
    private SparrowItems() {}

    public static final class ViewerRevisionTracker {
        private final ConcurrentHashMap<UUID, AtomicLong> revisions = new ConcurrentHashMap<>();
        private final MutableKeyedSignal<UUID, Long> signal = KeyedSignal.of(uuid ->
                revisions.computeIfAbsent(uuid, _ -> new AtomicLong()).get());
        private final KeyedAetherSignal<UUID, Long> wrappedSignal = new KeyedAetherSignal<>(signal);

        public KeyedAetherSignal<UUID, Long> signal() { return wrappedSignal; }

        public void markDirty(UUID viewerId) {
            if (viewerId == null) return;
            revisions.computeIfAbsent(viewerId, _ -> new AtomicLong()).incrementAndGet();
            signal.dirty(viewerId);
        }

        public void clear(UUID viewerId) {
            if (viewerId != null) {
                revisions.remove(viewerId);
                signal.remove(viewerId);
            }
        }

        public void clearAll() {
            for (UUID id : revisions.keySet()) signal.remove(id);
            revisions.clear();
        }
    }
}
