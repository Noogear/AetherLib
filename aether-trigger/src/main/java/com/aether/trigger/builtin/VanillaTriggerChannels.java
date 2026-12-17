package com.aether.trigger.builtin;

import com.aether.action.meta.ParamSpec;
import com.aether.trigger.bus.TriggerChannelRegistrar;
import com.aether.trigger.filter.AntiAbuseGuard;
import com.aether.trigger.filter.PlacedBlockTracker;
import com.aether.trigger.meta.TriggerType;
import com.aether.trigger.state.ScopedStateStore;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Facade holding canonical vanilla trigger IDs and delegating registration across domain-partitioned
 * channel registrars ({@link BlockChannels}, {@link CombatChannels}, {@link InventoryChannels},
 * {@link EntityChannels}, {@link PlayerSystemChannels}).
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
        BlockChannels.register(registrar, placed);
        CombatChannels.register(registrar);
        InventoryChannels.register(registrar, brewing);
        EntityChannels.register(registrar);
        PlayerSystemChannels.register(registrar, stateSupplier);
    }

    static TriggerType vt(String id, String category, List<ParamSpec> subjects, AntiAbuseGuard.Rule... guards) {
        return TriggerType.builder(id, category)
                .owner("aether")
                .modes(TriggerType.MODE_INCREMENTAL)
                .subject(subjects.toArray(ParamSpec[]::new))
                .antiAbuse(guards)
                .build();
    }
}
