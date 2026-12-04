val paperApiVersion: String by project

dependencies {
    api(project(":aether-text"))
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")

    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
}
