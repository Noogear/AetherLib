package com.aether.advancement;

import com.aether.advancement.model.ResetOptions;
import com.aether.advancement.storage.AdvancementStorage.Claim;
import com.aether.advancement.storage.AdvancementStorage.Owner;
import com.aether.advancement.storage.AdvancementStorage.Profile;
import com.aether.advancement.storage.AdvancementStorage.Progress;
import com.aether.advancement.storage.SqlAdvancementStorage;
import com.aether.database.AetherDatabase;
import com.aether.database.DatabaseConfig;
import com.aether.trigger.scope.ScopeType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AdvancementStorageAndClaimTest {
    @Test
    void persistsFiveTablesContributionsTeamLeaderboardAndFirstClearCas(@TempDir Path root) throws Exception {
        try (var database = AetherDatabase.builder(root, DatabaseConfig.sqlite("a.db", "")).build()) {
            database.initialize();
            var player = UUID.randomUUID();
            var other = UUID.randomUUID();
            var islandUuid = UUID.randomUUID();
            var owner = new Owner(ScopeType.ISLAND, islandUuid);
            var claim = new Claim("PLAYER", player, "sky:first");
            var milestone = new Claim("MILESTONE", player, "milestone:10");
            try (var storage = new SqlAdvancementStorage(database)) {
                storage.update(owner, "sky:first", _ -> new Progress(List.of(1d), 1000, player, 1));
                storage.addContribution(owner, "sky:first", player, 7.5);
                storage.addContribution(owner, "sky:first", player, 2.5);
                assertEquals(10.0, storage.contribution(owner, "sky:first", player));
                assertEquals(Map.of(player, 10.0), storage.contributions(owner, "sky:first"));

                storage.profile(new Profile(player, "First", 10, 1, "adv:sky:first", Set.of("sky:tab"), true));
                storage.profile(new Profile(other, "Second", 5, 1, null, Set.of(), false));

                // Concurrent CAS first clear: exactly 1 winner
                var fcWinners = new AtomicInteger();
                var fcStart = new CountDownLatch(1);
                try (var workers = Executors.newFixedThreadPool(2)) {
                    var f1 = workers.submit(() -> {
                        fcStart.await();
                        if (storage.recordFirstClear("sky:first", owner, "First", 1000)) fcWinners.incrementAndGet();
                        return null;
                    });
                    var f2 = workers.submit(() -> {
                        fcStart.await();
                        if (storage.recordFirstClear("sky:first", owner, "Second", 1001)) fcWinners.incrementAndGet();
                        return null;
                    });
                    fcStart.countDown();
                    f1.get();
                    f2.get();
                }
                assertEquals(1, fcWinners.get());
                assertTrue(storage.firstClear("sky:first").isPresent());
                assertEquals(islandUuid, storage.firstClear("sky:first").orElseThrow().ownerKey());
                assertFalse(storage.recordFirstClear("sky:first", owner, "Third", 1002));

                storage.flush();
                assertEquals(List.of("First", "Second"), storage.leaderboard(10).top().stream().map(Profile::name).toList());
                assertEquals(2, storage.leaderboard(1).ranks().get(other));

                var teamBoard = storage.teamLeaderboard(ScopeType.ISLAND, Map.of("sky:first", 25), _ -> "AlphaIsland", 10);
                assertEquals(1, teamBoard.top().size());
                assertEquals("AlphaIsland", teamBoard.top().getFirst().displayName());
                assertEquals(25, teamBoard.top().getFirst().points());
                assertEquals(1, teamBoard.ranks().get(islandUuid));

                assertTrue(storage.reserve(milestone, player, owner.scopeKey(), "direct", 1000));
                assertFalse(storage.reserve(milestone, player, owner.scopeKey(), "direct", 1001));
                var executed = new AtomicInteger();
                var start = new CountDownLatch(1);
                try (var workers = Executors.newFixedThreadPool(2)) {
                    Callable<Void> task = () -> {
                        start.await();
                        if (storage.reserve(claim, player, owner.scopeKey(), "direct", 1000)) executed.incrementAndGet();
                        return null;
                    };
                    var first = workers.submit(task);
                    var second = workers.submit(task);
                    start.countDown();
                    first.get();
                    second.get();
                }
                assertEquals(1, executed.get());

                // Verify ach_* table names
                assertTrue(database.read(session ->
                        session.sql("SELECT winner_display_name FROM {{ach_first_clears}} WHERE node_id='sky:first'")
                                .first(row -> row.getString(1))).isPresent());
                assertEquals(10.0, database.read(session ->
                        session.sql("SELECT contributed_value FROM {{ach_contributions}} WHERE node_id='sky:first'")
                                .first(row -> row.getDouble(1)).orElseThrow()));

                // Clear first clear & verify non-blocking cache cleared
                assertTrue(storage.clearFirstClear("sky:first"));
                assertTrue(storage.firstClear("sky:first").isEmpty());
                assertTrue(storage.recordFirstClear("sky:first", owner, "Reclaimed", 2000));
                assertEquals("Reclaimed", storage.firstClear("sky:first").orElseThrow().displayName());

                // Reset team retains personal claim
                storage.reset(owner, ResetOptions.all());
            }
            try (var storage = new SqlAdvancementStorage(database)) {
                assertNull(storage.progress(owner, "sky:first"));
                assertEquals(0.0, storage.contribution(owner, "sky:first", player));
                assertTrue(storage.claimed(claim));
                assertTrue(storage.claimed(milestone));
                assertEquals("adv:sky:first", storage.profile(player).pinnedRef());
                assertTrue(storage.profile(player).muted());
                assertEquals(Set.of("sky:tab"), storage.profile(player).discovered());
                assertEquals("Reclaimed", storage.firstClear("sky:first").orElseThrow().displayName());
            }
        }
    }
}
