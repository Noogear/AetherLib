val paperApiVersion: String by project

dependencies {
    api(project(":aether-text"))
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")

    // Optional bridges (not required by standalone consumers)
    compileOnly(project(":aether-config-paper"))
    compileOnly(project(":aether-prompt"))
    compileOnly(project(":aether-extension"))
    compileOnly(project(":aether-action"))

    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
    testImplementation(project(":aether-config-paper"))
    testImplementation(project(":aether-config-yaml"))
    testImplementation(project(":aether-prompt"))
    testImplementation(project(":aether-extension"))
    testImplementation(project(":aether-action"))
}
