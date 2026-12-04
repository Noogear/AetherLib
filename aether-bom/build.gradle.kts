plugins {
    `java-platform`
    `maven-publish`
}

val paperApiVersion: String by project
val snakeYamlVersion: String by project
val hikariVersion: String by project
val sparrowUiVersion: String by project
val packetEventsVersion: String by project
val fastutilVersion: String by project
val sqliteJdbcVersion: String by project
val asmVersion: String by project
val jetbrainsAnnotationsVersion: String by project

dependencies {
    constraints {
        rootProject.subprojects
            .filter { it.name != project.name }
            .forEach { sub ->
                api("${sub.group}:${sub.name}:${sub.version}")
            }
        api("io.papermc.paper:paper-api:$paperApiVersion")
        api("org.yaml:snakeyaml:$snakeYamlVersion")
        api("com.zaxxer:HikariCP:$hikariVersion")
        api("net.momirealms:sparrow-ui:$sparrowUiVersion")
        api("com.github.retrooper:packetevents-spigot:$packetEventsVersion")
        api("it.unimi.dsi:fastutil:$fastutilVersion")
        api("org.xerial:sqlite-jdbc:$sqliteJdbcVersion")
        api("org.ow2.asm:asm:$asmVersion")
        api("org.jetbrains:annotations:$jetbrainsAnnotationsVersion")
    }
}

publishing {
    publications {
        create<MavenPublication>("mavenBom") {
            from(components["javaPlatform"])
        }
    }
    repositories {
        mavenLocal()
    }
}

tasks.named("publishToMavenLocal") {
    doLast {
        val m2Dir = file(System.getProperty("user.home"))
            .resolve(".m2/repository/com/aether/aether-bom/${project.version}")
        m2Dir.mkdirs()
        for (scriptName in listOf("aether-dual-packaging.gradle", "aether-addon-packaging.gradle")) {
            val src = rootProject.file("gradle/$scriptName")
            if (src.exists()) {
                src.copyTo(m2Dir.resolve(scriptName), overwrite = true)
            }
        }
    }
}
