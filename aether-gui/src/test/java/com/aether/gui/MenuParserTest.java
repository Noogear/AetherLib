package com.aether.gui;

import com.aether.action.ActionResult;
import com.aether.config.core.ConfigManager;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.paper.MessageBundle;
import com.aether.config.view.ConfigSection;
import com.aether.config.yaml.YamlFormat;
import com.aether.gui.menu.ContextKey;
import com.aether.gui.menu.MenuCondition;
import com.aether.gui.menu.MenuDataSource;
import com.aether.gui.menu.MenuLocalization;
import com.aether.gui.menu.MenuParser;
import com.aether.gui.menu.MenuRegistry;
import com.aether.gui.menu.MenuSession;
import com.aether.gui.menu.MenuSpec;
import com.aether.action.ReactionSpec;
import com.aether.item.GuiItems;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MenuParserTest {

    @Test
    void parsesStrictMenuFormatWithEventsAndVariants() {
        String yaml = """
                title: '<gradient:#38bdf8:#c084fc>AetherMenu</gradient> <dark_gray>» <white>宠物仓库'
                title-update: 20
                options:
                  min-click-delay: 120
                  back-on-close: true
                events:
                  open:
                    - 'sound: minecraft:block.chest.open'
                  close:
                    - 'sound: minecraft:block.chest.close'
                layout:
                  - '`#########`'
                  - '`#..A.B..#`'
                  - '`#########`'
                icons:
                  '#':
                    display:
                      material: GRAY_STAINED_GLASS_PANE
                      name: ' '
                      hide-tooltip: true
                  A:
                    update: 10
                    refresh: true
                    display:
                      material: DIAMOND
                      name: '<aqua>钻石'
                    actions:
                      left:
                        - 'actionbar: <green>左键'
                        - 'delay: 5'
                        - 'title: <aqua>主标题|<gray>副标题'
                      right:
                        - 'page: next'
                """;
        ConfigManager cm = ConfigManager.builder().format(YamlFormat.create()).build();
        ConfigDiagnostics diag = new ConfigDiagnostics();
        ConfigSection sec = cm.parseSection("test.yml", new StringReader(yaml), diag);
        MenuSpec spec = MenuParser.parse("test", sec);

        assertEquals(20, spec.titleUpdateTicks());
        assertEquals(120L, spec.minClickDelayMs());
        assertTrue(spec.backOnClose());
        assertEquals(1, spec.openActions().size());
        assertEquals(1, spec.closeActions().size());
        assertEquals(3, spec.layout().size());
        assertEquals("#########", spec.layout().get(0));
        assertTrue(spec.icon('#').display().hideTooltip());
        assertEquals(10, spec.icon('A').updateTicks());
        assertTrue(spec.icon('A').refreshOnClick());
        assertEquals(3, spec.icon('A').actions().get("left").size());
        assertEquals(new ReactionSpec.ActionLine("delay: 5"), spec.icon('A').actions().get("left").get(1));
    }

    @Test
    void compilesConditionParenthesesAndNumericComparisons() {
        MenuSession session = new MenuSession("owner", new net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[0], Map.of("level", 10, "coins", 500));

        MenuCondition c1 = MenuCondition.compile("({level} >= 10 && {coins} > 100) || context:admin");
        assertTrue(c1.test(null, session));

        MenuCondition c2 = MenuCondition.compile("!({level} < 5) && {context} == 'owner'");
        assertTrue(c2.test(null, session));

        MenuCondition c3 = MenuCondition.compile("{level} >= 20 && {coins} >= 100");
        assertFalse(c3.test(null, session));

        MenuSession jobSession = new MenuSession("minion", new net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[0], Map.of("job", "miner", "strategy", "custom"));
        MenuCondition c4 = MenuCondition.compile("{job} in miner,farmer,slayer || {strategy} in fisher");
        assertTrue(c4.test(null, jobSession));
        MenuCondition c5 = MenuCondition.compile("{job} in fisher,slayer");
        assertFalse(c5.test(null, jobSession));
    }

    @Test
    void parsesStandaloneHeadItemFlagsAndNestedTrim() {
        String yaml = """
                title: '<aqua>Items'
                layout:
                  - '`####A####`'
                icons:
                  A:
                    display:
                      material: DIAMOND_CHESTPLATE
                      head: 'player:{player}'
                      item-flags:
                        - HIDE_ATTRIBUTES
                      trim:
                        material: gold
                        pattern: coast
                """;
        ConfigManager cm = ConfigManager.builder().format(YamlFormat.create()).build();
        ConfigDiagnostics diag = new ConfigDiagnostics();
        ConfigSection sec = cm.parseSection("items.yml", new StringReader(yaml), diag);
        MenuSpec spec = MenuParser.parse("items", sec);
        var iconA = spec.icon('A');
        assertNotNull(iconA);
        var disp = iconA.display();
        assertNotNull(disp);
        assertEquals("player:{player}", disp.head());
        assertEquals(java.util.List.of("HIDE_ATTRIBUTES"), disp.itemFlags());
        assertEquals("gold", disp.trimMaterial());
        assertEquals("coast", disp.trimPattern());
    }

    @Test
    void parsesExtraSectionListsAndMaps() {
        String yaml = """
                title: '<aqua>Biomes'
                layout:
                  - '`#########`'
                  - '`#.......#`'
                  - '`<###B###>`'
                extra:
                  curated-biomes:
                    - plains
                    - cherry_grove
                  biome-icons:
                    PLAINS: GRASS_BLOCK
                    CHERRY_GROVE: CHERRY_SAPLING
                """;
        ConfigManager cm = ConfigManager.builder().format(YamlFormat.create()).build();
        ConfigDiagnostics diag = new ConfigDiagnostics();
        ConfigSection sec = cm.parseSection("biomes.yml", new StringReader(yaml), diag);
        MenuSpec spec = MenuParser.parse("biomes", sec);

        assertEquals(java.util.List.of("plains", "cherry_grove"), spec.extraStringList("curated-biomes"));
        assertEquals(Map.of("PLAINS", "GRASS_BLOCK", "CHERRY_GROVE", "CHERRY_SAPLING"), spec.extraStringMap("biome-icons"));
    }

    @Test
    void openActionOnlyDispatchesToRegisteredBuiltInMenuHandlers() {
        com.aether.gui.menu.MenuRegistry reg = new com.aether.gui.menu.MenuRegistry();
        reg.registerAction("open:my-minions", ctx -> {});
        assertTrue(reg.hasAction("open:my-minions"));
        assertFalse(reg.hasAction("open:custom-menu"));
    }

    @Test
    void parsesDataSourceEmptyIconLoreModeAndVirtualInventory() {
        String yaml = """
                title: '<lang:ui.test.title>'
                layout:
                  - '`#########`'
                  - '`#.......#`'
                  - '`#VVVVVVV#`'
                icons:
                  '.':
                    source: 'pets:unlocked'
                    empty-icon: 'X'
                    lore-mode: append
                    display:
                      name: '<lang:ui.pets.name>'
                  X:
                    display:
                      material: BARRIER
                      name: '<lang:ui.pets.empty>'
                  V:
                    slot-type: virtual-inventory
                    inventory: feed-tray
                """;
        ConfigManager cm = ConfigManager.builder().format(YamlFormat.create()).build();
        ConfigDiagnostics diag = new ConfigDiagnostics();
        ConfigSection sec = cm.parseSection("declarative.yml", new StringReader(yaml), diag);
        MenuSpec spec = MenuParser.parse("declarative", sec);

        assertEquals("pets:unlocked", spec.icon('.').source());
        assertEquals('X', spec.icon('.').emptyIcon());
        assertTrue(spec.icon('.').appendLore());
        assertTrue(spec.icon('.').isDataSource());
        assertTrue(spec.icon('V').isVirtualInventory());
        assertEquals("feed-tray", spec.icon('V').inventoryId());
        assertTrue(GuiItems.containsDynamicToken(spec.primaryTitle()));
        assertEquals("<pet_name>", GuiItems.normalizePlaceholders("{pet.name}"));
    }

    @Test
    void expandsLangTokensAndEvaluatesParentChildContextAndContracts() {
        MessageBundle bundle = MessageBundle.inMemory(Map.of(
                "ui.title", "<gold>Hello {pet.name}",
                "ui.nested", "<lang:ui.title>!"
        ));
        assertEquals("<gold>Hello {pet.name}!", MenuLocalization.expand("<lang:ui.nested>", Locale.US, bundle));

        ContextKey<String> PET_ID = ContextKey.of("pet_id", String.class);
        ContextKey<Integer> SLOT = ContextKey.of("slot", Integer.class);

        MenuSession parent = MenuSession.builder()
                .contextTag("pets")
                .var("pet.enabled", true)
                .attr(SLOT, 2)
                .build();
        MenuSession child = parent.child()
                .attr(PET_ID, "dragon")
                .var("pet.selected", true)
                .build();

        assertEquals("dragon", child.require(PET_ID));
        assertEquals(2, child.require(SLOT));
        assertTrue(MenuCondition.compile("{pet.enabled} == true && {pet.selected} == true").test(null, child));
        assertFalse(MenuCondition.compile("{pet.selected} == true").test(null, parent));

        MenuRegistry reg = new MenuRegistry();
        List<String> captured = new ArrayList<>();
        reg.registerAction("storage:take", ctx -> {
            captured.add(ctx.require(PET_ID) + ":" + ctx.arg(0, "1"));
            return ActionResult.CONTINUE;
        }, PET_ID);

        assertTrue(captured.isEmpty());

        // Static validation detects unknown actions, sources, empty-icons, and open targets
        reg.registerDataSource("pets:unlocked", MenuDataSource.ofList((p, s) -> List.of(), (p, s, i) -> null));
        String badYaml = """
                title: 'Bad'
                layout:
                  - '`#.#A#B###`'
                icons:
                  '.':
                    source: 'missing:source'
                    empty-icon: 'Z'
                    actions:
                      all:
                        - 'call: unknown:action 1'
                  A:
                    actions:
                      all:
                        - 'open: nonexistent'
                """;
        ConfigManager cm = ConfigManager.builder().format(YamlFormat.create()).build();
        ConfigSection badSec = cm.parseSection("bad.yml", new StringReader(badYaml), new ConfigDiagnostics());
        MenuSpec badSpec = MenuParser.parse("bad", badSec);
        List<String> warnings = reg.validateMenuSpec(badSpec, java.util.Set.of("bad"));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("missing:source")));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("empty-icon 'Z'")));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("unknown:action")));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("nonexistent")));
    }

    @Test
    void subVariantsInheritParentDisplayAndActionsExceptHiddenOrExplicitEmpty() {
        String yaml = """
                title: 'Inherit'
                layout:
                  - '####T<O##'
                icons:
                  T:
                    icons:
                      - condition: '{enabled} == true'
                        display:
                          material: LIME_DYE
                          glow: true
                    display:
                      material: GRAY_DYE
                      name: '<aqua>Toggle'
                      lore:
                        - '<gray>Click to toggle'
                    actions:
                      all:
                        - 'sound: minecraft:ui.button.click'
                        - 'call: toggle'
                  '<':
                    icons:
                      - condition: '{page.has_prev} == false'
                        display:
                          material: GRAY_STAINED_GLASS_PANE
                          name: ' '
                          hide-tooltip: true
                    display:
                      material: ARROW
                      name: '<yellow>Prev'
                    actions:
                      all:
                        - 'page: prev'
                  O:
                    icons:
                      - condition: '{is_owner} == true'
                        display:
                          name: '<gold>Owner'
                        actions: []
                    display:
                      material: PLAYER_HEAD
                      name: '<aqua>Member'
                    actions:
                      all:
                        - 'call: kick'
                """;
        ConfigManager cm = ConfigManager.builder().format(YamlFormat.create()).build();
        ConfigSection sec = cm.parseSection("inherit.yml", new StringReader(yaml), new ConfigDiagnostics());
        MenuSpec spec = MenuParser.parse("inherit", sec);

        var toggleOn = spec.icon('T').subIcons().get(0);
        assertEquals("LIME_DYE", toggleOn.display().material());
        assertTrue(toggleOn.display().glow());
        assertEquals("<aqua>Toggle", toggleOn.display().name());
        assertEquals(List.of("<gray>Click to toggle"), toggleOn.display().lore());
        assertEquals(List.of(new ReactionSpec.ActionLine("sound: minecraft:ui.button.click"),
                new ReactionSpec.ActionLine("call: toggle")), toggleOn.actions().get("all"));

        var prevHidden = spec.icon('<').subIcons().get(0);
        assertEquals("GRAY_STAINED_GLASS_PANE", prevHidden.display().material());
        assertEquals(" ", prevHidden.display().name());
        assertTrue(prevHidden.display().hideTooltip());
        assertTrue(prevHidden.actions().isEmpty());

        var ownerIcon = spec.icon('O').subIcons().get(0);
        assertEquals("PLAYER_HEAD", ownerIcon.display().material());
        assertEquals("<gold>Owner", ownerIcon.display().name());
        assertTrue(ownerIcon.actions().isEmpty());
    }

    @Test
    void validatesMissingLangTokensAndNonChestMenuTypes() {
        MenuRegistry reg = new MenuRegistry();
        reg.bindMessages(com.aether.config.paper.MessageBundle.inMemory(Map.of("ui.ok", "OK"), ""));
        String yaml = """
                type: HOPPER
                title: '<lang:ui.missing_title>'
                layout:
                  - '##A##'
                icons:
                  A:
                    display:
                      material: STONE
                      name: '<lang:ui.ok>'
                      lore:
                        - '<lang:ui.missing_lore>'
                """;
        ConfigManager cm = ConfigManager.builder().format(YamlFormat.create()).build();
        ConfigSection sec = cm.parseSection("hopper.yml", new StringReader(yaml), new ConfigDiagnostics());
        MenuSpec spec = MenuParser.parse("hopper", sec);
        assertEquals(MenuSpec.MenuType.HOPPER, spec.type());
        List<String> warnings = reg.validateMenuSpec(spec, java.util.Set.of("hopper"));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("ui.missing_title")));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("ui.missing_lore")));
        assertFalse(warnings.stream().anyMatch(w -> w.contains("ui.ok")));
    }

    @Test
    void introspectionIdsAndDraftYamlCompilationWork() {
        MenuRegistry reg = new MenuRegistry();
        reg.registerAction("demo:click", ctx -> ActionResult.CONTINUE);
        reg.registerDataSource("demo:items", MenuDataSource.ofList((p, s) -> List.of(), (p, s, i) -> null));
        assertTrue(reg.actionHandlerIds().contains("demo:click"));
        assertTrue(reg.dataSourceIds().contains("demo:items"));

        String draftYaml = """
                title: '<gold>Draft Preview'
                layout:
                  - '####A####'
                icons:
                  A:
                    display: 'model:aether:ui/badge'
                    actions:
                      all:
                        - 'call: demo:click'
                """;
        var compiled = reg.compileDraftYaml("draft_test", draftYaml);
        assertEquals("draft_test", compiled.spec().id());
        assertEquals("aether:ui/badge", compiled.spec().icon('A').display().itemModel());
        assertTrue(reg.validateMenuSpec(compiled.spec(), java.util.Set.of("draft_test")).isEmpty());
    }
}
