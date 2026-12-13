package com.aether.buildlogic;

import java.util.List;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.artifacts.VersionCatalogsExtension;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.compile.JavaCompile;
import org.gradle.api.tasks.testing.Test;
import org.gradle.jvm.toolchain.JavaLanguageVersion;

public final class Java25Convention implements Plugin<Project> {
    @Override public void apply(Project project) {
        project.getPluginManager().apply("java-library");
        var java = project.getExtensions().getByType(JavaPluginExtension.class);
        java.getToolchain().getLanguageVersion().set(JavaLanguageVersion.of(25));
        project.getTasks().withType(JavaCompile.class).configureEach(task -> {
            var options = task.getOptions();
            options.getRelease().set(25);
            options.setEncoding("UTF-8");
            options.getCompilerArgs().addAll(List.of("-parameters", "-Xlint:unchecked", "-Xlint:deprecation"));
        });
        var libs = project.getRootProject().getExtensions().getByType(VersionCatalogsExtension.class).named("libs");
        project.getDependencies().add("testImplementation", libs.findLibrary("junit-jupiter").orElseThrow());
        project.getDependencies().add("testRuntimeOnly", "org.junit.platform:junit-platform-launcher");
        var sqlite = project.getLayout().getBuildDirectory().dir("tmp/sqlite");
        project.getTasks().withType(Test.class).configureEach(test -> {
            test.useJUnitPlatform();
            var dir = sqlite.get().getAsFile();
            test.doFirst(_task -> dir.mkdirs());
            test.systemProperty("org.sqlite.tmpdir", dir.getAbsolutePath());
        });
    }
}
