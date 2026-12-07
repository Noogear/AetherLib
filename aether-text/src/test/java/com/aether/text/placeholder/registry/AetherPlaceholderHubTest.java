package com.aether.text.placeholder.registry;

import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.text.placeholder.PlaceholderEvalScope;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AetherPlaceholderHubTest {
    @Test
    void localRoutesWinAndPolicyViewsCannotSharePinnedHandlesOrFrameValues() {
        var hub = AetherPlaceholderHub.createLocal();
        AtomicInteger externalCalls = new AtomicInteger();
        hub.setFallback((player, identifier, key) -> {
            externalCalls.incrementAndGet();
            return "external";
        });
        var expansion = hub.register(this, "aether", "Aether", "1", true);
        var module = expansion.module("", "addon")
                .global("value", CachePolicy.none(), context -> "local").register();
        var template = CompiledPlaceholderTemplate.compile("%aether_value% %vault_money%");
        var localOnly = hub.view(PlaceholderPolicy.LOCAL_ONLY);

        PlaceholderEvalScope.call(() -> {
            assertEquals("local external", template.evaluatePlain(hub, null, null));
            assertEquals("local %vault_money%", template.evaluatePlain(localOnly, null, null));
            assertEquals("%aether_value% %vault_money%",
                    template.evaluatePlain(hub.view(PlaceholderPolicy.DISABLED), null, null));
            assertEquals(1, externalCalls.get());
            return null;
        });

        assertEquals(List.of("%aether_value%"), expansion.documents());
        module.close();
        assertEquals("%aether_value% %vault_money%", template.evaluatePlain(localOnly, null, null));
        assertTrue(expansion.documents().isEmpty());
        hub.unregisterOwner(this);
        assertTrue(hub.expansions().isEmpty());
    }

    @Test
    void stampedCachingHandlesTagsGroupsPlayersAndEitherEndOfARelation() {
        var hub = AetherPlaceholderHub.createLocal();
        var expansion = hub.register(this, "aether", "Aether", "1", false);
        var first = player();
        var second = player();
        var third = player();
        var calls = new AtomicInteger();
        var global = new AtomicInteger();
        var group = new ContextKey<>(context -> context.player() == third ? "b" : "a");
        expansion.module("stats", "addon")
                .global("global", CachePolicy.global(60_000), context -> String.valueOf(global.incrementAndGet()))
                .scoped("group", group, CachePolicy.group(60_000), context -> String.valueOf(calls.incrementAndGet()))
                .player("player", CachePolicy.player(60_000), context -> String.valueOf(calls.incrementAndGet()))
                .relational("relation", group, CachePolicy.relational(60_000), context -> String.valueOf(calls.incrementAndGet()))
                .register();

        assertEquals("1", expansion.resolve(first, "stats_global"));
        assertEquals("1", expansion.resolve(second, "stats_global"));
        assertEquals("1", expansion.resolve(first, "stats_group"));
        assertEquals("1", expansion.resolve(second, "stats_group"));
        assertEquals("2", expansion.resolve(third, "stats_group"));
        assertEquals(0L, expansion.stats().epochBuckets(), "Cache reads must not allocate or populate epoch buckets");
        expansion.invalidateGroup("a", " STATS ");
        assertEquals("3", expansion.resolve(first, "stats_group"));
        assertEquals("2", expansion.resolve(third, "stats_group"));
        assertEquals("4", expansion.resolve(first, "stats_player"));
        assertEquals("5", expansion.resolveRelational(first, second, "stats_relation"));
        assertEquals("6", expansion.resolveRelational(second, first, "stats_relation"));
        hub.invalidatePlayer(second.getUniqueId());
        assertEquals("7", expansion.resolveRelational(first, second, "stats_relation"));
        assertEquals("8", expansion.resolveRelational(second, first, "stats_relation"));
        assertEquals("4", expansion.resolve(first, "stats_player"));
        expansion.invalidateTag(" STATS ");
        assertEquals("2", expansion.resolve(second, "stats_global"));
        expansion.invalidatePlayer(first.getUniqueId(), " STATS ");
        assertEquals("9", expansion.resolve(first, "stats_player"));
        expansion.invalidateTag(null);
        assertEquals("3", expansion.resolve(second, "stats_global"));
    }

    @Test
    void compilesTypedPatternsAndMemoizesMissingContextForTheFrame() {
        var hub = AetherPlaceholderHub.createLocal();
        var expansion = hub.register(this, "aether", "Aether", "1", false);
        AtomicInteger contextCalls = new AtomicInteger();
        var missing = new ContextKey<>(context -> {
            contextCalls.incrementAndGet();
            return null;
        });
        expansion.module("stats", "addon")
                .pattern("minion_{index:int}_{field}", CachePolicy.none(),
                        (context, args) -> args.intAt(0) + ":" + args.stringAt(1))
                .pattern("rank_{rank:long}_name", CachePolicy.none(), (context, args) -> {
                    assertNull(context.get(missing));
                    assertNull(context.get(missing));
                    return String.valueOf(args.longAt(0));
                })
                .pattern("unknown_{probe}", CachePolicy.global(60_000), (context, args) -> null)
                .register();

        assertEquals("42:job_id", expansion.resolve(null, "STATS_MINION_42_JOB_ID"));
        assertNull(expansion.resolve(null, "stats_minion__job"));
        assertNull(expansion.resolve(null, "stats_minion_2147483648_job"));
        assertNull(expansion.resolve(null, "stats_rank_9223372036854775808_name"));
        assertNull(expansion.resolve(null, "stats_rank_1_wrong_suffix"));
        assertNull(expansion.resolve(null, "stats_unknown_key"));
        assertNull(expansion.resolve(null, "stats_unknown_key"));
        assertEquals(0, expansion.stats().hits());
        PlaceholderEvalScope.run(() -> {
            assertEquals("9223372036854775807", expansion.resolve(null, "stats_rank_9223372036854775807_name"));
            assertEquals("2", expansion.resolve(null, "stats_rank_2_name"));
            assertEquals("-9223372036854775808", expansion.resolve(null, "stats_rank_-9223372036854775808_name"));
        });
        assertEquals(1, contextCalls.get());
        assertEquals(1, expansion.unregisterOwner("addon"));
        assertNull(expansion.resolve(null, "stats_minion_42_job"));
        assertTrue(expansion.documents().isEmpty());
    }

    private static Player player() {
        UUID id = UUID.randomUUID();
        return (Player) Proxy.newProxyInstance(OfflinePlayer.class.getClassLoader(), new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "hashCode" -> id.hashCode();
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
    }
}
