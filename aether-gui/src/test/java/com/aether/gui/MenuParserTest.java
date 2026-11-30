package com.aether.gui;

import com.aether.config.codec.CodecRegistry;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;
import com.aether.config.yaml.YamlFormat;
import com.aether.gui.menu.MenuCondition;
import com.aether.gui.menu.MenuIconSpec;
import com.aether.gui.menu.MenuParser;
import com.aether.gui.menu.MenuSession;
import com.aether.gui.menu.MenuSpec;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MenuParserTest {

    @Test
    void parsesLayoutSubIconsAndClickActions() throws Exception {
        String yaml = """
                Title:
                  - '<gold>主菜单'
                  - '<yellow>主菜单'

                Options:
                  Title-Update: 20
                  Min-Click-Delay: 150
                  Back-On-Close: true
                  Shared-Pane: true

                Layout:
                  - '`#########`'
                  - '`#..A.B..#`'
                  - '`####X####`'

                Icons:
                  '#':
                    display:
                      material: GRAY_STAINED_GLASS_PANE
                      name: ' '
                      hide-tooltip: true
                  A:
                    update: 20
                    throttle: 250
                    display:
                      material: EMERALD
                      name: '<green>商店 <gray>({balance})'
                      shiny: true
                      lore:
                        - '<gray>左键购买，右键预览'
                    icons:
                      - condition: 'context:vip'
                        display:
                          material: DIAMOND
                          name: '<aqua>VIP 商店'
                        actions:
                          all:
                            - 'sound: ui.button.click:0.8:1.2'
                            - 'open: vip_shop'
                    actions:
                      left:
                        - 'call: buy_item'
                      right:
                        - 'tell: <yellow>预览模式'
                  X:
                    display:
                      material: BARRIER
                      name: '<red>关闭'
                    actions:
                      all:
                        - 'close'
                """;

        ConfigDiagnostics diagnostics = new ConfigDiagnostics();
        ConfigNode.MapNode root = YamlFormat.create().parse("main.yml", new StringReader(yaml), diagnostics);
        ConfigSection section = ConfigSection.ofNode("main.yml", "", root, diagnostics, CodecRegistry.defaults());
        MenuSpec spec = MenuParser.parse("main", section);

        assertEquals("main", spec.id());
        assertEquals(2, spec.titles().size());
        assertTrue(spec.hasAnimatedTitle());
        assertEquals(20, spec.titleUpdateTicks());
        assertEquals(150L, spec.minClickDelayMs());
        assertTrue(spec.backOnClose());
        assertTrue(spec.sharedPane());

        assertEquals("#########", spec.layout().get(0));
        assertEquals("#..A.B..#", spec.layout().get(1));
        assertEquals("####X####", spec.layout().get(2));

        MenuIconSpec border = spec.icon('#');
        assertNotNull(border);
        assertTrue(border.isPureStaticDisplay());

        MenuIconSpec iconA = spec.icon('A');
        assertNotNull(iconA);
        assertFalse(iconA.isPureStaticDisplay());
        assertEquals(20, iconA.updateTicks());
        assertEquals(250L, iconA.throttleMs());
        assertTrue(iconA.display().glow());
        assertEquals(1, iconA.subIcons().size());
        assertEquals("context:vip", iconA.subIcons().getFirst().condition());
        assertEquals("DIAMOND", iconA.subIcons().getFirst().display().material());
        assertEquals(1, iconA.actions().get("left").size());
        assertEquals(1, iconA.actions().get("right").size());

        MenuCondition vipCond = MenuCondition.compile("context:vip || context:admin", Map.of());
        assertTrue(vipCond.test(null, MenuSession.ofContext("vip")));
        assertTrue(vipCond.test(null, MenuSession.ofContext("admin")));
        assertFalse(vipCond.test(null, MenuSession.ofContext("normal")));

        MenuCondition negated = MenuCondition.compile("!context:banned && context:vip", Map.of());
        assertTrue(negated.test(null, MenuSession.ofContext("vip")));
        assertFalse(negated.test(null, MenuSession.ofContext("banned")));
    }

    @Test
    void precompilesItemTemplateAndMenuActions() {
        com.aether.gui.item.GuiItemSpec mixed = new com.aether.gui.item.GuiItemSpec(
                "DIAMOND", 1, "<gold>Hello {player}",
                java.util.List.of("<gray>Static line", "<aqua>Balance: {balance}", "<green>Another static"),
                true, false, null, 7, null, null, java.util.List.of("HIDE_ATTRIBUTES"), "minecraft:ui.button.click"
        );
        com.aether.gui.item.CompiledItemTemplate tpl = com.aether.gui.item.CompiledItemTemplate.compile(mixed, org.bukkit.Material.STONE);
        assertFalse(tpl.isFullyStatic());
        assertEquals(2, tpl.staticLoreLineCount());
        assertEquals(1, tpl.dynamicLoreLineCount());
        assertNotNull(tpl.clickSound());

        com.aether.gui.item.GuiItemSpec pureStatic = com.aether.gui.item.GuiItemSpec.named(
                "EMERALD", "<green>Shop", java.util.List.of("<gray>Click to open"), false
        );
        assertTrue(com.aether.gui.item.CompiledItemTemplate.compile(pureStatic, org.bukkit.Material.STONE).isFullyStatic());

        assertSame(com.aether.gui.menu.MenuAction.CLOSE, com.aether.gui.menu.MenuAction.compile("close"));
        assertSame(com.aether.gui.menu.MenuAction.BACK, com.aether.gui.menu.MenuAction.compile("BACK"));
        assertSame(com.aether.gui.menu.MenuAction.REFRESH, com.aether.gui.menu.MenuAction.compile("refresh"));

        String[] parts = com.aether.gui.menu.MenuAction.splitPlayerToken("give {player} diamond 1");
        assertNotNull(parts);
        assertEquals("give Steve diamond 1", com.aether.gui.menu.MenuAction.joinSegments(parts, "Steve"));
        assertNull(com.aether.gui.menu.MenuAction.splitPlayerToken("spawn"));
    }
}
