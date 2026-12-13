package com.aether.trigger.builtin;

import com.aether.trigger.bus.TriggerBus;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.Map;

public final class ExternalSignalChannel {
    public static final String ID = "external:signal";

    private ExternalSignalChannel() {}

    public static void emit(TriggerBus bus, Player player, String id, Map<String, String> variables) {
        if (bus.demand(ID) == 0) return;
        if (!id.matches("[a-zA-Z0-9_.:/-]{1,96}") || variables.size() > 32) {
            throw new IllegalArgumentException("Invalid external signal");
        }
        var facts = new HashMap<>(variables);
        facts.put("id", id);
        bus.publish(ID, player, facts, 1);
    }
}
