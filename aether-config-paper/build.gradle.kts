val paperApiVersion: String by project

dependencies {
    api(project(":aether-config-core"))
    api(project(":aether-text"))
    api(project(":aether-action"))
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")

    testImplementation(project(":aether-config-yaml"))
    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
}
