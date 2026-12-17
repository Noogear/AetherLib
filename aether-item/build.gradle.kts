dependencies {
    api(project(":aether-text"))
    api(project(":aether-hook"))
    compileOnly(project(":aether-config"))
    api(project(":aether-runtime"))
    compileOnly(libs.paper.api)
    compileOnly(libs.packetevents.spigot)

    testImplementation(project(":aether-config"))
    testImplementation(libs.paper.api)
    testImplementation(libs.packetevents.spigot)
}
