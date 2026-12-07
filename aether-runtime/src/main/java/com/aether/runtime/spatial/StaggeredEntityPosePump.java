package com.aether.runtime.spatial;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.function.Consumer;

final class StaggeredEntityPosePump {
    private StaggeredEntityPosePump() {}

    static ScheduledTask start(Plugin host, Player player, long period, Consumer<Location> consumer, Runnable retired) {
        Location scratch = new Location(null, 0, 0, 0);
        long delay = 1L + Math.floorMod(player.getUniqueId().hashCode(), period);
        return player.getScheduler().runAtFixedRate(host, task -> consumer.accept(player.getLocation(scratch)),
                retired, delay, period);
    }
}
