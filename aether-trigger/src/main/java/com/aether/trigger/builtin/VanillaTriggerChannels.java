package com.aether.trigger.builtin;

import static com.aether.trigger.builtin.VanillaTriggerExtractors.*;

import com.aether.action.meta.ParamSpec;
import com.aether.action.meta.ParamType;
import com.aether.item.InventoryOps;
import com.aether.item.ItemMatcher;
import com.aether.item.RegistryKeys;
import com.aether.trigger.bus.FactExtractor;
import com.aether.trigger.bus.MutableSignal;
import com.aether.trigger.bus.TriggerChannelRegistrar;
import com.aether.trigger.filter.AntiAbuseGuard;
import com.aether.trigger.filter.PlacedBlockTracker;
import com.aether.trigger.filter.SpawnerEntityTracker;
import com.aether.trigger.meta.TriggerType;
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
    private static final Set<String> INTERACT_BLOCK_KEYS = Set.of(
            "block", "tool", "action", "world", "biome", "player_placed", "x", "y", "z");
    private static final Set<String> PLAYER_DEATH_KEYS = Set.of("cause", "damage_type", "world", "x", "y", "z");
    private static final Set<String> ENCHANT_KEYS = Set.of(
            "item", "exp_cost", "enchants", "enchant_levels", "max_level", "world", "x", "y", "z");
    private static final Set<String> FISH_KEYS = Set.of("entity", "item", "world", "x", "y", "z");
    private static final Set<String> TRADE_KEYS = Set.of("item", "entity", "world", "x", "y", "z");
    private static final Set<String> LEVEL_KEYS = Set.of("level", "old_level", "world", "x", "y", "z");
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

        ParamSpec blocks = ParamSpec.list("blocks", false, ParamType.BLOCK_SPEC);
        ParamSpec items = ParamSpec.list("items", false, ParamType.ITEM_SPEC);
        ParamSpec entities = ParamSpec.list("entities", false, ParamType.ENTITY_SPEC);
        ParamSpec ids = ParamSpec.list("id", false, ParamType.STRING);

        registrar.register(vt(BLOCK_BREAK, "mining", List.of(blocks),
                AntiAbuseGuard.PLACED_BLOCK.defaultOn(), AntiAbuseGuard.SILK_TOUCH.defaultOff()),
                BlockBreakEvent.class, (event, sink) -> {
            if (!PlacedBlockTracker.isInternalBreak()) {
                sink.emit(event.getPlayer(), null, 1.0);
            }
        }, breakExtractor);
        registrar.register(vt(BLOCK_PLACE, "mining", List.of(blocks)), BlockPlaceEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), placeExtractor);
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
        registrar.register(vt(ENTITY_TAME, "mobs", List.of(entities)), EntityTameEvent.class, (event, sink) -> {
            if (event.getOwner() instanceof Player player) sink.emit(player, event.getEntity(), 1.0);
        }, ENTITY_TAME_EXTRACTOR);
        registrar.register(vt(ENTITY_BREED, "mobs", List.of(entities)), EntityBreedEvent.class, (event, sink) -> {
            if (event.getBreeder() instanceof Player player) sink.emit(player, event.getEntity(), 1.0);
        }, ENTITY_BREED_EXTRACTOR);
        registrar.register(vt(CRAFT_ITEM, "crafting", List.of(items)), CraftItemEvent.class, (event, sink) -> {
            if (!(event.getWhoClicked() instanceof Player player)) return;
            ItemStack result = event.getCurrentItem();
            if (result == null || result.isEmpty() || event.getAction() == InventoryAction.NOTHING) return;
            int amount = computeMatrixResultAmount(player, result, event.getInventory().getMatrix(), event.isShiftClick());
            if (amount > 0) sink.emit(player, null, amount);
        }, CLICK_RESULT_EXTRACTOR);
        registrar.register(vt(SMELT_ITEM, "crafting", List.of(items)), FurnaceExtractEvent.class, (event, sink) -> {
            if (event.getItemAmount() > 0) sink.emit(event.getPlayer(), null, event.getItemAmount());
        }, SMELT_EXTRACTOR);
        registrar.register(vt(ENCHANT_ITEM, "crafting", List.of(items)), EnchantItemEvent.class,
                (event, sink) -> sink.emit(event.getEnchanter(), null, 1.0), ENCHANT_EXTRACTOR);
        registrar.register(vt(FISH_CATCH, "mobs", List.of(items)), PlayerFishEvent.class, (event, sink) -> {
            var state = event.getState();
            if (state != PlayerFishEvent.State.CAUGHT_FISH && state != PlayerFishEvent.State.CAUGHT_ENTITY) return;
            Entity caught = event.getCaught();
            if (caught != null) {
                sink.emit(event.getPlayer(), caught instanceof LivingEntity living ? living : null, 1.0);
            }
        }, FISH_EXTRACTOR);
        registrar.register(vt(ITEM_CONSUME, "items", List.of(items)), PlayerItemConsumeEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), CONSUME_EXTRACTOR);
        registrar.register(vt(VILLAGER_TRADE, "social", List.of(items, entities)), PlayerTradeEvent.class, (event, sink) -> {
            int amount = event.getTrade().getResult().getAmount();
            if (amount > 0) {
                var merchant = event.getMerchant();
                sink.emit(event.getPlayer(), merchant instanceof LivingEntity living ? living : null, amount);
            }
        }, TRADE_EXTRACTOR);
        registrar.register(vt(EXP_GAIN, "system", List.of()), PlayerExpChangeEvent.class, (event, sink) -> {
            if (event.getAmount() > 0) sink.emit(event.getPlayer(), null, event.getAmount());
        }, ACTOR_LOCATION);
        registrar.register(vt(LEVEL_UP, "system", List.of()), PlayerLevelChangeEvent.class, (event, sink) -> {
            int delta = event.getNewLevel() - event.getOldLevel();
            if (delta > 0) sink.emit(event.getPlayer(), null, delta);
        }, LEVEL_EXTRACTOR);

        registrar.register(vt(CROP_HARVEST, "mining", List.of(blocks, items),
                AntiAbuseGuard.PLACED_BLOCK.defaultOn(), AntiAbuseGuard.SILK_TOUCH.defaultOff()),
                BlockBreakEvent.class, (event, sink) -> {
            if (PlacedBlockTracker.isInternalBreak()) return;
            if (event.getBlock().getBlockData() instanceof Ageable crop && crop.getAge() == crop.getMaximumAge()) {
                sink.emit(event.getPlayer(), null, 1.0);
            }
        }, breakExtractor);
        registrar.attach(CROP_HARVEST, PlayerHarvestBlockEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), harvestExtractor);
        registrar.register(vt(BREW, "crafting", List.of(items)), BrewEvent.class, (event, sink) -> {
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
        registrar.register(vt(SMITH_ITEM, "crafting", List.of(items)), SmithItemEvent.class, (event, sink) -> {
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
        registrar.register(vt(ANVIL_USE, "crafting", List.of(items)), InventoryClickEvent.class, (event, sink) -> {
            if (event.getInventory().getType() != InventoryType.ANVIL
                    || event.getSlotType() != InventoryType.SlotType.RESULT
                    || !(event.getWhoClicked() instanceof Player player)
                    || !isResultTakeAction(event.getAction())) return;
            ItemStack result = event.getCurrentItem();
            if (result != null && !result.isEmpty()) sink.emit(player, null, result.getAmount());
        }, CLICK_RESULT_EXTRACTOR);
        registrar.register(vt(STONECUT, "crafting", List.of(items)), InventoryClickEvent.class, (event, sink) -> {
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
        registrar.register(vt(SHEAR, "mobs", List.of(entities)), PlayerShearEntityEvent.class, (event, sink) -> {
            Entity entity = event.getEntity();
            sink.emit(event.getPlayer(), entity instanceof LivingEntity living ? living : null, 1.0);
        }, SHEAR_EXTRACTOR);
        registrar.register(vt(MILK, "mobs", List.of(entities)), PlayerBucketFillEvent.class, (event, sink) -> {
            ItemStack filled = event.getItemStack();
            if (filled != null && filled.getType() == Material.MILK_BUCKET) {
                sink.emit(event.getPlayer(), null, 1.0);
            }
        }, BUCKET_FILL_EXTRACTOR);
        registrar.register(vt(BUCKET_FILL, "mobs", List.of(items, blocks)), PlayerBucketFillEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), BUCKET_FILL_EXTRACTOR);
        registrar.register(vt(BUCKET_EMPTY, "mobs", List.of(items, blocks)), PlayerBucketEmptyEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), BUCKET_EMPTY_EXTRACTOR);
        registrar.register(vt(BUCKET_ENTITY, "mobs", List.of(entities, items)), PlayerBucketEntityEvent.class, (event, sink) -> {
            Entity entity = event.getEntity();
            sink.emit(event.getPlayer(), entity instanceof LivingEntity living ? living : null, 1.0);
        }, BUCKET_ENTITY_EXTRACTOR);
        registrar.register(vt(FERTILIZE, "mining", List.of(blocks)), BlockFertilizeEvent.class, (event, sink) -> {
            Player player = event.getPlayer();
            if (player != null) sink.emit(player, null, 1.0);
        }, FERTILIZE_EXTRACTOR);
        registrar.register(vt(COMPOST, "mining", List.of(items)), EntityCompostItemEvent.class, (event, sink) -> {
            if (event.getEntity() instanceof Player player) sink.emit(player, null, 1.0);
        }, COMPOST_EXTRACTOR);
        registrar.register(vt(TILL_SOIL, "mining", List.of(blocks)), EntityChangeBlockEvent.class, (event, sink) -> {
            if (event.getTo() == Material.FARMLAND && event.getEntity() instanceof Player player) {
                sink.emit(player, null, 1.0);
            }
        }, TILL_EXTRACTOR);
        registrar.register(vt(BARTER, "social", List.of(items)), PiglinBarterEvent.class, (event, sink) -> {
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
        registrar.register(vt(CURE_VILLAGER, "social", List.of()), EntityTransformEvent.class, (event, sink) -> {
            if (event.getTransformReason() != EntityTransformEvent.TransformReason.CURED
                    || !(event.getEntity() instanceof ZombieVillager zombie)) return;
            OfflinePlayer converter = zombie.getConversionPlayer();
            Player player = converter == null ? null : converter.getPlayer();
            if (player == null) return;
            Entity transformed = event.getTransformedEntity();
            sink.emit(player, transformed instanceof LivingEntity living ? living : null, 1.0);
        }, CURE_EXTRACTOR);
        registrar.register(vt(RESURRECT, "combat", List.of()), EntityResurrectEvent.class, (event, sink) -> {
            if (event.getEntity() instanceof Player player) sink.emit(player, null, 1.0);
        }, ACTOR_LOCATION);
        registrar.register(vt(RAID_WIN, "combat", List.of()), RaidFinishEvent.class, (event, sink) -> {
            List<Player> winners = event.getWinners();
            for (int i = 0, n = winners.size(); i < n; i++) {
                Player winner = winners.get(i);
                if (winner != null) sink.emit(winner, null, 1.0);
            }
        }, RAID_EXTRACTOR);
        registrar.register(vt(PICKUP_ITEM, "items", List.of(items)), EntityPickupItemEvent.class, (event, sink) -> {
            if (event.getEntity() instanceof Player player) {
                int amount = event.getItem().getItemStack().getAmount();
                if (amount > 0) sink.emit(player, null, amount);
            }
        }, PICKUP_EXTRACTOR);
        registrar.register(vt(DROP_ITEM, "items", List.of(items)), PlayerDropItemEvent.class, (event, sink) -> {
            int amount = event.getItemDrop().getItemStack().getAmount();
            if (amount > 0) sink.emit(event.getPlayer(), null, amount);
        }, DROP_EXTRACTOR);
        registrar.register(vt(ITEM_BREAK, "items", List.of(items)), PlayerItemBreakEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), ITEM_BREAK_EXTRACTOR);
        registrar.register(vt(ITEM_MEND, "items", List.of(items)), PlayerItemMendEvent.class, (event, sink) -> {
            if (event.getRepairAmount() > 0) sink.emit(event.getPlayer(), null, event.getRepairAmount());
        }, ITEM_MEND_EXTRACTOR);
        registrar.register(vt(INTERACT_BLOCK, "items", List.of(blocks, items)), PlayerInteractEvent.class, (event, sink) -> {
            if (event.getClickedBlock() != null) sink.emit(event.getPlayer(), null, 1.0);
        }, interactBlockExtractor);
        registrar.register(vt(INTERACT_ENTITY, "items", List.of(entities, items)), PlayerInteractEntityEvent.class, (event, sink) -> {
            Entity clicked = event.getRightClicked();
            sink.emit(event.getPlayer(), clicked instanceof LivingEntity living ? living : null, 1.0);
        }, INTERACT_ENTITY_EXTRACTOR);
        registrar.register(vt(PROJECTILE_LAUNCH, "combat", List.of(entities)), ProjectileLaunchEvent.class, (event, sink) -> {
            if (event.getEntity().getShooter() instanceof Player player) sink.emit(player, null, 1.0);
        }, PROJECTILE_EXTRACTOR);
        registrar.register(vt(RIDE, "mobs", List.of(entities)), EntityMountEvent.class, (event, sink) -> {
            if (event.getEntity() instanceof Player player) {
                Entity mount = event.getMount();
                sink.emit(player, mount instanceof LivingEntity living ? living : null, 1.0);
            }
        }, RIDE_EXTRACTOR);
        registrar.register(vt(BED_ENTER, "combat", List.of()), PlayerBedEnterEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), BED_EXTRACTOR);
        registrar.register(vt(COMMAND, "social", List.of(ids)), PlayerCommandPreprocessEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), COMMAND_EXTRACTOR);
        registrar.register(vt(CHAT, "social", List.of()), AsyncChatEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), CHAT_EXTRACTOR);
        registrar.register(vt(PLAYER_JOIN, "system", List.of()), PlayerJoinEvent.class, (event, sink) -> {
            int packed = updateLoginStreak(event.getPlayer().getUniqueId(), stateSupplier == null ? null : stateSupplier.get());
            sink.emit(event.getPlayer(), null, 1.0, packed);
        }, JOIN_EXTRACTOR);
        registrar.register(vt(PLAYER_QUIT, "system", List.of()), PlayerQuitEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), ACTOR_LOCATION);
        registrar.register(vt(ADVANCEMENT_DONE, "system", List.of(ids)), PlayerAdvancementDoneEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), ADV_EXTRACTOR);
        StatisticChannel.register(registrar);
    }

    private static TriggerType vt(String id, String category, List<ParamSpec> subjects, AntiAbuseGuard.Rule... guards) {
        return TriggerType.builder(id, category)
                .owner("aether")
                .modes(TriggerType.MODE_INCREMENTAL)
                .subject(subjects.toArray(ParamSpec[]::new))
                .antiAbuse(guards)
                .build();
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
}
