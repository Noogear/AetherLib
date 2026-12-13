package com.aether.buildlogic;

import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.publish.PublishingExtension;
import org.gradle.api.publish.maven.MavenPublication;

/**
 * Standard library/API convention: Java 25 + sources JAR + maven-publish to mavenLocal.
 */
public final class LibraryConvention implements Plugin<Project> {
    @Override
    public void apply(Project project) {
        project.getPluginManager().apply("com.aether.java25");
        project.getPluginManager().apply("maven-publish");

        var java = project.getExtensions().getByType(JavaPluginExtension.class);
        java.withSourcesJar();

        project.getExtensions().configure(PublishingExtension.class, publishing -> {
            publishing.publications(pubs -> pubs.create("mavenJava", MavenPublication.class, pub ->
                    pub.from(project.getComponents().getByName("java"))));
            publishing.repositories(repos -> repos.mavenLocal());
        });
    }
}
