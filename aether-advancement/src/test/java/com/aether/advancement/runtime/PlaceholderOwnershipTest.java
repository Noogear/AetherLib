package com.aether.advancement.runtime;

import com.aether.advancement.runtime.OwnerIndexSnapshot.Node;
import com.aether.advancement.runtime.OwnerIndexSnapshot.Stats;
import com.aether.advancement.storage.AdvancementStorage.TeamEntry;
import com.aether.text.placeholder.registry.AetherPlaceholderHub;
import com.aether.trigger.scope.ScopeType;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PlaceholderOwnershipTest {
    @Test
    void globalAndPluginExpandersRespectOwnershipPreformatMetricsAndSupportTabsTagsPinnedTeamBoards() {
        var hub = AetherPlaceholderHub.createLocal();
        var customHost = hub.register(this, "myquests", "Test", "1", true);
        var weave = hub.register(this, "aetherweave", "Test", "1", true);
        var sky = hub.register(this, "aethersky", "Test", "1", true);
        var island = new Node("Island", "aethersky", 5, 5, true, false, "Hero", 1700000000000L);
        var rune = new Node("Rune", "aetherweave", 1, 2, false, false);
        var scope = new OwnerIndexSnapshot(new Stats(1, 2, 10, 1, 1),
                Map.of("aethersky", new Stats(1, 1, 10, 1, 1), "aetherweave", new Stats(0, 1, 0, 0, 0)),
                Map.of("aetherweave:loom", new Stats(0, 1, 0, 0, 0), "aethersky:journey", new Stats(1, 1, 10, 1, 1)),
                Map.of("island", new Stats(1, 1, 10, 1, 1)),
                Map.of("aetherweave:rune", rune, "aethersky:island", island), rune);
        UUID id = UUID.randomUUID();
        UUID islandId = UUID.randomUUID();
        var player = (OfflinePlayer) Proxy.newProxyInstance(OfflinePlayer.class.getClassLoader(),
                new Class<?>[]{OfflinePlayer.class}, (_, method, _) -> method.getName().equals("getUniqueId") ? id : null);
        var islandLeaders = List.of(new TeamEntry(ScopeType.ISLAND, islandId, "SkyPeak", 120, 4));
        try (var globalModule = OwnerIndexSnapshot.bind(_ -> scope, List::of, _ -> 8,
                     s -> s == ScopeType.ISLAND ? islandLeaders : List.of(),
                     (s, _) -> s == ScopeType.ISLAND ? 3 : 0,
                     "MyQuests", customHost, "adv_", true);
             var weaveModule = OwnerIndexSnapshot.bind(_ -> scope, List::of, _ -> 8,
                     _ -> List.of(), (_, _) -> 0,
                     "AetherWeave", weave, "adv_", false);
             var skyModule = OwnerIndexSnapshot.bind(_ -> scope, List::of, _ -> 8,
                     _ -> List.of(), (_, _) -> 0,
                     "AetherSky", sky, "adv_", false)) {
            // Host expansion works for ANY identifier when includeGlobal=true (not hardcoded "aetherquests")
            assertEquals("1", customHost.resolve(player, "adv_completed"));
            assertEquals("aethersky", customHost.resolve(player, "adv_node_aethersky:island_owner"));
            assertEquals("Hero", customHost.resolve(player, "adv_node_aethersky:island_first_clear_name"));
            assertEquals("1700000000000", customHost.resolve(player, "adv_node_aethersky:island_first_clear_at"));
            assertEquals("100", customHost.resolve(player, "adv_tab_aethersky:journey_pct"));
            assertEquals("1", customHost.resolve(player, "adv_tab_aethersky:journey_unclaimed"));
            assertEquals("1", customHost.resolve(player, "adv_tag_island_team_completed"));
            assertEquals("1", customHost.resolve(player, "adv_plugin_aethersky_team_completed"));
            assertEquals("8", customHost.resolve(player, "adv_rank"));
            assertEquals("3", customHost.resolve(player, "adv_team_rank_island"));
            assertEquals("SkyPeak", customHost.resolve(player, "adv_team_top_island_1_name"));
            assertEquals("120", customHost.resolve(player, "adv_team_top_island_1_points"));
            assertEquals("4", customHost.resolve(player, "adv_team_top_island_1_completed"));
            assertEquals("aetherweave", customHost.resolve(player, "adv_pinned_owner"));

            // Non-global plugin modules support tab, tag, pinned, and shorthand alias lookup with zero cross-owner leak
            assertEquals("1", sky.resolve(player, "adv_team_completed"));
            assertEquals("100", sky.resolve(player, "adv_tab_journey_pct"));
            assertEquals("100", sky.resolve(player, "adv_tab_aethersky:journey_pct"));
            assertEquals("0", sky.resolve(player, "adv_tab_aetherweave:loom_total"));
            assertEquals("1", sky.resolve(player, "adv_tag_island_completed"));
            assertEquals("", sky.resolve(player, "adv_pinned_owner"));
            assertEquals("50", weave.resolve(player, "adv_node_rune_pct"));
            assertEquals("50", weave.resolve(player, "adv_node_aetherweave:rune_pct"));
            assertEquals("1", weave.resolve(player, "adv_node_rune_remaining"));
            assertEquals("█████░░░░░", weave.resolve(player, "adv_node_rune_bar"));
            assertEquals("Rune", weave.resolve(player, "adv_pinned_title"));
            assertEquals("aetherweave", weave.resolve(player, "adv_pinned_owner"));
            assertNull(weave.resolve(player, "adv_node_aethersky:island_done"));
            assertNull(sky.resolve(player, "adv_node_aetherweave:rune_pct"));
            assertNull(sky.resolve(player, "adv_plugin_aetherweave_pct"));

            // Verify preformatted strings return identical cached references (zero allocation on read)
            assertSame(rune.pctStr(), weave.resolve(player, "adv_node_rune_pct"));
            assertSame(island.firstClearName(), customHost.resolve(player, "adv_node_aethersky:island_first_clear_name"));
        }
    }
}
