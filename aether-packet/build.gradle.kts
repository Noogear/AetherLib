val paperApiVersion: String by project
val packetEventsVersion: String by project
val fastutilVersion: String by project
val nettyBufferVersion: String by project

dependencies {
    api(project(":aether-runtime"))
    api(project(":aether-gui"))
    api(project(":aether-hook"))
    compileOnlyApi("com.github.retrooper:packetevents-spigot:$packetEventsVersion")
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")
    compileOnly("it.unimi.dsi:fastutil:$fastutilVersion")

    testImplementation("com.github.retrooper:packetevents-spigot:$packetEventsVersion")
    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
    testImplementation("it.unimi.dsi:fastutil:$fastutilVersion")
    testImplementation("io.netty:netty-buffer:$nettyBufferVersion")
}
