val paperApiVersion: String by project
val fastutilVersion: String by project

dependencies {
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")
    compileOnly("it.unimi.dsi:fastutil:$fastutilVersion")

    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
    testImplementation("it.unimi.dsi:fastutil:$fastutilVersion")
}
