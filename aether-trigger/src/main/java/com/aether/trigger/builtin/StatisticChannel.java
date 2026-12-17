package com.aether.trigger.builtin;

import com.aether.action.meta.ParamSpec;
import com.aether.action.meta.ParamType;
import com.aether.item.RegistryKeys;
import com.aether.trigger.bus.FactExtractor;
import com.aether.trigger.bus.TriggerChannelRegistrar;
import com.aether.trigger.meta.TriggerType;
import org.bukkit.event.player.PlayerStatisticIncrementEvent;

import java.util.Map;
import java.util.Set;

/**
 * Dedicated lazy zero-allocation channel for {@code vanilla:statistic}.
 */
public final class StatisticChannel {
    public static final String ID = "vanilla:statistic";

    private static final Set<String> KEYS = Set.of(
            "statistic", "material", "entity", "new_value", "value", "world", "x", "y", "z");

    private static final FactExtractor<PlayerStatisticIncrementEvent> EXTRACTOR =
            VanillaTriggerExtractors.MapFactExtractor.<PlayerStatisticIncrementEvent>builder(KEYS)
                    .actorLoc(PlayerStatisticIncrementEvent::getPlayer)
                    .raw("statistic", (e, _) -> e.getStatistic())
                    .str("statistic", (e, _) -> RegistryKeys.statisticName(e.getStatistic()))
                    .raw("material", (e, _) -> e.getMaterial())
                    .raw("entity", (e, _) -> e.getEntityType())
                    .intFact("new_value", (e, _) -> e.getNewValue())
                    .intFact("value", (e, _) -> e.getNewValue())
                    .build();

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
