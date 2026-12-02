val paperDialogApiVersion: String by project
val sparrowUiVersion: String by project

dependencies {
    api(project(":aether-config-core"))
    api(project(":aether-config-paper"))
    api("net.momirealms:sparrow-ui:$sparrowUiVersion")
    compileOnly("io.papermc.paper:paper-api:$paperDialogApiVersion")

    testImplementation(project(":aether-config-yaml"))
    testImplementation("net.momirealms:sparrow-ui:$sparrowUiVersion")
    testImplementation("io.papermc.paper:paper-api:$paperDialogApiVersion")
}
