dependencies {
    api(project(":aether-text"))
    compileOnly(libs.paper.api)

    testImplementation(libs.paper.api)
}
