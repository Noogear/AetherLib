plugins {
    id("com.gradleup.shadow") version "9.4.1"
}

val bundled by configurations.creating
configurations.compileClasspath { extendsFrom(bundled) }
configurations.testImplementation { extendsFrom(bundled) }

dependencies {
    rootProject.subprojects.filter { it != project && it.name !in setOf("aether-bom", "aether-database-apt") }.forEach {
        bundled(project(it.path)) { isTransitive = false }
    }
    bundled(libs.sparrow.ui) { isTransitive = false }
    compileOnly(libs.paper.api)
    compileOnly(libs.packetevents.spigot)
    testImplementation(libs.paper.api)
}

tasks.processResources {
    val pluginVersion = project.version.toString()
    inputs.property("version", pluginVersion)
    filesMatching("paper-plugin.yml") { expand("version" to pluginVersion) }
}

tasks.jar {
    enabled = false
}

tasks.shadowJar {
    archiveBaseName.set("AetherLib")
    archiveClassifier.set("")
    configurations = listOf(bundled)
    relocate("net.momirealms.sparrow", "com.aether.shaded.sparrow")
    exclude(
        "META-INF/MANIFEST.MF", "META-INF/maven/**",
        "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA",
        "module-info.class"
    )
}

tasks.assemble {
    dependsOn(tasks.shadowJar)
}
