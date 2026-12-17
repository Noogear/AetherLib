package com.aether.trigger.builtin;

import com.aether.action.meta.ParamSpec;
import com.aether.action.meta.ParamType;
import com.aether.trigger.bus.FactExtractor;
import com.aether.trigger.bus.TriggerChannelRegistrar;
import com.aether.trigger.filter.AntiAbuseGuard;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityResurrectEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerBedEnterEvent;
import org.bukkit.event.raid.RaidFinishEvent;

import java.util.List;
import java.util.Set;

import static com.aether.trigger.builtin.VanillaTriggerChannels.*;
import static com.aether.trigger.builtin.VanillaTriggerExtractors.*;

/** Combat, survival, raid, and projectile vanilla trigger channels. */
final class CombatChannels {

    private static final Set<String> PLAYER_DEATH_KEYS = Set.of("cause", "damage_type", "world", "x", "y", "z");
    private static final Set<String> RAID_KEYS = Set.of("bad_omen_level", "world", "x", "y", "z");

    private static final FactExtractor<EntityDeathEvent> ENTITY_KILL_EXTRACTOR = combatExtractor(
            EntityDeathEvent::getEntity,
            e -> { EntityDamageEvent last = e.getEntity().getLastDamageCause(); return last == null ? null : last.getCause(); }
    );
    private static final FactExtractor<EntityDamageByEntityEvent> ENTITY_DAMAGE_EXTRACTOR = combatExtractor(
            EntityDamageByEntityEvent::getEntity,
            EntityDamageByEntityEvent::getCause
    );
    private static final FactExtractor<PlayerDeathEvent> PLAYER_DEATH_EXTRACTOR =
            MapFactExtractor.<PlayerDeathEvent>builder(PLAYER_DEATH_KEYS)
                    .actorLoc(PlayerDeathEvent::getEntity)
                    .raw("cause", (e, _) -> {
                        EntityDamageEvent last = e.getEntity().getLastDamageCause();
                        return last != null ? last.getCause() : e.getDamageSource().getDamageType();
                    })
                    .raw("damage_type", (e, _) -> e.getDamageSource().getDamageType())
                    .build();
    private static final FactExtractor<RaidFinishEvent> RAID_EXTRACTOR =
            MapFactExtractor.<RaidFinishEvent>builder(RAID_KEYS)
                    .intFact("bad_omen_level", (e, _) -> e.getRaid().getBadOmenLevel())
                    .build();
    private static final FactExtractor<ProjectileLaunchEvent> PROJECTILE_EXTRACTOR = entityExtractor(ProjectileLaunchEvent::getEntity);
    private static final FactExtractor<PlayerBedEnterEvent> BED_EXTRACTOR = simpleBlockExtractor(PlayerBedEnterEvent::getBed);

    private CombatChannels() {}

    static void register(TriggerChannelRegistrar registrar) {
        ParamSpec entities = ParamSpec.list("entities", false, ParamType.ENTITY_SPEC);

        registrar.register(vt(ENTITY_KILL, "combat", List.of(entities),
                AntiAbuseGuard.SPAWNER_MOB.defaultOn(), AntiAbuseGuard.PVP_COOLDOWN.defaultOff()),
                EntityDeathEvent.class, (event, sink) -> {
            LivingEntity entity = event.getEntity();
            Player killer = entity.getKiller();
            if (killer != null) sink.emit(killer, entity, 1.0);
        }, ENTITY_KILL_EXTRACTOR);
        registrar.register(vt(ENTITY_DAMAGE, "combat", List.of(entities),
                AntiAbuseGuard.SPAWNER_MOB.defaultOn()),
                EntityDamageByEntityEvent.class, (event, sink) -> {
            if (event.getFinalDamage() > 0.0 && event.getDamageSource().getCausingEntity() instanceof Player player) {
                Entity victim = event.getEntity();
                sink.emit(player, victim instanceof LivingEntity living ? living : null, event.getFinalDamage());
            }
        }, ENTITY_DAMAGE_EXTRACTOR);
        registrar.register(vt(PLAYER_DEATH, "combat", List.of()), PlayerDeathEvent.class,
                (event, sink) -> sink.emit(event.getEntity(), null, 1.0), PLAYER_DEATH_EXTRACTOR);
        registrar.register(vt(RESURRECT, "combat", List.of()), EntityResurrectEvent.class, (event, sink) -> {
            if (event.getEntity() instanceof Player player) sink.emit(player, null, 1.0);
        }, ACTOR_LOCATION);
        registrar.register(vt(RAID_WIN, "combat", List.of()), RaidFinishEvent.class, (event, sink) -> {
            for (Player winner : event.getWinners()) {
                if (winner != null) sink.emit(winner, null, 1.0);
            }
        }, RAID_EXTRACTOR);
        registrar.register(vt(PROJECTILE_LAUNCH, "combat", List.of(entities)), ProjectileLaunchEvent.class, (event, sink) -> {
            if (event.getEntity().getShooter() instanceof Player player) sink.emit(player, null, 1.0);
        }, PROJECTILE_EXTRACTOR);
        registrar.register(vt(BED_ENTER, "combat", List.of()), PlayerBedEnterEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), BED_EXTRACTOR);
    }
}
