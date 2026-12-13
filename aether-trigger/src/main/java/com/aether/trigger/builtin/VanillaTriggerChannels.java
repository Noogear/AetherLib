package com.aether.trigger.builtin;

import com.aether.item.InventoryOps;
import com.aether.item.ItemMatcher;
import com.aether.item.RegistryKeys;
import com.aether.trigger.bus.FactExtractor;
import com.aether.trigger.bus.MutableSignal;
import com.aether.trigger.bus.TriggerChannelRegistrar;
import com.aether.trigger.filter.PlacedBlockTracker;
import com.aether.trigger.filter.SpawnerEntityTracker;
import com.aether.trigger.scope.ScopeType;
import com.aether.trigger.state.ScopedStateStore;
import io.papermc.paper.event.entity.EntityCompostItemEvent;
import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.event.player.PlayerTradeEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Boss;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Piglin;
import org.bukkit.entity.Player;
import org.bukkit.entity.ZombieVillager;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.enchantment.EnchantItemEvent;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityMountEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityResurrectEvent;
import org.bukkit.event.entity.EntityTameEvent;
import org.bukkit.event.entity.EntityTransformEvent;
import org.bukkit.event.entity.PiglinBarterEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.inventory.BrewEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.FurnaceExtractEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.SmithItemEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerBedEnterEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketEntityEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerExpChangeEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerHarvestBlockEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemBreakEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerItemMendEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerLevelChangeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerShearEntityEvent;
import org.bukkit.event.raid.RaidFinishEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;
import org.jetbrains.annotations.Nullable;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Registers all 47 lazy zero-allocation vanilla event channels with compile-time constant IDs,
 * stateless {@link FactExtractor} singletons, cached {@link RegistryKeys} formatting, and
 * axis-direct coordinate access (zero {@code getLocation()} calls on hot paths).
 */
public final class VanillaTriggerChannels {
    public static final String BLOCK_BREAK = "vanilla:block_break";
    public static final String BLOCK_PLACE = "vanilla:block_place";
    public static final String ENTITY_KILL = "vanilla:entity_kill";
    public static final String ENTITY_DAMAGE = "vanilla:entity_damage";
    public static final String PLAYER_DEATH = "vanilla:player_death";
    public static final String ENTITY_TAME = "vanilla:entity_tame";
    public static final String ENTITY_BREED = "vanilla:entity_breed";
    public static final String CRAFT_ITEM = "vanilla:craft_item";
    public static final String SMELT_ITEM = "vanilla:smelt_item";
    public static final String ENCHANT_ITEM = "vanilla:enchant_item";
    public static final String FISH_CATCH = "vanilla:fish_catch";
    public static final String ITEM_CONSUME = "vanilla:item_consume";
    public static final String VILLAGER_TRADE = "vanilla:villager_trade";
    public static final String EXP_GAIN = "vanilla:exp_gain";
    public static final String LEVEL_UP = "vanilla:level_up";

    public static final String CROP_HARVEST = "vanilla:crop_harvest";
    public static final String BREW = "vanilla:brew";
    public static final String SMITH_ITEM = "vanilla:smith_item";
    public static final String ANVIL_USE = "vanilla:anvil_use";
    public static final String STONECUT = "vanilla:stonecut";
    public static final String SHEAR = "vanilla:shear";
    public static final String MILK = "vanilla:milk";
    public static final String BUCKET_FILL = "vanilla:bucket_fill";
    public static final String BUCKET_EMPTY = "vanilla:bucket_empty";
    public static final String BUCKET_ENTITY = "vanilla:bucket_entity";
    public static final String FERTILIZE = "vanilla:fertilize";
    public static final String COMPOST = "vanilla:compost";
    public static final String TILL_SOIL = "vanilla:till_soil";
    public static final String BARTER = "vanilla:barter";
    public static final String CURE_VILLAGER = "vanilla:cure_villager";
    public static final String RESURRECT = "vanilla:resurrect";
    public static final String RAID_WIN = "vanilla:raid_win";
    public static final String PICKUP_ITEM = "vanilla:pickup_item";
    public static final String DROP_ITEM = "vanilla:drop_item";
    public static final String ITEM_BREAK = "vanilla:item_break";
    public static final String ITEM_MEND = "vanilla:item_mend";
    public static final String INTERACT_BLOCK = "vanilla:interact_block";
    public static final String INTERACT_ENTITY = "vanilla:interact_entity";
    public static final String PROJECTILE_LAUNCH = "vanilla:projectile_launch";
    public static final String RIDE = "vanilla:ride";
    public static final String BED_ENTER = "vanilla:bed_enter";
    public static final String COMMAND = "vanilla:command";
    public static final String CHAT = "vanilla:chat";
    public static final String PLAYER_JOIN = "vanilla:player_join";
    public static final String PLAYER_QUIT = "vanilla:player_quit";
    public static final String ADVANCEMENT_DONE = "vanilla:advancement_done";
    public static final String STATISTIC = StatisticChannel.ID;

    public static final Set<String> ALL_IDS = Set.of(
            BLOCK_BREAK, BLOCK_PLACE, ENTITY_KILL, ENTITY_DAMAGE, PLAYER_DEATH,
            ENTITY_TAME, ENTITY_BREED, CRAFT_ITEM, SMELT_ITEM, ENCHANT_ITEM,
            FISH_CATCH, ITEM_CONSUME, VILLAGER_TRADE, EXP_GAIN, LEVEL_UP,
            CROP_HARVEST, BREW, SMITH_ITEM, ANVIL_USE, STONECUT,
            SHEAR, MILK, BUCKET_FILL, BUCKET_EMPTY, BUCKET_ENTITY,
            FERTILIZE, COMPOST, TILL_SOIL, BARTER, CURE_VILLAGER,
            RESURRECT, RAID_WIN, PICKUP_ITEM, DROP_ITEM, ITEM_BREAK,
            ITEM_MEND, INTERACT_BLOCK, INTERACT_ENTITY, PROJECTILE_LAUNCH, RIDE,
            BED_ENTER, COMMAND, CHAT, PLAYER_JOIN, PLAYER_QUIT,
            ADVANCEMENT_DONE, STATISTIC
    );

    private static final String LOGIN_DAY_KEY = "internal:last_login_day";
    private static final String LOGIN_STREAK_KEY = "internal:login_streak";
    private static final double BARTER_RADIUS = 16.0;
    private static final double BARTER_RADIUS_SQ = BARTER_RADIUS * BARTER_RADIUS;

    private static final Set<String> LOC_KEYS = Set.of("world", "x", "y", "z");
    private static final Set<String> BLOCK_KEYS = Set.of(
            "block", "tool", "world", "biome", "player_placed", "x", "y", "z",
            "is_mature", "age", "silk_touch", "fortune");
    private static final Set<String> INTERACT_BLOCK_KEYS = Set.of(
            "block", "tool", "action", "world", "biome", "player_placed", "x", "y", "z");
    private static final Set<String> SIMPLE_BLOCK_KEYS = Set.of("block", "world", "x", "y", "z");
    private static final Set<String> COMBAT_KEYS = Set.of(
            "entity", "weapon", "is_boss", "spawner_mob", "spawn_reason", "is_player",
            "victim", "cause", "world", "biome", "x", "y", "z");
    private static final Set<String> PLAYER_DEATH_KEYS = Set.of("cause", "damage_type", "world", "x", "y", "z");
    private static final Set<String> ENTITY_KEYS = Set.of("entity", "world", "x", "y", "z");
    private static final Set<String> ITEM_KEYS = Set.of("item", "amount", "world", "x", "y", "z");
    private static final Set<String> POTION_ITEM_KEYS = Set.of(
            "item", "potion_type", "upgraded", "extended", "splash", "world", "x", "y", "z");
    private static final Set<String> ENCHANT_KEYS = Set.of(
            "item", "exp_cost", "enchants", "enchant_levels", "max_level", "world", "x", "y", "z");
    private static final Set<String> FISH_KEYS = Set.of("entity", "item", "world", "x", "y", "z");
    private static final Set<String> TRADE_KEYS = Set.of("item", "entity", "world", "x", "y", "z");
    private static final Set<String> LEVEL_KEYS = Set.of("level", "old_level", "world", "x", "y", "z");
    private static final Set<String> ENTITY_ITEM_KEYS = Set.of("entity", "item", "world", "x", "y", "z");
    private static final Set<String> BUCKET_FILL_KEYS = Set.of("item", "bucket", "block", "world", "x", "y", "z");
    private static final Set<String> BUCKET_EMPTY_KEYS = Set.of("item", "bucket", "block", "world", "x", "y", "z");
    private static final Set<String> COMPOST_KEYS = Set.of("item", "block", "raised", "world", "x", "y", "z");
    private static final Set<String> BARTER_KEYS = Set.of("item", "input", "amount", "world", "x", "y", "z");
    private static final Set<String> RAID_KEYS = Set.of("bad_omen_level", "world", "x", "y", "z");
    private static final Set<String> COMMAND_KEYS = Set.of("command", "main_command", "world", "x", "y", "z");
    private static final Set<String> CHAT_KEYS = Set.of("message", "world", "x", "y", "z");
    private static final Set<String> JOIN_KEYS = Set.of("streak", "new_day", "world", "x", "y", "z");
    private static final Set<String> ADV_KEYS = Set.of("advancement", "id", "world", "x", "y", "z");

    private static final FactExtractor<Object> ACTOR_LOCATION = new FactExtractor<>() {
        @Override
        public @Nullable Object raw(Object event, MutableSignal signal, String key) {
            return actorLocRaw(signal.actor(), key);
        }

        @Override
        public double numeric(Object event, MutableSignal signal, String key) {
            return entityCoord(signal.actor(), key);
        }

        @Override
        public @Nullable String string(Object event, MutableSignal signal, String key) {
            return actorLocString(signal.actor(), key);
        }

        @Override
        public Set<String> keys() {
            return LOC_KEYS;
        }
    };

    private static final FactExtractor<EntityDeathEvent> ENTITY_KILL_EXTRACTOR = new CombatExtractor<>(
            EntityDeathEvent::getEntity,
            event -> {
                EntityDamageEvent last = event.getEntity().getLastDamageCause();
                return last == null ? null : last.getCause();
            }
    );

    private static final FactExtractor<EntityDamageByEntityEvent> ENTITY_DAMAGE_EXTRACTOR = new CombatExtractor<>(
            EntityDamageByEntityEvent::getEntity,
            EntityDamageByEntityEvent::getCause
    );

    private static final FactExtractor<PlayerDeathEvent> PLAYER_DEATH_EXTRACTOR = new FactExtractor<>() {
        @Override
        public @Nullable Object raw(PlayerDeathEvent event, MutableSignal signal, String key) {
            Player player = event.getEntity();
            return switch (key) {
                case "cause" -> {
                    EntityDamageEvent last = player.getLastDamageCause();
                    yield last != null ? last.getCause() : event.getDamageSource().getDamageType();
                }
                case "damage_type" -> event.getDamageSource().getDamageType();
                default -> actorLocRaw(player, key);
            };
        }

        @Override
        public double numeric(PlayerDeathEvent event, MutableSignal signal, String key) {
            return entityCoord(event.getEntity(), key);
        }

        @Override
        public @Nullable String string(PlayerDeathEvent event, MutableSignal signal, String key) {
            String loc = actorLocString(event.getEntity(), key);
            return loc != null ? loc : RegistryKeys.format(raw(event, signal, key));
        }

        @Override
        public Set<String> keys() {
            return PLAYER_DEATH_KEYS;
        }
    };

    private static final FactExtractor<EntityTameEvent> ENTITY_TAME_EXTRACTOR = entityExtractor(EntityTameEvent::getEntity);
    private static final FactExtractor<EntityBreedEvent> ENTITY_BREED_EXTRACTOR = entityExtractor(EntityBreedEvent::getEntity);
    private static final FactExtractor<PlayerInteractEntityEvent> INTERACT_ENTITY_EXTRACTOR = entityExtractor(PlayerInteractEntityEvent::getRightClicked);
    private static final FactExtractor<ProjectileLaunchEvent> PROJECTILE_EXTRACTOR = entityExtractor(ProjectileLaunchEvent::getEntity);
    private static final FactExtractor<EntityMountEvent> RIDE_EXTRACTOR = entityExtractor(EntityMountEvent::getMount);
    private static final FactExtractor<EntityTransformEvent> CURE_EXTRACTOR = entityExtractor(EntityTransformEvent::getTransformedEntity);

    private static final FactExtractor<InventoryClickEvent> CLICK_RESULT_EXTRACTOR = itemExtractor(InventoryClickEvent::getCurrentItem);
    private static final FactExtractor<EntityPickupItemEvent> PICKUP_EXTRACTOR = itemExtractor(e -> e.getItem().getItemStack());
    private static final FactExtractor<PlayerDropItemEvent> DROP_EXTRACTOR = itemExtractor(e -> e.getItemDrop().getItemStack());
    private static final FactExtractor<PlayerItemBreakEvent> ITEM_BREAK_EXTRACTOR = itemExtractor(PlayerItemBreakEvent::getBrokenItem);
    private static final FactExtractor<PlayerItemMendEvent> ITEM_MEND_EXTRACTOR = itemExtractor(PlayerItemMendEvent::getItem);

    private static final FactExtractor<FurnaceExtractEvent> SMELT_EXTRACTOR = new FactExtractor<>() {
        @Override
        public @Nullable ItemStack item(FurnaceExtractEvent event, MutableSignal signal) {
            if (signal.hasCachedItem()) return signal.cachedItem();
            return signal.cacheItem(event.getItemStack());
        }

        @Override
        public @Nullable Object raw(FurnaceExtractEvent event, MutableSignal signal, String key) {
            return switch (key) {
                case "item" -> itemFact(item(event, signal));
                case "amount" -> event.getItemAmount();
                default -> actorLocRaw(event.getPlayer(), key);
            };
        }

        @Override
        public double numeric(FurnaceExtractEvent event, MutableSignal signal, String key) {
            return "amount".equals(key) ? event.getItemAmount() : entityCoord(event.getPlayer(), key);
        }

        @Override
        public @Nullable String string(FurnaceExtractEvent event, MutableSignal signal, String key) {
            if ("amount".equals(key)) return Integer.toString(event.getItemAmount());
            String loc = actorLocString(event.getPlayer(), key);
            return loc != null ? loc : RegistryKeys.format(raw(event, signal, key));
        }

        @Override
        public Set<String> keys() {
            return ITEM_KEYS;
        }
    };

    private static final FactExtractor<EnchantItemEvent> ENCHANT_EXTRACTOR = new FactExtractor<>() {
        @Override
        public @Nullable ItemStack item(EnchantItemEvent event, MutableSignal signal) {
            return event.getItem();
        }

        @Override
        public @Nullable Object raw(EnchantItemEvent event, MutableSignal signal, String key) {
            return switch (key) {
                case "item" -> itemFact(event.getItem());
                case "exp_cost" -> event.getExpLevelCost();
                case "enchants", "enchant_levels" -> event.getEnchantsToAdd();
                case "max_level" -> maxEnchantLevel(event.getEnchantsToAdd());
                default -> actorLocRaw(event.getEnchanter(), key);
            };
        }

        @Override
        public double numeric(EnchantItemEvent event, MutableSignal signal, String key) {
            return switch (key) {
                case "exp_cost" -> event.getExpLevelCost();
                case "max_level" -> maxEnchantLevel(event.getEnchantsToAdd());
                default -> entityCoord(event.getEnchanter(), key);
            };
        }

        @Override
        public @Nullable String string(EnchantItemEvent event, MutableSignal signal, String key) {
            return switch (key) {
                case "exp_cost" -> Integer.toString(event.getExpLevelCost());
                case "max_level" -> Integer.toString(maxEnchantLevel(event.getEnchantsToAdd()));
                case "enchants" -> formatEnchantKeys(event.getEnchantsToAdd());
                case "enchant_levels" -> formatEnchantLevels(event.getEnchantsToAdd());
                default -> {
                    String loc = actorLocString(event.getEnchanter(), key);
                    yield loc != null ? loc : RegistryKeys.format(raw(event, signal, key));
                }
            };
        }

        @Override
        public Set<String> keys() {
            return ENCHANT_KEYS;
        }
    };

    private static final FactExtractor<PlayerFishEvent> FISH_EXTRACTOR = new FactExtractor<>() {
        @Override
        public @Nullable ItemStack item(PlayerFishEvent event, MutableSignal signal) {
            if (signal.hasCachedItem()) return signal.cachedItem();
            Entity caught = event.getCaught();
            return signal.cacheItem(caught instanceof Item dropped ? dropped.getItemStack() : null);
        }

        @Override
        public @Nullable Object raw(PlayerFishEvent event, MutableSignal signal, String key) {
            return switch (key) {
                case "entity" -> event.getCaught() != null ? event.getCaught().getType() : null;
                case "item" -> {
                    ItemStack stack = item(event, signal);
                    yield stack == null ? "" : itemFact(stack);
                }
                default -> actorLocRaw(event.getPlayer(), key);
            };
        }

        @Override
        public double numeric(PlayerFishEvent event, MutableSignal signal, String key) {
            return entityCoord(event.getPlayer(), key);
        }

        @Override
        public @Nullable String string(PlayerFishEvent event, MutableSignal signal, String key) {
            String loc = actorLocString(event.getPlayer(), key);
            return loc != null ? loc : RegistryKeys.format(raw(event, signal, key));
        }

        @Override
        public Set<String> keys() {
            return FISH_KEYS;
        }
    };

    private static final FactExtractor<PlayerItemConsumeEvent> CONSUME_EXTRACTOR = potionExtractor(
            (event, _) -> event.getItem(),
            PlayerItemConsumeEvent::getPlayer,
            null
    );

    private static final FactExtractor<BrewEvent> BREW_EXTRACTOR = potionExtractor(
            (event, signal) -> {
                int idx = signal.slotIndex();
                List<ItemStack> results = event.getResults();
                return idx >= 0 && idx < results.size() ? results.get(idx) : null;
            },
            null,
            BrewEvent::getBlock
    );

    private static final FactExtractor<PlayerTradeEvent> TRADE_EXTRACTOR = new FactExtractor<>() {
        @Override
        public @Nullable ItemStack item(PlayerTradeEvent event, MutableSignal signal) {
            if (signal.hasCachedItem()) return signal.cachedItem();
            return signal.cacheItem(event.getTrade().getResult());
        }

        @Override
        public @Nullable Object raw(PlayerTradeEvent event, MutableSignal signal, String key) {
            return switch (key) {
                case "item" -> itemFact(item(event, signal));
                case "entity" -> event.getMerchant().getType();
                default -> actorLocRaw(event.getMerchant(), key);
            };
        }

        @Override
        public double numeric(PlayerTradeEvent event, MutableSignal signal, String key) {
            return entityCoord(event.getMerchant(), key);
        }

        @Override
        public @Nullable String string(PlayerTradeEvent event, MutableSignal signal, String key) {
            String loc = actorLocString(event.getMerchant(), key);
            return loc != null ? loc : RegistryKeys.format(raw(event, signal, key));
        }

        @Override
        public Set<String> keys() {
            return TRADE_KEYS;
        }
    };

    private static final FactExtractor<PlayerLevelChangeEvent> LEVEL_EXTRACTOR = new FactExtractor<>() {
        @Override
        public @Nullable Object raw(PlayerLevelChangeEvent event, MutableSignal signal, String key) {
            return switch (key) {
                case "level" -> event.getNewLevel();
                case "old_level" -> event.getOldLevel();
                default -> actorLocRaw(event.getPlayer(), key);
            };
        }

        @Override
        public double numeric(PlayerLevelChangeEvent event, MutableSignal signal, String key) {
            return switch (key) {
                case "level" -> event.getNewLevel();
                case "old_level" -> event.getOldLevel();
                default -> entityCoord(event.getPlayer(), key);
            };
        }

        @Override
        public @Nullable String string(PlayerLevelChangeEvent event, MutableSignal signal, String key) {
            return switch (key) {
                case "level" -> Integer.toString(event.getNewLevel());
                case "old_level" -> Integer.toString(event.getOldLevel());
                default -> actorLocString(event.getPlayer(), key);
            };
        }

        @Override
        public Set<String> keys() {
            return LEVEL_KEYS;
        }
    };

    private static final FactExtractor<PlayerShearEntityEvent> SHEAR_EXTRACTOR = entityItemExtractor(
            PlayerShearEntityEvent::getEntity, PlayerShearEntityEvent::getItem);

    private static final FactExtractor<PlayerBucketEntityEvent> BUCKET_ENTITY_EXTRACTOR = entityItemExtractor(
            PlayerBucketEntityEvent::getEntity, PlayerBucketEntityEvent::getEntityBucket);

    private static final FactExtractor<PlayerBucketFillEvent> BUCKET_FILL_EXTRACTOR = new FactExtractor<>() {
        @Override
        public @Nullable ItemStack item(PlayerBucketFillEvent event, MutableSignal signal) {
            return event.getItemStack();
        }

        @Override
        public @Nullable Object raw(PlayerBucketFillEvent event, MutableSignal signal, String key) {
            return switch (key) {
                case "item" -> itemFact(event.getItemStack());
                case "bucket" -> event.getBucket();
                case "block" -> event.getBlockClicked().getType();
                default -> actorLocRaw(event.getPlayer(), key);
            };
        }

        @Override
        public double numeric(PlayerBucketFillEvent event, MutableSignal signal, String key) {
            return entityCoord(event.getPlayer(), key);
        }

        @Override
        public @Nullable String string(PlayerBucketFillEvent event, MutableSignal signal, String key) {
            String loc = actorLocString(event.getPlayer(), key);
            return loc != null ? loc : RegistryKeys.format(raw(event, signal, key));
        }

        @Override
        public Set<String> keys() {
            return BUCKET_FILL_KEYS;
        }
    };

    private static final FactExtractor<PlayerBucketEmptyEvent> BUCKET_EMPTY_EXTRACTOR = new FactExtractor<>() {
        @Override
        public @Nullable ItemStack item(PlayerBucketEmptyEvent event, MutableSignal signal) {
            return event.getItemStack();
        }

        @Override
        public @Nullable Object raw(PlayerBucketEmptyEvent event, MutableSignal signal, String key) {
            return switch (key) {
                case "item", "bucket" -> event.getBucket();
                case "block" -> event.getBlockClicked().getType();
                default -> actorLocRaw(event.getPlayer(), key);
            };
        }

        @Override
        public double numeric(PlayerBucketEmptyEvent event, MutableSignal signal, String key) {
            return entityCoord(event.getPlayer(), key);
        }

        @Override
        public @Nullable String string(PlayerBucketEmptyEvent event, MutableSignal signal, String key) {
            String loc = actorLocString(event.getPlayer(), key);
            return loc != null ? loc : RegistryKeys.format(raw(event, signal, key));
        }

        @Override
        public Set<String> keys() {
            return BUCKET_EMPTY_KEYS;
        }
    };

    private static final FactExtractor<BlockFertilizeEvent> FERTILIZE_EXTRACTOR = simpleBlockExtractor(BlockFertilizeEvent::getBlock);
    private static final FactExtractor<EntityChangeBlockEvent> TILL_EXTRACTOR = simpleBlockExtractor(EntityChangeBlockEvent::getBlock);
    private static final FactExtractor<PlayerBedEnterEvent> BED_EXTRACTOR = simpleBlockExtractor(PlayerBedEnterEvent::getBed);

    private static final FactExtractor<EntityCompostItemEvent> COMPOST_EXTRACTOR = new FactExtractor<>() {
        @Override
        public @Nullable ItemStack item(EntityCompostItemEvent event, MutableSignal signal) {
            return event.getItem();
        }

        @Override
        public @Nullable Object raw(EntityCompostItemEvent event, MutableSignal signal, String key) {
            return switch (key) {
                case "item" -> itemFact(event.getItem());
                case "block" -> event.getBlock().getType();
                case "raised" -> event.willRaiseLevel() ? Boolean.TRUE : Boolean.FALSE;
                default -> blockLocRaw(event.getBlock(), key);
            };
        }

        @Override
        public @Nullable Boolean bool(EntityCompostItemEvent event, MutableSignal signal, String key) {
            return "raised".equals(key) ? (event.willRaiseLevel() ? Boolean.TRUE : Boolean.FALSE) : null;
        }

        @Override
        public double numeric(EntityCompostItemEvent event, MutableSignal signal, String key) {
            return blockCoord(event.getBlock(), key);
        }

        @Override
        public @Nullable String string(EntityCompostItemEvent event, MutableSignal signal, String key) {
            String loc = blockLocString(event.getBlock(), key);
            return loc != null ? loc : RegistryKeys.format(raw(event, signal, key));
        }

        @Override
        public Set<String> keys() {
            return COMPOST_KEYS;
        }
    };

    private static final FactExtractor<PiglinBarterEvent> BARTER_EXTRACTOR = new FactExtractor<>() {
        @Override
        public @Nullable ItemStack item(PiglinBarterEvent event, MutableSignal signal) {
            int idx = signal.slotIndex();
            List<ItemStack> outcome = event.getOutcome();
            return idx >= 0 && idx < outcome.size() ? outcome.get(idx) : null;
        }

        @Override
        public @Nullable Object raw(PiglinBarterEvent event, MutableSignal signal, String key) {
            return switch (key) {
                case "item" -> itemFact(item(event, signal));
                case "input" -> itemFact(event.getInput());
                case "amount" -> (int) signal.amount();
                default -> actorLocRaw(event.getEntity(), key);
            };
        }

        @Override
        public double numeric(PiglinBarterEvent event, MutableSignal signal, String key) {
            return "amount".equals(key) ? signal.amount() : entityCoord(event.getEntity(), key);
        }

        @Override
        public @Nullable String string(PiglinBarterEvent event, MutableSignal signal, String key) {
            if ("amount".equals(key)) return Integer.toString((int) signal.amount());
            String loc = actorLocString(event.getEntity(), key);
            return loc != null ? loc : RegistryKeys.format(raw(event, signal, key));
        }

        @Override
        public Set<String> keys() {
            return BARTER_KEYS;
        }
    };

    private static final FactExtractor<RaidFinishEvent> RAID_EXTRACTOR = new FactExtractor<>() {
        @Override
        public @Nullable Object raw(RaidFinishEvent event, MutableSignal signal, String key) {
            return "bad_omen_level".equals(key) ? event.getRaid().getBadOmenLevel() : actorLocRaw(signal.actor(), key);
        }

        @Override
        public double numeric(RaidFinishEvent event, MutableSignal signal, String key) {
            return "bad_omen_level".equals(key) ? event.getRaid().getBadOmenLevel() : entityCoord(signal.actor(), key);
        }

        @Override
        public @Nullable String string(RaidFinishEvent event, MutableSignal signal, String key) {
            return "bad_omen_level".equals(key) ? Integer.toString(event.getRaid().getBadOmenLevel())
                    : actorLocString(signal.actor(), key);
        }

        @Override
        public Set<String> keys() {
            return RAID_KEYS;
        }
    };

    private static final FactExtractor<PlayerCommandPreprocessEvent> COMMAND_EXTRACTOR = new FactExtractor<>() {
        @Override
        public @Nullable Object raw(PlayerCommandPreprocessEvent event, MutableSignal signal, String key) {
            return switch (key) {
                case "command" -> stripSlash(event.getMessage());
                case "main_command" -> mainCommand(event.getMessage());
                default -> actorLocRaw(event.getPlayer(), key);
            };
        }

        @Override
        public double numeric(PlayerCommandPreprocessEvent event, MutableSignal signal, String key) {
            return entityCoord(event.getPlayer(), key);
        }

        @Override
        public @Nullable String string(PlayerCommandPreprocessEvent event, MutableSignal signal, String key) {
            return switch (key) {
                case "command" -> stripSlash(event.getMessage());
                case "main_command" -> mainCommand(event.getMessage());
                default -> actorLocString(event.getPlayer(), key);
            };
        }

        @Override
        public Set<String> keys() {
            return COMMAND_KEYS;
        }
    };

    private static final FactExtractor<AsyncChatEvent> CHAT_EXTRACTOR = new FactExtractor<>() {
        @Override
        public @Nullable Object raw(AsyncChatEvent event, MutableSignal signal, String key) {
            return "message".equals(key)
                    ? PlainTextComponentSerializer.plainText().serialize(event.message())
                    : actorLocRaw(event.getPlayer(), key);
        }

        @Override
        public double numeric(AsyncChatEvent event, MutableSignal signal, String key) {
            return entityCoord(event.getPlayer(), key);
        }

        @Override
        public @Nullable String string(AsyncChatEvent event, MutableSignal signal, String key) {
            return "message".equals(key)
                    ? PlainTextComponentSerializer.plainText().serialize(event.message())
                    : actorLocString(event.getPlayer(), key);
        }

        @Override
        public Set<String> keys() {
            return CHAT_KEYS;
        }
    };

    private static final FactExtractor<PlayerJoinEvent> JOIN_EXTRACTOR = new FactExtractor<>() {
        @Override
        public @Nullable Object raw(PlayerJoinEvent event, MutableSignal signal, String key) {
            int packed = signal.slotIndex();
            return switch (key) {
                case "streak" -> packed >= 0 ? (packed >>> 1) : 1;
                case "new_day" -> (packed & 1) != 0 ? Boolean.TRUE : Boolean.FALSE;
                default -> actorLocRaw(event.getPlayer(), key);
            };
        }

        @Override
        public double numeric(PlayerJoinEvent event, MutableSignal signal, String key) {
            if ("streak".equals(key)) {
                int packed = signal.slotIndex();
                return packed >= 0 ? (packed >>> 1) : 1;
            }
            return entityCoord(event.getPlayer(), key);
        }

        @Override
        public @Nullable Boolean bool(PlayerJoinEvent event, MutableSignal signal, String key) {
            return "new_day".equals(key) ? ((signal.slotIndex() & 1) != 0 ? Boolean.TRUE : Boolean.FALSE) : null;
        }

        @Override
        public @Nullable String string(PlayerJoinEvent event, MutableSignal signal, String key) {
            int packed = signal.slotIndex();
            return switch (key) {
                case "streak" -> Integer.toString(packed >= 0 ? (packed >>> 1) : 1);
                case "new_day" -> (packed & 1) != 0 ? "true" : "false";
                default -> actorLocString(event.getPlayer(), key);
            };
        }

        @Override
        public Set<String> keys() {
            return JOIN_KEYS;
        }
    };

    private static final FactExtractor<PlayerAdvancementDoneEvent> ADV_EXTRACTOR = new FactExtractor<>() {
        @Override
        public @Nullable Object raw(PlayerAdvancementDoneEvent event, MutableSignal signal, String key) {
            return ("advancement".equals(key) || "id".equals(key))
                    ? RegistryKeys.keyed(event.getAdvancement())
                    : actorLocRaw(event.getPlayer(), key);
        }

        @Override
        public double numeric(PlayerAdvancementDoneEvent event, MutableSignal signal, String key) {
            return entityCoord(event.getPlayer(), key);
        }

        @Override
        public @Nullable String string(PlayerAdvancementDoneEvent event, MutableSignal signal, String key) {
            return ("advancement".equals(key) || "id".equals(key))
                    ? RegistryKeys.keyed(event.getAdvancement())
                    : actorLocString(event.getPlayer(), key);
        }

        @Override
        public Set<String> keys() {
            return ADV_KEYS;
        }
    };

    private VanillaTriggerChannels() {}

    public static void register(TriggerChannelRegistrar registrar, PlacedBlockTracker placed) {
        register(registrar, placed, null, null);
    }

    public static void register(
            TriggerChannelRegistrar registrar,
            PlacedBlockTracker placed,
            @Nullable BrewingOwnerTracker brewing,
            @Nullable Supplier<ScopedStateStore> stateSupplier
    ) {
        FactExtractor<BlockBreakEvent> breakExtractor = new BlockExtractor<>(
                BlockBreakEvent::getBlock,
                e -> e.getPlayer().getInventory().getItemInMainHand(),
                placed
        );
        FactExtractor<BlockPlaceEvent> placeExtractor = new BlockExtractor<>(
                BlockPlaceEvent::getBlockPlaced,
                BlockPlaceEvent::getItemInHand,
                null
        );
        FactExtractor<PlayerHarvestBlockEvent> harvestExtractor = new BlockExtractor<>(
                PlayerHarvestBlockEvent::getHarvestedBlock,
                e -> e.getPlayer().getInventory().getItem(e.getHand()),
                placed
        );
        FactExtractor<PlayerInteractEvent> interactBlockExtractor = new FactExtractor<>() {
            @Override
            public @Nullable Object raw(PlayerInteractEvent event, MutableSignal signal, String key) {
                Block block = event.getClickedBlock();
                if (block == null) return null;
                return switch (key) {
                    case "block" -> block.getType();
                    case "tool" -> itemFact(event.getItem());
                    case "action" -> event.getAction();
                    case "biome" -> cachedBlockBiome(block, signal);
                    case "player_placed" -> cachedPlaced(placed, block, signal);
                    default -> blockLocRaw(block, key);
                };
            }

            @Override
            public @Nullable Boolean bool(PlayerInteractEvent event, MutableSignal signal, String key) {
                Block block = event.getClickedBlock();
                return block != null && "player_placed".equals(key) ? cachedPlaced(placed, block, signal) : null;
            }

            @Override
            public double numeric(PlayerInteractEvent event, MutableSignal signal, String key) {
                Block block = event.getClickedBlock();
                return block == null ? Double.NaN : blockCoord(block, key);
            }

            @Override
            public @Nullable String string(PlayerInteractEvent event, MutableSignal signal, String key) {
                Block block = event.getClickedBlock();
                if (block == null) return null;
                String loc = blockLocString(block, key);
                return loc != null ? loc : RegistryKeys.format(raw(event, signal, key));
            }

            @Override
            public Set<String> keys() {
                return INTERACT_BLOCK_KEYS;
            }
        };

        // 15 core legacy channels
        registrar.register(BLOCK_BREAK, BlockBreakEvent.class, (event, sink) -> {
            if (!PlacedBlockTracker.isInternalBreak()) {
                sink.emit(event.getPlayer(), null, 1.0);
            }
        }, breakExtractor);
        registrar.register(BLOCK_PLACE, BlockPlaceEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), placeExtractor);
        registrar.register(ENTITY_KILL, EntityDeathEvent.class, (event, sink) -> {
            LivingEntity entity = event.getEntity();
            Player killer = entity.getKiller();
            if (killer != null) sink.emit(killer, entity, 1.0);
        }, ENTITY_KILL_EXTRACTOR);
        registrar.register(ENTITY_DAMAGE, EntityDamageByEntityEvent.class, (event, sink) -> {
            if (event.getFinalDamage() > 0.0 && event.getDamageSource().getCausingEntity() instanceof Player player) {
                Entity victim = event.getEntity();
                sink.emit(player, victim instanceof LivingEntity living ? living : null, event.getFinalDamage());
            }
        }, ENTITY_DAMAGE_EXTRACTOR);
        registrar.register(PLAYER_DEATH, PlayerDeathEvent.class,
                (event, sink) -> sink.emit(event.getEntity(), null, 1.0), PLAYER_DEATH_EXTRACTOR);
        registrar.register(ENTITY_TAME, EntityTameEvent.class, (event, sink) -> {
            if (event.getOwner() instanceof Player player) sink.emit(player, event.getEntity(), 1.0);
        }, ENTITY_TAME_EXTRACTOR);
        registrar.register(ENTITY_BREED, EntityBreedEvent.class, (event, sink) -> {
            if (event.getBreeder() instanceof Player player) sink.emit(player, event.getEntity(), 1.0);
        }, ENTITY_BREED_EXTRACTOR);
        registrar.register(CRAFT_ITEM, CraftItemEvent.class, (event, sink) -> {
            if (!(event.getWhoClicked() instanceof Player player)) return;
            ItemStack result = event.getCurrentItem();
            if (result == null || result.isEmpty() || event.getAction() == InventoryAction.NOTHING) return;
            int amount = computeMatrixResultAmount(player, result, event.getInventory().getMatrix(), event.isShiftClick());
            if (amount > 0) sink.emit(player, null, amount);
        }, CLICK_RESULT_EXTRACTOR);
        registrar.register(SMELT_ITEM, FurnaceExtractEvent.class, (event, sink) -> {
            if (event.getItemAmount() > 0) sink.emit(event.getPlayer(), null, event.getItemAmount());
        }, SMELT_EXTRACTOR);
        registrar.register(ENCHANT_ITEM, EnchantItemEvent.class,
                (event, sink) -> sink.emit(event.getEnchanter(), null, 1.0), ENCHANT_EXTRACTOR);
        registrar.register(FISH_CATCH, PlayerFishEvent.class, (event, sink) -> {
            var state = event.getState();
            if (state != PlayerFishEvent.State.CAUGHT_FISH && state != PlayerFishEvent.State.CAUGHT_ENTITY) return;
            Entity caught = event.getCaught();
            if (caught != null) {
                sink.emit(event.getPlayer(), caught instanceof LivingEntity living ? living : null, 1.0);
            }
        }, FISH_EXTRACTOR);
        registrar.register(ITEM_CONSUME, PlayerItemConsumeEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), CONSUME_EXTRACTOR);
        registrar.register(VILLAGER_TRADE, PlayerTradeEvent.class, (event, sink) -> {
            int amount = event.getTrade().getResult().getAmount();
            if (amount > 0) {
                var merchant = event.getMerchant();
                sink.emit(event.getPlayer(), merchant instanceof LivingEntity living ? living : null, amount);
            }
        }, TRADE_EXTRACTOR);
        registrar.register(EXP_GAIN, PlayerExpChangeEvent.class, (event, sink) -> {
            if (event.getAmount() > 0) sink.emit(event.getPlayer(), null, event.getAmount());
        }, ACTOR_LOCATION);
        registrar.register(LEVEL_UP, PlayerLevelChangeEvent.class, (event, sink) -> {
            int delta = event.getNewLevel() - event.getOldLevel();
            if (delta > 0) sink.emit(event.getPlayer(), null, delta);
        }, LEVEL_EXTRACTOR);

        // 31 additional vanilla channels (+ vanilla:statistic = 47 total)
        registrar.register(CROP_HARVEST, BlockBreakEvent.class, (event, sink) -> {
            if (PlacedBlockTracker.isInternalBreak()) return;
            if (event.getBlock().getBlockData() instanceof Ageable crop && crop.getAge() == crop.getMaximumAge()) {
                sink.emit(event.getPlayer(), null, 1.0);
            }
        }, breakExtractor);
        registrar.attach(CROP_HARVEST, PlayerHarvestBlockEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), harvestExtractor);
        registrar.register(BREW, BrewEvent.class, (event, sink) -> {
            if (brewing == null || Bukkit.getServer() == null) return;
            UUID ownerId = brewing.ownerOf(event.getBlock());
            if (ownerId == null) return;
            Player owner = Bukkit.getPlayer(ownerId);
            if (owner == null) return;
            List<ItemStack> results = event.getResults();
            for (int i = 0, n = results.size(); i < n; i++) {
                ItemStack stack = results.get(i);
                if (stack != null && !stack.isEmpty()) {
                    sink.emit(owner, null, stack.getAmount(), i);
                }
            }
        }, BREW_EXTRACTOR);
        registrar.register(SMITH_ITEM, SmithItemEvent.class, (event, sink) -> {
            if (!(event.getWhoClicked() instanceof Player player)) return;
            ItemStack result = event.getCurrentItem();
            if (result == null || result.isEmpty() || !isResultTakeAction(event.getAction())) return;
            int amount = computeMatrixResultAmount(player, result, new ItemStack[]{
                    event.getInventory().getInputTemplate(),
                    event.getInventory().getInputMineral(),
                    event.getInventory().getInputEquipment()
            }, event.isShiftClick());
            if (amount > 0) sink.emit(player, null, amount);
        }, CLICK_RESULT_EXTRACTOR);
        registrar.register(ANVIL_USE, InventoryClickEvent.class, (event, sink) -> {
            if (event.getInventory().getType() != InventoryType.ANVIL
                    || event.getSlotType() != InventoryType.SlotType.RESULT
                    || !(event.getWhoClicked() instanceof Player player)
                    || !isResultTakeAction(event.getAction())) return;
            ItemStack result = event.getCurrentItem();
            if (result != null && !result.isEmpty()) sink.emit(player, null, result.getAmount());
        }, CLICK_RESULT_EXTRACTOR);
        registrar.register(STONECUT, InventoryClickEvent.class, (event, sink) -> {
            if (event.getInventory().getType() != InventoryType.STONECUTTER
                    || event.getSlotType() != InventoryType.SlotType.RESULT
                    || !(event.getWhoClicked() instanceof Player player)
                    || !isResultTakeAction(event.getAction())) return;
            ItemStack result = event.getCurrentItem();
            if (result == null || result.isEmpty()) return;
            int amount = result.getAmount();
            if (event.isShiftClick()) {
                ItemStack input = event.getInventory().getItem(0);
                int crafts = input == null || input.isEmpty() ? 1 : input.getAmount();
                var inv = player.getInventory();
                int fit = InventoryOps.maxFit(inv.getStorageContents(), inv.getMaxStackSize(), result);
                amount = (int) Math.min((long) crafts * amount, fit);
            }
            if (amount > 0) sink.emit(player, null, amount);
        }, CLICK_RESULT_EXTRACTOR);
        registrar.register(SHEAR, PlayerShearEntityEvent.class, (event, sink) -> {
            Entity entity = event.getEntity();
            sink.emit(event.getPlayer(), entity instanceof LivingEntity living ? living : null, 1.0);
        }, SHEAR_EXTRACTOR);
        registrar.register(MILK, PlayerBucketFillEvent.class, (event, sink) -> {
            ItemStack filled = event.getItemStack();
            if (filled != null && filled.getType() == Material.MILK_BUCKET) {
                sink.emit(event.getPlayer(), null, 1.0);
            }
        }, BUCKET_FILL_EXTRACTOR);
        registrar.register(BUCKET_FILL, PlayerBucketFillEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), BUCKET_FILL_EXTRACTOR);
        registrar.register(BUCKET_EMPTY, PlayerBucketEmptyEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), BUCKET_EMPTY_EXTRACTOR);
        registrar.register(BUCKET_ENTITY, PlayerBucketEntityEvent.class, (event, sink) -> {
            Entity entity = event.getEntity();
            sink.emit(event.getPlayer(), entity instanceof LivingEntity living ? living : null, 1.0);
        }, BUCKET_ENTITY_EXTRACTOR);
        registrar.register(FERTILIZE, BlockFertilizeEvent.class, (event, sink) -> {
            Player player = event.getPlayer();
            if (player != null) sink.emit(player, null, 1.0);
        }, FERTILIZE_EXTRACTOR);
        registrar.register(COMPOST, EntityCompostItemEvent.class, (event, sink) -> {
            if (event.getEntity() instanceof Player player) sink.emit(player, null, 1.0);
        }, COMPOST_EXTRACTOR);
        registrar.register(TILL_SOIL, EntityChangeBlockEvent.class, (event, sink) -> {
            if (event.getTo() == Material.FARMLAND && event.getEntity() instanceof Player player) {
                sink.emit(player, null, 1.0);
            }
        }, TILL_EXTRACTOR);
        registrar.register(BARTER, PiglinBarterEvent.class, (event, sink) -> {
            Piglin piglin = event.getEntity();
            Player nearest = findNearestPlayer(piglin);
            if (nearest == null) return;
            List<ItemStack> outcome = event.getOutcome();
            for (int i = 0, n = outcome.size(); i < n; i++) {
                ItemStack stack = outcome.get(i);
                if (stack != null && !stack.isEmpty()) {
                    sink.emit(nearest, piglin, stack.getAmount(), i);
                }
            }
        }, BARTER_EXTRACTOR);
        registrar.register(CURE_VILLAGER, EntityTransformEvent.class, (event, sink) -> {
            if (event.getTransformReason() != EntityTransformEvent.TransformReason.CURED
                    || !(event.getEntity() instanceof ZombieVillager zombie)) return;
            OfflinePlayer converter = zombie.getConversionPlayer();
            Player player = converter == null ? null : converter.getPlayer();
            if (player == null) return;
            Entity transformed = event.getTransformedEntity();
            sink.emit(player, transformed instanceof LivingEntity living ? living : null, 1.0);
        }, CURE_EXTRACTOR);
        registrar.register(RESURRECT, EntityResurrectEvent.class, (event, sink) -> {
            if (event.getEntity() instanceof Player player) sink.emit(player, null, 1.0);
        }, ACTOR_LOCATION);
        registrar.register(RAID_WIN, RaidFinishEvent.class, (event, sink) -> {
            List<Player> winners = event.getWinners();
            for (int i = 0, n = winners.size(); i < n; i++) {
                Player winner = winners.get(i);
                if (winner != null) sink.emit(winner, null, 1.0);
            }
        }, RAID_EXTRACTOR);
        registrar.register(PICKUP_ITEM, EntityPickupItemEvent.class, (event, sink) -> {
            if (event.getEntity() instanceof Player player) {
                int amount = event.getItem().getItemStack().getAmount();
                if (amount > 0) sink.emit(player, null, amount);
            }
        }, PICKUP_EXTRACTOR);
        registrar.register(DROP_ITEM, PlayerDropItemEvent.class, (event, sink) -> {
            int amount = event.getItemDrop().getItemStack().getAmount();
            if (amount > 0) sink.emit(event.getPlayer(), null, amount);
        }, DROP_EXTRACTOR);
        registrar.register(ITEM_BREAK, PlayerItemBreakEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), ITEM_BREAK_EXTRACTOR);
        registrar.register(ITEM_MEND, PlayerItemMendEvent.class, (event, sink) -> {
            if (event.getRepairAmount() > 0) sink.emit(event.getPlayer(), null, event.getRepairAmount());
        }, ITEM_MEND_EXTRACTOR);
        registrar.register(INTERACT_BLOCK, PlayerInteractEvent.class, (event, sink) -> {
            if (event.getClickedBlock() != null) sink.emit(event.getPlayer(), null, 1.0);
        }, interactBlockExtractor);
        registrar.register(INTERACT_ENTITY, PlayerInteractEntityEvent.class, (event, sink) -> {
            Entity clicked = event.getRightClicked();
            sink.emit(event.getPlayer(), clicked instanceof LivingEntity living ? living : null, 1.0);
        }, INTERACT_ENTITY_EXTRACTOR);
        registrar.register(PROJECTILE_LAUNCH, ProjectileLaunchEvent.class, (event, sink) -> {
            if (event.getEntity().getShooter() instanceof Player player) sink.emit(player, null, 1.0);
        }, PROJECTILE_EXTRACTOR);
        registrar.register(RIDE, EntityMountEvent.class, (event, sink) -> {
            if (event.getEntity() instanceof Player player) {
                Entity mount = event.getMount();
                sink.emit(player, mount instanceof LivingEntity living ? living : null, 1.0);
            }
        }, RIDE_EXTRACTOR);
        registrar.register(BED_ENTER, PlayerBedEnterEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), BED_EXTRACTOR);
        registrar.register(COMMAND, PlayerCommandPreprocessEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), COMMAND_EXTRACTOR);
        registrar.register(CHAT, AsyncChatEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), CHAT_EXTRACTOR);
        registrar.register(PLAYER_JOIN, PlayerJoinEvent.class, (event, sink) -> {
            int packed = updateLoginStreak(event.getPlayer().getUniqueId(), stateSupplier == null ? null : stateSupplier.get());
            sink.emit(event.getPlayer(), null, 1.0, packed);
        }, JOIN_EXTRACTOR);
        registrar.register(PLAYER_QUIT, PlayerQuitEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), ACTOR_LOCATION);
        registrar.register(ADVANCEMENT_DONE, PlayerAdvancementDoneEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), ADV_EXTRACTOR);
        StatisticChannel.register(registrar);
    }

    private static int updateLoginStreak(UUID playerId, @Nullable ScopedStateStore store) {
        if (store == null) return 1 << 1;
        try {
            long today = LocalDate.now(ZoneOffset.UTC).toEpochDay();
            var dayAddr = new ScopedStateStore.Address(ScopeType.PLAYER, playerId, LOGIN_DAY_KEY);
            var streakAddr = new ScopedStateStore.Address(ScopeType.PLAYER, playerId, LOGIN_STREAK_KEY);
            double prevDayRaw = store.getNumber(dayAddr);
            double prevStreakRaw = store.getNumber(streakAddr);
            int streak = Double.isNaN(prevStreakRaw) ? 0 : Math.max(0, (int) prevStreakRaw);
            boolean newDay;
            if (Double.isNaN(prevDayRaw)) {
                streak = 1;
                newDay = true;
            } else {
                long prevDay = (long) prevDayRaw;
                if (prevDay == today) {
                    streak = Math.max(1, streak);
                    newDay = false;
                } else if (prevDay == today - 1L) {
                    streak = streak + 1;
                    newDay = true;
                } else {
                    streak = 1;
                    newDay = true;
                }
            }
            if (newDay) {
                store.set(dayAddr, ScopedStateStore.Kind.NUMBER, Long.toString(today), 0L);
                store.set(streakAddr, ScopedStateStore.Kind.NUMBER, Integer.toString(streak), 0L);
            }
            return (Math.min(streak, 0x3FFFFFFF) << 1) | (newDay ? 1 : 0);
        } catch (RuntimeException ignored) {
            return 1 << 1;
        }
    }

    private static int computeMatrixResultAmount(Player player, ItemStack result, ItemStack[] matrix, boolean shiftClick) {
        int amount = result.getAmount();
        if (!shiftClick) return amount;
        int crafts = Integer.MAX_VALUE;
        for (ItemStack ingredient : matrix) {
            if (ingredient != null && !ingredient.isEmpty()) {
                crafts = Math.min(crafts, ingredient.getAmount());
            }
        }
        if (crafts != Integer.MAX_VALUE && crafts > 0) {
            var inventory = player.getInventory();
            int fit = InventoryOps.maxFit(inventory.getStorageContents(), inventory.getMaxStackSize(), result);
            amount = (int) Math.min((long) crafts * amount, fit);
        }
        return amount;
    }

    private static boolean isResultTakeAction(InventoryAction action) {
        return switch (action) {
            case PICKUP_ALL, PICKUP_HALF, PICKUP_SOME, PICKUP_ONE,
                    MOVE_TO_OTHER_INVENTORY, HOTBAR_SWAP,
                    DROP_ONE_SLOT, DROP_ALL_SLOT -> true;
            default -> false;
        };
    }

    private static @Nullable Player findNearestPlayer(Piglin piglin) {
        double px = piglin.getX();
        double py = piglin.getY();
        double pz = piglin.getZ();
        Player nearest = null;
        double bestDistSq = BARTER_RADIUS_SQ;
        List<Entity> nearby = piglin.getNearbyEntities(BARTER_RADIUS, BARTER_RADIUS, BARTER_RADIUS);
        for (int i = 0, n = nearby.size(); i < n; i++) {
            if (nearby.get(i) instanceof Player candidate) {
                double dx = candidate.getX() - px;
                double dy = candidate.getY() - py;
                double dz = candidate.getZ() - pz;
                double distSq = dx * dx + dy * dy + dz * dz;
                if (distSq <= bestDistSq) {
                    bestDistSq = distSq;
                    nearest = candidate;
                }
            }
        }
        return nearest;
    }

    private record BlockExtractor<E>(
            Function<E, Block> blockFn,
            Function<E, @Nullable ItemStack> toolFn,
            @Nullable PlacedBlockTracker placed
    ) implements FactExtractor<E> {
        private @Nullable ItemStack tool(E event, MutableSignal signal) {
            if (signal.hasCachedTool()) return signal.cachedTool();
            return signal.cacheTool(toolFn.apply(event));
        }

        private boolean isMature(Block block, MutableSignal signal) {
            int state = signal.triState(MutableSignal.FLAG_IS_MATURE);
            if (state != MutableSignal.TRI_UNSET) return state == MutableSignal.TRI_TRUE;
            boolean mature = block.getBlockData() instanceof Ageable crop && crop.getAge() == crop.getMaximumAge();
            return signal.cacheTriState(MutableSignal.FLAG_IS_MATURE, mature);
        }

        private boolean hasSilkTouch(E event, MutableSignal signal) {
            int state = signal.triState(MutableSignal.FLAG_SILK_TOUCH);
            if (state != MutableSignal.TRI_UNSET) return state == MutableSignal.TRI_TRUE;
            ItemStack stack = tool(event, signal);
            boolean silk = stack != null && !stack.isEmpty() && stack.getEnchantmentLevel(Enchantment.SILK_TOUCH) > 0;
            return signal.cacheTriState(MutableSignal.FLAG_SILK_TOUCH, silk);
        }

        private int fortune(E event, MutableSignal signal) {
            ItemStack stack = tool(event, signal);
            return stack != null && !stack.isEmpty() ? stack.getEnchantmentLevel(Enchantment.FORTUNE) : 0;
        }

        private int age(Block block) {
            return block.getBlockData() instanceof Ageable crop ? crop.getAge() : 0;
        }

        @Override
        public @Nullable Object raw(E event, MutableSignal signal, String key) {
            Block block = blockFn.apply(event);
            return switch (key) {
                case "block" -> block.getType();
                case "tool" -> itemFact(tool(event, signal));
                case "biome" -> cachedBlockBiome(block, signal);
                case "player_placed" -> cachedPlaced(placed, block, signal) ? Boolean.TRUE : Boolean.FALSE;
                case "is_mature" -> isMature(block, signal) ? Boolean.TRUE : Boolean.FALSE;
                case "age" -> age(block);
                case "silk_touch" -> hasSilkTouch(event, signal) ? Boolean.TRUE : Boolean.FALSE;
                case "fortune" -> fortune(event, signal);
                default -> blockLocRaw(block, key);
            };
        }

        @Override
        public double numeric(E event, MutableSignal signal, String key) {
            return switch (key) {
                case "age" -> age(blockFn.apply(event));
                case "fortune" -> fortune(event, signal);
                default -> blockCoord(blockFn.apply(event), key);
            };
        }

        @Override
        public @Nullable Boolean bool(E event, MutableSignal signal, String key) {
            return switch (key) {
                case "player_placed" -> cachedPlaced(placed, blockFn.apply(event), signal) ? Boolean.TRUE : Boolean.FALSE;
                case "is_mature" -> isMature(blockFn.apply(event), signal) ? Boolean.TRUE : Boolean.FALSE;
                case "silk_touch" -> hasSilkTouch(event, signal) ? Boolean.TRUE : Boolean.FALSE;
                default -> null;
            };
        }

        @Override
        public @Nullable String string(E event, MutableSignal signal, String key) {
            Block block = blockFn.apply(event);
            String loc = blockLocString(block, key);
            if (loc != null) return loc;
            return switch (key) {
                case "player_placed" -> cachedPlaced(placed, block, signal) ? "true" : "false";
                case "is_mature" -> isMature(block, signal) ? "true" : "false";
                case "silk_touch" -> hasSilkTouch(event, signal) ? "true" : "false";
                case "age" -> Integer.toString(age(block));
                case "fortune" -> Integer.toString(fortune(event, signal));
                default -> RegistryKeys.format(raw(event, signal, key));
            };
        }

        @Override
        public Set<String> keys() {
            return BLOCK_KEYS;
        }
    }

    private record CombatExtractor<E>(
            Function<E, Entity> victimFn,
            Function<E, EntityDamageEvent.@Nullable DamageCause> causeFn
    ) implements FactExtractor<E> {
        private boolean isSpawner(Entity victim, MutableSignal signal) {
            int state = signal.triState(MutableSignal.FLAG_SPAWNER_MOB);
            if (state != MutableSignal.TRI_UNSET) return state == MutableSignal.TRI_TRUE;
            return signal.cacheTriState(MutableSignal.FLAG_SPAWNER_MOB, SpawnerEntityTracker.isSpawnerMob(victim));
        }

        private Object weapon(MutableSignal signal) {
            Player actor = signal.actor();
            if (actor == null || (Bukkit.getServer() != null && !Bukkit.isOwnedByCurrentRegion(actor))) {
                return "";
            }
            if (!signal.hasCachedTool()) {
                signal.cacheTool(actor.getInventory().getItemInMainHand());
            }
            return itemFact(signal.cachedTool());
        }

        @Override
        public @Nullable Object raw(E event, MutableSignal signal, String key) {
            Entity victim = victimFn.apply(event);
            return switch (key) {
                case "entity" -> victim.getType();
                case "weapon" -> weapon(signal);
                case "is_boss" -> victim instanceof Boss ? Boolean.TRUE : Boolean.FALSE;
                case "spawner_mob" -> isSpawner(victim, signal) ? Boolean.TRUE : Boolean.FALSE;
                case "spawn_reason" -> {
                    var reason = victim.getEntitySpawnReason();
                    yield reason == null ? "UNKNOWN" : reason;
                }
                case "is_player" -> victim instanceof Player ? Boolean.TRUE : Boolean.FALSE;
                case "victim" -> victim.getUniqueId().toString();
                case "cause" -> {
                    var cause = causeFn.apply(event);
                    yield cause == null ? "unknown" : cause;
                }
                case "biome" -> cachedEntityBiome(victim, signal);
                default -> actorLocRaw(victim, key);
            };
        }

        @Override
        public double numeric(E event, MutableSignal signal, String key) {
            return entityCoord(victimFn.apply(event), key);
        }

        @Override
        public @Nullable Boolean bool(E event, MutableSignal signal, String key) {
            Entity victim = victimFn.apply(event);
            return switch (key) {
                case "is_boss" -> victim instanceof Boss ? Boolean.TRUE : Boolean.FALSE;
                case "spawner_mob" -> isSpawner(victim, signal) ? Boolean.TRUE : Boolean.FALSE;
                case "is_player" -> victim instanceof Player ? Boolean.TRUE : Boolean.FALSE;
                default -> null;
            };
        }

        @Override
        public @Nullable String string(E event, MutableSignal signal, String key) {
            Entity victim = victimFn.apply(event);
            String loc = actorLocString(victim, key);
            if (loc != null) return loc;
            return switch (key) {
                case "is_boss" -> victim instanceof Boss ? "true" : "false";
                case "spawner_mob" -> isSpawner(victim, signal) ? "true" : "false";
                case "is_player" -> victim instanceof Player ? "true" : "false";
                default -> RegistryKeys.format(raw(event, signal, key));
            };
        }

        @Override
        public Set<String> keys() {
            return COMBAT_KEYS;
        }
    }

    @FunctionalInterface
    private interface ItemGetter<E> {
        @Nullable ItemStack get(E event, MutableSignal signal);
    }

    private static <E> FactExtractor<E> potionExtractor(
            ItemGetter<E> itemFn,
            @Nullable Function<E, Entity> entityFn,
            @Nullable Function<E, Block> blockFn
    ) {
        return new FactExtractor<>() {
            @Override
            public @Nullable ItemStack item(E event, MutableSignal signal) {
                if (signal.hasCachedItem()) return signal.cachedItem();
                return signal.cacheItem(itemFn.get(event, signal));
            }

            private @Nullable PotionType basePotion(E event, MutableSignal signal) {
                ItemStack stack = item(event, signal);
                if (stack == null || !stack.hasItemMeta()) return null;
                return stack.getItemMeta() instanceof PotionMeta pm ? pm.getBasePotionType() : null;
            }

            private boolean isSplash(E event, MutableSignal signal) {
                ItemStack stack = item(event, signal);
                if (stack == null) return false;
                Material type = stack.getType();
                return type == Material.SPLASH_POTION || type == Material.LINGERING_POTION;
            }

            private boolean hasPotionPrefix(E event, MutableSignal signal, String prefix) {
                PotionType base = basePotion(event, signal);
                if (base == null) return false;
                String key = RegistryKeys.potionType(base);
                int colon = key.indexOf(':');
                return key.regionMatches(colon + 1, prefix, 0, prefix.length());
            }

            @Override
            public @Nullable Object raw(E event, MutableSignal signal, String key) {
                return switch (key) {
                    case "item" -> itemFact(item(event, signal));
                    case "potion_type" -> {
                        PotionType base = basePotion(event, signal);
                        yield base != null ? base : "";
                    }
                    case "upgraded" -> hasPotionPrefix(event, signal, "strong_") ? Boolean.TRUE : Boolean.FALSE;
                    case "extended" -> hasPotionPrefix(event, signal, "long_") ? Boolean.TRUE : Boolean.FALSE;
                    case "splash" -> isSplash(event, signal) ? Boolean.TRUE : Boolean.FALSE;
                    default -> blockFn != null ? blockLocRaw(blockFn.apply(event), key)
                            : actorLocRaw(entityFn != null ? entityFn.apply(event) : signal.actor(), key);
                };
            }

            @Override
            public @Nullable Boolean bool(E event, MutableSignal signal, String key) {
                return switch (key) {
                    case "upgraded" -> hasPotionPrefix(event, signal, "strong_") ? Boolean.TRUE : Boolean.FALSE;
                    case "extended" -> hasPotionPrefix(event, signal, "long_") ? Boolean.TRUE : Boolean.FALSE;
                    case "splash" -> isSplash(event, signal) ? Boolean.TRUE : Boolean.FALSE;
                    default -> null;
                };
            }

            @Override
            public double numeric(E event, MutableSignal signal, String key) {
                return blockFn != null ? blockCoord(blockFn.apply(event), key)
                        : entityCoord(entityFn != null ? entityFn.apply(event) : signal.actor(), key);
            }

            @Override
            public @Nullable String string(E event, MutableSignal signal, String key) {
                String loc = blockFn != null ? blockLocString(blockFn.apply(event), key)
                        : actorLocString(entityFn != null ? entityFn.apply(event) : signal.actor(), key);
                return loc != null ? loc : RegistryKeys.format(raw(event, signal, key));
            }

            @Override
            public Set<String> keys() {
                return POTION_ITEM_KEYS;
            }
        };
    }

    private static <E> FactExtractor<E> entityExtractor(Function<E, Entity> entityFn) {
        return new FactExtractor<>() {
            @Override
            public @Nullable Object raw(E event, MutableSignal signal, String key) {
                Entity entity = entityFn.apply(event);
                return "entity".equals(key) ? entity.getType() : actorLocRaw(entity, key);
            }

            @Override
            public double numeric(E event, MutableSignal signal, String key) {
                return entityCoord(entityFn.apply(event), key);
            }

            @Override
            public @Nullable String string(E event, MutableSignal signal, String key) {
                Entity entity = entityFn.apply(event);
                return "entity".equals(key) ? RegistryKeys.entityType(entity.getType()) : actorLocString(entity, key);
            }

            @Override
            public Set<String> keys() {
                return ENTITY_KEYS;
            }
        };
    }

    private static <E> FactExtractor<E> entityItemExtractor(Function<E, Entity> entityFn, Function<E, @Nullable ItemStack> itemFn) {
        return new FactExtractor<>() {
            @Override
            public @Nullable ItemStack item(E event, MutableSignal signal) {
                return itemFn.apply(event);
            }

            @Override
            public @Nullable Object raw(E event, MutableSignal signal, String key) {
                Entity entity = entityFn.apply(event);
                return switch (key) {
                    case "entity" -> entity.getType();
                    case "item" -> itemFact(itemFn.apply(event));
                    default -> actorLocRaw(entity, key);
                };
            }

            @Override
            public double numeric(E event, MutableSignal signal, String key) {
                return entityCoord(entityFn.apply(event), key);
            }

            @Override
            public @Nullable String string(E event, MutableSignal signal, String key) {
                Entity entity = entityFn.apply(event);
                String loc = actorLocString(entity, key);
                return loc != null ? loc : RegistryKeys.format(raw(event, signal, key));
            }

            @Override
            public Set<String> keys() {
                return ENTITY_ITEM_KEYS;
            }
        };
    }

    private static <E> FactExtractor<E> itemExtractor(Function<E, @Nullable ItemStack> itemFn) {
        return new FactExtractor<>() {
            @Override
            public @Nullable ItemStack item(E event, MutableSignal signal) {
                return itemFn.apply(event);
            }

            @Override
            public @Nullable Object raw(E event, MutableSignal signal, String key) {
                return switch (key) {
                    case "item" -> itemFact(itemFn.apply(event));
                    case "amount" -> (int) signal.amount();
                    default -> actorLocRaw(signal.actor(), key);
                };
            }

            @Override
            public double numeric(E event, MutableSignal signal, String key) {
                return "amount".equals(key) ? signal.amount() : entityCoord(signal.actor(), key);
            }

            @Override
            public @Nullable String string(E event, MutableSignal signal, String key) {
                if ("amount".equals(key)) return Integer.toString((int) signal.amount());
                String loc = actorLocString(signal.actor(), key);
                return loc != null ? loc : RegistryKeys.format(raw(event, signal, key));
            }

            @Override
            public Set<String> keys() {
                return ITEM_KEYS;
            }
        };
    }

    private static <E> FactExtractor<E> simpleBlockExtractor(Function<E, Block> blockFn) {
        return new FactExtractor<>() {
            @Override
            public @Nullable Object raw(E event, MutableSignal signal, String key) {
                Block block = blockFn.apply(event);
                return "block".equals(key) ? block.getType() : blockLocRaw(block, key);
            }

            @Override
            public double numeric(E event, MutableSignal signal, String key) {
                return blockCoord(blockFn.apply(event), key);
            }

            @Override
            public @Nullable String string(E event, MutableSignal signal, String key) {
                Block block = blockFn.apply(event);
                return "block".equals(key) ? RegistryKeys.material(block.getType()) : blockLocString(block, key);
            }

            @Override
            public Set<String> keys() {
                return SIMPLE_BLOCK_KEYS;
            }
        };
    }

    private static boolean cachedPlaced(@Nullable PlacedBlockTracker placed, Block block, MutableSignal signal) {
        if (placed == null) return false;
        int state = signal.triState(MutableSignal.FLAG_PLAYER_PLACED);
        if (state != MutableSignal.TRI_UNSET) return state == MutableSignal.TRI_TRUE;
        return signal.cacheTriState(MutableSignal.FLAG_PLAYER_PLACED, placed.isPlayerPlaced(block));
    }

    private static Biome cachedBlockBiome(Block block, MutableSignal signal) {
        if (signal.hasCachedBiome()) return signal.cachedBiome();
        return signal.cacheBiome(block.getWorld().getBiome(block.getX(), block.getY(), block.getZ()));
    }

    private static Biome cachedEntityBiome(Entity entity, MutableSignal signal) {
        if (signal.hasCachedBiome()) return signal.cachedBiome();
        World world = entity.getWorld();
        return signal.cacheBiome(world.getBiome(
                (int) Math.floor(entity.getX()),
                (int) Math.floor(entity.getY()),
                (int) Math.floor(entity.getZ())));
    }

    private static Object itemFact(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) return Material.AIR;
        return stack.hasItemMeta() ? ItemMatcher.itemId(stack) : stack.getType();
    }

    private static @Nullable Object blockLocRaw(Block block, String key) {
        return switch (key) {
            case "world" -> block.getWorld();
            case "x" -> block.getX();
            case "y" -> block.getY();
            case "z" -> block.getZ();
            default -> null;
        };
    }

    private static double blockCoord(Block block, String key) {
        return switch (key) {
            case "x" -> block.getX();
            case "y" -> block.getY();
            case "z" -> block.getZ();
            default -> Double.NaN;
        };
    }

    private static @Nullable String blockLocString(Block block, String key) {
        return switch (key) {
            case "world" -> block.getWorld().getName();
            case "x" -> Integer.toString(block.getX());
            case "y" -> Integer.toString(block.getY());
            case "z" -> Integer.toString(block.getZ());
            default -> null;
        };
    }

    private static @Nullable Object actorLocRaw(@Nullable Entity entity, String key) {
        if (entity == null) return null;
        return switch (key) {
            case "world" -> entity.getWorld();
            case "x" -> (int) Math.floor(entity.getX());
            case "y" -> (int) Math.floor(entity.getY());
            case "z" -> (int) Math.floor(entity.getZ());
            default -> null;
        };
    }

    private static double entityCoord(@Nullable Entity entity, String key) {
        if (entity == null) return Double.NaN;
        return switch (key) {
            case "x" -> entity.getX();
            case "y" -> entity.getY();
            case "z" -> entity.getZ();
            default -> Double.NaN;
        };
    }

    private static @Nullable String actorLocString(@Nullable Entity entity, String key) {
        if (entity == null) return null;
        return switch (key) {
            case "world" -> entity.getWorld().getName();
            case "x" -> Integer.toString((int) Math.floor(entity.getX()));
            case "y" -> Integer.toString((int) Math.floor(entity.getY()));
            case "z" -> Integer.toString((int) Math.floor(entity.getZ()));
            default -> null;
        };
    }

    private static int maxEnchantLevel(Map<Enchantment, Integer> enchants) {
        int max = 0;
        for (int level : enchants.values()) {
            if (level > max) max = level;
        }
        return max;
    }

    private static String formatEnchantKeys(Map<Enchantment, Integer> enchants) {
        if (enchants.isEmpty()) return "";
        if (enchants.size() == 1) {
            return RegistryKeys.enchantment(enchants.keySet().iterator().next());
        }
        List<String> list = new ArrayList<>(enchants.size());
        for (Enchantment ench : enchants.keySet()) {
            list.add(RegistryKeys.enchantment(ench));
        }
        Collections.sort(list);
        return String.join(",", list);
    }

    private static String formatEnchantLevels(Map<Enchantment, Integer> enchants) {
        if (enchants.isEmpty()) return "";
        List<String> list = new ArrayList<>(enchants.size());
        for (var entry : enchants.entrySet()) {
            list.add(RegistryKeys.enchantment(entry.getKey()) + "=" + entry.getValue());
        }
        Collections.sort(list);
        return String.join(",", list);
    }

    private static String stripSlash(String message) {
        return !message.isEmpty() && message.charAt(0) == '/' ? message.substring(1) : message;
    }

    private static String mainCommand(String message) {
        String stripped = stripSlash(message).trim();
        int space = stripped.indexOf(' ');
        String head = space < 0 ? stripped : stripped.substring(0, space);
        return head.toLowerCase(Locale.ROOT);
    }
}
