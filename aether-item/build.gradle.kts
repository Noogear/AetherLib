val paperApiVersion: String by project

dependencies {
    api(project(":aether-text"))
    compileOnly(project(":aether-config-core"))
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")

    testImplementation(project(":aether-config-core"))
    testImplementation(project(":aether-config-yaml"))
    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
}
