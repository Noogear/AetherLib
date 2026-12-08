dependencies {
    compileOnly(project(":aether-config-core"))
    compileOnly(libs.hikaricp) {
        exclude(group = "org.slf4j", module = "slf4j-api")
    }

    testImplementation(project(":aether-config-core"))
    testImplementation(project(":aether-config-yaml"))
    testAnnotationProcessor(project(":aether-database-apt"))
    testImplementation(libs.hikaricp) {
        exclude(group = "org.slf4j", module = "slf4j-api")
    }
    testImplementation(libs.sqlite.jdbc)
}

tasks.named<Test>("test") {
    val sqliteTmp = layout.buildDirectory.dir("tmp/sqlite").get().asFile
    doFirst {
        sqliteTmp.mkdirs()
    }
    systemProperty("org.sqlite.tmpdir", sqliteTmp.absolutePath)
}
