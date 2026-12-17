package com.aether.trigger.builtin;

import com.aether.action.meta.ParamSpec;
import com.aether.action.meta.ParamType;
import com.aether.item.RegistryKeys;
import com.aether.trigger.bus.FactExtractor;
import com.aether.trigger.bus.TriggerChannelRegistrar;
import com.aether.trigger.scope.ScopeType;
import com.aether.trigger.state.ScopedStateStore;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerExpChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerLevelChangeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.Nullable;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import static com.aether.trigger.builtin.VanillaTriggerChannels.*;
import static com.aether.trigger.builtin.VanillaTriggerExtractors.*;

/** Player progression, chat/command, session, advancement, and statistic vanilla trigger channels. */
final class PlayerSystemChannels {

    private static final String LOGIN_DAY_KEY = "internal:last_login_day";
    private static final String LOGIN_STREAK_KEY = "internal:login_streak";

    private static final Set<String> LEVEL_KEYS = Set.of("level", "old_level", "world", "x", "y", "z");
    private static final Set<String> COMMAND_KEYS = Set.of("command", "main_command", "world", "x", "y", "z");
    private static final Set<String> CHAT_KEYS = Set.of("message", "world", "x", "y", "z");
    private static final Set<String> JOIN_KEYS = Set.of("streak", "new_day", "world", "x", "y", "z");
    private static final Set<String> ADV_KEYS = Set.of("advancement", "id", "world", "x", "y", "z");

    private static final FactExtractor<PlayerLevelChangeEvent> LEVEL_EXTRACTOR =
            MapFactExtractor.<PlayerLevelChangeEvent>builder(LEVEL_KEYS)
                    .actorLoc(PlayerLevelChangeEvent::getPlayer)
                    .intFact("level", (e, _) -> e.getNewLevel())
                    .intFact("old_level", (e, _) -> e.getOldLevel())
                    .build();

    private static final FactExtractor<PlayerCommandPreprocessEvent> COMMAND_EXTRACTOR =
            MapFactExtractor.<PlayerCommandPreprocessEvent>builder(COMMAND_KEYS)
                    .actorLoc(PlayerCommandPreprocessEvent::getPlayer)
                    .raw("command", (e, _) -> stripSlash(e.getMessage()))
                    .str("command", (e, _) -> stripSlash(e.getMessage()))
                    .raw("main_command", (e, _) -> mainCommand(e.getMessage()))
                    .str("main_command", (e, _) -> mainCommand(e.getMessage()))
                    .build();

    private static final FactExtractor<AsyncChatEvent> CHAT_EXTRACTOR =
            MapFactExtractor.<AsyncChatEvent>builder(CHAT_KEYS)
                    .actorLoc(AsyncChatEvent::getPlayer)
                    .raw("message", (e, _) -> PlainTextComponentSerializer.plainText().serialize(e.message()))
                    .str("message", (e, _) -> PlainTextComponentSerializer.plainText().serialize(e.message()))
                    .build();

    private static final FactExtractor<PlayerJoinEvent> JOIN_EXTRACTOR =
            MapFactExtractor.<PlayerJoinEvent>builder(JOIN_KEYS)
                    .actorLoc(PlayerJoinEvent::getPlayer)
                    .intFact("streak", (_, s) -> s.slotIndex() >= 0 ? (s.slotIndex() >>> 1) : 1)
                    .bool("new_day", (_, s) -> (s.slotIndex() & 1) != 0)
                    .build();

    private static final FactExtractor<PlayerAdvancementDoneEvent> ADV_EXTRACTOR =
            MapFactExtractor.<PlayerAdvancementDoneEvent>builder(ADV_KEYS)
                    .actorLoc(PlayerAdvancementDoneEvent::getPlayer)
                    .raw("advancement", (e, _) -> RegistryKeys.keyed(e.getAdvancement()))
                    .str("advancement", (e, _) -> RegistryKeys.keyed(e.getAdvancement()))
                    .raw("id", (e, _) -> RegistryKeys.keyed(e.getAdvancement()))
                    .str("id", (e, _) -> RegistryKeys.keyed(e.getAdvancement()))
                    .build();

    private PlayerSystemChannels() {}

    static void register(TriggerChannelRegistrar registrar, @Nullable Supplier<ScopedStateStore> stateSupplier) {
        ParamSpec ids = ParamSpec.list("id", false, ParamType.STRING);

        registrar.register(vt(EXP_GAIN, "system", List.of()), PlayerExpChangeEvent.class, (event, sink) -> {
            if (event.getAmount() > 0) sink.emit(event.getPlayer(), null, event.getAmount());
        }, ACTOR_LOCATION);
        registrar.register(vt(LEVEL_UP, "system", List.of()), PlayerLevelChangeEvent.class, (event, sink) -> {
            int delta = event.getNewLevel() - event.getOldLevel();
            if (delta > 0) sink.emit(event.getPlayer(), null, delta);
        }, LEVEL_EXTRACTOR);
        registrar.register(vt(COMMAND, "social", List.of(ids)), PlayerCommandPreprocessEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), COMMAND_EXTRACTOR);
        registrar.register(vt(CHAT, "social", List.of()), AsyncChatEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), CHAT_EXTRACTOR);
        registrar.register(vt(PLAYER_JOIN, "system", List.of()), PlayerJoinEvent.class, (event, sink) -> {
            int packed = updateLoginStreak(event.getPlayer().getUniqueId(), stateSupplier == null ? null : stateSupplier.get());
            sink.emit(event.getPlayer(), null, 1.0, packed);
        }, JOIN_EXTRACTOR);
        registrar.register(vt(PLAYER_QUIT, "system", List.of()), PlayerQuitEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), ACTOR_LOCATION);
        registrar.register(vt(ADVANCEMENT_DONE, "system", List.of(ids)), PlayerAdvancementDoneEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), ADV_EXTRACTOR);
        StatisticChannel.register(registrar);
    }

    private static int updateLoginStreak(UUID playerId, @Nullable ScopedStateStore store) {
        if (store == null) return 1 << 1;
        try {
            long today = LocalDate.now(ZoneOffset.UTC).toEpochDay();
            var dayAddr = new ScopedStateStore.Address(ScopeType.PLAYER, playerId, LOGIN_DAY_KEY);
            var streakAddr = new ScopedStateStore.Address(ScopeType.PLAYER, playerId, LOGIN_STREAK_KEY);
            double prevDayRaw = store.getNumber(dayAddr);
            double prevStreakRaw = store.getNumber(streakAddr);
            int streak = Double.isNaN(prevStreakRaw) ? 0 : Math.max(0, (int) prevStreakRaw);
            boolean newDay;
            if (Double.isNaN(prevDayRaw)) {
                streak = 1;
                newDay = true;
            } else {
                long prevDay = (long) prevDayRaw;
                if (prevDay == today) { streak = Math.max(1, streak); newDay = false; }
                else if (prevDay == today - 1L) { streak = streak + 1; newDay = true; }
                else { streak = 1; newDay = true; }
            }
            if (newDay) {
                store.set(dayAddr, ScopedStateStore.Kind.NUMBER, Long.toString(today), 0L);
                store.set(streakAddr, ScopedStateStore.Kind.NUMBER, Integer.toString(streak), 0L);
            }
            return (Math.min(streak, 0x3FFFFFFF) << 1) | (newDay ? 1 : 0);
        } catch (RuntimeException ignored) {
            return 1 << 1;
        }
    }
}
