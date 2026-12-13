dependencies {
    annotationProcessor(project(":aether-database-apt"))
    api(project(":aether-trigger"))
    api(project(":aether-packet"))
    implementation(project(":aether-config"))
    compileOnly(project(":aether-database"))
    compileOnly(project(":aether-economy"))
    implementation(project(":aether-item"))
    compileOnly(libs.paper.api)

    testImplementation(libs.paper.api)
    testImplementation(project(":aether-database"))
    testImplementation(project(":aether-economy"))
    testRuntimeOnly(libs.sqlite.jdbc)
    testRuntimeOnly(libs.packetevents.spigot)
}
