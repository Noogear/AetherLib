package com.aether.trigger.filter;

import org.bukkit.entity.Entity;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;

/** Checks Paper's natively persisted entity spawn reason without registering listeners or writing PDC. */
public final class SpawnerEntityTracker {
    private SpawnerEntityTracker() {}

    public static boolean isSpawnerMob(Entity entity) {
        SpawnReason reason = entity.getEntitySpawnReason();
        return reason == SpawnReason.SPAWNER || reason == SpawnReason.TRIAL_SPAWNER;
    }
}
