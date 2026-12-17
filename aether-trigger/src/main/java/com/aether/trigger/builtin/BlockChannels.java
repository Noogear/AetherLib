package com.aether.trigger.builtin;

import com.aether.action.meta.ParamSpec;
import com.aether.action.meta.ParamType;
import com.aether.trigger.bus.FactExtractor;
import com.aether.trigger.bus.TriggerChannelRegistrar;
import com.aether.trigger.filter.AntiAbuseGuard;
import com.aether.trigger.filter.PlacedBlockTracker;
import io.papermc.paper.event.entity.EntityCompostItemEvent;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.player.PlayerHarvestBlockEvent;
import org.bukkit.event.player.PlayerInteractEvent;

import java.util.List;
import java.util.Set;

import static com.aether.trigger.builtin.VanillaTriggerChannels.*;
import static com.aether.trigger.builtin.VanillaTriggerExtractors.*;

/** Block, mining, farming, and block-interaction vanilla trigger channels. */
final class BlockChannels {

    private static final Set<String> INTERACT_BLOCK_KEYS = Set.of(
            "block", "tool", "action", "world", "biome", "player_placed", "x", "y", "z");
    private static final Set<String> COMPOST_KEYS = Set.of("item", "block", "raised", "world", "x", "y", "z");

    private static final FactExtractor<BlockFertilizeEvent> FERTILIZE_EXTRACTOR = simpleBlockExtractor(BlockFertilizeEvent::getBlock);
    private static final FactExtractor<EntityChangeBlockEvent> TILL_EXTRACTOR = simpleBlockExtractor(EntityChangeBlockEvent::getBlock);
    private static final FactExtractor<EntityCompostItemEvent> COMPOST_EXTRACTOR =
            MapFactExtractor.<EntityCompostItemEvent>builder(COMPOST_KEYS)
                    .blockLoc(EntityCompostItemEvent::getBlock)
                    .item((e, _) -> e.getItem())
                    .raw("item", (e, _) -> itemFact(e.getItem()))
                    .raw("block", (e, _) -> e.getBlock().getType())
                    .bool("raised", (e, _) -> e.willRaiseLevel())
                    .build();

    private BlockChannels() {}

    static void register(TriggerChannelRegistrar registrar, PlacedBlockTracker placed) {
        ParamSpec blocks = ParamSpec.list("blocks", false, ParamType.BLOCK_SPEC);
        ParamSpec items = ParamSpec.list("items", false, ParamType.ITEM_SPEC);

        FactExtractor<BlockBreakEvent> breakExtractor = blockExtractor(
                BlockBreakEvent::getBlock, e -> e.getPlayer().getInventory().getItemInMainHand(), placed);
        FactExtractor<BlockPlaceEvent> placeExtractor = blockExtractor(
                BlockPlaceEvent::getBlockPlaced, BlockPlaceEvent::getItemInHand, null);
        FactExtractor<PlayerHarvestBlockEvent> harvestExtractor = blockExtractor(
                PlayerHarvestBlockEvent::getHarvestedBlock, e -> e.getPlayer().getInventory().getItem(e.getHand()), placed);
        FactExtractor<PlayerInteractEvent> interactBlockExtractor = MapFactExtractor.<PlayerInteractEvent>builder(INTERACT_BLOCK_KEYS)
                .blockLoc(PlayerInteractEvent::getClickedBlock)
                .raw("block", (e, _) -> { Block b = e.getClickedBlock(); return b == null ? null : b.getType(); })
                .raw("tool", (e, _) -> itemFact(e.getItem()))
                .raw("action", (e, _) -> e.getAction())
                .raw("biome", (e, s) -> { Block b = e.getClickedBlock(); return b == null ? null : cachedBlockBiome(b, s); })
                .bool("player_placed", (e, s) -> { Block b = e.getClickedBlock(); return b != null && cachedPlaced(placed, b, s); })
                .build();

        registrar.register(vt(BLOCK_BREAK, "mining", List.of(blocks),
                AntiAbuseGuard.PLACED_BLOCK.defaultOn(), AntiAbuseGuard.SILK_TOUCH.defaultOff()),
                BlockBreakEvent.class, (event, sink) -> {
            if (!PlacedBlockTracker.isInternalBreak()) sink.emit(event.getPlayer(), null, 1.0);
        }, breakExtractor);
        registrar.register(vt(BLOCK_PLACE, "mining", List.of(blocks)), BlockPlaceEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), placeExtractor);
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
        registrar.register(vt(INTERACT_BLOCK, "items", List.of(blocks, items)), PlayerInteractEvent.class, (event, sink) -> {
            if (event.getClickedBlock() != null) sink.emit(event.getPlayer(), null, 1.0);
        }, interactBlockExtractor);
    }
}
