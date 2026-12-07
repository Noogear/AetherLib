package com.aether.hologram;

import com.aether.packet.PacketDispatcher;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Atomic multi-entity hologram grouping multiple {@link AetherHologram} parts (for example, a
 * {@link TextHologram} paired with a floating {@link ItemHologram}) so spawn and destroy packets
 * arrive in the same client frame via {@link PacketDispatcher#writeAtomicBundle}.
 */
public final class CompositeHologram {

    private final List<AetherHologram> parts;

    public CompositeHologram(List<? extends AetherHologram> parts) {
        Objects.requireNonNull(parts, "parts");
        this.parts = List.copyOf(parts);
    }

    public List<AetherHologram> parts() {
        return parts;
    }

    public void spawnAtomicFor(Player player, PacketDispatcher dispatcher) {
        if (parts.isEmpty() || player == null) {
            return;
        }
        User user = AetherHologram.resolveUser(player);
        if (user == null) {
            return;
        }
        List<PacketWrapper<?>> bundle = new ArrayList<>(parts.size() * 2);
        for (AetherHologram part : parts) {
            if (!part.isDestroyed() && part.viewerUsers.putIfAbsent(player.getUniqueId(), user) == null) {
                part.appendSpawnPackets(player, bundle);
            }
        }
        if (!bundle.isEmpty()) {
            dispatcher.writeAtomicBundle(user, bundle);
        }
    }

    public void despawnAtomicFor(Player player, PacketDispatcher dispatcher) {
        if (parts.isEmpty() || player == null) {
            return;
        }
        int[] ids = new int[parts.size()];
        int count = 0;
        User user = null;
        for (AetherHologram part : parts) {
            User registered = part.viewerUsers.remove(player.getUniqueId());
            if (registered != null) {
                user = registered;
                part.onViewerRemoved(player.getUniqueId());
                ids[count++] = part.entityId();
            }
        }
        if (count == 0) {
            return;
        }
        if (user != null) {
            int[] trimmed = count == ids.length ? ids : java.util.Arrays.copyOf(ids, count);
            dispatcher.writeOrSend(user, new WrapperPlayServerDestroyEntities(trimmed));
        }
    }
}
