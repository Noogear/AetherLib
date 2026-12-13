dependencies {
    api(project(":aether-text"))
    compileOnly(project(":aether-config"))
    compileOnly(project(":aether-runtime"))
    testImplementation(project(":aether-runtime"))
    compileOnly(libs.paper.api)
    compileOnly(libs.packetevents.spigot)

    testImplementation(project(":aether-config"))
    testImplementation(libs.paper.api)
    testImplementation(libs.packetevents.spigot)
}
