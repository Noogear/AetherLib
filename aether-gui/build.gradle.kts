dependencies {
    api(project(":aether-item"))
    api(project(":aether-dialog"))
    api(project(":aether-action"))
    api(project(":aether-runtime"))
    api(project(":aether-text"))
    api(project(":aether-hook"))
    api(project(":aether-config"))
    implementation(libs.sparrow.ui)
    compileOnly(libs.paper.api)

    testImplementation(project(":aether-config"))
    testImplementation(libs.sparrow.ui)
    testImplementation(libs.paper.api)
    testImplementation("org.mockito:mockito-core:5.23.0")
}
