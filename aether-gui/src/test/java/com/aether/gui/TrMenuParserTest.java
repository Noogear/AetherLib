package com.aether.gui;

import com.aether.config.codec.CodecRegistry;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;
import com.aether.config.yaml.YamlFormat;
import com.aether.gui.trmenu.MenuSessionData;
import com.aether.gui.trmenu.TrCondition;
import com.aether.gui.trmenu.TrIconSpec;
import com.aether.gui.trmenu.TrMenuParser;
import com.aether.gui.trmenu.TrMenuSpec;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TrMenuParserTest {

    @Test
    void parsesTrMenuFormatWithBackticksSubIconsAndClickActions() throws Exception {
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
                      name: '<green>普通商店 <gray>({balance})'
                      shiny: true
                      lore:
                        - '<gray>左键购买，右键预览'
                    icons:
                      - condition: 'context:vip'
                        display:
                          material: DIAMOND
                          name: '<aqua>VIP 专属商店'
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
        TrMenuSpec spec = TrMenuParser.parse("main", section);

        assertEquals("main", spec.id());
        assertEquals(2, spec.titles().size());
        assertTrue(spec.hasAnimatedTitle());
        assertEquals(20, spec.titleUpdateTicks());
        assertEquals(150L, spec.minClickDelayMs());
        assertTrue(spec.backOnClose());
        assertTrue(spec.sharedPane());

        // Backticks stripped cleanly
        assertEquals("#########", spec.layout().get(0));
        assertEquals("#..A.B..#", spec.layout().get(1));
        assertEquals("####X####", spec.layout().get(2));

        // '#' is pure static -> globally shareable
        TrIconSpec border = spec.icon('#');
        assertNotNull(border);
        assertTrue(border.isPureStaticDisplay());

        // 'A' has sub-icons, update, throttle, left/right actions
        TrIconSpec iconA = spec.icon('A');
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

        // Condition compilation test
        TrCondition vipCond = TrCondition.compile("context:vip || context:admin", Map.of());
        assertTrue(vipCond.test(null, MenuSessionData.ofContext("vip")));
        assertTrue(vipCond.test(null, MenuSessionData.ofContext("admin")));
        assertFalse(vipCond.test(null, MenuSessionData.ofContext("normal")));

        TrCondition negated = TrCondition.compile("!context:banned && context:vip", Map.of());
        assertTrue(negated.test(null, MenuSessionData.ofContext("vip")));
        assertFalse(negated.test(null, MenuSessionData.ofContext("banned")));
    }
}
