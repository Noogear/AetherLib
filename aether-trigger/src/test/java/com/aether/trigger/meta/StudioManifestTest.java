package com.aether.trigger.meta;

import com.aether.action.ActionKeys;
import com.aether.action.ActionRegistry;
import com.aether.action.ActionResult;
import com.aether.action.ActionType;
import com.aether.action.ConditionType;
import com.aether.action.meta.ActionRole;
import com.aether.action.meta.ParamSpec;
import com.aether.trigger.bus.FactExtractor;
import com.aether.trigger.bus.MutableSignal;
import com.aether.trigger.bus.TriggerBus;
import com.aether.trigger.filter.AntiAbuseGuard;
import org.bukkit.event.Event;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class StudioManifestTest {

    @Test
    void triggerBusAutoDerivesSubjectOnlyAndPreservesExplicitTriggerTypes() {
        try (var bus = new TriggerBus(null, null)) {
            var registrar = bus.registrar(null);
            registrar.declare("custom:boss_kill");
            registrar.register("custom:special_mine", Event.class, (e, sink) -> {}, new FactExtractor<>() {
                @Override public @Nullable Object raw(Event event, MutableSignal signal, String key) { return null; }
                @Override public Set<String> keys() { return Set.of("block", "world", "depth"); }
            });
            registrar.register(TriggerType.builder("custom:documented", "combat")
                    .owner("myplugin")
                    .modes(TriggerType.MODE_INCREMENTAL)
                    .extra(ParamSpec.string("boss", true))
                    .facts(Map.of("boss", "string"))
                    .antiAbuse(AntiAbuseGuard.SPAWNER_MOB.defaultOn())
                    .build());

            Map<String, TriggerType> all = bus.triggerTypes();
            assertTrue(all.containsKey("custom:boss_kill"));
            TriggerType derived = all.get("custom:special_mine");
            assertNotNull(derived);
            assertTrue(derived.subjectParams().stream().anyMatch(p -> p.key().equals("blocks")));
            assertFalse(derived.subjectParams().stream().anyMatch(p -> p.key().equals("world")));
            assertTrue(derived.exposedFacts().containsKey("depth"));

            TriggerType doc = all.get("custom:documented");
            assertEquals("myplugin", doc.ownerPlugin());
            assertEquals(1, doc.extraParams().size());
            assertTrue(doc.supportsGuard(AntiAbuseGuard.SPAWNER_MOB));
            assertTrue(doc.defaultEnabled(AntiAbuseGuard.SPAWNER_MOB));
        }
    }

    @Test
    void actionRegistryExposesTypesAndWritesV3Manifest(@TempDir Path dir) throws Exception {
        var registry = ActionRegistry.createDefault();
        registry.register(ActionType.custom(ActionKeys.of("testplugin", "custom_action"), _ -> _ -> ActionResult.CONTINUE));
        registry.register(ActionType.reward(ActionKeys.of("testplugin", "custom_gem"), _ -> _ -> ActionResult.CONTINUE,
                ParamSpec.integer("amount", true, 1, 1.0, 99.0)));
        registry.register(ConditionType.flag(ActionKeys.of("testplugin", "custom_cond"), "test", _ -> true));

        var actions = registry.actions();
        assertTrue(actions.containsKey("tell"));
        assertTrue(actions.containsKey("console"));
        assertTrue(actions.containsKey("custom_action"));
        assertEquals(ActionRole.CUSTOM, actions.get("custom_action").role());
        assertEquals("testplugin", actions.get("custom_gem").ownerPlugin());
        assertEquals("custom_gem: {amount}", actions.get("custom_gem").template());

        var conditions = registry.conditions();
        assertTrue(conditions.containsKey("perm"));
        assertTrue(conditions.containsKey("custom_cond"));

        var triggerMap = Map.of("vanilla:block_break", TriggerType.builder("vanilla:block_break", "mining")
                .owner("aether")
                .antiAbuse(AntiAbuseGuard.PLACED_BLOCK.defaultOn(), AntiAbuseGuard.SILK_TOUCH.defaultOff())
                .build());

        var manifest = StudioManifestJson.buildManifest(
                "AetherQuests", "1.0.0", triggerMap, actions, conditions,
                Map.of("sky", Map.of("island_level", "number")),
                List.of(Map.of("id", "boss_key", "material", "TRIPWIRE_HOOK")),
                List.of("saved"), List.of("coins"), List.of("world"), Map.of());
        Path file = StudioManifestJson.writeManifest(dir, manifest);
        assertTrue(Files.exists(file));
        String json = Files.readString(file);
        assertTrue(json.contains("\"schemaVersion\": 3"));
        assertTrue(json.contains("\"testplugin:custom_gem\""));
        assertTrue(json.contains("\"antiAbuseGuards\""));
        assertTrue(json.contains("\"PLACED_BLOCK\""));
        assertTrue(json.contains("\"boss_key\""));
        assertFalse(json.contains("\"aliases\""));
    }
}
