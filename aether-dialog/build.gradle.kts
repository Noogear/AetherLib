dependencies {
    api(project(":aether-config"))
    api(project(":aether-action"))
    implementation(project(":aether-runtime"))
    implementation(project(":aether-item"))
    compileOnly(libs.paper.api)
    compileOnly(libs.caffeine)

    testImplementation(libs.paper.api)
    testImplementation(libs.caffeine)
}
