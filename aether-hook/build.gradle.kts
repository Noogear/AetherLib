val paperApiVersion: String by project

dependencies {
    api(project(":aether-text"))
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")
    compileOnly("me.clip:placeholderapi:2.11.6")

    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
    testImplementation("me.clip:placeholderapi:2.11.6")
}
