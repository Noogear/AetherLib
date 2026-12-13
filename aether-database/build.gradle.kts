dependencies {
    compileOnly(project(":aether-config"))
    compileOnly(libs.hikaricp) {
        exclude(group = "org.slf4j", module = "slf4j-api")
    }

    testImplementation(project(":aether-config"))
    testAnnotationProcessor(project(":aether-database-apt"))
    testImplementation(libs.hikaricp) {
        exclude(group = "org.slf4j", module = "slf4j-api")
    }
    testImplementation(libs.sqlite.jdbc)
}

val generatedResourcesDir = layout.buildDirectory.dir("generated/resources/aether-runtime-libraries")

val generateRuntimeLibraries = tasks.register("generateRuntimeLibraries") {
    val outputFile = generatedResourcesDir.map { it.file("META-INF/aether/runtime-libraries.properties") }
    val props = linkedMapOf(
        "hikari" to "com.zaxxer:HikariCP:${libs.versions.hikaricp.get()}",
        "caffeine" to "com.github.ben-manes.caffeine:caffeine:${libs.versions.caffeine.get()}",
        "jedis" to "redis.clients:jedis:${libs.versions.jedis.get()}",
        "mariadb" to "org.mariadb.jdbc:mariadb-java-client:${libs.versions.mariadb.get()}",
        "mysql" to "com.mysql:mysql-connector-j:${libs.versions.mysql.get()}",
        "postgresql" to "org.postgresql:postgresql:${libs.versions.postgresql.get()}"
    )
    inputs.properties(props)
    outputs.file(outputFile)
    doLast {
        val file = outputFile.get().asFile
        file.parentFile.mkdirs()
        file.writeText(props.entries.joinToString("\n") { "${it.key}=${it.value}" } + "\n", Charsets.UTF_8)
    }
}

sourceSets.named("main") {
    resources.srcDir(generatedResourcesDir)
}

tasks.named("processResources") {
    dependsOn(generateRuntimeLibraries)
}

tasks.named("sourcesJar") {
    dependsOn(generateRuntimeLibraries)
}

tasks.named<Test>("test") {
    val sqliteTmp = layout.buildDirectory.dir("tmp/sqlite").get().asFile
    doFirst {
        sqliteTmp.mkdirs()
    }
    systemProperty("org.sqlite.tmpdir", sqliteTmp.absolutePath)
}
