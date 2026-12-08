val bundled by configurations.creating
configurations.compileClasspath { extendsFrom(bundled) }

dependencies {
    rootProject.subprojects.filter { it != project && it.name !in setOf("aether-bom", "aether-database-apt", "aether-dialog-canvas") }.forEach {
        bundled(project(it.path)) { isTransitive = false }
    }
    bundled(libs.sparrow.ui) { isTransitive = false }
    compileOnly(libs.paper.api)
    compileOnly(libs.packetevents.spigot)
}

tasks.processResources {
    val pluginVersion = project.version.toString()
    inputs.property("version", pluginVersion)
    filesMatching("paper-plugin.yml") { expand("version" to pluginVersion) }
}

tasks.jar {
    archiveBaseName.set("AetherLib")
    duplicatesStrategy = DuplicatesStrategy.FAIL
    from(bundled.elements.map { archives -> archives.map { zipTree(it.asFile) } })
    exclude("META-INF/MANIFEST.MF", "META-INF/maven/**", "META-INF/*.SF", "META-INF/*.DSA",
        "META-INF/*.RSA", "module-info.class")
}
