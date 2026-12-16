package com.aether.trigger.builtin;

import com.aether.action.meta.ParamSpec;
import com.aether.action.meta.ParamType;
import com.aether.item.RegistryKeys;
import com.aether.trigger.bus.FactExtractor;
import com.aether.trigger.bus.MutableSignal;
import com.aether.trigger.bus.TriggerChannelRegistrar;
import com.aether.trigger.meta.TriggerType;
import org.bukkit.Statistic;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerStatisticIncrementEvent;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Set;

/**
 * Dedicated lazy zero-allocation channel for {@code vanilla:statistic}.
 */
public final class StatisticChannel {
    public static final String ID = "vanilla:statistic";

    private static final Set<String> KEYS = Set.of(
            "statistic", "material", "entity", "new_value", "value", "world", "x", "y", "z");

    private static final FactExtractor<PlayerStatisticIncrementEvent> EXTRACTOR = new FactExtractor<>() {
        @Override
        public @Nullable Object raw(PlayerStatisticIncrementEvent event, MutableSignal signal, String key) {
            Player player = event.getPlayer();
            return switch (key) {
                case "statistic" -> event.getStatistic();
                case "material" -> event.getMaterial();
                case "entity" -> event.getEntityType();
                case "new_value", "value" -> event.getNewValue();
                case "world" -> player.getWorld();
                case "x" -> player.getX();
                case "y" -> player.getY();
                case "z" -> player.getZ();
                default -> null;
            };
        }

        @Override
        public double numeric(PlayerStatisticIncrementEvent event, MutableSignal signal, String key) {
            Player player = event.getPlayer();
            return switch (key) {
                case "new_value", "value" -> event.getNewValue();
                case "x" -> player.getX();
                case "y" -> player.getY();
                case "z" -> player.getZ();
                default -> Double.NaN;
            };
        }

        @Override
        public @Nullable String string(PlayerStatisticIncrementEvent event, MutableSignal signal, String key) {
            return switch (key) {
                case "statistic" -> {
                    Statistic stat = event.getStatistic();
                    yield RegistryKeys.statisticName(stat);
                }
                case "new_value", "value" -> Integer.toString(event.getNewValue());
                case "x" -> Integer.toString((int) Math.floor(event.getPlayer().getX()));
                case "y" -> Integer.toString((int) Math.floor(event.getPlayer().getY()));
                case "z" -> Integer.toString((int) Math.floor(event.getPlayer().getZ()));
                default -> RegistryKeys.format(raw(event, signal, key));
            };
        }

        @Override
        public Set<String> keys() {
            return KEYS;
        }
    };

    private StatisticChannel() {}

    public static final TriggerType TYPE = TriggerType.builder(ID, "system")
            .owner("aether")
            .modes(TriggerType.MODE_ALL)
            .subject(
                    ParamSpec.list("statistic", true, ParamType.STATISTIC),
                    ParamSpec.list("blocks", false, ParamType.BLOCK_SPEC),
                    ParamSpec.list("items", false, ParamType.ITEM_SPEC),
                    ParamSpec.list("entities", false, ParamType.ENTITY_SPEC)
            )
            .facts(Map.of("statistic", "string", "new_value", "number", "value", "number", "material", "string", "entity", "string"))
            .build();

    public static AutoCloseable register(TriggerChannelRegistrar registrar) {
        return registrar.register(TYPE, PlayerStatisticIncrementEvent.class, (event, sink) -> {
            long delta = (long) event.getNewValue() - event.getPreviousValue();
            if (delta > 0L) {
                sink.emit(event.getPlayer(), null, (double) delta);
            }
        }, EXTRACTOR);
    }
}
