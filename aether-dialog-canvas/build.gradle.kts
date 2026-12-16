dependencies {
    api(project(":aether-dialog"))
    implementation(project(":aether-runtime"))
    compileOnly(libs.paper.api)

    testImplementation(libs.paper.api)
}
