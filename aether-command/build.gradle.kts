val paperApiVersion: String by project

dependencies {
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")
    compileOnly(project(":aether-config-paper"))

    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
    testImplementation(project(":aether-config-paper"))
}
