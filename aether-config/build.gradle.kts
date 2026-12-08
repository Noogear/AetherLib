dependencies {
    api(libs.snakeyaml)
    api(project(":aether-text"))
    compileOnly(project(":aether-runtime"))
    compileOnly(libs.paper.api)

    testImplementation(project(":aether-runtime"))
    testImplementation(libs.paper.api)
}
