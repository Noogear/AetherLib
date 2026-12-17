package com.aether.trigger.builtin;

import com.aether.action.meta.ParamSpec;
import com.aether.action.meta.ParamType;
import com.aether.trigger.bus.FactExtractor;
import com.aether.trigger.bus.TriggerChannelRegistrar;
import io.papermc.paper.event.player.PlayerTradeEvent;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Piglin;
import org.bukkit.entity.Player;
import org.bukkit.entity.ZombieVillager;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.entity.EntityMountEvent;
import org.bukkit.event.entity.EntityTameEvent;
import org.bukkit.event.entity.EntityTransformEvent;
import org.bukkit.event.entity.PiglinBarterEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketEntityEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerShearEntityEvent;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;

import static com.aether.trigger.builtin.VanillaTriggerChannels.*;
import static com.aether.trigger.builtin.VanillaTriggerExtractors.*;

/** Mob interaction, husbandry, fishing, trading, bartering, and bucket vanilla trigger channels. */
final class EntityChannels {

    private static final double BARTER_RADIUS = 16.0;
    private static final double BARTER_RADIUS_SQ = BARTER_RADIUS * BARTER_RADIUS;

    private static final Set<String> FISH_KEYS = Set.of("entity", "item", "world", "x", "y", "z");
    private static final Set<String> TRADE_KEYS = Set.of("item", "entity", "world", "x", "y", "z");
    private static final Set<String> BUCKET_KEYS = Set.of("item", "bucket", "block", "world", "x", "y", "z");
    private static final Set<String> BARTER_KEYS = Set.of("item", "input", "amount", "world", "x", "y", "z");

    private static final FactExtractor<EntityTameEvent> TAME_EXTRACTOR = entityExtractor(EntityTameEvent::getEntity);
    private static final FactExtractor<EntityBreedEvent> BREED_EXTRACTOR = entityExtractor(EntityBreedEvent::getEntity);
    private static final FactExtractor<PlayerInteractEntityEvent> INTERACT_EXTRACTOR = entityExtractor(PlayerInteractEntityEvent::getRightClicked);
    private static final FactExtractor<EntityMountEvent> RIDE_EXTRACTOR = entityExtractor(EntityMountEvent::getMount);
    private static final FactExtractor<EntityTransformEvent> CURE_EXTRACTOR = entityExtractor(EntityTransformEvent::getTransformedEntity);
    private static final FactExtractor<PlayerShearEntityEvent> SHEAR_EXTRACTOR =
            entityItemExtractor(PlayerShearEntityEvent::getEntity, PlayerShearEntityEvent::getItem);
    private static final FactExtractor<PlayerBucketEntityEvent> BUCKET_ENTITY_EXTRACTOR =
            entityItemExtractor(PlayerBucketEntityEvent::getEntity, PlayerBucketEntityEvent::getEntityBucket);

    private static final FactExtractor<PlayerFishEvent> FISH_EXTRACTOR = MapFactExtractor.<PlayerFishEvent>builder(FISH_KEYS)
            .actorLoc(PlayerFishEvent::getPlayer)
            .item((e, s) -> s.hasCachedItem() ? s.cachedItem()
                    : s.cacheItem(e.getCaught() instanceof Item dropped ? dropped.getItemStack() : null))
            .raw("entity", (e, _) -> e.getCaught() != null ? e.getCaught().getType() : null)
            .raw("item", (e, s) -> {
                ItemStack stack = s.hasCachedItem() ? s.cachedItem()
                        : s.cacheItem(e.getCaught() instanceof Item dropped ? dropped.getItemStack() : null);
                return stack == null ? "" : itemFact(stack);
            })
            .build();

    private static final FactExtractor<PlayerTradeEvent> TRADE_EXTRACTOR = MapFactExtractor.<PlayerTradeEvent>builder(TRADE_KEYS)
            .actorLoc(PlayerTradeEvent::getMerchant)
            .item((e, s) -> s.hasCachedItem() ? s.cachedItem() : s.cacheItem(e.getTrade().getResult()))
            .raw("item", (e, s) -> itemFact(s.hasCachedItem() ? s.cachedItem() : s.cacheItem(e.getTrade().getResult())))
            .raw("entity", (e, _) -> e.getMerchant().getType())
            .build();

    private static final FactExtractor<PlayerBucketFillEvent> BUCKET_FILL_EXTRACTOR = MapFactExtractor.<PlayerBucketFillEvent>builder(BUCKET_KEYS)
            .actorLoc(PlayerBucketFillEvent::getPlayer)
            .item((e, _) -> e.getItemStack())
            .raw("item", (e, _) -> itemFact(e.getItemStack()))
            .raw("bucket", (e, _) -> e.getBucket())
            .raw("block", (e, _) -> e.getBlockClicked().getType())
            .build();

    private static final FactExtractor<PlayerBucketEmptyEvent> BUCKET_EMPTY_EXTRACTOR = MapFactExtractor.<PlayerBucketEmptyEvent>builder(BUCKET_KEYS)
            .actorLoc(PlayerBucketEmptyEvent::getPlayer)
            .item((e, _) -> e.getItemStack())
            .raw("item", (e, _) -> e.getBucket())
            .raw("bucket", (e, _) -> e.getBucket())
            .raw("block", (e, _) -> e.getBlockClicked().getType())
            .build();

    private static final FactExtractor<PiglinBarterEvent> BARTER_EXTRACTOR = MapFactExtractor.<PiglinBarterEvent>builder(BARTER_KEYS)
            .actorLoc(PiglinBarterEvent::getEntity)
            .item((e, s) -> {
                int idx = s.slotIndex();
                List<ItemStack> out = e.getOutcome();
                return idx >= 0 && idx < out.size() ? out.get(idx) : null;
            })
            .raw("item", (e, s) -> {
                int idx = s.slotIndex();
                List<ItemStack> out = e.getOutcome();
                return itemFact(idx >= 0 && idx < out.size() ? out.get(idx) : null);
            })
            .raw("input", (e, _) -> itemFact(e.getInput()))
            .intFact("amount", (_, s) -> s.amount())
            .build();

    private EntityChannels() {}

    static void register(TriggerChannelRegistrar registrar) {
        ParamSpec blocks = ParamSpec.list("blocks", false, ParamType.BLOCK_SPEC);
        ParamSpec items = ParamSpec.list("items", false, ParamType.ITEM_SPEC);
        ParamSpec entities = ParamSpec.list("entities", false, ParamType.ENTITY_SPEC);

        registrar.register(vt(ENTITY_TAME, "mobs", List.of(entities)), EntityTameEvent.class, (event, sink) -> {
            if (event.getOwner() instanceof Player player) sink.emit(player, event.getEntity(), 1.0);
        }, TAME_EXTRACTOR);
        registrar.register(vt(ENTITY_BREED, "mobs", List.of(entities)), EntityBreedEvent.class, (event, sink) -> {
            if (event.getBreeder() instanceof Player player) sink.emit(player, event.getEntity(), 1.0);
        }, BREED_EXTRACTOR);
        registrar.register(vt(FISH_CATCH, "mobs", List.of(items)), PlayerFishEvent.class, (event, sink) -> {
            var state = event.getState();
            if (state != PlayerFishEvent.State.CAUGHT_FISH && state != PlayerFishEvent.State.CAUGHT_ENTITY) return;
            Entity caught = event.getCaught();
            if (caught != null) sink.emit(event.getPlayer(), caught instanceof LivingEntity living ? living : null, 1.0);
        }, FISH_EXTRACTOR);
        registrar.register(vt(VILLAGER_TRADE, "social", List.of(items, entities)), PlayerTradeEvent.class, (event, sink) -> {
            int amount = event.getTrade().getResult().getAmount();
            if (amount > 0) {
                var merchant = event.getMerchant();
                sink.emit(event.getPlayer(), merchant instanceof LivingEntity living ? living : null, amount);
            }
        }, TRADE_EXTRACTOR);
        registrar.register(vt(SHEAR, "mobs", List.of(entities)), PlayerShearEntityEvent.class, (event, sink) -> {
            Entity entity = event.getEntity();
            sink.emit(event.getPlayer(), entity instanceof LivingEntity living ? living : null, 1.0);
        }, SHEAR_EXTRACTOR);
        registrar.register(vt(MILK, "mobs", List.of(entities)), PlayerBucketFillEvent.class, (event, sink) -> {
            ItemStack filled = event.getItemStack();
            if (filled != null && filled.getType() == Material.MILK_BUCKET) sink.emit(event.getPlayer(), null, 1.0);
        }, BUCKET_FILL_EXTRACTOR);
        registrar.register(vt(BUCKET_FILL, "mobs", List.of(items, blocks)), PlayerBucketFillEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), BUCKET_FILL_EXTRACTOR);
        registrar.register(vt(BUCKET_EMPTY, "mobs", List.of(items, blocks)), PlayerBucketEmptyEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), BUCKET_EMPTY_EXTRACTOR);
        registrar.register(vt(BUCKET_ENTITY, "mobs", List.of(entities, items)), PlayerBucketEntityEvent.class, (event, sink) -> {
            Entity entity = event.getEntity();
            sink.emit(event.getPlayer(), entity instanceof LivingEntity living ? living : null, 1.0);
        }, BUCKET_ENTITY_EXTRACTOR);
        registrar.register(vt(BARTER, "social", List.of(items)), PiglinBarterEvent.class, (event, sink) -> {
            Piglin piglin = event.getEntity();
            Player nearest = findNearestPlayer(piglin);
            if (nearest == null) return;
            List<ItemStack> outcome = event.getOutcome();
            for (int i = 0, n = outcome.size(); i < n; i++) {
                ItemStack stack = outcome.get(i);
                if (stack != null && !stack.isEmpty()) sink.emit(nearest, piglin, stack.getAmount(), i);
            }
        }, BARTER_EXTRACTOR);
        registrar.register(vt(CURE_VILLAGER, "social", List.of()), EntityTransformEvent.class, (event, sink) -> {
            if (event.getTransformReason() != EntityTransformEvent.TransformReason.CURED
                    || !(event.getEntity() instanceof ZombieVillager zombie)) return;
            OfflinePlayer converter = zombie.getConversionPlayer();
            Player player = converter == null ? null : converter.getPlayer();
            if (player == null) return;
            Entity transformed = event.getTransformedEntity();
            sink.emit(player, transformed instanceof LivingEntity living ? living : null, 1.0);
        }, CURE_EXTRACTOR);
        registrar.register(vt(INTERACT_ENTITY, "items", List.of(entities, items)), PlayerInteractEntityEvent.class, (event, sink) -> {
            Entity clicked = event.getRightClicked();
            sink.emit(event.getPlayer(), clicked instanceof LivingEntity living ? living : null, 1.0);
        }, INTERACT_EXTRACTOR);
        registrar.register(vt(RIDE, "mobs", List.of(entities)), EntityMountEvent.class, (event, sink) -> {
            if (event.getEntity() instanceof Player player) {
                Entity mount = event.getMount();
                sink.emit(player, mount instanceof LivingEntity living ? living : null, 1.0);
            }
        }, RIDE_EXTRACTOR);
    }

    private static @Nullable Player findNearestPlayer(Piglin piglin) {
        double px = piglin.getX(), py = piglin.getY(), pz = piglin.getZ();
        Player nearest = null;
        double bestDistSq = BARTER_RADIUS_SQ;
        for (Entity entity : piglin.getNearbyEntities(BARTER_RADIUS, BARTER_RADIUS, BARTER_RADIUS)) {
            if (entity instanceof Player candidate) {
                double dx = candidate.getX() - px, dy = candidate.getY() - py, dz = candidate.getZ() - pz;
                double distSq = dx * dx + dy * dy + dz * dz;
                if (distSq <= bestDistSq) { bestDistSq = distSq; nearest = candidate; }
            }
        }
        return nearest;
    }
}
