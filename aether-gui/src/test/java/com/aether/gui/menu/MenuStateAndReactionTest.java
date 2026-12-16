package com.aether.gui.menu;

import com.aether.action.ActionKeys;
import com.aether.action.ActionResult;
import com.aether.action.ActionType;
import com.aether.action.ReactionSpec;
import com.aether.action.meta.ActionRole;
import com.aether.config.core.ConfigManager;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.yaml.YamlFormat;
import com.aether.gui.window.SparrowWindows;
import com.aether.dialog.DialogPresenter;
import com.aether.text.placeholder.PlaceholderEvalScope;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.pane.page.Page;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class MenuStateAndReactionTest {
    @Test
    void nestedDenyAndReturnStopTheWholeCombinedClickChain() {
        MenuSpec menu = parse("demo", """
                layout: ['AAAAAAAAA']
                icons:
                  A:
                    actions:
                      all: 'trace: common'
                      shift-left;shift_right:
                      - condition: '{FLAG} == true'
                        actions: 'trace: yes'
                        deny:
                        - condition: '{missing} == true'
                          actions: 'trace: wrong'
                          deny: ['trace: deny', 'return', 'trace: unreachable']
                      - 'trace: after'
                """);
        List<String> trace = new ArrayList<>();
        MenuRegistry registry = new MenuRegistry();
        registry.registerActionType(ActionType.simple(ActionKeys.of("test", "trace"), ActionRole.CUSTOM, (_, payload) -> trace.add(payload)));
        GuiReactionCompiler.ClickTable plan = new GuiReactionCompiler.ClickTable(menu.icon('A').actions(), registry);
        assertEquals(EnumSet.of(ClickType.SHIFT_LEFT, ClickType.SHIFT_RIGHT), GuiReactionCompiler.mapClickTypes("shift-left;shift_right"));
        assertTrue(GuiReactionCompiler.mapClickTypes("right,misspelled").isEmpty());
        assertTrue(MenuCondition.compile("{click} == SHIFT_LEFT")
                .test(null, MenuSession.EMPTY, -1, null, ClickType.SHIFT_LEFT));
        assertEquals(ActionResult.STOP, GuiReactionCompiler.execute(plan.actions(ClickType.SHIFT_RIGHT),
                null, null, MenuSession.EMPTY, registry));
        assertEquals(List.of("common", "deny"), trace);
        trace.clear();
        assertEquals(ActionResult.CONTINUE, GuiReactionCompiler.execute(plan.actions(ClickType.SHIFT_LEFT),
                null, null, MenuSession.builder().var("flag", true).build(), registry));
        assertEquals(List.of("common", "yes", "after"), trace);

        assertTrue(MenuCondition.compile("chance:100%").test(null, MenuSession.EMPTY));
        assertFalse(MenuCondition.compile("chance:0%").test(null, MenuSession.EMPTY));
    }

    @Test
    void delayedReactionContinuesAtTheOuterChainOnTheEntityScheduler() {
        AtomicReference<Runnable> resume = new AtomicReference<>();
        EntityScheduler scheduler = proxy(EntityScheduler.class, (obj, method, args) -> {
            if (method.getName().equals("runDelayed")) {
                assertEquals(2L, args[3]);
                Consumer<?> task = (Consumer<?>) args[1];
                resume.set(() -> task.accept(null));
            }
            return null;
        });
        Player viewer = proxy(Player.class, (obj, method, args) -> scheduler);
        Plugin plugin = proxy(Plugin.class, (obj, method, args) -> method.getName().equals("isEnabled"));
        MenuRegistry registry = new MenuRegistry(plugin);
        List<String> trace = new ArrayList<>();
        registry.registerAction("trace", ctx -> { trace.add(ctx.arg(0)); });
        com.aether.action.ReactionPlan code = GuiReactionCompiler.compile(List.of(
                new ReactionSpec.Conditional("true", List.of(
                        new ReactionSpec.ActionLine("call: trace before"),
                        new ReactionSpec.ActionLine("delay: 2"),
                        new ReactionSpec.ActionLine("call: trace after")), List.of()),
                new ReactionSpec.ActionLine("call: trace outer")), registry);

        assertTrue(GuiReactionCompiler.execute(code, null, viewer, MenuSession.EMPTY, registry).suspended());
        assertEquals(List.of("before"), trace);
        resume.get().run();
        assertEquals(List.of("before", "after", "outer"), trace);
    }

    @Test
    void slotStateExpiresClearsAndRejectsFrozenSlots() {
        List<Integer> updated = new ArrayList<>();
        List<Runnable> timeouts = new ArrayList<>();
        AtomicInteger cancellations = new AtomicInteger();
        AtomicLong clock = new AtomicLong();
        SlotStateController state = new SlotStateController(slot -> slot == 9, updated::add,
                (seconds, expire) -> {
                    timeouts.add(expire);
                    return cancellations::incrementAndGet;
                }, clock::get);

        assertFalse(state.set(9, "blocked", 5, null));
        assertTrue(state.set(3, "first", 5, null));
        assertNull(state.at(2));
        assertTrue(state.set(4, "delete", 2, "entry"));
        assertTrue(state.isEntry(4, "entry"));
        assertFalse(state.isEntry(4, "replacement"));
        assertEquals(List.of(3, 3, 4), updated);
        timeouts.getFirst().run();
        assertEquals("delete", state.at(4).name());
        assertTrue(MenuCondition.compile("{state} == delete && {state.seconds} == 2")
                .test(null, MenuSession.EMPTY, 4, state, null));
        clock.addAndGet(2_000_000_000L);
        assertNull(state.at(4));
        timeouts.get(1).run();
        assertEquals(List.of(3, 3, 4, 4), updated);

        assertTrue(state.set(4, "persist", 0, null));
        clock.addAndGet(60_000_000_000L);
        assertEquals("persist", state.at(4).name());
        state.clearOther(4);
        assertNotNull(state.at(4));
        state.clearOther(5);
        assertNull(state.at(4));
        assertTrue(state.set(4, "close", 2, null));
        state.dispose();
        assertNull(state.at(4));
        assertEquals(3, cancellations.get());
    }

    @Test
    void nativePageAndLayoutActionsClearTheWindowState() {
        MenuSession session = MenuSession.builder().build();
        var page = Page.of(List.of("first", "second"), 1);
        session.bindPage(null, page);
        var tab = SparrowWindows.lazyTabs(Map.of("a", () -> Pane.empty(9, 1), "b", () -> Pane.empty(9, 1)), "a");
        session.bindTab(null, tab);
        Player viewer = viewer();
        Window window = proxy(Window.class, (obj, method, args) -> switch (method.getName()) {
            case "data" -> session;
            case "isOpen" -> true;
            case "frozenAt" -> false;
            default -> null;
        });
        ItemStack cursor = new ItemStack() {
            @Override
            public ItemStack clone() {
                return this;
            }
        };
        ItemClick click = new ItemClick(viewer, ClickType.LEFT, window, cursor, 4);
        MenuRegistry registry = new MenuRegistry();
        com.aether.action.Action state = GuiReactionCompiler.compileAction("state: marked persist", registry);

        assertEquals(ActionResult.CONTINUE, GuiReactionCompiler.executeAction(state, click, viewer, session, registry));
        assertEquals("marked", session.slotState().at(4).name());
        assertEquals(ActionResult.CONTINUE, GuiReactionCompiler.executeAction(
                GuiReactionCompiler.compileAction("page: next", registry), click, viewer, session, registry));
        assertEquals(1, page.page().get());
        assertNull(session.slotState().at(4));

        GuiReactionCompiler.executeAction(state, click, viewer, session, registry);
        assertEquals(ActionResult.CONTINUE, GuiReactionCompiler.executeAction(
                GuiReactionCompiler.compileAction("tab: b", registry), click, viewer, session, registry));
        assertEquals("b", tab.selected().get());
        assertNull(session.slotState().at(4));
    }

    @Test
    void liveVarsAreReusedAcrossConditionsAndRenderingInOneFrame() {
        AtomicInteger calls = new AtomicInteger();
        MenuSession parent = MenuSession.builder().liveVars((viewer, vars) -> {
            calls.incrementAndGet();
            vars.var("balance", 12).var("flag", true);
        }).build();
        Player viewer = viewer();
        MenuCondition condition = MenuCondition.compile("{balance} > 10 && {flag}");
        PlaceholderEvalScope.run(() -> {
            for (int i = 0; i < 28; i++) {
                MenuSession entry = parent.child().build();
                assertTrue(condition.test(viewer, entry));
                entry.resolveRender(viewer);
            }
            assertEquals(1, calls.get());
        });
        assertTrue(condition.test(viewer, parent));
        assertEquals(3, calls.get());
    }

    @Test
    void separateSparrowSlotCallbacksShareLiveVarsForTheViewerTick() {
        AtomicInteger tick = new AtomicInteger(10);
        AtomicInteger calls = new AtomicInteger();
        Player viewer = viewer(tick);
        MenuSession session = MenuSession.builder().liveVars((player, vars) -> {
            calls.incrementAndGet();
            vars.var("price", tick.get());
        }).build();

        for (int slot = 0; slot < 28; slot++) {
            session.withRenderScope(viewer, () -> {
                assertEquals("10", session.resolveConditionValue("price", viewer));
                session.resolveRender(viewer);
                return null;
            });
        }
        assertEquals(1, calls.get());
        Player other = viewer(new AtomicInteger(10));
        session.withRenderScope(other, () -> {
            session.resolveRender(other);
            return null;
        });
        assertEquals(2, calls.get());
        tick.incrementAndGet();
        session.withRenderScope(viewer, () -> {
            assertEquals("11", session.resolveConditionValue("price", viewer));
            return null;
        });
        assertEquals(3, calls.get());
    }

    @Test
    void tenSlotCallbacksShareTheCompiledConditionValueForOneTick() {
        AtomicInteger tick = new AtomicInteger(10);
        AtomicInteger calls = new AtomicInteger();
        Player viewer = viewer(tick);
        MenuSession session = MenuSession.builder().build();
        MenuCondition condition = MenuCondition.compile("%vault_eco_balance% >= 1000");
        com.aether.text.placeholder.ExternalPlaceholderBackend backend = (target, id, params) -> {
            calls.incrementAndGet();
            return tick.get() == 10 ? "2500" : "500";
        };
        com.aether.text.AetherText.withPlaceholderBackend(backend, () -> {
            for (int slot = 0; slot < 10; slot++) {
                assertTrue(session.withRenderScope(viewer, () -> condition.test(viewer, session)));
            }
            assertEquals(1, calls.get());
            tick.incrementAndGet();
            assertFalse(session.withRenderScope(viewer, () -> condition.test(viewer, session)));
            assertEquals(2, calls.get());
            return null;
        });
    }

    @Test
    void positionalDialogActionsInheritEntryContextAndShareChestFallback() {
        ContextKey<String> entry = ContextKey.of("entry", String.class);
        Player viewer = viewer();
        AtomicReference<Object[]> shown = new AtomicReference<>();
        DialogPresenter adapter = proxy(DialogPresenter.class, (obj, method, args) -> {
            if (method.getName().equals("showConfirm")) shown.set(args);
            return null;
        });
        MenuRegistry registry = new MenuRegistry(proxy(Plugin.class, (obj, method, args) -> null)).bindDialogPresenter(adapter);
        List<String> trace = new ArrayList<>();
        registry.registerAction("shop:buy", ctx -> {
            trace.add(ctx.require(entry) + " " + ctx.arg(0));
            return ActionResult.CONTINUE;
        }, entry);
        registry.registerAction("cancelled", ctx -> { trace.add("cancel"); });
        CompiledMenu menu = registry.compile(parse("confirm", """
                title: '{1}'
                render-type: dialog
                dialog:
                  body: '{2}'
                  destructive-if: '{3} == danger'
                layout: ['####I####', '##Y###N##', '#########']
                icons:
                  Y:
                    display: {name: 'Yes'}
                    actions: ['back', 'call: {0}']
                  N:
                    display: {name: 'No'}
                    actions: 'call: cancelled'
                """));
        assertEquals(List.of(), registry.validateMenus());
        MenuSession caller = MenuSession.builder().attr(entry, "flower").var("player", "Target Name").var("price", 25).build();
        com.aether.action.Action open = GuiReactionCompiler.compileAction("open: confirm 'shop:buy 25%' 'Buy Flower' 'For {player} at {price}' danger", registry);
        assertEquals(ActionResult.CONTINUE, GuiReactionCompiler.executeAction(open, null, viewer, caller, registry));
        Object[] show = shown.get();
        assertEquals("Buy Flower", PlainTextComponentSerializer.plainText().serialize((Component) show[2]));
        assertEquals("For Target Name at 25", PlainTextComponentSerializer.plainText().serialize((Component) show[3]));
        ((Runnable) show[7]).run();
        ((DialogPresenter.DialogOptions) show[6]).onCancel().run();
        assertEquals(List.of("flower 25%"), trace);

        GuiReactionCompiler.executeAction(open, null, viewer, caller, registry);
        ((DialogPresenter.DialogOptions) shown.get()[6]).onCancel().run();
        assertEquals(List.of("flower 25%", "cancel"), trace);

        // Dialog cancel with 'back' reopens parent window; confirm with 'back' + 'call: {0}' does not race parent.open()
        AtomicInteger parentReopened = new AtomicInteger();
        Window dialogParent = proxy(Window.class, (obj, method, args) -> switch (method.getName()) {
            case "open" -> {
                parentReopened.incrementAndGet();
                yield CompletableFuture.completedFuture(null);
            }
            case "navigate" -> CompletableFuture.completedFuture(null);
            default -> null;
        });
        CompiledMenu backConfirm = registry.compile(parse("confirm-back", """
                title: '{1}'
                render-type: dialog
                dialog:
                  body: '{2}'
                layout: ['####I####', '##Y###N##', '#########']
                icons:
                  Y:
                    display: {name: 'Yes'}
                    actions: ['back', 'call: {0}']
                  N:
                    display: {name: 'No'}
                    actions: ['back']
                """));
        shown.set(null);
        backConfirm.openOrNavigateRaw(dialogParent, viewer, caller.child().args(List.of("shop:buy 10%", "T", "B")).build());
        ((DialogPresenter.DialogOptions) shown.get()[6]).onCancel().run();
        assertEquals(1, parentReopened.get());

        shown.set(null);
        trace.clear();
        backConfirm.openOrNavigateRaw(dialogParent, viewer, caller.child().args(List.of("shop:buy 10%", "T", "B")).build());
        ((Runnable) shown.get()[7]).run();
        assertEquals(1, parentReopened.get());
        assertEquals(List.of("flower 10%"), trace);


    }

    @Test
    void stateVariantsRetainSharedPane() {
        CompiledMenu menu = new MenuRegistry().compile(parse("shared", """
                layout: ['####A####']
                icons:
                  '#':
                    display: {material: STONE}
                  A:
                    actions: 'state: yes persist'
                    icons:
                    - condition: '{state} == yes'
                      display: {material: PAPER}
                      actions: 'clear_state'
                """));
        assertEquals(CompiledMenu.PaneSharingMode.SHARED_PANE, menu.sharingMode());
    }

    @Test
    void legacyConfirmBlocksAreRejectedBeforeTheirActionsCanRun() {
        assertThrows(IllegalArgumentException.class, () -> parse("legacy", """
                layout: ['AAAAAAAAA']
                icons:
                  A:
                    confirm: {mode: inline}
                    actions: 'call: delete'
                """));
    }

    private static MenuSpec parse(String id, String yaml) {
        var manager = ConfigManager.builder().format(YamlFormat.create()).build();
        var diagnostics = new ConfigDiagnostics();
        var section = manager.parseSection(id + ".yml", new StringReader(yaml), diagnostics);
        assertFalse(diagnostics.hasErrors(), diagnostics::formatAll);
        return MenuParser.parse(id, section);
    }

    private static Player viewer() {
        return viewer(new AtomicInteger());
    }

    private static Player viewer(AtomicInteger tick) {
        UUID id = UUID.randomUUID();
        return proxy(Player.class, (obj, method, args) -> switch (method.getName()) {
            case "getName" -> "Viewer";
            case "getTicksLived" -> tick.get();
            case "getUniqueId" -> id;
            case "isOnline" -> true;
            case "locale" -> Locale.US;
            default -> null;
        });
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
}
