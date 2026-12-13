dependencies {
    api(project(":aether-extension"))
    api(project(":aether-runtime"))
    compileOnly(libs.paper.api)
    testImplementation(libs.paper.api)
}
