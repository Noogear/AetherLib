dependencies {
    compileOnly(libs.paper.api)
    compileOnly(project(":aether-runtime"))
    testImplementation(project(":aether-runtime"))
}
