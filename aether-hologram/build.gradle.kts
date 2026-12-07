dependencies {
    api(project(":aether-packet"))
    api(project(":aether-runtime"))
    api(project(":aether-text"))
    compileOnly(project(":aether-config-core"))
    compileOnly(project(":aether-config-paper"))
    compileOnlyApi(libs.packetevents.spigot)
    compileOnly(libs.paper.api)
    compileOnly(libs.fastutil)

    testImplementation(project(":aether-config-core"))
    testImplementation(project(":aether-config-yaml"))
    testImplementation(project(":aether-config-paper"))
    testImplementation(libs.packetevents.spigot)
    testImplementation(libs.paper.api)
    testImplementation(libs.fastutil)
    testImplementation(libs.netty.buffer)
}
