dependencies {
    api(project(":aether-text"))
    compileOnly(project(":aether-config-core"))
    compileOnly(project(":aether-runtime"))
    testImplementation(project(":aether-runtime"))
    compileOnly(libs.paper.api)

    testImplementation(project(":aether-config-core"))
    testImplementation(project(":aether-config-yaml"))
    testImplementation(libs.paper.api)
}
