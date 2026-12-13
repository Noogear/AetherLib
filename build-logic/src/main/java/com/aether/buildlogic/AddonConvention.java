package com.aether.buildlogic;

import org.gradle.api.GradleException;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.tasks.bundling.Jar;
import org.gradle.language.jvm.tasks.ProcessResources;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Standard Aether addon JAR packaging and addon.yml verification convention.
 */
public final class AddonConvention implements Plugin<Project> {

    @Override
    public void apply(Project project) {
        project.getPluginManager().apply("com.aether.java25");

        var ext = project.getExtensions().create("aetherAddon", AetherAddonExtension.class);
        ext.getArchiveName().convention(project.getName());
        ext.getValidateManifest().convention(true);

        project.afterEvaluate(p -> {
            String archiveName = ext.getArchiveName().get();
            String version = p.getVersion().toString();
            boolean validate = ext.getValidateManifest().get();

            p.getTasks().named("processResources", ProcessResources.class, task -> {
                task.setFilteringCharset("UTF-8");
                task.getInputs().property("version", version);
                task.filesMatching("addon.yml", details -> details.expand(Map.of("version", version)));
                if (validate) {
                    task.doLast(ignored -> {
                        File manifest = new File(task.getDestinationDir(), "addon.yml");
                        if (!manifest.isFile()) {
                            return;
                        }
                        String text;
                        try {
                            text = Files.readString(manifest.toPath(), StandardCharsets.UTF_8);
                        } catch (IOException ex) {
                            throw new GradleException("Failed reading addon.yml in " + p.getPath(), ex);
                        }
                        for (String key : new String[]{"id", "main", "version"}) {
                            if (!Pattern.compile("(?m)^" + key + "\\s*:").matcher(text).find()) {
                                throw new GradleException("Missing required key '" + key + "' in " + p.getPath() + "/addon.yml");
                            }
                        }
                    });
                }
            });

            p.getTasks().named("jar", Jar.class, jar -> {
                jar.getArchiveBaseName().set(archiveName);
                jar.setPreserveFileTimestamps(false);
                jar.setReproducibleFileOrder(true);
            });
        });
    }
}
