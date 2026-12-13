package com.aether.buildlogic;

import org.gradle.api.GradleException;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.artifacts.ExternalModuleDependency;
import org.gradle.api.file.DuplicatesStrategy;
import org.gradle.api.tasks.bundling.Jar;
import org.gradle.language.jvm.tasks.ProcessResources;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Standard Paper/Folia Aether plugin packaging and descriptor/dependency verification convention.
 */
public final class PluginConvention implements Plugin<Project> {

    @Override
    public void apply(Project project) {
        project.getPluginManager().apply("com.aether.java25");

        var ext = project.getExtensions().create("aetherPlugin", AetherPluginExtension.class);
        ext.getPluginName().convention(project.getRootProject().getName());
        ext.getBundleProjects().convention(List.of());
        ext.getPaperApiVersion().convention("26.3");
        ext.getRequireFoliaSupported().convention(true);
        ext.getRequireAetherLib().convention(true);

        var bundled = project.getConfigurations().create("aetherPluginContents", cfg -> {
            cfg.setCanBeConsumed(false);
            cfg.setTransitive(false);
        });

        project.afterEvaluate(p -> {
            for (String path : ext.getBundleProjects().get()) {
                p.getDependencies().add(bundled.getName(), p.getDependencies().project(Map.of("path", path)));
            }

            String pluginName = ext.getPluginName().get();
            String pluginVersion = p.getVersion().toString();
            String requiredApi = ext.getPaperApiVersion().get();
            boolean requireFolia = ext.getRequireFoliaSupported().get();
            boolean requireLib = ext.getRequireAetherLib().get();

            p.getTasks().named("processResources", ProcessResources.class, task -> {
                task.setFilteringCharset("UTF-8");
                task.getInputs().property("version", pluginVersion);
                task.getInputs().property("paperApiVersion", requiredApi);
                task.filesMatching("paper-plugin.yml", details -> details.expand(Map.of("version", pluginVersion)));
                task.doLast(_t -> {
                    File descFile = new File(task.getDestinationDir(), "paper-plugin.yml");
                    if (!descFile.isFile()) {
                        throw new GradleException("Missing paper-plugin.yml in " + pluginName);
                    }
                    String descriptor;
                    try {
                        descriptor = Files.readString(descFile.toPath(), StandardCharsets.UTF_8);
                    } catch (IOException ex) {
                        throw new GradleException("Failed reading paper-plugin.yml in " + pluginName, ex);
                    }
                    boolean hasApi = Pattern.compile("(?m)^api-version:\\s*['\"]" + Pattern.quote(requiredApi) + "['\"]\\s*$")
                            .matcher(descriptor).find();
                    if (!hasApi) {
                        throw new GradleException("Invalid api-version (expected '" + requiredApi + "') in " + pluginName + "/paper-plugin.yml");
                    }
                    if (requireFolia && !Pattern.compile("(?m)^folia-supported:\\s*true\\s*$").matcher(descriptor).find()) {
                        throw new GradleException("Missing 'folia-supported: true' in " + pluginName + "/paper-plugin.yml");
                    }
                    if (requireLib) {
                        boolean hasAetherLib = Pattern.compile("(?m)^\\s*AetherLib:").matcher(descriptor).find();
                        boolean hasJoin = Pattern.compile("(?s)AetherLib:.*?join-classpath:\\s*true").matcher(descriptor).find();
                        if (!hasAetherLib || !hasJoin) {
                            throw new GradleException("Missing AetherLib join-classpath: true dependency in " + pluginName + "/paper-plugin.yml");
                        }
                    }
                });
            });

            p.getTasks().named("jar", Jar.class, jar -> {
                jar.getArchiveBaseName().set(pluginName);
                jar.setDuplicatesStrategy(DuplicatesStrategy.FAIL);
                jar.setPreserveFileTimestamps(false);
                jar.setReproducibleFileOrder(true);
                jar.from(bundled.getElements().map(files -> files.stream()
                        .map(f -> p.zipTree(f.getAsFile())).toList()));
                jar.exclude("META-INF/MANIFEST.MF");
            });

            if (requireLib) {
                var verifyDeps = p.getTasks().register("verifyRuntimeDependencies", task -> {
                    task.setGroup("verification");
                    task.setDescription("Ensures shared AetherLib runtime modules are declared compileOnly, not implementation/api.");
                    task.doLast(_t -> {
                        List<String> violations = new ArrayList<>();
                        for (String cfgName : List.of("implementation", "api", "runtimeOnly")) {
                            var cfg = p.getConfigurations().findByName(cfgName);
                            if (cfg == null) continue;
                            for (var dep : cfg.getDependencies()) {
                                if (dep instanceof ExternalModuleDependency extDep
                                        && "com.aether".equals(extDep.getGroup())
                                        && extDep.getName().startsWith("aether-")) {
                                    violations.add(cfgName + " -> " + extDep.getGroup() + ":" + extDep.getName());
                                }
                            }
                        }
                        if (!violations.isEmpty()) {
                            throw new GradleException(pluginName + " must declare AetherLib dependencies as compileOnly (provided by AetherLib join-classpath):\n  "
                                    + String.join("\n  ", violations));
                        }
                    });
                });
                p.getTasks().named("check", check -> check.dependsOn(verifyDeps));
            }
        });
    }
}
