import io.papermc.paperweight.userdev.ReobfArtifactConfiguration

plugins {
    id("io.papermc.paperweight.userdev")
}

paperweight.reobfArtifactConfiguration = ReobfArtifactConfiguration.MOJANG_PRODUCTION
tasks.named("reobfJar") { enabled = false }

dependencies {
    paperweight.paperDevBundle(libs.versions.paper.get())
    api(project(":aether-runtime"))
    compileOnly(libs.fastutil)

    testImplementation("org.mockito:mockito-core:5.23.0")
    testImplementation(libs.paper.api)
    testImplementation(libs.fastutil)
}
