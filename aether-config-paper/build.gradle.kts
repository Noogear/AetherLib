dependencies {
    compileOnly(project(":aether-runtime"))
    testImplementation(project(":aether-runtime"))
    api(project(":aether-config-core"))
    api(project(":aether-text"))
    testImplementation(project(":aether-action"))
    compileOnly(libs.paper.api)

    testImplementation(project(":aether-config-yaml"))
    testImplementation(libs.paper.api)
}
