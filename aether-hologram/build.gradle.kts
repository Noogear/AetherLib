val paperApiVersion: String by project
val packetEventsVersion: String by project
val nettyBufferVersion: String by project

dependencies {
    api(project(":aether-packet"))
    api(project(":aether-config-paper"))
    compileOnlyApi("com.github.retrooper:packetevents-spigot:$packetEventsVersion")
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")

    testImplementation("com.github.retrooper:packetevents-spigot:$packetEventsVersion")
    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
    testImplementation("io.netty:netty-buffer:$nettyBufferVersion")
}
