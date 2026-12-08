package com.aether.dialog;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

final class PresentedDialogs {
    private static final ConcurrentHashMap<UUID, Object> OPEN = new ConcurrentHashMap<>();

    static void show(UUID viewer, Object view) { OPEN.put(viewer, view); }
    static boolean owns(UUID viewer, Object view) { return OPEN.get(viewer) == view; }
    static boolean release(UUID viewer, Object view) { return OPEN.remove(viewer, view); }

    private PresentedDialogs() {}
}
