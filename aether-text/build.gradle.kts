val paperApiVersion: String by project

dependencies {
    api(project(":aether-common"))
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")

    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
}
