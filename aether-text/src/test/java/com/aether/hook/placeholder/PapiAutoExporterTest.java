package com.aether.hook.placeholder;

import com.aether.text.placeholder.registry.AetherPlaceholderHub;
import com.aether.text.placeholder.registry.CachePolicy;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PapiAutoExporterTest {
    @Test
    void adapterReadsCompiledRoutesAndLiveDocuments() {
        var hub = AetherPlaceholderHub.createLocal();
        var expansion = hub.register(this, "aether", "Aether", "1", true);
        var module = expansion.module("stats", "addon")
                .global("global", CachePolicy.none(), context -> "42")
                .pattern("rank_{rank:int}_name", CachePolicy.none(), (context, args) -> String.valueOf(args.intAt(0)))
                .register();
        var adapter = new PapiAutoExporter.Adapter(expansion);

        assertEquals("aether", adapter.getIdentifier());
        assertEquals("42", adapter.onRequest(null, "stats_global"));
        assertEquals("3", adapter.onRequest(null, "stats_rank_3_name"));
        assertEquals(List.of("%aether_stats_global%", "%aether_stats_rank_<rank>_name%"), adapter.getPlaceholders());

        module.close();
        assertNull(adapter.onRequest(null, "stats_global"));
        assertTrue(adapter.getPlaceholders().isEmpty());
    }
}
