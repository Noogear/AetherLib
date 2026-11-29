val paperApiVersion: String by project

dependencies {
    compileOnlyApi("io.papermc.paper:paper-api:$paperApiVersion")

    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
}
