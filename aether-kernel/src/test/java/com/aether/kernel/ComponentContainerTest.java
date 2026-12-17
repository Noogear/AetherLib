package com.aether.kernel;

import org.bukkit.plugin.ServicePriority;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

final class ComponentContainerTest {

    interface SampleService {
        String id();
    }

    @Test
    void hierarchicalResolutionAndPriorityMultiBindingsWorkWithFallbackOnClose() {
        try (var root = ComponentContainer.standalone("root")) {
            var low = root.register(SampleService.class, () -> "core", ServicePriority.Lowest, "core");
            var child = root.createChild("plugin", null);
            var high = child.register(SampleService.class, () -> "override", ServicePriority.High, "plugin");

            assertEquals("override", child.get(SampleService.class).id());
            assertEquals("core", root.get(SampleService.class).id());
            assertEquals(List.of("override", "core"),
                    child.findAll(SampleService.class).stream().map(SampleService::id).toList());

            high.close();
            assertEquals("core", child.get(SampleService.class).id());

            low.close();
            assertTrue(child.find(SampleService.class).isEmpty());
        }
    }

    @Test
    void multiPhaseStartupOrderAndPartialFailureLifoRollback() {
        List<String> events = new ArrayList<>();
        List<Throwable> errors = new ArrayList<>();

        class First implements ComponentLifecycle.Loadable, ComponentLifecycle.Enableable,
                ComponentLifecycle.PostEnableable, ComponentLifecycle.Disposable {
            @Override public void load(ComponentContext ctx) {
                events.add("load:first");
                ctx.register(SampleService.class, () -> "from-first");
                ctx.onClose(() -> events.add("scope:first"));
            }
            @Override public void enable(ComponentContext ctx) { events.add("enable:first"); }
            @Override public void postEnable(ComponentContext ctx) { events.add("post:first"); }
            @Override public void disable() { events.add("disable:first"); }
        }

        class Second implements ComponentLifecycle.Loadable, ComponentLifecycle.Enableable, ComponentLifecycle.Disposable {
            @Override public void load(ComponentContext ctx) {
                events.add("load:second:" + ctx.get(SampleService.class).id());
                ctx.onClose(() -> events.add("scope:second"));
            }
            @Override public void enable(ComponentContext ctx) {
                events.add("enable:second");
                throw new IllegalStateException("boom during enable");
            }
            @Override public void disable() {
                events.add("disable:second");
                throw new RuntimeException("disable error isolated");
            }
        }

        var container = ComponentContainer.root("test", null, null, errors::add);
        assertThrows(IllegalStateException.class, () -> container.start(List.of(new First(), new Second())));
        assertEquals(List.of(
                "load:first",
                "load:second:from-first",
                "enable:first",
                "enable:second",
                "disable:second",
                "scope:second",
                "disable:first",
                "scope:first"
        ), events);
        assertEquals(1, errors.size());
        assertTrue(container.isClosed());
    }

    @Test
    void twoPhaseReloadAbortsOnStage1AndRollsBackOnStage2Failure() {
        List<String> log = new ArrayList<>();
        AtomicBoolean failPrepare = new AtomicBoolean(true);
        AtomicBoolean failCommit = new AtomicBoolean(false);

        class CompA implements ComponentLifecycle.ReloadableComponent {
            @Override public ReloadPrepared prepareReload() {
                return ReloadPrepared.of(
                        () -> log.add("commit:A"),
                        () -> log.add("rollback:A"),
                        () -> log.add("after:A")
                );
            }
        }
        class CompB implements ComponentLifecycle.ReloadableComponent {
            @Override public ReloadPrepared prepareReload() {
                if (failPrepare.get()) throw new IllegalArgumentException("bad config");
                return ReloadPrepared.of(
                        () -> {
                            log.add("commit:B");
                            if (failCommit.get()) throw new IllegalStateException("swap failed");
                        },
                        () -> log.add("rollback:B"),
                        () -> log.add("after:B")
                );
            }
        }

        try (var container = ComponentContainer.standalone("reload-test")) {
            container.start(List.of(new CompA(), new CompB()));

            // Stage 1 failure -> zero commits
            ReloadReport r1 = container.reloader().reloadSync();
            assertInstanceOf(ReloadReport.Failure.class, r1);
            assertEquals("CompB", ((ReloadReport.Failure) r1).failedModuleId());
            assertTrue(log.isEmpty());

            // Stage 2 failure -> rollback A
            failPrepare.set(false);
            failCommit.set(true);
            ReloadReport r2 = container.reloader().reloadSync();
            assertInstanceOf(ReloadReport.Failure.class, r2);
            assertEquals(List.of("commit:A", "commit:B", "rollback:A"), log);

            // Success -> commit + afterCommit in order
            log.clear();
            failCommit.set(false);
            ReloadReport r3 = container.reloader().reloadSync();
            assertInstanceOf(ReloadReport.Success.class, r3);
            assertEquals(List.of("commit:A", "commit:B", "after:A", "after:B"), log);
            assertEquals(1L, container.reloader().reloadCount());
        }
    }
}
