dependencies {
    api(project(":aether-dialog"))
    compileOnly(libs.paper.api)

    testImplementation(libs.paper.api)
}
