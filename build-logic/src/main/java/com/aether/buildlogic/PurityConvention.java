package com.aether.buildlogic;

import org.gradle.api.GradleException;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.artifacts.ProjectDependency;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Compile-time architecture purity guard applied at a plugin's root project.
 * Enforces:
 * <ul>
 *   <li>P1: {@code :api} never depends on or imports internal modules ({@code :engine}, {@code :core}, {@code :content}, {@code :plugin}).</li>
 *   <li>P2: {@code :content} / addons never depend on or import {@code :engine}, {@code :core}, or {@code :plugin}.</li>
 *   <li>P3: Business plugins never import relocated {@code net.momirealms.sparrow.*}.</li>
 *   <li>P4: Business plugins never mutate global {@code AetherText.setPlugin(...)} or {@code AetherText.setPalette(...)}.</li>
 * </ul>
 */
public final class PurityConvention implements Plugin<Project> {

    @Override
    public void apply(Project root) {
        var ext = root.getExtensions().create("aetherPurity", AetherPurityExtension.class);
        ext.getApiProject().convention(":api");
        ext.getInternalProjects().convention(List.of(":engine", ":core", ":content", ":plugin"));
        ext.getContentProjects().convention(List.of(":content"));
        ext.getForbiddenApiImportPrefixes().convention(List.of());
        ext.getForbiddenContentImportPrefixes().convention(List.of());
        ext.getForbidGlobalAetherTextMutation().convention(true);
        ext.getForbidDirectSparrowImport().convention(true);

        var verifyPurity = root.getTasks().register("verifyPurity", task -> {
            task.setGroup("verification");
            task.setDescription("Enforces Aether 2.0 compile-time architecture purity boundaries.");
            task.doLast(ignored -> {
                List<String> violations = new ArrayList<>();

                // P1: :api isolation
                Project api = root.findProject(ext.getApiProject().get());
                if (api != null) {
                    Set<String> forbidden = Set.copyOf(ext.getInternalProjects().get());
                    checkProjectDeps(api, forbidden, ":api", violations);
                    checkImports(root.getProjectDir(), api.file("src/main/java"),
                            ext.getForbiddenApiImportPrefixes().get(), ":api", violations);
                }

                // P2: :content & :addons:* dogfood SPI isolation
                Set<String> engineAndPlugin = Set.of(":engine", ":core", ":plugin");
                List<Project> contentTargets = new ArrayList<>();
                for (String cp : ext.getContentProjects().get()) {
                    Project found = root.findProject(cp);
                    if (found != null) contentTargets.add(found);
                }
                Project addonsRoot = root.findProject(":addons");
                if (addonsRoot != null) {
                    contentTargets.addAll(addonsRoot.getChildProjects().values());
                }
                for (Project content : contentTargets) {
                    checkProjectDeps(content, engineAndPlugin, content.getPath(), violations);
                    checkImports(root.getProjectDir(), content.file("src/main/java"),
                            ext.getForbiddenContentImportPrefixes().get(), content.getPath(), violations);
                }

                // P3 & P4 across all subprojects' main Java sources
                boolean forbidSparrow = ext.getForbidDirectSparrowImport().get();
                boolean forbidGlobalText = ext.getForbidGlobalAetherTextMutation().get();
                for (Project sub : root.getSubprojects()) {
                    File src = sub.file("src/main/java");
                    if (!src.isDirectory()) continue;
                    scanSourceRules(root.getProjectDir(), src, forbidSparrow, forbidGlobalText, violations);
                }

                if (!violations.isEmpty()) {
                    throw new GradleException("Aether 2.0 architecture purity violation(s) in " + root.getName() + ":\n  "
                            + String.join("\n  ", violations));
                }
            });
        });

        root.getTasks().matching(t -> t.getName().equals("check")).configureEach(c -> c.dependsOn(verifyPurity));
        root.subprojects(sub -> {
            if (sub.getPath().equals(":plugin")) {
                sub.afterEvaluate(p -> p.getTasks().matching(t -> t.getName().equals("check"))
                        .configureEach(c -> c.dependsOn(verifyPurity)));
            }
        });
    }

    private static final Set<String> MAIN_CONFIGS = Set.of("api", "implementation", "compileOnly", "compileOnlyApi", "runtimeOnly");

    private static void checkProjectDeps(Project target, Set<String> forbidden, String label, List<String> violations) {
        target.getConfigurations().forEach(cfg -> {
            if (!MAIN_CONFIGS.contains(cfg.getName())) return;
            cfg.getDependencies().withType(ProjectDependency.class, dep -> {
                if (forbidden.contains(dep.getPath())) {
                    violations.add(label + " must not depend on " + dep.getPath() + " (configuration: " + cfg.getName() + ")");
                }
            });
        });
    }

    private static void checkImports(File rootDir, File srcDir, List<String> forbiddenPrefixes, String label, List<String> violations) {
        if (!srcDir.isDirectory() || forbiddenPrefixes.isEmpty()) return;
        for (Path file : javaFiles(srcDir)) {
            List<String> lines = readLines(file);
            for (int i = 0; i < lines.size(); i++) {
                String trimmed = lines.get(i).trim();
                if (!trimmed.startsWith("import ")) continue;
                String target = trimmed.substring(7).replaceFirst("^static\\s+", "").trim();
                if (target.endsWith(";")) target = target.substring(0, target.length() - 1);
                for (String prefix : forbiddenPrefixes) {
                    if (target.startsWith(prefix)) {
                        violations.add(label + " forbidden import " + rel(rootDir, file) + ":" + (i + 1) + " -> " + target);
                    }
                }
            }
        }
    }

    private static void scanSourceRules(File rootDir, File srcDir, boolean forbidSparrow, boolean forbidGlobalText, List<String> violations) {
        if (!forbidSparrow && !forbidGlobalText) return;
        for (Path file : javaFiles(srcDir)) {
            List<String> lines = readLines(file);
            for (int i = 0; i < lines.size(); i++) {
                String trimmed = lines.get(i).trim();
                if (forbidSparrow && !trimmed.startsWith("//") && !trimmed.startsWith("*")
                        && trimmed.contains("net.momirealms.sparrow.")) {
                    violations.add("Direct sparrow-ui reference forbidden (use aether-gui) at " + rel(rootDir, file) + ":" + (i + 1));
                }
                if (forbidGlobalText && !trimmed.startsWith("//") && !trimmed.startsWith("*")) {
                    if (trimmed.contains("AetherText.setPlugin(") || trimmed.contains("AetherText.setPalette(")) {
                        violations.add("Global AetherText mutation forbidden in business plugin at " + rel(rootDir, file) + ":" + (i + 1));
                    }
                }
            }
        }
    }

    private static List<Path> javaFiles(File dir) {
        try (Stream<Path> walk = Files.walk(dir.toPath())) {
            return walk.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".java")).toList();
        } catch (IOException ex) {
            throw new GradleException("Failed scanning " + dir, ex);
        }
    }

    private static List<String> readLines(Path file) {
        try {
            return Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new GradleException("Failed reading " + file, ex);
        }
    }

    private static String rel(File rootDir, Path file) {
        return rootDir.toPath().relativize(file).toString().replace('\\', '/');
    }
}
