dependencies {
    api(project(":aether-runtime"))
    compileOnly(libs.paper.api)
    compileOnly(libs.fastutil)

    testImplementation("org.mockito:mockito-core:5.23.0")
    testImplementation(libs.paper.api)
    testImplementation(libs.fastutil)
}
