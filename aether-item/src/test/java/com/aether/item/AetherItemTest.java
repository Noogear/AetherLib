package com.aether.item;

import com.aether.config.core.ConfigManager;
import com.aether.config.codec.CodecRegistry;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;
import com.aether.config.yaml.YamlFormat;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AetherItemTest {

    public record ItemHolder(GuiItemSpec item, GuiItemSpec shortItem) {
    }

    @Test
    void rejectsScalarCustomModelData() {
        var item = ConfigNode.MapNode.ofEntries(List.of(
                ConfigNode.MapEntry.of("custom-model-data", ConfigNode.ScalarNode.of(42))
        ));
        var section = ConfigSection.ofNode("test", "", item, new ConfigDiagnostics(), CodecRegistry.defaults());
        assertThrows(IllegalArgumentException.class, () -> ItemCodecs.parseGuiItemSpec(section));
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
                  custom-model-data: {floats: [42.0]}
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
        assertEquals(List.of(42.0f), spec.customModelFloats());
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
                "PLAYER_HEAD", 1, "<aqua>Head", List.of(), false, false, null,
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
                        null, null, null, List.of(), null, Map.of("sharpness", 5), "gold", "coast",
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
    void customBlockRegistryRecognizesCraftEnginePrefixAndExternalPlaceholderHook() {
        assertTrue(CustomBlockRegistry.hasPrefix("ce:my:ore"));
        assertTrue(CustomBlockRegistry.hasPrefix("craftengine:my:ore"));
        assertFalse(CustomBlockRegistry.hasPrefix("ia:ns:block"));
        assertFalse(CustomBlockRegistry.hasPrefix("nexo:ruby_ore"));
        assertFalse(CustomBlockRegistry.hasPrefix("oraxen:ruby_ore"));
        assertFalse(CustomBlockRegistry.hasPrefix("DIAMOND_ORE"));

        try {
            com.aether.text.AetherText.setExternalPlaceholderBackend((player, id, params) ->
                    "test".equals(id) && "val".equals(params) ? "42" : null);
            assertEquals("Value: 42", GuiItems.applyExternalPlaceholders(null, "Value: %test_val%"));
            assertEquals("No tokens", GuiItems.applyExternalPlaceholders(null, "No tokens"));
            assertTrue(GuiItems.containsDynamicToken("Cost: <papi:test_val>"));
            assertTrue(GuiItems.containsDynamicToken("Rel: <rel_papi:aethersky_role>"));
        } finally {
            com.aether.text.AetherText.setExternalPlaceholderBackend(null);
        }
    }

    @Test
    void containsDynamicTokenAndLocalizedTemplatePreserveRuntimePlaceholders() {
        assertFalse(GuiItems.containsDynamicToken("<green><bold>Confirm</bold></green>"));
        assertFalse(GuiItems.containsDynamicToken("<#ff8800>Title</#ff8800>"));
        assertFalse(GuiItems.containsDynamicToken("<color:gold><!italic>Label"));
        assertFalse(GuiItems.containsDynamicToken("<gradient:red:blue>Gradient</gradient>"));
        assertFalse(GuiItems.containsDynamicToken("<primary><ok>OK</ok></primary>"));
        assertFalse(GuiItems.containsDynamicToken("<hover:show_text:'<gray>Tip'>Hover</hover>"));
        assertFalse(GuiItems.containsDynamicToken("Cost < 10 and <3"));

        assertTrue(GuiItems.containsDynamicToken("<aqua><home>"));
        assertTrue(GuiItems.containsDynamicToken("<gray><world> (<x>, <y>, <z>)"));
        assertTrue(GuiItems.containsDynamicToken("<gray>Within <yellow><state_seconds>s</yellow>"));
        assertTrue(GuiItems.containsDynamicToken("<hover:show_text:'<player>'>Hover</hover>"));
        assertTrue(GuiItems.containsDynamicToken("<white><1></white>"));

        GuiItemSpec dynamicSpec = new GuiItemSpec(
                "LIGHT_BLUE_BED", 1, "<lang:ui.home-item-name>",
                List.of("<lang:ui.inline-confirm-lore>", "<lang:ui.time-var>"),
                true, false, null, null, null, List.of(), null,
                Map.of(), null, null, null, null, null, false, null, null, null,
                List.of(), List.of(), List.of(), List.of(), List.of()
        );
        CompiledItemTemplate dynamicTemplate = CompiledItemTemplate.compile(dynamicSpec, Material.STONE);
        CompiledItemTemplate.LocalizedTemplate dynLoc = dynamicTemplate.compileLocalized(Locale.SIMPLIFIED_CHINESE, s -> switch (s) {
            case "<lang:ui.home-item-name>" -> "<aqua><home>";
            case "<lang:ui.inline-confirm-lore>" -> "<gray>请在 <yellow>{state.seconds}s</yellow> 内再次点击";
            case "<lang:ui.time-var>" -> "<gray>剩余 {time}s";
            default -> s;
        });
        assertFalse(dynLoc.fullyStatic);
        assertNull(dynLoc.staticName);
        assertNotNull(dynLoc.compiledName);
        assertNull(dynLoc.staticLore);
        assertEquals(2, dynLoc.loreLines.size());

        PlainTextComponentSerializer plain = PlainTextComponentSerializer.plainText();
        assertEquals("spawn", plain.serialize(GuiItems.mmWithCompiled(
                dynLoc.compiledName, null, null, Placeholder.unparsed("home", "spawn"))));
        assertEquals("请在 5s 内再次点击", plain.serialize(GuiItems.mmWithCompiled(
                dynLoc.loreLines.get(0).compiledPlaceholders(), null, null, Placeholder.unparsed("state_seconds", "5"))));
        assertEquals("剩余 12s", plain.serialize(GuiItems.mmWithCompiled(
                dynLoc.loreLines.get(1).compiledPlaceholders(), null, null, Placeholder.unparsed("time", "12"))));

        GuiItemSpec staticSpec = new GuiItemSpec(
                "DARK_OAK_DOOR", 1, "<lang:ui.btn-back>", List.of("<lang:ui.btn-back-lore>"),
                false, false, null, null, null, List.of(), null,
                Map.of(), null, null, null, null, null, false, null, null, null,
                List.of(), List.of(), List.of(), List.of(), List.of()
        );
        CompiledItemTemplate staticTemplate = CompiledItemTemplate.compile(staticSpec, Material.STONE);
        CompiledItemTemplate.LocalizedTemplate staticLoc = staticTemplate.compileLocalized(Locale.SIMPLIFIED_CHINESE, s -> switch (s) {
            case "<lang:ui.btn-back>" -> "<green><bold>返回</bold></green>";
            case "<lang:ui.btn-back-lore>" -> "<gray>返回上一级菜单";
            default -> s;
        });
        assertTrue(staticLoc.fullyStatic);
        assertNotNull(staticLoc.staticName);
        assertNotNull(staticLoc.staticLore);
        assertEquals("返回", plain.serialize(staticLoc.staticName));
        assertEquals("返回上一级菜单", plain.serialize(staticLoc.staticLore.get(0)));
    }

    @Test
    void pricesAndMatchingUseAliasesRegisteredAfterCompilation() {
        var prices = LocalItemPriceTable.compileDoubles(
                Map.of("paper", 1.0, "late_alias:ruby", 5.5, "diamond", -3.0), null, null);
        var scaled = LocalItemPriceTable.compileScaled(Map.of(Material.PAPER, 100L),
                Map.of("late_alias:ruby", 0L, "PAPER", 1000L));
        var matcher = CompiledItemMatcher.compile(List.of("late_alias:ruby"));
        var stack = new org.bukkit.inventory.ItemStack() {
            @Override public Material getType() { return Material.PAPER; }
            @Override public boolean hasItemMeta() { return true; }
        };
        assertEquals("craftengine:ns:item", CustomItemRegistry.normalizeId("CE:NS:ITEM"));
        assertEquals("craftengine:ruby_ore", CustomBlockRegistry.normalizeId("CE:Ruby_Ore"));
        assertEquals(1.0, prices.unitPriceDouble(stack));
        assertEquals(100L, scaled.unitPrice(stack).longValueExact());
        assertFalse(matcher.matches(stack));
        assertNull(prices.unitPrice(Material.DIAMOND));
        CustomItemProvider provider = new CustomItemProvider() {
            @Override public String namespace() { return "late_provider"; }
            @Override public List<String> aliases() { return List.of("late_alias"); }
            @Override public boolean isAvailable() { return true; }
            @Override public org.bukkit.inventory.ItemStack buildItem(String id) { return null; }
            @Override public String identifyItem(org.bukkit.inventory.ItemStack item) { return "RUBY"; }
        };
        try {
            CustomItemRegistry.register(provider);
            assertTrue(matcher.matches(stack));
            assertEquals(5.5, prices.unitPriceDouble(stack));
            assertEquals(0L, scaled.unitPrice(stack).longValueExact());
            assertEquals(java.math.BigDecimal.valueOf(5.5), prices.customPrices().get("late_provider:ruby"));
        } finally {
            CustomItemRegistry.unregister(provider.namespace());
        }
        assertFalse(matcher.matches(stack));
        assertEquals(1.0, prices.unitPriceDouble(stack));
    }

    @Test
    void compiledMaterialAndWildcardRulesRespectAir() {
        var finite = CompiledItemMatcher.compile(List.of("DIAMOND", "minecraft:cobblestone"));
        assertEquals(java.util.Set.of(Material.DIAMOND, Material.COBBLESTONE), finite.resolveFiniteMaterials());
        assertFalse(finite.matches(Material.PAPER));
        var wildcard = CompiledItemMatcher.compile(List.of("ALL"));
        assertTrue(wildcard.matches(Material.PAPER));
        assertFalse(wildcard.matches(Material.AIR));
        assertNull(wildcard.resolveFiniteMaterials());
    }

    @Test
    void cachedItemBlobSerializesOnceAndProtectsItsBytes() {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        class Stack extends org.bukkit.inventory.ItemStack {
            private int amount = 64;

            @Override public Material getType() { return Material.PAPER; }
            @Override public int getAmount() { return amount; }
            @Override public void setAmount(int value) { amount = value; }
            @Override public Stack clone() {
                Stack copy = new Stack();
                copy.amount = amount;
                return copy;
            }
            @Override public byte[] serializeAsBytes() {
                calls.incrementAndGet();
                return new byte[] {(byte) amount};
            }
        }
        Stack original = new Stack();
        var blob = CachedItemBlob.of(original);
        assertEquals(64, original.getAmount());
        assertEquals(1, blob.prototypeCopy().getAmount());
        byte[] copy = blob.serializedBytes();
        copy[0] = 99;
        assertArrayEquals(new byte[] {1}, blob.serializedBytes());
        assertSame(blob.serializedBytesReadOnly(), blob.serializedBytesReadOnly());
        assertEquals(1, calls.get());
    }

    @Test
    @SuppressWarnings({"UnstableApiUsage", "unchecked"})
    void itemComponentsAllowsEmptyDefaultLoreAndSkipsItemMetaOnPaper() {
        var customNameKey = fakeComponentKey();
        var itemNameKey = fakeComponentKey();
        var enchantmentsKey = (io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.ItemEnchantments>) fakeComponentKey();
        var storedEnchantmentsKey = (io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.ItemEnchantments>) fakeComponentKey();
        var loreKey = (io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.ItemLore>) fakeComponentKey();
        var itemModelKey = fakeComponentKey();
        var cmdKey = (io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.CustomModelData>) fakeComponentKey();

        var emptyLore = (io.papermc.paper.datacomponent.item.ItemLore) java.lang.reflect.Proxy.newProxyInstance(
                io.papermc.paper.datacomponent.item.ItemLore.class.getClassLoader(),
                new Class<?>[] {io.papermc.paper.datacomponent.item.ItemLore.class},
                (p, m, a) -> "lines".equals(m.getName()) ? List.of() : null);
        var nonEmptyLore = (io.papermc.paper.datacomponent.item.ItemLore) java.lang.reflect.Proxy.newProxyInstance(
                io.papermc.paper.datacomponent.item.ItemLore.class.getClassLoader(),
                new Class<?>[] {io.papermc.paper.datacomponent.item.ItemLore.class},
                (p, m, a) -> "lines".equals(m.getName()) ? List.of(net.kyori.adventure.text.Component.text("lore")) : null);
        var emptyPdc = (io.papermc.paper.persistence.PersistentDataContainerView) java.lang.reflect.Proxy.newProxyInstance(
                io.papermc.paper.persistence.PersistentDataContainerView.class.getClassLoader(),
                new Class<?>[] {io.papermc.paper.persistence.PersistentDataContainerView.class},
                (p, m, a) -> switch (m.getName()) {
                    case "isEmpty" -> true;
                    case "getKeys" -> java.util.Set.of();
                    default -> null;
                });

        class ComponentStack extends org.bukkit.inventory.ItemStack {
            private final io.papermc.paper.datacomponent.item.ItemLore lore;

            ComponentStack(io.papermc.paper.datacomponent.item.ItemLore lore) {
                this.lore = lore;
            }

            @Override public Material getType() { return Material.DIAMOND; }
            @Override public boolean hasData(io.papermc.paper.datacomponent.DataComponentType type) {
                // Mirror Paper 1.21+ where default prototype always has LORE (ItemLore.EMPTY).
                return type == loreKey;
            }
            @Override public boolean isDataOverridden(io.papermc.paper.datacomponent.DataComponentType type) {
                return false;
            }
            @Override public <T> T getData(io.papermc.paper.datacomponent.DataComponentType.Valued<T> type) {
                if (type == loreKey) {
                    return (T) lore;
                }
                return null;
            }
            @Override public io.papermc.paper.persistence.PersistentDataContainerView getPersistentDataContainer() {
                return emptyPdc;
            }
            @Override public org.bukkit.inventory.meta.ItemMeta getItemMeta() {
                throw new AssertionError("getItemMeta() must not be called on zero-copy DataComponentTypes path");
            }
        }

        assertTrue(ItemComponents.passesComponentSafetyGuards(
                new ComponentStack(emptyLore), true, true, true, true,
                customNameKey, itemNameKey, enchantmentsKey, storedEnchantmentsKey, loreKey, itemModelKey, cmdKey));
        assertFalse(ItemComponents.hasLoreComponents(emptyLore));
        assertFalse(ItemComponents.passesComponentSafetyGuards(
                new ComponentStack(nonEmptyLore), false, false, true, false,
                customNameKey, itemNameKey, enchantmentsKey, storedEnchantmentsKey, loreKey, itemModelKey, cmdKey));
        assertTrue(ItemComponents.hasLoreComponents(nonEmptyLore));
    }

    @SuppressWarnings("UnstableApiUsage")
    private static io.papermc.paper.datacomponent.DataComponentType.Valued<?> fakeComponentKey() {
        return (io.papermc.paper.datacomponent.DataComponentType.Valued<?>) java.lang.reflect.Proxy.newProxyInstance(
                io.papermc.paper.datacomponent.DataComponentType.Valued.class.getClassLoader(),
                new Class<?>[] {io.papermc.paper.datacomponent.DataComponentType.Valued.class},
                (p, m, a) -> switch (m.getName()) {
                    case "equals" -> p == a[0];
                    case "hashCode" -> System.identityHashCode(p);
                    case "toString" -> "FakeComponentKey";
                    default -> null;
                });
    }

    @Test
    void customBlockRegistryInvalidateBumpsEpochAndFilterRetainsAccessors() {
        long before = CustomBlockRegistry.epoch();
        CustomBlockRegistry.invalidateCache();
        assertTrue(CustomBlockRegistry.epoch() > before);

        ItemMatcher.ItemFilter filter = ItemMatcher.ItemFilter.of(
                List.of("DIAMOND"), List.of("DIRT"), true, false, true, false);
        assertEquals(CompiledItemMatcher.compile(List.of("DIAMOND")), filter.whitelist());
        assertEquals(CompiledItemMatcher.compile(List.of("DIRT")), filter.blacklist());
        assertTrue(filter.skipNamedItems());
        assertFalse(filter.skipEnchantedItems());
        assertTrue(filter.skipLoreItems());
        assertFalse(filter.skipCustomItems());
        assertEquals(filter, ItemMatcher.ItemFilter.of(
                List.of("DIAMOND"), List.of("DIRT"), true, false, true, false));
    }

    @Test
    void registryKeysCachesCanonicalStrings() {
        assertEquals("minecraft:diamond_ore", RegistryKeys.material(Material.DIAMOND_ORE));
        assertSame(RegistryKeys.material(Material.DIAMOND_ORE), RegistryKeys.material(Material.DIAMOND_ORE));
        assertEquals("minecraft:zombie", RegistryKeys.entityType(org.bukkit.entity.EntityType.ZOMBIE));
        assertEquals("entity_attack", RegistryKeys.damageCause(org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_ATTACK));
        assertEquals("true", RegistryKeys.format(Boolean.TRUE));
        assertEquals("false", RegistryKeys.format(Boolean.FALSE));
        assertEquals("minecraft:diamond_ore", RegistryKeys.format(Material.DIAMOND_ORE));
        var world = (org.bukkit.World) java.lang.reflect.Proxy.newProxyInstance(
                org.bukkit.World.class.getClassLoader(),
                new Class<?>[]{org.bukkit.World.class},
                (_, m, _) -> "getName".equals(m.getName()) ? "sky_world" : null);
        assertEquals("sky_world", RegistryKeys.format(world));
    }

    @Test
    void structuredItemMatcherEvaluatesMetaEnchantsDurabilityPotionCmdAndPlainFastPath() {
        var emptyPdc = (org.bukkit.persistence.PersistentDataContainer) java.lang.reflect.Proxy.newProxyInstance(
                org.bukkit.persistence.PersistentDataContainer.class.getClassLoader(),
                new Class<?>[]{org.bukkit.persistence.PersistentDataContainer.class},
                (_, m, _) -> "isEmpty".equals(m.getName()) ? true : null);
        var sharpness = stubEnchantment("sharpness");

        var cmdComp = (org.bukkit.inventory.meta.components.CustomModelDataComponent) java.lang.reflect.Proxy.newProxyInstance(
                org.bukkit.inventory.meta.components.CustomModelDataComponent.class.getClassLoader(),
                new Class<?>[]{org.bukkit.inventory.meta.components.CustomModelDataComponent.class},
                (_, m, _) -> "getFloats".equals(m.getName()) ? List.of(105.0f) : List.of());

        var swordMeta = (org.bukkit.inventory.meta.Damageable) java.lang.reflect.Proxy.newProxyInstance(
                org.bukkit.inventory.meta.Damageable.class.getClassLoader(),
                new Class<?>[]{org.bukkit.inventory.meta.Damageable.class},
                (_, m, _) -> switch (m.getName()) {
                    case "hasDisplayName", "hasItemName", "hasLore" -> false;
                    case "getPersistentDataContainer" -> emptyPdc;
                    case "getEnchants" -> Map.of(sharpness, 4);
                    case "getDamage" -> 100;
                    case "hasDamage", "hasMaxDamage" -> true;
                    case "getMaxDamage" -> 1561;
                    case "getCustomModelDataComponent" -> cmdComp;
                    default -> null;
                });
        var namedMeta = (org.bukkit.inventory.meta.ItemMeta) java.lang.reflect.Proxy.newProxyInstance(
                org.bukkit.inventory.meta.ItemMeta.class.getClassLoader(),
                new Class<?>[]{org.bukkit.inventory.meta.ItemMeta.class},
                (_, m, _) -> switch (m.getName()) {
                    case "hasDisplayName" -> true;
                    case "hasItemName", "hasLore", "hasCustomModelData" -> false;
                    case "getPersistentDataContainer" -> emptyPdc;
                    case "getEnchants" -> Map.of();
                    default -> null;
                });
        var strongHeal = org.bukkit.potion.PotionType.STRONG_HEALING;
        var potionMeta = (org.bukkit.inventory.meta.PotionMeta) java.lang.reflect.Proxy.newProxyInstance(
                org.bukkit.inventory.meta.PotionMeta.class.getClassLoader(),
                new Class<?>[]{org.bukkit.inventory.meta.PotionMeta.class},
                (_, m, _) -> switch (m.getName()) {
                    case "getBasePotionType" -> strongHeal;
                    case "hasDisplayName", "hasItemName", "hasLore", "hasCustomModelData" -> false;
                    case "getPersistentDataContainer" -> emptyPdc;
                    case "getEnchants" -> Map.of();
                    default -> null;
                });

        var sword = stubStack(Material.DIAMOND_SWORD, swordMeta);
        var namedDiamond = stubStack(Material.DIAMOND, namedMeta);
        var plainDiamond = stubStack(Material.DIAMOND, null);
        var splashPotion = stubStack(Material.SPLASH_POTION, potionMeta);
        int remaining = 1561 - 100;

        var swordMatcher = ItemMatcher.parseObject(Map.of(
                "material", "DIAMOND_SWORD",
                "ignore-meta", false,
                "enchants", Map.of("sharpness", "3..5"),
                "durability", (remaining - 10) + ".." + (remaining + 10),
                "custom-model-data", "100..110"
        ));
        assertTrue(swordMatcher.isValid());
        assertTrue(swordMatcher.matches(sword));
        assertFalse(ItemMatcher.parseObject(Map.of("material", "DIAMOND_SWORD", "enchants", Map.of("sharpness", 5))).matches(sword));
        assertFalse(ItemMatcher.parseObject(Map.of("material", "DIAMOND_SWORD", "durability", (remaining + 1) + "..")).matches(sword));

        var strictPlain = ItemMatcher.parseObject(Map.of("material", "DIAMOND", "ignore-meta", false));
        assertTrue(strictPlain.matches(plainDiamond));
        assertFalse(strictPlain.matches(namedDiamond));

        var potionMatcher = ItemMatcher.parseObject(Map.of(
                "potion", Map.of("type", "healing", "upgraded", true, "extended", false, "splash", true)));
        assertTrue(potionMatcher.matches(splashPotion));
        assertFalse(ItemMatcher.parseObject(Map.of("potion", Map.of("type", "healing", "splash", false))).matches(splashPotion));

        // Plain vanilla stack skips CustomItemRegistry.identify for non-plain providers, but matches matchesPlainItems() providers.
        var identifyCalls = new java.util.concurrent.atomic.AtomicInteger();
        CustomItemProvider metaOnly = new CustomItemProvider() {
            @Override public String namespace() { return "metaonly"; }
            @Override public boolean isAvailable() { return true; }
            @Override public org.bukkit.inventory.ItemStack buildItem(String id) { return null; }
            @Override public String identifyItem(org.bukkit.inventory.ItemStack stack) {
                identifyCalls.incrementAndGet();
                return "gem";
            }
        };
        CustomItemProvider savedPlain = new CustomItemProvider() {
            @Override public String namespace() { return "savedtest"; }
            @Override public boolean isAvailable() { return true; }
            @Override public boolean matchesPlainItems() { return true; }
            @Override public org.bukkit.inventory.ItemStack buildItem(String id) { return null; }
            @Override public String identifyItem(org.bukkit.inventory.ItemStack stack) { return null; }
            @Override public boolean matchesItem(org.bukkit.inventory.ItemStack stack, String itemId) {
                return "starter".equals(itemId) && stack.getType() == Material.DIAMOND;
            }
        };
        try {
            CustomItemRegistry.register(metaOnly);
            CustomItemRegistry.register(savedPlain);
            assertFalse(CompiledItemMatcher.compile(List.of("metaonly:gem")).matches(plainDiamond));
            assertEquals(0, identifyCalls.get());
            assertTrue(CompiledItemMatcher.compile(List.of("savedtest:starter")).matches(plainDiamond));
            assertEquals(0, identifyCalls.get());
        } finally {
            CustomItemRegistry.unregister("metaonly");
            CustomItemRegistry.unregister("savedtest");
        }

        // InventoryOps.fits guards null/empty items
        assertTrue(InventoryOps.fits(new org.bukkit.inventory.ItemStack[0], 64, java.util.Arrays.asList((org.bukkit.inventory.ItemStack) null)));
        assertTrue(InventoryOps.fits(null, 0, List.of()));
    }

    private static org.bukkit.inventory.ItemStack stubStack(Material type, org.bukkit.inventory.meta.ItemMeta meta) {
        return new org.bukkit.inventory.ItemStack() {
            @Override public Material getType() { return type; }
            @Override public boolean hasItemMeta() { return meta != null; }
            @Override public org.bukkit.inventory.meta.ItemMeta getItemMeta() { return meta; }
        };
    }

    private static org.bukkit.Keyed stubEnchantment(String key) {
        var nk = org.bukkit.NamespacedKey.minecraft(key);
        return (org.bukkit.Keyed) java.lang.reflect.Proxy.newProxyInstance(
                org.bukkit.Keyed.class.getClassLoader(),
                new Class<?>[]{org.bukkit.Keyed.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getKey" -> nk;
                    case "equals" -> p == a[0];
                    case "hashCode" -> System.identityHashCode(p);
                    default -> null;
                });
    }
}
