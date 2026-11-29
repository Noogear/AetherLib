# AetherLib

Aether 插件生态（`AetherMinions`、`AetherSky`、`AetherPets`、`AetherChests`）的统一模块化基础库。
面向 **Java 21** 与 **Paper 1.21.4+ / Folia** 设计，所有子模块均可按需引入并通过 `aether-bom` 统一管理版本。

---

## 模块总览

| 模块 | 坐标 (`com.aether:*`) | 核心职责 | 复用来源 |
| :--- | :--- | :--- | :--- |
| **BOM** | `aether-bom` | 统一管理全部子模块版本约束 | 全部插件 |
| **配置核心** | `aether-config-core` | 零依赖声明式配置绑定、校验、插值、迁移、注释保留 AST | 整合 `Aether-Config` |
| **YAML 配置** | `aether-config-yaml` | 基于 SnakeYAML 的格式后端 | 整合 `Aether-Config` |
| **Paper 配置与消息** | `aether-config-paper` | Paper Codec、诊断输出、`MessageBundle` 与统一 `AetherMessageService`（MiniMessage + `{key}`/`<key>` + 静态缓存） | 整合 `Aether-Config` + `Minions`/`Pets`/`Chests` |
| **领地/保护探测** | `aether-protection` | 统一领地与保护插件权限探测（`ProtectionService`、`ProtectionProvider`、`ProbeMode`） | 整合 `Aether-Protection` + `Minions`/`Chests` |
| **命令框架** | `aether-command` | Paper 1.21.4+ 原生 Brigadier 生命周期注册器、流式构建器、补全与玩家解析助手 | `Minions`/`Sky`/`Pets`/`Chests` |
| **线程与分片循环** | `aether-runtime` | `ShardedEventLoop`/`Group` 单写者异步分片循环、`TickWheel` O(1) 时间轮、`BackgroundIoExecutor`、`AetherScheduler`（Folia 优先）、`PaperRuntime`、`BlockPos`/`ChunkKey`、`LoadedChunkRegistry`、`RegionWorkDispatcher` | `Minions`/`Pets`/`Sky`/`Chests` |
| **数据库引擎** | `aether-database` | SQLite WAL 单写连接 + MySQL/MariaDB/PostgreSQL HikariCP、`SqlDialect` 跨方言 UPSERT、`SchemaMigrator` 版本迁移、`WriteBehindBatcher` 写合并批处理 | `Sky`/`Minions`/`Pets`/`Chests` |
| **YAML GUI 引擎** | `aether-gui` | 声明式 `GuiLayoutConfig`/`GuiItemSpec`/`GuiButtonSpec`、`YamlMenuLoader`、Adventure 物品与音效构建 `GuiItems`、Sparrow-UI `SparrowGuiBuilder` 与 `PaginatedGuiBuilder` | `Sky`/`Minions`/`Pets` |
| **PacketEvents 发包** | `aether-packet` | `EntityIdAllocator`、`MetadataSchemaRegistry`（1.21.4~26.3 含 1.21.9+ Avatar 偏移）、`MetadataContainer`（脏追踪+覆盖层回滚）、`PacketDispatcher`（原子 Bundle + 零拷贝 `retainedDuplicate` 广播 + 帧尾刷盘）、`VirtualEntity`、`PacketInteractionRouter`、`WorldSpatialGrid`/`SpatialViewerTracker` | `Minions`/`Pets`/`Sky`/`Chests` |
| **第三方零硬依赖桥接** | `aether-hook` | `DeferredPluginHook`（事件驱动延迟挂钩）、`VaultEconomyBridge`、`LuckPermsBridge`、`PermissionLimitResolver`（权限与数值限额缓存）、`SkinsRestorerBridge` & `SkinService` | `Minions`/`Sky`/`Pets`/`Chests` |
| **通用工具与指标** | `aether-common` | `NumberFormatUtil`、`SlidingSalesTracker`（零 GC 60 槽滑动窗口）、`BatchedNotifierService`（Folia 批量汇总通知）、`InventorySerializer`（Paper 原生字节序列化）、`CooldownManager`、`GitHubUpdateChecker`、`FastTrig` | `Minions`/`Chests`/`Sky`/`Pets` |

---

## 快速接入（Gradle Kotlin DSL）

### 1. 发布到本地 Maven（或使用 `includeBuild`）

```bash
./gradlew build publishToMavenLocal
```

### 2. 在插件项目中按需引入

```kotlin
repositories {
    mavenLocal {
        content { includeGroup("com.aether") }
    }
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.codemc.io/repository/maven-releases/")
    maven("https://repo.momirealms.net/snapshots")
}

dependencies {
    implementation(platform("com.aether:aether-bom:1.0.0-SNAPSHOT"))

    // 按需选择模块
    implementation("com.aether:aether-config-yaml")
    implementation("com.aether:aether-config-paper")
    implementation("com.aether:aether-protection")
    implementation("com.aether:aether-command")
    implementation("com.aether:aether-runtime")
    implementation("com.aether:aether-database")
    implementation("com.aether:aether-gui")
    implementation("com.aether:aether-hook")
    implementation("com.aether:aether-packet")
    implementation("com.aether:aether-common")
}
```

> 建议在插件的 `shadowJar` 任务中对 `com.aether` 与 `com.zaxxer.hikari` 进行 relocate，避免多个 Aether 插件之间产生类冲突。

---

## 核心模块使用示例

### 分片异步循环 + PacketDispatcher 帧尾合并刷盘

```java
PacketDispatcher dispatcher = new PacketDispatcher();
ShardedEventLoopGroup loops = new ShardedEventLoopGroup("MyPlugin", 0, dispatcher, Throwable::printStackTrace);
loops.startAll();

ShardedEventLoop shard = loops.assignLeastLoaded();
shard.registerTickable(actorId, () -> {
    // 单写者线程内更新状态与发包，帧尾自动合并 flushPackets()
});
```

### 多方言数据库 + 版本化迁移

```java
AetherDatabase db = new AetherDatabase(plugin.getDataPath(), DatabaseConfig.sqlite("data.db", "myplugin_"), "MyPlugin-DB");
db.initialize();
SchemaMigrator.migrate(db, List.of(
    (conn, dialect, prefix) -> { /* v1 DDL */ }
));
```

### 原生 Brigadier 命令注册

```java
AetherCommandRegistrar registrar = new AetherCommandRegistrar();
registrar.register(
    AetherCommandBuilder.literal("myplugin")
        .requiresPermission("myplugin.use")
        .onNonPlayer(sender -> messages.send(sender, "player-only"))
        .executesPlayer((player, ctx) -> openMainMenu(player))
        .build(),
    "Main command",
    List.of("mp")
);
registrar.attachToLifecycle(plugin);
```

### 可选依赖零硬依赖延迟挂钩

```java
DeferredPluginHook.whenEnabled(plugin, "Vault", () -> vaultBridge.init(plugin.getLogger()));
DeferredPluginHook.whenEnabled(plugin, "LuckPerms", () -> {
    LuckPermsBridge lp = new LuckPermsBridge(plugin, plugin.getLogger(), limitResolver::invalidatePlayer);
    limitResolver.attachLuckPerms(lp);
});
```

---

## 构建与测试

```bash
./gradlew clean build test publishToMavenLocal
```
