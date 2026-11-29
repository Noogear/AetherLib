val hikariVersion: String by project
val sqliteJdbcVersion: String by project

dependencies {
    api("com.zaxxer:HikariCP:$hikariVersion") {
        exclude(group = "org.slf4j", module = "slf4j-api")
    }
    compileOnly(project(":aether-config-core"))

    testImplementation("org.xerial:sqlite-jdbc:$sqliteJdbcVersion")
}

tasks.named<Test>("test") {
    val sqliteTmp = layout.buildDirectory.dir("tmp/sqlite").get().asFile
    doFirst {
        sqliteTmp.mkdirs()
    }
    systemProperty("org.sqlite.tmpdir", sqliteTmp.absolutePath)
}
