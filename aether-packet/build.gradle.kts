dependencies {
    api(project(":aether-runtime"))
    api(project(":aether-text"))
    api(project(":aether-hook"))
    compileOnly(project(":aether-item"))
    compileOnly(project(":aether-config"))
    compileOnlyApi(libs.packetevents.spigot)
    compileOnly(libs.paper.api)
    compileOnly(libs.fastutil)

    testImplementation(project(":aether-item"))
    testImplementation(project(":aether-config"))
    testImplementation(libs.packetevents.spigot)
    testImplementation(libs.paper.api)
    testImplementation(libs.fastutil)
    testImplementation(libs.netty.buffer)
}
