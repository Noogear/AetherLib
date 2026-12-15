dependencies {
    api(project(":aether-trigger"))
    implementation(project(":aether-item"))
    compileOnly(project(":aether-economy"))
    compileOnly(libs.paper.api)
    compileOnly(libs.fastutil)

    testImplementation(libs.paper.api)
    testImplementation(project(":aether-economy"))
    testImplementation(libs.fastutil)
    testRuntimeOnly(libs.sqlite.jdbc)
}
