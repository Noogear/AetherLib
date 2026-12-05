val paperApiVersion: String by project
val sparrowUiVersion: String by project

dependencies {
    api(project(":aether-item"))
    api(project(":aether-prompt"))
    api(project(":aether-action"))
    api(project(":aether-economy"))
    api(project(":aether-runtime"))
    api(project(":aether-hook"))
    api(project(":aether-config-core"))
    api(project(":aether-config-paper"))
    api("net.momirealms:sparrow-ui:$sparrowUiVersion")
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")

    testImplementation(project(":aether-config-yaml"))
    testImplementation("net.momirealms:sparrow-ui:$sparrowUiVersion")
    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
}
