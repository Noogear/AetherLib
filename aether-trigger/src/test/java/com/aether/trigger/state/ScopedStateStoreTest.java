package com.aether.trigger.state;

import com.aether.action.EvalContext;
import com.aether.database.AetherDatabase;
import com.aether.database.DatabaseConfig;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.trigger.action.TriggerActionLibrary;
import com.aether.trigger.scope.ScopeType;
import com.aether.trigger.scope.ScopeProvider;
import com.aether.trigger.scope.ScopeRegistry;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ScopedStateStoreTest {
    @Test
    void deletingAnIslandDiscardsPendingAndPersistedVariables(@TempDir Path directory) throws Exception {
        var config = DatabaseConfig.sqlite("delete.db", "");
        try (var db = AetherDatabase.builder(directory, config).build()) {
            db.initialize();
            var island = new ScopedStateStore.Address(ScopeType.ISLAND, "old-island", "points");
            var server = new ScopedStateStore.Address(ScopeType.SERVER, "global", "points");
            try (var store = new ScopedStateStore(db, Clock.systemUTC())) {
                store.add(island, 4, 0);
                store.flush();
                store.add(island, 2, 0);
                store.add(server, 9, 0);
                store.deleteScope(ScopeType.ISLAND, "old-island");
                assertNull(store.get(island));
            }
            try (var store = new ScopedStateStore(db, Clock.systemUTC())) {
                assertNull(store.get(island));
                assertEquals(9, store.get(server).number());
            }
        }
    }
    @Test
    void persistsFourIndependentScopesAndExpiresOnRead(@TempDir Path directory) throws Exception {
        Clock now = Clock.fixed(Instant.ofEpochMilli(1000), ZoneOffset.UTC);
        Clock afterExpiry = Clock.offset(now, java.time.Duration.ofMillis(50));
        var playerId = UUID.randomUUID().toString();
        var addresses = List.of(
                new ScopedStateStore.Address(ScopeType.PLAYER, playerId, "score"),
                new ScopedStateStore.Address(ScopeType.ISLAND, "island", "score"),
                new ScopedStateStore.Address(ScopeType.TEAM, "team", "score"),
                new ScopedStateStore.Address(ScopeType.SERVER, "global", "score"));
        var config = DatabaseConfig.sqlite("test.db", "");
        try (var db = AetherDatabase.builder(directory, config).build()) {
            db.initialize();
            try (var state = new ScopedStateStore(db, now)) {
                state.set(addresses.get(0), ScopedStateStore.Kind.FLAG, "true", 0);
                state.set(addresses.get(1), ScopedStateStore.Kind.STRING, "island", 50);
                state.add(addresses.get(2), 5, 0);
                state.add(addresses.get(2), -3, 0);
                state.set(addresses.get(3), ScopedStateStore.Kind.STRING, "global", 0);
            }
            try (var state = new ScopedStateStore(db, afterExpiry)) {
                assertFalse(state.isScopeLoaded(ScopeType.PLAYER, playerId));
                assertEquals("true", state.get(addresses.get(0)).display());
                assertTrue(state.isScopeLoaded(ScopeType.PLAYER, playerId));
                state.evictScope(ScopeType.PLAYER, playerId);
                state.flush();
                assertFalse(state.isScopeLoaded(ScopeType.PLAYER, playerId));
                assertEquals("true", state.get(addresses.get(0)).display());
                assertNull(state.get(addresses.get(1)));
                assertEquals(2, state.get(addresses.get(2)).number());
                assertEquals("global", state.get(addresses.get(3)).display());
                var plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(),
                        new Class<?>[]{Plugin.class}, (_, method, _) -> switch (method.getName()) {
                            case "getName" -> "TestTrigger";
                            case "hashCode" -> 101;
                            case "equals" -> false;
                            default -> null;
                        });
                var uuid = UUID.fromString(playerId);
                var offline = (OfflinePlayer) Proxy.newProxyInstance(OfflinePlayer.class.getClassLoader(),
                        new Class<?>[]{OfflinePlayer.class}, (_, method, _) -> method.getName().equals("getUniqueId") ? uuid : null);
                var online = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(),
                        new Class<?>[]{Player.class}, (_, method, _) -> method.getName().equals("getUniqueId") ? uuid : null);
                var teams = new ScopeRegistry();
                try {
                    teams.register(plugin, new ScopeProvider() {
                        @Override public ScopeType scopeType() { return ScopeType.TEAM; }
                        @Override public Object resolveScopeKey(UUID id) { return id.equals(uuid) ? "team" : null; }
                        @Override public Collection<UUID> onlineMembers(Object scopeKey) { return List.of(uuid); }
                    });
                    var hub = com.aether.text.placeholder.registry.AetherPlaceholderHub.createLocal();
                    var aether = hub.register(this, "aether", "Test", "1", true);
                    try (var binding = state.bindPlaceholders(aether, teams)) {
                        assertEquals("global", aether.resolve(null, "state_score"));
                        assertEquals("2.0", aether.resolve(offline, "state_TEAM:Score"));
                        assertEquals("", aether.resolve(offline, "state_island:score"));
                    }
                    var library = new TriggerActionLibrary(plugin, null, teams, () -> state, new com.aether.trigger.variable.VariableRegistry());
                    var enriched = library.enrich(EvalContext.of(plugin, online, Map.of()));
                    assertFalse(library.registry().compileCondition("flag:island:missing").test(enriched));
                    assertFalse(library.registry().compileCondition("var:island:missing").test(enriched));
                    assertTrue(library.registry().compileCondition("{var:team:score} >= 2").test(enriched));
                } finally {
                    AetherServiceHub.closePluginScope(plugin);
                }
                state.clear(addresses.get(3));
            }
            try (var state = new ScopedStateStore(db, now)) {
                assertNull(state.get(addresses.get(1)));
                assertNull(state.get(addresses.get(3)));
            }
        }
    }

    @Test
    void preservesUuidScopeKeysParsesCanonicalStringsAndClearsScopeInMemoryThenStorage(@TempDir Path directory) throws Exception {
        UUID playerUuid = UUID.randomUUID();
        UUID islandUuid = UUID.randomUUID();
        var playerAddr = new ScopedStateStore.Address(ScopeType.PLAYER, playerUuid, "kills");
        var islandAddr = new ScopedStateStore.Address(ScopeType.ISLAND, islandUuid, "points");
        assertSame(playerUuid, playerAddr.scopeKey());
        assertSame(islandUuid, islandAddr.scopeKey());
        assertEquals(islandUuid, ScopedStateStore.parseScopeKey(ScopeType.ISLAND, islandUuid.toString()));
        assertEquals("guild-alpha", ScopedStateStore.parseScopeKey(ScopeType.TEAM, "guild-alpha"));
        assertEquals("global", ScopedStateStore.parseScopeKey(ScopeType.SERVER, "global"));
        assertThrows(IllegalArgumentException.class, () -> ScopedStateStore.parseScopeKey(ScopeType.SERVER, "other"));

        var config = DatabaseConfig.sqlite("uuid_scope.db", "");
        try (var db = AetherDatabase.builder(directory, config).build()) {
            db.initialize();
            try (var store = new ScopedStateStore(db, Clock.systemUTC())) {
                store.set(playerAddr, ScopedStateStore.Kind.FLAG, "true", 0);
                store.set(islandAddr, ScopedStateStore.Kind.NUMBER, "42", 0);
                assertEquals(Boolean.TRUE, store.getFlag(playerAddr));
                assertEquals(42.0, store.getNumber(islandAddr));
                store.flush();
            }
            try (var store = new ScopedStateStore(db, Clock.systemUTC())) {
                assertEquals(42.0, store.getNumber(islandAddr));
                long delSeq = store.clearScopeInMemory(ScopeType.ISLAND, islandUuid);
                assertNull(store.get(islandAddr));
                // Newer write after async-scheduled delete survives storage purge.
                var freshAddr = new ScopedStateStore.Address(ScopeType.ISLAND, islandUuid, "after_reset");
                store.set(freshAddr, ScopedStateStore.Kind.NUMBER, "7", 0);
                store.deleteScopeFromStorage(ScopeType.ISLAND, islandUuid, delSeq);
                store.flush();
            }
            try (var store = new ScopedStateStore(db, Clock.systemUTC())) {
                assertNull(store.get(islandAddr));
                assertEquals(7.0, store.getNumber(new ScopedStateStore.Address(ScopeType.ISLAND, islandUuid, "after_reset")));
            }
        }

        // ScopeRegistry broadcasts both RESET and DELETED with raw Object scopeKey.
        var registry = new ScopeRegistry();
        var events = new java.util.ArrayList<ScopeRegistry.ScopeEvent>();
        try (var ignored = registry.listen(null, events::add)) {
            registry.notifyScopeReset(ScopeType.ISLAND, islandUuid);
            registry.notifyScopeDeleted(ScopeType.ISLAND, islandUuid);
        }
        assertEquals(2, events.size());
        assertEquals(ScopeRegistry.Change.RESET, events.get(0).change());
        assertSame(islandUuid, events.get(0).scopeKey());
        assertEquals(ScopeRegistry.Change.DELETED, events.get(1).change());
        assertSame(islandUuid, events.get(1).scopeKey());
    }
}
