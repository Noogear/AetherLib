package com.aether.gui;

import com.aether.gui.menu.CompiledMenu;
import com.aether.gui.menu.MenuIconSpec;
import com.aether.gui.menu.MenuRegistry;
import com.aether.gui.menu.MenuReactionSpec;
import com.aether.gui.menu.MenuSpec;
import com.aether.gui.papi.PapiSignals;
import com.aether.item.GuiItemSpec;
import com.aether.item.ItemComponents;
import com.aether.text.AetherText;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.text.placeholder.ExternalPlaceholderBackend;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.item.provider.RenderContext;
import net.momirealms.sparrow.ui.window.Window;
import net.momirealms.sparrow.ui.state.Signal;
import org.bukkit.OfflinePlayer;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SparrowV2FeaturesTest {

    @Test
    void sharedPaneIsBuiltNonFrozenAndPreservesActions() {
        MenuRegistry registry = new MenuRegistry();
        registry.registerAction("ping", ctx -> {});
        MenuIconSpec border = new MenuIconSpec('#', null, GuiItemSpec.filler("GRAY_STAINED_GLASS_PANE"),
                0, false, -1L, List.of(), Map.of(), null, null, null, false, null, null, null, null);
        MenuIconSpec btn = new MenuIconSpec('A', null,
                GuiItemSpec.of("DIAMOND", "<green>Click Me", List.of("<gray>Line 1")),
                0, false, 100L, List.of(), Map.of("all", List.of(new MenuReactionSpec.ActionLine("call: ping"))),
                null, null, null, false, null, null, null, null);
        MenuSpec spec = new MenuSpec(
                "shared_test", List.of("<gold>Test"), 0, 100L, false, List.of(), List.of(),
                List.of("####A####"), Map.of('#', border, 'A', btn), Map.of(), MenuSpec.MenuType.CHEST,
                null, null, MenuSpec.RenderType.WINDOW, null
        );
        CompiledMenu compiled = registry.compile(spec);
        assertEquals(CompiledMenu.PaneSharingMode.SHARED_PANE, compiled.sharingMode());
        NormalPane pane = compiled.sharedPane();
        assertNotNull(pane, "Tier 1 menu must pre-build a shared NormalPane");
        assertFalse(pane.frozen(), "Shared interactive NormalPane must NEVER be frozen (F1 regression guard)");
        assertNotNull(pane.background(), "Pure-static '#' border should be optimized into Pane.setBackground");
        assertTrue(registry.validateMenus().isEmpty());
    }

    @Test
    void menuLinterRejectsBrokenMiniMessageTags() {
        MenuRegistry registry = new MenuRegistry();
        MenuIconSpec bad = new MenuIconSpec('A', null,
                GuiItemSpec.of("STONE", "<click:run_command:'/is>Broken", List.of()),
                0, false, -1L, List.of(), Map.of(), null, null, null, false, null, null, null, null);
        MenuSpec spec = new MenuSpec(
                "bad_mm", List.of("<gold>OK"), 0, 0L, false, List.of(), List.of(),
                List.of("AAAAAAAAA"), Map.of('A', bad), Map.of(), MenuSpec.MenuType.CHEST,
                null, null, MenuSpec.RenderType.WINDOW, null
        );
        List<String> issues = registry.validateMenuSpec(spec, Set.of("bad_mm"));
        assertFalse(issues.isEmpty(), "Menu linter must catch broken MiniMessage markup");
        assertTrue(issues.getFirst().contains("invalid MiniMessage"), () -> "Unexpected issue: " + issues);
    }

    @Test
    void unchangedPeriodicValuesReuseTheStackWithoutCloningOrWritingItsName() {
        MenuRegistry registry = new MenuRegistry();
        var icon = new MenuIconSpec('A', null, GuiItemSpec.of("STONE", "<green>%vault_value%", List.of()),
                20, false, -1L, List.of(), Map.of(), null, null, null, false, null, null, null, null);
        var menu = registry.compile(new MenuSpec(
                "periodic", List.of("Periodic"), 0, 0L, false, List.of(), List.of(),
                List.of("AAAAAAAAA"), Map.of('A', icon), Map.of(), MenuSpec.MenuType.CHEST,
                null, null, MenuSpec.RenderType.WINDOW, null));
        var provider = menu.sharedPane().item(0).getItemProvider();
        var window = mock(Window.class);
        var viewer = mock(Player.class);
        AtomicInteger tick = new AtomicInteger();
        when(viewer.getTicksLived()).thenAnswer(ignored -> tick.get());
        when(viewer.getUniqueId()).thenReturn(UUID.randomUUID());
        when(viewer.getName()).thenReturn("Viewer");
        when(viewer.locale()).thenReturn(Locale.US);
        when(window.viewer()).thenReturn(viewer);
        when(window.data(com.aether.gui.menu.MenuSession.class)).thenReturn(com.aether.gui.menu.MenuSession.builder().build());

        var prototype = mock(ItemStack.class);
        var first = mock(ItemStack.class);
        var second = mock(ItemStack.class);
        Material nonAir = mock(Material.class);
        when(prototype.getType()).thenReturn(nonAir);
        when(first.getType()).thenReturn(nonAir);
        when(second.getType()).thenReturn(nonAir);
        when(prototype.clone()).thenReturn(first, second);
        var input = new AtomicReference<>("100");
        ExternalPlaceholderBackend backend = (target, id, params) -> input.get();
        AetherText.setExternalPlaceholderBackend(backend);
        try (var itemComponents = mockStatic(ItemComponents.class)) {
            itemComponents.when(() -> ItemComponents.createStack(Material.STONE, 1)).thenReturn(prototype);
            var context = new RenderContext(window, 0);
            assertSame(first, provider.provide(context).join());
            tick.addAndGet(20);
            assertSame(first, provider.provide(context).join());
            verify(prototype, times(1)).clone();
            itemComponents.verify(() -> ItemComponents.setCustomName(same(first), any()), times(1));

            input.set("200");
            tick.addAndGet(20);
            assertSame(second, provider.provide(context).join());
            verify(prototype, times(2)).clone();
            itemComponents.verify(() -> ItemComponents.setCustomName(same(second), any()), times(1));
        } finally {
            AetherText.setExternalPlaceholderBackend(null);
        }
    }

    @Test
    void clickInvalidatesSameTickEvalFrameSoPostClickRerenderReadsFreshValues() {
        MenuRegistry registry = new MenuRegistry();
        AtomicReference<String> value = new AtomicReference<>("100");
        registry.registerAction("bump", ctx -> { value.set("200"); });
        var icon = new MenuIconSpec('A', null, GuiItemSpec.of("STONE", "<green>%vault_value%", List.of()),
                0, true, -1L, List.of(), Map.of("all", List.of(new MenuReactionSpec.ActionLine("call: bump"))),
                null, null, null, false, null, null, null, null);
        var menu = registry.compile(new MenuSpec(
                "click_fresh", List.of("Fresh"), 0, 0L, false, List.of(), List.of(),
                List.of("AAAAAAAAA"), Map.of('A', icon), Map.of(), MenuSpec.MenuType.CHEST,
                null, null, MenuSpec.RenderType.WINDOW, null));
        var item = menu.sharedPane().item(0);
        var provider = item.getItemProvider();
        var window = mock(Window.class);
        var viewer = mock(Player.class);
        when(viewer.getTicksLived()).thenReturn(42);
        when(viewer.getUniqueId()).thenReturn(UUID.randomUUID());
        when(viewer.getName()).thenReturn("Viewer");
        when(viewer.locale()).thenReturn(Locale.US);
        when(window.viewer()).thenReturn(viewer);
        var session = com.aether.gui.menu.MenuSession.builder().build();
        when(window.data(com.aether.gui.menu.MenuSession.class)).thenReturn(session);

        var prototype = mock(ItemStack.class);
        var first = mock(ItemStack.class);
        var second = mock(ItemStack.class);
        Material nonAir = mock(Material.class);
        when(prototype.getType()).thenReturn(nonAir);
        when(first.getType()).thenReturn(nonAir);
        when(second.getType()).thenReturn(nonAir);
        when(prototype.clone()).thenReturn(first, second);
        AtomicInteger backendCalls = new AtomicInteger();
        ExternalPlaceholderBackend backend = (target, id, params) -> {
            backendCalls.incrementAndGet();
            return value.get();
        };
        AetherText.setExternalPlaceholderBackend(backend);
        try (var itemComponents = mockStatic(ItemComponents.class)) {
            itemComponents.when(() -> ItemComponents.createStack(Material.STONE, 1)).thenReturn(prototype);
            var context = new RenderContext(window, 0);
            provider.provide(context).join();
            // Same tick before click reuses cached frame (still 1 backend call)
            provider.provide(context).join();
            assertEquals(1, backendCalls.get());

            // Click mutates state on the SAME tick 42 and invalidates the render frame
            var click = mock(net.momirealms.sparrow.ui.item.click.ItemClick.class);
            when(click.player()).thenReturn(viewer);
            when(click.window()).thenReturn(window);
            when(click.windowSlot()).thenReturn(0);
            when(click.clickType()).thenReturn(org.bukkit.event.inventory.ClickType.LEFT);
            item.handleClick(click);

            // Re-render on the SAME tick 42 must re-query backend and render "200"
            provider.provide(context).join();
            assertEquals(2, backendCalls.get());
            itemComponents.verify(() -> ItemComponents.setCustomName(same(second), argThat(comp ->
                    net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(comp).equals("200"))));
        } finally {
            AetherText.setExternalPlaceholderBackend(null);
        }
    }

    @Test
    void papiSignalsEvaluatesInitialValues() {
        AtomicReference<String> value = new AtomicReference<>("100");
        ExternalPlaceholderBackend backend = new ExternalPlaceholderBackend() {
            @Override public boolean isAvailable() { return true; }
            @Override public @Nullable String resolve(@Nullable OfflinePlayer target, String identifier, String params) {
                return "bank".equals(identifier) ? value.get() : null;
            }
            @Override public @Nullable String resolveRelational(@Nullable Player viewer, @Nullable Player target, String identifier, String params) {
                return null;
            }
        };
        CompiledPlaceholderTemplate tpl = CompiledPlaceholderTemplate.compile("Balance: %bank_bal%");
        Signal<String[]> sig = PapiSignals.watch(tpl, backend, null, null, Runnable::run, 20L);
        assertArrayEquals(new String[]{"100"}, sig.get());
    }
}
