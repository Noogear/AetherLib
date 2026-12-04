val paperApiVersion: String by project
val packetEventsVersion: String by project
val nettyBufferVersion: String by project

dependencies {
    api(project(":aether-packet"))
    api(project(":aether-runtime"))
    api(project(":aether-text"))
    compileOnly(project(":aether-config-core"))
    compileOnly(project(":aether-config-paper"))
    compileOnlyApi("com.github.retrooper:packetevents-spigot:$packetEventsVersion")
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")

    testImplementation(project(":aether-config-core"))
    testImplementation(project(":aether-config-yaml"))
    testImplementation(project(":aether-config-paper"))
    testImplementation("com.github.retrooper:packetevents-spigot:$packetEventsVersion")
    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
    testImplementation("io.netty:netty-buffer:$nettyBufferVersion")
}
