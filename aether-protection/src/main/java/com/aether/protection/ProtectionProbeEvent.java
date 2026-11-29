package com.aether.protection;

import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * Marker interface implemented by all synthetic Bukkit events dispatched by {@link ProtectionService}.
 * <p>
 * Third-party or host plugins can check {@code ProtectionProbeEvent.isProbe(event)} to skip
 * side effects (durability, skill XP, chat messages, statistics) while standard protection plugins
 * continue to handle the superclass Bukkit events transparently.
 */
public interface ProtectionProbeEvent {

    ProtectionAction protectionAction();

    static boolean isProbe(@Nullable Event event) {
        return event instanceof ProtectionProbeEvent;
    }

    /** Synthetic {@link BlockBreakEvent} with drops and XP disabled to minimize listener side effects. */
    final class Break extends BlockBreakEvent implements ProtectionProbeEvent {
        private final ProtectionAction action;

        public Break(Block theBlock, Player player, ProtectionAction action) {
            super(theBlock, player);
            this.action = action;
            setDropItems(false);
            setExpToDrop(0);
        }

        @Override
        public ProtectionAction protectionAction() {
            return action;
        }
    }

    /** Synthetic {@link BlockPlaceEvent} tagged as a protection probe. */
    final class Place extends BlockPlaceEvent implements ProtectionProbeEvent {
        public Place(
            Block placedBlock,
            BlockState replacedBlockState,
            Block placedAgainst,
            ItemStack itemInHand,
            Player thePlayer,
            boolean canBuild,
            EquipmentSlot hand
        ) {
            super(placedBlock, replacedBlockState, placedAgainst, itemInHand, thePlayer, canBuild, hand);
        }

        @Override
        public ProtectionAction protectionAction() {
            return ProtectionAction.PLACE;
        }
    }

    /** Synthetic {@link PlayerInteractEvent} tagged as a protection probe. */
    final class Interact extends PlayerInteractEvent implements ProtectionProbeEvent {
        private final ProtectionAction action;

        public Interact(
            Player who,
            Action clickAction,
            @Nullable ItemStack item,
            @Nullable Block clickedBlock,
            BlockFace clickedFace,
            @Nullable EquipmentSlot hand,
            ProtectionAction action
        ) {
            super(who, clickAction, item, clickedBlock, clickedFace, hand);
            this.action = action;
        }

        @Override
        public ProtectionAction protectionAction() {
            return action;
        }
    }
}
