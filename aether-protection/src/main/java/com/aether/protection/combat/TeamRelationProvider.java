package com.aether.protection.combat;

import org.bukkit.entity.LivingEntity;
import org.jetbrains.annotations.Nullable;

/**
 * Pluggable SPI implemented by party, guild, island, or faction plugins to inform friendly-fire checks.
 */
@FunctionalInterface
public interface TeamRelationProvider {
    /** Returns a semantic relation, or {@code null} to abstain to lower-priority providers. */
    @Nullable TeamRelation classify(LivingEntity actor, LivingEntity target);
}
