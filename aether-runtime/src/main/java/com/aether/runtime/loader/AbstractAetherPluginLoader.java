package com.aether.runtime.loader;

import io.papermc.paper.plugin.loader.PluginClasspathBuilder;
import io.papermc.paper.plugin.loader.PluginLoader;
import io.papermc.paper.plugin.loader.library.impl.MavenLibraryResolver;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.graph.Exclusion;
import org.eclipse.aether.repository.RemoteRepository;

import java.util.Collection;
import java.util.List;

/**
 * Shared Paper {@link PluginLoader} base class for {@code -slim} Aether plugin distributions.
 *
 * <p>Resolves the Maven Central mirror safely across Paper/Folia 1.21.4+ versions (reflectively
 * reading {@code MavenLibraryResolver.MAVEN_CENTRAL_DEFAULT_MIRROR} with a Google Maven Central
 * mirror fallback) without embedding domain-specific artifact coordinates.
 */
@SuppressWarnings("UnstableApiUsage")
public abstract class AbstractAetherPluginLoader implements PluginLoader {

    public static final String MIRROR_SYSTEM_PROPERTY = "aether.maven.mirror";
    public static final String MIRROR_ENV_VAR = "AETHER_MAVEN_MIRROR";
    public static final String DEFAULT_CENTRAL_MIRROR =
            "https://maven-central.storage-download.googleapis.com/maven2";

    @Override
    public final void classloader(PluginClasspathBuilder classpathBuilder) {
        MavenLibraryResolver resolver = new MavenLibraryResolver();
        resolver.addRepository(new RemoteRepository.Builder(
                "central", "default", resolveCentralMirrorUrl()
        ).build());
        configureLibraries(resolver);
        classpathBuilder.addLibrary(resolver);
    }

    /**
     * Subclasses declare their required runtime Maven artifacts here.
     */
    protected abstract void configureLibraries(MavenLibraryResolver resolver);

    protected final void addArtifact(MavenLibraryResolver resolver, String coordinates) {
        resolver.addDependency(new Dependency(new DefaultArtifact(coordinates), null));
    }

    protected final void addArtifact(
            MavenLibraryResolver resolver,
            String coordinates,
            List<Exclusion> exclusions
    ) {
        resolver.addDependency(new Dependency(new DefaultArtifact(coordinates), null, false, exclusions));
    }

    protected final void addArtifactExcludingSlf4j(MavenLibraryResolver resolver, String coordinates) {
        addArtifact(resolver, coordinates, List.of(new Exclusion("org.slf4j", "slf4j-api", "*", "*")));
    }

    protected final void addArtifacts(MavenLibraryResolver resolver, Collection<String> coordinates) {
        for (String coord : coordinates) {
            if (coord != null && !coord.isBlank()) {
                addArtifact(resolver, coord);
            }
        }
    }

    public static String resolveCentralMirrorUrl() {
        String sysOverride = System.getProperty(MIRROR_SYSTEM_PROPERTY);
        if (sysOverride != null && !sysOverride.isBlank()) {
            return sysOverride.trim();
        }
        String envOverride = System.getenv(MIRROR_ENV_VAR);
        if (envOverride != null && !envOverride.isBlank()) {
            return envOverride.trim();
        }
        try {
            Object val = MavenLibraryResolver.class.getField("MAVEN_CENTRAL_DEFAULT_MIRROR").get(null);
            if (val instanceof String url && !url.isBlank()) {
                return url;
            }
        } catch (ReflectiveOperationException ignored) {
        }
        return DEFAULT_CENTRAL_MIRROR;
    }
}
