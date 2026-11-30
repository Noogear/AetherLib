package com.aether.runtime.loader;

import io.papermc.paper.plugin.loader.PluginClasspathBuilder;
import io.papermc.paper.plugin.loader.PluginLoader;
import io.papermc.paper.plugin.loader.library.impl.MavenLibraryResolver;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.graph.Exclusion;
import org.eclipse.aether.repository.RemoteRepository;

import java.util.List;

/**
 * Shared Paper {@link PluginLoader} base class for {@code -slim} Aether plugin distributions.
 *
 * <p>Resolves the Maven Central mirror safely across Paper/Folia 1.21.4+ versions (reflectively
 * reading {@code MavenLibraryResolver.MAVEN_CENTRAL_DEFAULT_MIRROR} with a Google Maven Central
 * mirror fallback) and provides standard presets for HikariCP and JDBC drivers.
 */
@SuppressWarnings("UnstableApiUsage")
public abstract class AbstractAetherPluginLoader implements PluginLoader {

    public static final String DEFAULT_CENTRAL_MIRROR =
            "https://maven-central.storage-download.googleapis.com/maven2";

    public static final String HIKARI_COORDS = "com.zaxxer:HikariCP:6.2.1";
    public static final String MARIADB_COORDS = "org.mariadb.jdbc:mariadb-java-client:3.5.1";
    public static final String MYSQL_COORDS = "com.mysql:mysql-connector-j:9.1.0";
    public static final String POSTGRESQL_COORDS = "org.postgresql:postgresql:42.7.5";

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

    protected final void addHikari(MavenLibraryResolver resolver) {
        resolver.addDependency(new Dependency(
                new DefaultArtifact(HIKARI_COORDS),
                null,
                false,
                List.of(new Exclusion("org.slf4j", "slf4j-api", "*", "*"))
        ));
    }

    protected final void addMariaDb(MavenLibraryResolver resolver) {
        addArtifact(resolver, MARIADB_COORDS);
    }

    protected final void addMySql(MavenLibraryResolver resolver) {
        addArtifact(resolver, MYSQL_COORDS);
    }

    protected final void addPostgreSql(MavenLibraryResolver resolver) {
        addArtifact(resolver, POSTGRESQL_COORDS);
    }

    protected final void addStandardSqlDrivers(MavenLibraryResolver resolver) {
        addMariaDb(resolver);
        addMySql(resolver);
    }

    protected final void addArtifact(MavenLibraryResolver resolver, String coordinates) {
        resolver.addDependency(new Dependency(new DefaultArtifact(coordinates), null));
    }

    public static String resolveCentralMirrorUrl() {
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
