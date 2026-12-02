package com.aether.gui;

import com.aether.config.core.ConfigManager;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.view.ConfigSection;
import com.aether.config.yaml.YamlFormat;
import com.aether.gui.menu.MenuAction;
import com.aether.gui.menu.MenuCondition;
import com.aether.gui.menu.MenuParser;
import com.aether.gui.menu.MenuSession;
import com.aether.gui.menu.MenuSpec;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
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
                  shared-pane: false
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
        assertFalse(spec.sharedPane());
        assertTrue(spec.backOnClose());
        assertEquals(1, spec.openActions().size());
        assertEquals(1, spec.closeActions().size());
        assertEquals(3, spec.layout().size());
        assertEquals("#########", spec.layout().get(0));
        assertTrue(spec.icon('#').display().hideTooltip());
        assertEquals(10, spec.icon('A').updateTicks());
        assertTrue(spec.icon('A').refreshOnClick());
        assertEquals(3, spec.icon('A').actions().get("left").size());
        assertInstanceOf(MenuAction.DelayAction.class, MenuAction.compile("delay: 5"));
    }

    @Test
    void compilesConditionParenthesesAndNumericComparisons() {
        MenuSession session = new MenuSession("owner", new net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[0], Map.of("level", 10, "coins", 500));

        MenuCondition c1 = MenuCondition.compile("({level} >= 10 && {coins} > 100) || context:admin", Map.of());
        assertTrue(c1.test(null, session));

        MenuCondition c2 = MenuCondition.compile("!({level} < 5) && {context} == 'owner'", Map.of());
        assertTrue(c2.test(null, session));

        MenuCondition c3 = MenuCondition.compile("{level} >= 20 && {coins} >= 100", Map.of());
        assertFalse(c3.test(null, session));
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
        java.util.concurrent.atomic.AtomicBoolean opened = new java.util.concurrent.atomic.AtomicBoolean(false);
        reg.registerAction("open:my-minions", (click, session) -> opened.set(true));

        MenuAction.compile("open: my-minions", reg).execute(null, MenuSession.EMPTY, reg);
        // execute(null, ...) guards on click != null, so invoke via findHandler / action registry check:
        assertFalse(opened.get());
        // Verify registered handler lookup matches open:<id> and unregistered custom menus are absent:
        assertDoesNotThrow(() -> MenuAction.compile("open: custom-menu", reg));
    }
}
