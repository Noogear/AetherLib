package com.aether.registry;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class TypeBuilderAndSchemaTest {

    @Test
    void typeRegistryResolvesAliasesPriorityOverridesAndRestoresOnHandleClose() {
        var registry = new TypeRegistry<String>();
        var base = registry.register("damage", "core-damage", "aether", 0, List.of("dmg", "hurt"));
        var override = registry.register("damage", "addon-damage", "my-addon", 10, List.of("dmg"));

        assertEquals("addon-damage", registry.get("damage"));
        assertEquals("addon-damage", registry.get("DMG"));
        assertEquals("core-damage", registry.get("hurt"));
        assertEquals(1, registry.size());

        override.close();
        assertEquals("core-damage", registry.get("damage"));
        assertEquals("core-damage", registry.get("dmg"));

        assertEquals(1, registry.unregisterOwner("aether"));
        assertTrue(registry.find("damage").isEmpty());
        base.close(); // idempotent
    }

    @Test
    void typeBuilderBuildsWithFallbackAndExportsSelfDescribingStudioManifest(@TempDir Path tmp) throws Exception {
        var builder = new TypeBuilder<String, String>();
        var schema = SchemaDescriptor.builder("message")
                .aliases("msg", "tell")
                .category("chat")
                .owner("aether")
                .template("tell: {text}")
                .field(SchemaDescriptor.FieldDescriptor.string("text", true))
                .build();

        var handle = builder.register(input -> "SENT:" + input, schema, "message", "msg", "tell");
        assertEquals("SENT:hello", builder.build("MSG", "hello").orElseThrow());
        assertEquals("FALLBACK:x", builder.buildOrDefault("unknown", "x", s -> "FALLBACK:" + s));
        assertEquals(1, builder.schemas().size());
        assertEquals("chat", builder.schemas().getFirst().category());

        try (var hub = new StudioManifestHub()) {
            hub.registerRegistry("aether", "actions", builder.registry());
            hub.registerSchema("aether", "dialog", () -> Map.of("version", 1, "elements", List.of("body.item")));
            hub.registerContributor("demo", b -> {
                b.addUniqueStrings("menuIds", List.of("shop_main", "quests_main"));
                b.putExtra("feature", "bettergui-open-registry");
            });

            Path exported = hub.export(tmp, "DemoPlugin", "2.0.0");
            assertTrue(Files.exists(exported));
            String json = Files.readString(exported);
            assertTrue(json.contains("\"schemaVersion\": 4"));
            assertTrue(json.contains("\"plugin\": \"DemoPlugin\""));
            assertTrue(json.contains("\"id\": \"message\""));
            assertTrue(json.contains("\"template\": \"tell: {text}\""));
            assertTrue(json.contains("\"body.item\""));
            assertTrue(json.contains("\"quests_main\""));
            assertTrue(json.contains("\"bettergui-open-registry\""));
        }

        handle.close();
        assertTrue(builder.build("msg", "hello").isEmpty());
    }
}
