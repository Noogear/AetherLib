dependencies {
    api(libs.netty.common)
    compileOnly(libs.paper.api)
    compileOnly(libs.fastutil)
    compileOnly(libs.gson)

    testImplementation(libs.paper.api)
    testImplementation(libs.fastutil)
    testImplementation(libs.gson)
}
