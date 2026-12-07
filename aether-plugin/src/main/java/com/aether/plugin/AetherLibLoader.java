package com.aether.plugin;

import com.aether.database.DatabaseMavenArtifacts;
import com.aether.runtime.loader.AbstractAetherPluginLoader;
import io.papermc.paper.plugin.loader.library.impl.MavenLibraryResolver;
import org.eclipse.aether.graph.Exclusion;

import java.util.List;

public final class AetherLibLoader extends AbstractAetherPluginLoader {
    private static final List<Exclusion> JEDIS_EXCLUSIONS = List.of(
            new Exclusion("org.slf4j", "slf4j-api", "*", "*"),
            new Exclusion("com.google.code.gson", "gson", "*", "*")
    );

    @Override
    protected void configureLibraries(MavenLibraryResolver resolver) {
        addArtifactExcludingSlf4j(resolver, DatabaseMavenArtifacts.HIKARI);
        addArtifacts(resolver, DatabaseMavenArtifacts.EXTRA_SQL_DRIVERS);
        addArtifact(resolver, DatabaseMavenArtifacts.CAFFEINE);
        addArtifact(resolver, DatabaseMavenArtifacts.JEDIS, JEDIS_EXCLUSIONS);
    }
}
