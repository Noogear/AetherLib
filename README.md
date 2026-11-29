# AetherLib

面向 **Java 21** 与 **Paper 1.21.4+ / Folia** 的模块化 Minecraft 插件基础设施库。
所有子模块低耦合设计、可按需单独引入，并通过 `aether-bom` 统一管理版本。

---

## 模块架构与职责

| 模块 | Maven 坐标 | 核心作用 |
| :--- | :--- | :--- |
| **BOM** | `com.aether:aether-bom` | Gradle `java-platform` 版本约束表，一键对齐全部子模块版本。 |
| **配置核心** | `com.aether:aether-config-core` | 纯 Java 21 声明式配置引擎（零运行时依赖）：注解驱动 Record/POJO 绑定、校验（`@Range`/`@NonBlank`/`@Pattern`）、占位符插值、版本迁移与自动备份、注释保留 AST 与拼写纠错诊断。 |
| **YAML 后端** | `com.aether:aether-config-yaml` | 基于 SnakeYAML 的格式解析与序列化后端，保持注释与键顺序不丢失。 |
| **Paper 配置与消息** | `com.aether:aether-config-paper` | Paper 专用编解码器（`PaperCodecs`）、控制台/聊天诊断渲染（`PaperDiagnostics`）与统一国际化消息服务 **`AetherMessageService`**（Adventure MiniMessage、`{key}`/`<key>`/`<lang:{key}>` 兼容、前缀管理与无锁静态组件缓存）。 |
| **领地/保护探测** | `com.aether:aether-protection` | 统一权限与领地保护探测服务（`ProtectionService`、`ProtectionProvider`、`ProbeMode`、`Verdict`），以无副作用探测机制兼容主流领地与反破坏插件。 |
| **命令框架** | `com.aether:aether-command` | Paper 1.21.4+ 原生 Brigadier 命令框架：`AetherCommandRegistrar`（安全挂载 `LifecycleEvents.COMMANDS`）、流式 `AetherCommandBuilder`、玩家/选择器解析、前缀补全与配置重载诊断输出。 |
| **运行时与线程优化** | `com.aether:aether-runtime` | Folia 优先的高并发运行时设施：单写者异步分片事件循环（`ShardedEventLoop` / `ShardedEventLoopGroup`）、O(1) 256 槽时间轮（`TickWheel`）、解耦帧尾刷盘钩子（`FrameFlusher`）、独立后台 IO 池（`BackgroundIoExecutor`）、统一调度器（`AetherScheduler`）、无强引用空间键（`BlockPos` / `ChunkKey`）、无锁乐观读区块索引（`LoadedChunkRegistry`）与区块级预算区域调度桥（`RegionWorkDispatcher`）。 |
| **多方言数据库** | `com.aether:aether-database` | 零 ORM 高性能持久层：`AetherDatabase`（SQLite WAL 单写连接 + MySQL / MariaDB / PostgreSQL HikariCP 连接池）、跨方言类型与便携 UPSERT 生成（`SqlDialect`）、版本化 DDL 迁移器（`SchemaMigrator`）与高并发写合并批处理器（`WriteBehindBatcher`）。 |
| **YAML GUI 引擎** | `com.aether:aether-gui` | 基于 **Sparrow-UI** 的声明式 YAML 菜单引擎：支持字符矩阵布局、1.21+ 物品属性与头颅染色、静态图标零分配共享缓存、基于 `Signal` 的单槽位局部响应式重绘、异步物品加载、异步分页与下一页预取（`Page.async` + `prefetch`）、点击节流与权限守卫。 |
| **PacketEvents 发包层** | `com.aether:aether-packet` | 纯发包虚拟实体与空间视野引擎：无冲突 ID 分配（`EntityIdAllocator`）、跨版本元数据索引表（`MetadataSchemaRegistry`，兼容 1.21.4 ~ 26.3 含 1.21.9+ 索引变更）、脏追踪与覆盖层回滚容器（`MetadataContainer`）、原子 Bundle 与零拷贝 `retainedDuplicate` 多端广播发包器（`PacketDispatcher`，实现 `FrameFlusher`）、`VirtualEntity`、防抖交互路由（`PacketInteractionRouter<T>`）及无锁空间视野追踪（`WorldSpatialGrid` / `SpatialViewerTracker`）。 |
| **第三方零硬依赖桥接** | `com.aether:aether-hook` | 基于 `MethodHandle`/反射的可选依赖桥接（缺失目标插件时零报错）：事件驱动延迟挂钩（`DeferredPluginHook`，解决 Paper 插件软依赖加载顺序问题）、`VaultEconomyBridge`、`LuckPermsBridge`、缓存权限与数值限额解析（`PermissionLimitResolver`）及异步皮肤服务（`SkinsRestorerBridge` / `SkinService`）。 |
| **通用工具与指标** | `com.aether:aether-common` | 轻量通用组件：紧凑数字格式化（`NumberFormatUtil`，如 `1.2K`/`3.5M`）、零 GC 60 槽滑动窗口统计（`SlidingSalesTracker`）、Folia 批量汇总通知（`BatchedNotifierService`）、Paper 原生物品字节序列化（`InventorySerializer`）、线程安全冷却管理（`CooldownManager`）、GitHub Releases 异步更新检查（`GitHubUpdateChecker`）与快速三角函数查表（`FastTrig`）。 |

---

## 快速接入（Gradle Kotlin DSL）

### 1. 发布到本地 Maven（或使用 `includeBuild`）

```bash
./gradlew build publishToMavenLocal
```

### 2. 在插件中按需引入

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

> 建议在插件的 `shadowJar` 配置中对 `com.aether`、`com.zaxxer.hikari` 与 `net.momirealms.sparrow.ui` 做 `relocate`，防止多插件共存时类路径冲突。

---

## YAML GUI 引擎（`aether-gui`）深度指南

### Sparrow-UI 性能优化特性

`aether-gui` 在声明式 YAML 之上完整打通了 Sparrow-UI 的核心性能能力：

1. **静态图标共享缓存（零分配）**：不含 `{placeholder}` 的边框与静态装饰物品通过 `Item.simple(...)` 缓存为共享实例，百人同时打开菜单也不重复构造 `ItemStack`。
2. **`Signal` 局部槽位重绘**：通过 `SparrowGuiBuilder#reactiveButton(symbol, resolverSupplier, signals...)` 绑定 Sparrow-UI `Signal<?>`，状态变更时仅重绘对应单个槽位，绝不重建整张菜单。
3. **异步物品渲染（防主/区域线程卡顿）**：通过 `SparrowGuiBuilder#asyncButton(...)` 先立即展示占位物品，再在后台线程解析头颅纹理或数据库统计并无感替换。
4. **异步分页 + 下一页预取**：`PaginatedGuiBuilder#openAsync(...)` 底层采用 `Page.async(ioExecutor, fetcher, totalPages)`，并在打开及每次翻页时自动调用 `page.prefetch(nextPage)` 预加载下一页数据，翻页零等待。
5. **响应式实时分页**：`PaginatedGuiBuilder#openReactive(...)` 绑定 `Signal<List<Item>>`，底层集合增删时自动增量同步界面。
6. **内置点击节流与权限守卫**：在 YAML 中声明 `click-throttle-ms` 与 `permission` 会自动挂载 `ItemGuards.throttle(...)` 和 `ItemGuards.permission(...)`，防止连点刷包与越权触发。
7. **按槽位按需刷新**：仅在 YAML 中显式配置 `update-ticks` 或 `update-on-click: true` 的按钮才会开启定时或点击后重绘，其余按钮保持静态常量零开销。

### YAML 菜单文件格式规范

#### 示例 1：常规交互菜单（`menus/main.yml`）

```yaml
# 支持 MiniMessage 与 {placeholder} 占位符
title: "<gradient:#5eead4:#38bdf8><bold>主菜单</bold></gradient> <gray>({player})"

# 1~6 行，每行 9 个字符；# 默认作为背景填充符
layout:
  - "#########"
  - "#..A.B..#"
  - "#...C...#"
  - "####X####"

# 静态装饰物品定义（键为单个布局字符）
items:
  "#":
    material: GRAY_STAINED_GLASS_PANE
    name: " "
    hide-tooltip: true

# 可交互按钮定义（键为单个布局字符）
buttons:
  A:
    action: "open_shop"                 # 绑定到 SparrowGuiBuilder#onAction("open_shop", ...)
    permission: "myplugin.shop"         # 可见性校验 + 点击权限守卫（无权限自动隐藏为填充物）
    visible-contexts: ["normal", "vip"] # 可选：仅在指定 contextTag 下显示
    click-sound: "ui.button.click:0.8:1.2" # 格式：sound_key[:volume[:pitch]]
    click-throttle-ms: 250              # 点击防抖节流（毫秒）
    update-ticks: 20                    # 可选：每 20 tick 局部刷新该槽位（0 表示不定时刷新）
    update-on-click: false              # 可选：点击后自动重绘该槽位
    item:
      material: EMERALD
      amount: 1
      name: "<green>商店 <gray>(余额: {balance})"
      lore:
        - "<gray>点击打开道具商店"
        - "<yellow>当前折扣: <white>{discount}%"
      glow: true                        # 附魔光效（1.21+ setEnchantmentGlintOverride）
      hide-tooltip: false
      item-model: "myplugin:shop_icon"  # 1.21.4+ 原生 item_model 命名空间键
      custom-model-data: 1001           # 兼容 CustomModelData
      item-flags:
        - HIDE_ATTRIBUTES

  B:
    action: "open_profile"
    click-throttle-ms: 300
    item:
      material: PLAYER_HEAD
      head: "player:{player}"           # 支持 "player:<名>"、"base64:<纹理>" 或原始 Base64
      name: "<aqua>个人档案"
      lore:
        - "<gray>查看你的统计数据"

  C:
    action: "toggle_mode"
    update-on-click: true
    item:
      material: LEATHER_CHESTPLATE
      color: "#38BDF8"                  # 十六进制染色（支持皮革甲、药水、地图）
      name: "<gold>切换模式"

  X:
    action: "close"                     # 内置动作：直接关闭当前窗口
    click-sound: "block.wooden_door.close:0.6:1.0"
    material: BARRIER                   # 简化写法：不嵌套 item: 节点也可直接写物品字段
    name: "<red>关闭菜单"
```

#### 示例 2：分页菜单（`menus/list.yml`）

```yaml
title: "<gold>物品列表"

# 约定保留字符：
#   . = 分页内容槽位（数量自动决定每页容量）
#   < = 上一页   > = 下一页   B = 返回/关闭
#   # = 主边框   = = 次边框   L / R = 顶部左右扩展功能槽
layout:
  - "L#######R"
  - "#.......#"
  - "#.......#"
  - "#.......#"
  - "#.......#"
  - "###<B>###"

items:
  "#":
    material: BLACK_STAINED_GLASS_PANE
    name: " "
    hide-tooltip: true
  "<":
    material: ARROW
    name: "<yellow>上一页 <gray>({current}/{total})"
    click-sound: "item.book.page_turn:0.8:1.0"
  ">":
    material: ARROW
    name: "<yellow>下一页 <gray>({current}/{total})"
    click-sound: "item.book.page_turn:0.8:1.1"
  "B":
    material: BARRIER
    name: "<red>返回"
    click-sound: "ui.button.click:0.7:0.9"
```

### Java 接入示例

```java
// 1. 响应式普通菜单（仅当 balanceSignal 变化时局部重绘 'A' 槽位）
MutableSignal<Double> balanceSignal = Signals.mutable(1000.0);

new SparrowGuiBuilder(mainLayout)
    .placeholders(AetherMessageService.placeholder("player", player.getName()))
    .reactiveButton('A', () -> new TagResolver[] {
        AetherMessageService.placeholder("balance", NumberFormatUtil.formatCompact(balanceSignal.get())),
        AetherMessageService.placeholder("discount", 15)
    }, balanceSignal)
    .onAction("open_shop", (p, act) -> openShop(p))
    .open(player);

// 2. 异步数据库分页菜单（自动预取下一页，翻页零卡顿）
PaginatedGuiBuilder.openAsync(
    player,
    GuiItems.mm(listLayout.title()),
    ioExecutor,
    pageIndex -> queryPageItemsFromDb(player.getUniqueId(), pageIndex, 28),
    () -> queryTotalPages(player.getUniqueId(), 28),
    null,
    null,
    () -> openMainMenu(player),
    listLayout,
    Material.GRAY_STAINED_GLASS_PANE,
    GuiItems.mm("<red>返回"),
    GuiItems.mm("<red>关闭")
);
```

---

## 其他核心模块快速示例

### 分片异步循环 + PacketDispatcher 帧尾合并刷盘

```java
PacketDispatcher dispatcher = new PacketDispatcher();
ShardedEventLoopGroup loops = new ShardedEventLoopGroup("MyPlugin", 0, dispatcher, Throwable::printStackTrace);
loops.startAll();

ShardedEventLoop shard = loops.assignLeastLoaded();
shard.registerTickable(actorId, () -> {
    // 单写者线程内更新逻辑与写包，帧尾自动合并 flushPackets()
});
```

### 多方言数据库 + 版本迁移

```java
AetherDatabase db = new AetherDatabase(plugin.getDataPath(), DatabaseConfig.sqlite("data.db", "myplugin_"), "MyPlugin-DB");
db.initialize();
SchemaMigrator.migrate(db, List.of(
    new SchemaMigration() {
        @Override public int version() { return 1; }
        @Override public void apply(Connection conn, SqlDialect dialect, String prefix) throws SQLException {
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE IF NOT EXISTS " + prefix + "data (id " + dialect.uuidType() + " PRIMARY KEY, payload " + dialect.blobType() + ")");
            }
        }
    }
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

### 事件驱动可选依赖延迟挂钩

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
