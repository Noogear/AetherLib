dependencies {
    api(project(":aether-runtime"))
    api(project(":aether-action"))
    compileOnly(project(":aether-database"))
    annotationProcessor(project(":aether-database-apt"))
    implementation(project(":aether-item"))
    compileOnly(project(":aether-economy"))
    compileOnly(libs.paper.api)

    testImplementation(libs.paper.api)
    testImplementation(project(":aether-database"))
    testImplementation(project(":aether-economy"))
    testRuntimeOnly(libs.sqlite.jdbc)
}
