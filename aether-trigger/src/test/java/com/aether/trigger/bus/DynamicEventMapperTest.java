package com.aether.trigger.bus;

import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class DynamicEventMapperTest {

    public static final class SampleCustomEvent extends Event {
        private static final HandlerList HANDLERS = new HandlerList();
        private final Player actor;
        private final Entity victim;
        private final double power;

        public SampleCustomEvent(Player actor, Entity victim, double power) {
            this.actor = actor;
            this.victim = victim;
            this.power = power;
        }

        public Player getActor() { return actor; }
        public Entity getVictim() { return victim; }
        public double getPower() { return power; }

        @Override
        public @NotNull HandlerList getHandlers() { return HANDLERS; }
    }

    @Test
    void bindsAndDispatchesViaMethodHandlesWithDemandGate() {
        var mapper = new DynamicEventMapper(null, DynamicEventMapperTest.class.getClassLoader(),
                LoggerFactory.getLogger(DynamicEventMapperTest.class));

        List<Consumer<Event>> registered = new ArrayList<>();
        DynamicEventMapper.EventRegistrar registrar = new DynamicEventMapper.EventRegistrar() {
            @Override
            public <E extends Event> void register(Class<E> eventClass, EventPriority priority, boolean ignoreCancelled, Consumer<E> handler) {
                registered.add(e -> handler.accept(eventClass.cast(e)));
            }
        };

        AtomicBoolean hasDemand = new AtomicBoolean(true);
        List<String> received = new ArrayList<>();
        var spec = new DynamicEventMapper.MappingSpec(
                "boss-hit",
                SampleCustomEvent.class.getName(),
                "getActor",
                "getVictim",
                "getPower",
                EventPriority.MONITOR,
                true
        );

        int count = mapper.bindAll(
                List.of(spec, new DynamicEventMapper.MappingSpec("missing", "com.example.NoSuchEvent", "getPlayer", null, null, null, true)),
                alias -> "boss_hit".equals(alias) ? 7 : 8,
                registrar,
                slot -> slot == 7 && hasDemand.get(),
                (alias, slot, player, target, damage, raw) ->
                        received.add(alias + ":" + slot + ":" + (player != null) + ":" + (target != null) + ":" + damage)
        );

        assertEquals(1, count);
        assertEquals(1, registered.size());

        Player fakePlayer = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(), new Class<?>[]{Player.class}, (_, _, _) -> null);
        Entity fakeTarget = (Entity) Proxy.newProxyInstance(
                Entity.class.getClassLoader(), new Class<?>[]{Entity.class}, (_, _, _) -> null);

        registered.getFirst().accept(new SampleCustomEvent(fakePlayer, fakeTarget, 12.5));
        assertEquals(List.of("boss_hit:7:true:true:12.5"), received);

        hasDemand.set(false);
        registered.getFirst().accept(new SampleCustomEvent(fakePlayer, fakeTarget, 99.0));
        assertEquals(1, received.size());
    }
}
