package com.aether.extension;

import com.aether.kernel.ComponentContainer;
import com.aether.kernel.ComponentContext;
import com.aether.kernel.ComponentLifecycle;
import com.aether.runtime.ResourceScope;
import org.bukkit.plugin.ServicePriority;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class AetherExtensionTest {

    interface SampleService {
        String id();
    }

    @Test
    void addonManagerBindsChildComponentContainerLifecycleAndUnloadsCleanly(@TempDir Path tmp) throws Exception {
        Path emptyJar = resourceJar(tmp, "sample-addon", Map.of("addon.yml", "id: sample"));
        List<String> events = new ArrayList<>();
        try (var parent = ComponentContainer.standalone("host");
             var manager = new AddonManager<SampleAddon>(getClass().getClassLoader(), parent, List.of(), List.of(), null)) {
            parent.register(SampleService.class, () -> "host-svc", ServicePriority.Lowest, "host");
            var manifest = new AddonManifest("sample", "Sample", "1.0", "1.0", "SampleAddon", List.of(), List.of(), List.of());
            var failures = manager.loadAll(
                    List.of(new AddonManager.DiscoveryEntry(manifest, emptyJar)),
                    Set.of(),
                    (_, _) -> new SampleAddon(events)
            );
            assertTrue(failures.isEmpty());
            assertEquals("addon-svc", parent.get(SampleService.class).id());
            assertEquals(List.of("load:host-svc", "enable", "post"), events);

            assertTrue(manager.unload("sample"));
            assertEquals("host-svc", parent.get(SampleService.class).id());
            assertEquals(List.of("load:host-svc", "enable", "post", "disable", "scope-close"), events);
        }
    }

    static final class SampleAddon implements AddonManager.ManagedAddon,
            ComponentLifecycle.Loadable, ComponentLifecycle.Enableable,
            ComponentLifecycle.PostEnableable, ComponentLifecycle.Disposable {
        private final List<String> events;
        SampleAddon(List<String> events) { this.events = events; }
        @Override public void load(ComponentContext ctx) {
            events.add("load:" + ctx.get(SampleService.class).id());
            ctx.registerInParent(SampleService.class, () -> "addon-svc", ServicePriority.High);
            ctx.onClose(() -> events.add("scope-close"));
        }
        @Override public void enable(ComponentContext ctx) { events.add("enable"); }
        @Override public void postEnable(ComponentContext ctx) { events.add("post"); }
        @Override public void disable() { events.add("disable"); }
    }

    @Test
    void operationResultAndErrorCodeCarrySourceAndParams() {
        ErrorCode code = ErrorCode.of("aethersky", "insufficient_funds");
        assertEquals("aethersky:insufficient_funds", code.asString());

        OperationResult<Integer> failed = OperationResult.fail(code, "as-economy", Map.of("cost", "500"), null);
        assertTrue(failed.isFailure());
        assertEquals("as-economy", failed.deniedBySource());
        assertEquals("500", failed.params().get("cost"));
        assertEquals(code, failed.map(Object::toString).errorCode());

        OperationResult<Integer> ok = OperationResult.ok(42);
        assertTrue(ok.success());
        assertEquals("42", ok.map(Object::toString).value());
    }

    @Test
    void resourceScopeClosesInLifoOrderAndContinuesOnError() {
        List<String> order = new ArrayList<>();
        List<Throwable> errors = new ArrayList<>();
        try (var container = ComponentContainer.standalone("scope-test")) {
            ResourceScope scope = new ResourceScope(errors::add);
            scope.onClose(() -> order.add("first"));
            scope.onClose(() -> {
                order.add("failing");
                throw new IllegalStateException("boom");
            });
            scope.track(container.register(SampleService.class, () -> "svc", ServicePriority.Normal, "demo"));
            scope.onClose(() -> order.add("last"));

            assertTrue(container.find(SampleService.class).isPresent());
            scope.close();
            scope.close(); // idempotent

            assertEquals(List.of("last", "failing", "first"), order);
            assertEquals(1, errors.size());
            assertTrue(container.find(SampleService.class).isEmpty());
            assertTrue(scope.isClosed());
        }
    }

    @Test
    void dependencyGraphSorterHandlesHardSoftExternalMissingAndCyclic() {
        AddonManifest base = new AddonManifest("base", "Base", "1.0", "1.0", "BaseMain", List.of("external-plugin"), List.of(), List.of());
        AddonManifest mid = new AddonManifest("mid", "Mid", "1.0", "1.0", "MidMain", List.of("base"), List.of("optional-absent"), List.of());
        AddonManifest top = new AddonManifest("top", "Top", "1.0", "1.0", "TopMain", List.of(), List.of("mid"), List.of());
        AddonManifest broken = new AddonManifest("broken", "Broken", "1.0", "1.0", "BrokenMain", List.of("missing"), List.of(), List.of());
        AddonManifest cycA = new AddonManifest("cyc-a", "A", "1.0", "1.0", "AMain", List.of("cyc-b"), List.of(), List.of());
        AddonManifest cycB = new AddonManifest("cyc-b", "B", "1.0", "1.0", "BMain", List.of("cyc-a"), List.of(), List.of());

        var result = DependencyGraphSorter.sortManifests(
                List.of(top, mid, base, broken, cycA, cycB),
                Set.of("external-plugin")
        );

        assertEquals(List.of("base", "mid", "top"), result.ordered().stream().map(AddonManifest::id).toList());
        assertTrue(result.rejectedWithReason().containsKey("broken"));
        assertTrue(result.rejectedWithReason().containsKey("cyc-a"));
        assertTrue(result.rejectedWithReason().containsKey("cyc-b"));

        assertTrue(base.isApiCompatible("1.2"));
        assertFalse(new AddonManifest("x", "X", "1.0", "1.3", "XMain", List.of(), List.of(), List.of()).isApiCompatible("1.2"));
        assertFalse(new AddonManifest("y", "Y", "1.0", "2.0", "YMain", List.of(), List.of(), List.of()).isApiCompatible("1.2"));
    }

    @Test
    void dagAddonClassLoaderDelegatesExplicitDependenciesAndBlocksHostInternals(@TempDir Path tmp) throws Exception {
        Path jarA = compileToJar(tmp, "addonA", Map.of(
                "demo/addona/SharedApi.java",
                """
                package demo.addona;
                public final class SharedApi {
                    public static String greet(String name) { return "Hello " + name; }
                }
                """
        ), List.of());

        Path jarB = compileToJar(tmp, "addonB", Map.of(
                "demo/addonb/ConsumerAddon.java",
                """
                package demo.addonb;
                import demo.addona.SharedApi;
                public final class ConsumerAddon {
                    public static String run() { return SharedApi.greet("World"); }
                }
                """
        ), List.of(jarA));

        Path jarC = compileToJar(tmp, "addonC", Map.of(
                "demo/addonc/IsolatedAddon.java",
                """
                package demo.addonc;
                public final class IsolatedAddon {
                    public static String ping() { return "ok"; }
                }
                """
        ), List.of());

        ClassLoader parent = getClass().getClassLoader();
        try (DagAddonClassLoader loaderA = new DagAddonClassLoader("addon-a", jarA, parent,
                List.of("com.aether.sky.core."), List.of("com.aether.sky.api."), List.of());
             DagAddonClassLoader loaderB = new DagAddonClassLoader("addon-b", jarB, parent,
                     List.of("com.aether.sky.core."), List.of("com.aether.sky.api."), List.of(loaderA));
             DagAddonClassLoader loaderC = new DagAddonClassLoader("addon-c", jarC, parent,
                     List.of("com.aether.sky.core."), List.of("com.aether.sky.api."), List.of())) {

            // Addon B declares dependency on Addon A -> resolves demo.addona.SharedApi cleanly
            Class<?> consumer = Class.forName("demo.addonb.ConsumerAddon", true, loaderB);
            assertEquals("Hello World", consumer.getMethod("run").invoke(null));

            // Addon C does NOT depend on Addon A -> isolated
            assertThrows(ClassNotFoundException.class, () -> Class.forName("demo.addona.SharedApi", true, loaderC));

            // Blocked internal package is rejected immediately
            assertThrows(ClassNotFoundException.class, () -> loaderB.loadClass("com.aether.sky.core.SecretCore"));
        }
    }

    @Test
    void addonResourcesFollowDagAndLocalSeedingCannotSeeDependenciesOrParent(@TempDir Path tmp) throws Exception {
        Path parentJar = resourceJar(tmp, "parent", Map.of("lang/en.yml", "parent", "lang/zh.yml", "parent",
                "core/private.txt", "blocked", "api/public.txt", "parent"));
        Path leafJar = resourceJar(tmp, "leaf", Map.of("lang/en.yml", "leaf", "dependency.yml", "leaf"));
        Path middleJar = resourceJar(tmp, "middle", Map.of("lang/en.yml", "middle"));
        Path rootJar = resourceJar(tmp, "root", Map.of("lang/en.yml", "root", "api/public.txt", "local"));
        try (var parent = new java.net.URLClassLoader(new java.net.URL[]{parentJar.toUri().toURL()}, null);
             var leaf = new DagAddonClassLoader("leaf", leafJar, parent, List.of("core"), List.of("api"), List.of());
             var middle = new DagAddonClassLoader("middle", middleJar, parent, List.of("core"), List.of("api"), List.of(leaf));
             var root = new DagAddonClassLoader("root", rootJar, parent, List.of("core"), List.of("api"), List.of(middle, leaf))) {
            leaf.addDependencyLoader(root);
            assertEquals("root", read(root.getResourceAsStream("/lang/en.yml")));
            assertEquals("leaf", read(root.getResourceAsStream("dependency.yml")));
            assertEquals("parent", read(root.getResourceAsStream("lang/zh.yml")));
            assertEquals("parent", read(root.getResourceAsStream("api/public.txt")));
            assertEquals("root", read(root.openLocalResource("lang/en.yml")));
            assertNull(root.openLocalResource("dependency.yml"));
            assertNull(root.findLocalResource("lang/zh.yml"));
            assertNull(root.getResource("core/private.txt"));
            assertNull(root.getResourceAsStream("core/private.txt"));
            assertFalse(root.getResources("core/private.txt").hasMoreElements());
            assertNull(root.getResource("absent"));
            var names = new ArrayList<String>();
            var resources = root.getResources("lang/en.yml");
            while (resources.hasMoreElements()) {
                var connection = resources.nextElement().openConnection();
                connection.setUseCaches(false);
                names.add(read(connection.getInputStream()));
            }
            assertEquals(List.of("root", "middle", "leaf", "parent"), names);
        }
    }

    private static String read(java.io.InputStream input) throws IOException {
        try (input) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Path resourceJar(Path root, String name, Map<String, String> entries) throws IOException {
        Path jar = root.resolve(name + ".jar");
        try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
            for (var entry : entries.entrySet()) {
                out.putNextEntry(new JarEntry(entry.getKey()));
                out.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return jar;
    }

    private static Path compileToJar(Path root, String name, Map<String, String> sources, List<Path> classpath) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "JDK javac required for classloader test");
        Path srcDir = root.resolve(name + "-src");
        Path classesDir = root.resolve(name + "-classes");
        Files.createDirectories(classesDir);

        List<String> args = new ArrayList<>();
        args.add("-d");
        args.add(classesDir.toString());
        if (!classpath.isEmpty()) {
            args.add("-cp");
            args.add(String.join(System.getProperty("path.separator"), classpath.stream().map(Path::toString).toList()));
        }
        for (Map.Entry<String, String> e : sources.entrySet()) {
            Path file = srcDir.resolve(e.getKey());
            Files.createDirectories(file.getParent());
            Files.writeString(file, e.getValue(), StandardCharsets.UTF_8);
            args.add(file.toString());
        }
        assertEquals(0, compiler.run(null, null, null, args.toArray(String[]::new)), "Failed to compile " + name);

        Path jarPath = root.resolve(name + ".jar");
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jarPath));
             var stream = Files.walk(classesDir)) {
            for (Path p : stream.filter(Files::isRegularFile).toList()) {
                String entryName = classesDir.relativize(p).toString().replace('\\', '/');
                jos.putNextEntry(new JarEntry(entryName));
                jos.write(Files.readAllBytes(p));
                jos.closeEntry();
            }
        }
        return jarPath;
    }
}
