val paperApiVersion: String by project

dependencies {
    api(project(":aether-config-core"))
    api(project(":aether-common"))
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")

    testImplementation(project(":aether-config-yaml"))
    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
}
