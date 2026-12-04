package com.aether.item;

import com.aether.config.core.ConfigManager;
import com.aether.config.yaml.YamlFormat;
import net.kyori.adventure.sound.Sound;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AetherItemTest {

    public record ItemHolder(GuiItemSpec item, GuiItemSpec shortItem) {
    }

    @Test
    void parseSoundPreservesNamespacedUnderscoresAndSupportsSemicolons() {
        Sound modern = GuiItems.parseSound("minecraft:entity.armor_stand.place:0.9:1.1");
        assertNotNull(modern);
        assertEquals("minecraft:entity.armor_stand.place", modern.name().asString());
        assertEquals(0.9f, modern.volume(), 0.001f);
        assertEquals(1.1f, modern.pitch(), 0.001f);

        Sound semi = GuiItems.parseSound("minecraft:entity.armor_stand.place;0.7;1.3");
        assertNotNull(semi);
        assertEquals("minecraft:entity.armor_stand.place", semi.name().asString());
        assertEquals(0.7f, semi.volume(), 0.001f);
        assertEquals(1.3f, semi.pitch(), 0.001f);

        Sound unnamespaced = GuiItems.parseSound("ui.button.click:0.5:1.2");
        assertNotNull(unnamespaced);
        assertEquals("minecraft:ui.button.click", unnamespaced.name().asString());
    }

    @Test
    void itemCodecRoundTripsFullGuiItemSpec(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("items.yml");
        Files.writeString(file, """
                item:
                  material: DIAMOND_CHESTPLATE
                  amount: 2
                  name: '<aqua>Guard'
                  lore:
                    - '<gray>Line 1'
                  glow: true
                  hide-tooltip: true
                  item-model: aether:guard_armor
                  custom-model-data: 42
                  skin: mirror
                  color: '#FFAA00'
                  item-flags:
                    - HIDE_ATTRIBUTES
                  click-sound: 'minecraft:ui.button.click;0.6;1.2'
                  enchantments:
                    protection: 4
                  trim:
                    material: gold
                    pattern: coast
                short-item: 'head:base64:abc'
                """, StandardCharsets.UTF_8);

        ConfigManager manager = ConfigManager.builder()
                .format(YamlFormat.create())
                .codecs(r -> r.register(GuiItemSpec.class, ItemCodecs.GUI_ITEM_SPEC))
                .build();

        var handle = manager.load(ItemHolder.class, file);
        ItemHolder loaded = handle.get();
        GuiItemSpec spec = loaded.item();
        assertEquals("DIAMOND_CHESTPLATE", spec.material());
        assertEquals(2, spec.amount());
        assertTrue(spec.glow());
        assertTrue(spec.hideTooltip());
        assertEquals("aether:guard_armor", spec.itemModel());
        assertEquals(42, spec.customModelData());
        assertEquals("mirror", spec.head());
        assertEquals("#FFAA00", spec.color());
        assertEquals(List.of("HIDE_ATTRIBUTES"), spec.itemFlags());
        assertEquals("minecraft:ui.button.click;0.6;1.2", spec.clickSound());
        assertEquals(Map.of("protection", 4), spec.enchantments());
        assertEquals("gold", spec.trimMaterial());
        assertEquals("coast", spec.trimPattern());

        assertEquals("PLAYER_HEAD", loaded.shortItem().material());
        assertEquals("base64:abc", loaded.shortItem().head());

        handle.save(loaded);
        String yaml = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(yaml.contains("item-model: aether:guard_armor"));
        assertTrue(yaml.contains("hide-tooltip: true"));
        assertTrue(yaml.contains("click-sound:"));
    }

    @Test
    void isDisplayStaticDetectsDynamicMaterialHeadNameAndLore() {
        assertTrue(GuiItems.isDisplayStatic(GuiItemSpec.simple("DIAMOND")));
        assertFalse(GuiItems.isDisplayStatic(GuiItemSpec.simple("{status_material}")));
        assertFalse(GuiItems.isDisplayStatic(new GuiItemSpec(
                "PLAYER_HEAD", 1, "<aqua>Head", List.of(), false, false, null, null,
                "{player_head}", null, List.of(), null, Map.of(), null, null,
                null, null, null, false, null, null, null,
                List.of(), List.of(), List.of(), List.of(), List.of()
        )));
        assertFalse(GuiItems.isDisplayStatic(GuiItemSpec.named("STONE", "<aqua>{name}", List.of(), false)));
    }

    @Test
    void compiledItemTemplateMarksDynamicMaterialNonStatic() {
        CompiledItemTemplate tpl = CompiledItemTemplate.compile(
                new GuiItemSpec("{mat}", 1, "<green>OK", List.of("<gray>Static"), false, false,
                        null, null, null, null, List.of(), null, Map.of("sharpness", 5), "gold", "coast",
                        null, null, null, false, null, null, null,
                        List.of(), List.of(), List.of(), List.of(), List.of()),
                Material.STONE
        );
        assertFalse(tpl.isFullyStatic());
        assertEquals(Material.STONE, tpl.material());
    }

    @Test
    void decodesBannerPatternsAndModernItemSpecFields(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("modern.yml");
        Files.writeString(file, """
                item:
                  material: WHITE_BANNER
                  amount: 90
                  max-stack-size: 99
                  glint-override: false
                  tooltip-style: aether:fancy
                  rarity: EPIC
                  unbreakable: true
                  banner-patterns:
                    - 'RED:CREEPER'
                    - 'BLUE:STRIPE_TOP'
                short-item: 'STONE'
                """, StandardCharsets.UTF_8);
        ConfigManager cm = ConfigManager.builder()
                .format(YamlFormat.create())
                .codecs(r -> r.register(GuiItemSpec.class, ItemCodecs.GUI_ITEM_SPEC))
                .build();
        ItemHolder loaded = cm.load(ItemHolder.class, file).get();
        GuiItemSpec spec = loaded.item();
        assertEquals(90, spec.amount());
        assertEquals(Integer.valueOf(99), spec.maxStackSize());
        assertEquals(Boolean.FALSE, spec.glintOverride());
        assertEquals("aether:fancy", spec.tooltipStyle());
        assertEquals("EPIC", spec.rarity());
        assertTrue(spec.unbreakable());
        assertEquals(List.of("RED:CREEPER", "BLUE:STRIPE_TOP"), spec.bannerPatterns());

        GuiItemSpec overridden = spec.withFallbackIcon("BLUE_BANNER", null, false);
        assertEquals(List.of("RED:CREEPER", "BLUE:STRIPE_TOP"), overridden.bannerPatterns());
        assertEquals(Boolean.FALSE, overridden.glintOverride());
    }

    @Test
    void customBlockRegistryRecognizesCraftEngineAndOtherPrefixesAndExternalPlaceholderHook() {
        assertTrue(CustomBlockRegistry.hasPrefix("ce:my:ore"));
        assertTrue(CustomBlockRegistry.hasPrefix("craftengine:my:ore"));
        assertTrue(CustomBlockRegistry.hasPrefix("ia:ns:block"));
        assertTrue(CustomBlockRegistry.hasPrefix("nexo:ruby_ore"));
        assertTrue(CustomBlockRegistry.hasPrefix("oraxen:ruby_ore"));
        assertFalse(CustomBlockRegistry.hasPrefix("DIAMOND_ORE"));

        try {
            GuiItems.setExternalPlaceholderBackend((player, id, params) ->
                    "test".equals(id) && "val".equals(params) ? "42" : null);
            assertEquals("Value: 42", GuiItems.applyExternalPlaceholders(null, "Value: %test_val%"));
            assertEquals("No tokens", GuiItems.applyExternalPlaceholders(null, "No tokens"));
            assertTrue(GuiItems.containsDynamicToken("Cost: <papi:test_val>"));
            assertTrue(GuiItems.containsDynamicToken("Rel: <rel_papi:aethersky_role>"));
        } finally {
            GuiItems.setExternalPlaceholderBackend(null);
        }
    }
}
