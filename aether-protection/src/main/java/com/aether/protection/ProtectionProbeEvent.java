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
 * {@link #isProbe(Event)} is relocation-safe and O(1) cached via {@link ClassValue}, recognizing
 * synthetic probe events dispatched by any shadow-relocated Aether plugin.
 */
public interface ProtectionProbeEvent {

    String RELOCATED_INTERFACE_SUFFIX = ".aether.protection.ProtectionProbeEvent";

    ClassValue<Boolean> PROBE_CLASS_CACHE = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            if (ProtectionProbeEvent.class.isAssignableFrom(type)) {
                return Boolean.TRUE;
            }
            for (Class<?> cur = type; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                for (Class<?> iface : cur.getInterfaces()) {
                    if (matchesProbeInterface(iface)) {
                        return Boolean.TRUE;
                    }
                }
            }
            return Boolean.FALSE;
        }

        private boolean matchesProbeInterface(Class<?> iface) {
            String name = iface.getName();
            if (name.endsWith(RELOCATED_INTERFACE_SUFFIX) || "com.aether.protection.ProtectionProbeEvent".equals(name)) {
                return true;
            }
            for (Class<?> parent : iface.getInterfaces()) {
                if (matchesProbeInterface(parent)) {
                    return true;
                }
            }
            return false;
        }
    };

    ProtectionAction protectionAction();

    static boolean isProbe(@Nullable Event event) {
        if (event == null) {
            return false;
        }
        return event instanceof ProtectionProbeEvent || Boolean.TRUE.equals(PROBE_CLASS_CACHE.get(event.getClass()));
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
