package com.aether.gui.menu;

import com.aether.action.ActionKeys;
import com.aether.action.ActionResult;
import com.aether.action.ConditionType;
import com.aether.config.core.ConfigManager;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.paper.MessageBundle;
import com.aether.config.view.ConfigSection;
import com.aether.config.yaml.YamlFormat;
import com.aether.item.GuiItemSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ModularMenuExtensionTest {

    @Test
    void parsesVisibleIfAndExtensionSlotsAndManagesHandles(@TempDir Path tmp) throws Exception {
        ConfigManager cm = ConfigManager.builder().format(YamlFormat.create()).build();
        String mainYaml = """
                title: '<aqua>Main'
                layout:
                  - '#########'
                  - '#W#P#E#E#'
                  - '#########'
                icons:
                  '#':
                    display:
                      material: GRAY_STAINED_GLASS_PANE
                      name: ' '
                  'W':
                    visible-if: 'addon:as-warps'
                    empty-icon: '#'
                    display:
                      material: ENDER_PEARL
                      name: '<green>Warps'
                  'P':
                    extension: '@ext:as-level:panel'
                    empty-icon: '#'
                  'E':
                    source: 'ext:main'
                    empty-icon: '#'
                """;

        MessageBundle coreLang = MessageBundle.inMemory(Map.of("ok", "OK"), Locale.US, null);
        MessageBundle addonLang = MessageBundle.inMemory(Map.of("title", "<gold>Top Islands"), Locale.US, null);

        DeclarativeMenuHost host = DeclarativeMenuHost.builder(null)
                .messages(coreLang)
                .menusDirectory(tmp.resolve("core-menus"), cm, name -> null, List.of())
                .build();

        MenuRegistry reg = host.registry();
        AutoCloseable condHandle = reg.registerCondition(ConditionType.of(ActionKeys.of("test", "addon"), "test", (ctx, arg) -> "as-warps".equals(arg)));
        AutoCloseable actHandle = reg.registerActionHandle("demo:open", ctx -> ActionResult.CONTINUE);
        AutoCloseable dsHandle = reg.registerDataSourceHandle("demo:list", MenuDataSource.ofList((p, s) -> List.of(), (p, s, i) -> null));

        assertTrue(reg.hasAction("demo:open"));
        assertTrue(reg.hasDataSource("demo:list"));
        assertTrue(reg.hasDataSource("ext:main"));
        assertTrue(reg.hasDataSource("extensions"));
        org.bukkit.entity.Player dummyPlayer = (org.bukkit.entity.Player) java.lang.reflect.Proxy.newProxyInstance(
                org.bukkit.entity.Player.class.getClassLoader(),
                new Class<?>[]{org.bukkit.entity.Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> "Tester";
                    case "hasPermission" -> true;
                    default -> null;
                }
        );
        assertTrue(reg.evaluateCondition("addon:as-warps", dummyPlayer, MenuSession.EMPTY));
        assertFalse(reg.evaluateCondition("addon:as-missing", dummyPlayer, MenuSession.EMPTY));

        ConfigDiagnostics diag = new ConfigDiagnostics();
        ConfigSection sec = cm.parseSection("main.yml", new StringReader(mainYaml), diag);
        assertFalse(diag.hasErrors());
        MenuSpec mainSpec = MenuParser.parse("main", sec);

        assertEquals("addon:as-warps", mainSpec.icon('W').visibleIf());
        assertEquals("as-level:panel", mainSpec.icon('P').extensionRef());
        assertTrue(mainSpec.icon('P').isPinnedExtension());
        assertTrue(mainSpec.icon('E').isExtensionSource());
        assertFalse(mainSpec.icon('W').isPureStaticDisplay());
        assertFalse(mainSpec.icon('P').isPureStaticDisplay());
        assertEquals(List.of(), reg.validateMenuSpec(mainSpec, Set.of("main")));

        AutoCloseable ext1 = reg.registerMenuExtension("main", MenuExtensionItem.of(
                "as-level:panel", "as-level", 10, GuiItemSpec.simple("EXPERIENCE_BOTTLE"), null));
        AutoCloseable ext2 = reg.registerMenuExtension("main", MenuExtensionItem.of(
                "as-bank:panel", "as-bank", 20, GuiItemSpec.simple("EMERALD"), null));

        assertEquals(List.of("as-bank:panel", "as-level:panel"),
                reg.menuExtensions("main").stream().map(MenuExtensionItem::id).toList());
        assertTrue(reg.findMenuExtension("main", "as-level:panel").isPresent());

        // Mount empty addon directory + addon messages to verify mount lifecycle headlessly
        AutoCloseable mounted = host.mountMenuSource("as_level", tmp.resolve("addon-menus"), cm, null, List.of(), addonLang);
        assertEquals("<gold>Top Islands", coreLang.raw(Locale.US, "as_level:title"));
        mounted.close();
        assertFalse(coreLang.hasKey(Locale.US, "as_level:title"));

        ext1.close();
        assertEquals(1, reg.unregisterMenuExtensions("as-bank"));
        assertTrue(reg.menuExtensions("main").isEmpty());
        ext2.close();

        actHandle.close();
        dsHandle.close();
        condHandle.close();
        assertFalse(reg.hasAction("demo:open"));
        assertFalse(reg.hasDataSource("demo:list"));
    }
}
