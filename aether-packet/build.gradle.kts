dependencies {
    api(project(":aether-loop"))
    compileOnly(project(":aether-runtime"))
    compileOnly(project(":aether-item"))
    compileOnly(project(":aether-hook"))
    compileOnly(project(":aether-text"))
    compileOnlyApi(libs.packetevents.spigot)
    compileOnly(libs.paper.api)
    compileOnly(libs.fastutil)

    testImplementation(project(":aether-runtime"))
    testImplementation(project(":aether-item"))
    testImplementation(project(":aether-hook"))
    testImplementation(project(":aether-text"))
    testImplementation(libs.packetevents.spigot)
    testImplementation(libs.paper.api)
    testImplementation(libs.fastutil)
    testImplementation(libs.netty.buffer)
}
