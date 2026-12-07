dependencies {
    api(project(":aether-text"))
    compileOnly(project(":aether-runtime"))
    compileOnly(libs.paper.api)

    testImplementation(libs.paper.api)
    testImplementation(project(":aether-runtime"))
}
