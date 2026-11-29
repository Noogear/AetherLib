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
| **YAML GUI 引擎** | `com.aether:aether-gui` | 基于 **Sparrow-UI** 的极致性能 TrMenu 风格声明式菜单引擎：支持跨玩家共享 `Structure` / 冻结 `Pane` / 静态 `Item` 与子 `Pane` 复用、加载期预编译条件与分点击动作、`Signal` 单槽位局部响应式重绘、异步分页与下一页预取（`Page.async` + `prefetch`）、点击节流与原生窗口导航栈。 |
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

## YAML GUI 引擎（`aether-gui`）— TrMenu 风格与极致性能设计

### 核心性能优化机制（深度利用 Sparrow-UI）

1. **跨玩家共享 `Structure`、`Pane` 与 `Item` 图（零分配打开）**：
   - 加载 YAML 时仅编译一次 `Structure.of(...)` 与 `Item` 实例，当 `Options.Shared-Pane: true`（默认开启）时，整张冻结的 `NormalPane` 在所有在线玩家间共享。
   - 动态内容通过 Sparrow-UI 的 `RenderContext#player()` 和 `Window#data(MenuSessionData.class)` 按需读取当前玩家与会话上下文，实现 **千人并发打开零 `Structure`/零 `Pane`/零 `Item` 对象分配**。
2. **全局静态物品与共享子 `Pane` 复用**：
   - 无占位符、无条件、无点击动作的边框/装饰自动进入 `TrMenuRegistry` 全局 `Item.simple(...)` 共享池。
   - 可通过 `registry.registerSharedSubPane('N', sharedNavbarPane)` 将公共导航栏/顶栏作为共享子 `Pane` 嵌入任意菜单。
3. **加载期全量预编译（点击与渲染零字符串解析）**：
   - `condition:`（支持 `&&`、`||`、`!`、`perm:`、`context:` 及自定义 Java 谓词）在加载时编译为函数式 Lambda。
   - `actions:`（支持 `all`、`left`、`right`、`shift_left`、`shift_right`、`middle`、`drop`、`offhand`）在加载时编译为 `EnumMap<ClickType, List<TrAction>>`，点击时直接 O(1) 查表执行。
4. **`Signal` 单槽位局部响应式重绘 + 模板 O(1) 克隆**：
   - `registry.bindSignals("main", 'A', balanceSignal)` 底层绑定 `ItemBuilder#dependsOn(...)`，状态变更仅重绘单个槽位。
   - 需要为单名玩家挂载独立 `Page` 或 `Scroll` 时，`compiledMenu.copyPaneBuilder()` 通过 Sparrow-UI `Pane.Builder#copy()` O(1) 浅拷贝已预填充的静态模板。
5. **异步分页 + 自动预取下一页**：
   - `PaginatedGuiBuilder#openAsync(...)` 基于 `Page.async(ioExecutor, fetcher, totalPages)` 异步加载数据，并在打开与每次翻页时自动调用 `page.prefetch(nextPage)` 预热下一页。
6. **内置点击节流守卫**：
   - 支持全局 `Options.Min-Click-Delay` 与单图标 `throttle:`，直接挂载 Sparrow-UI `ItemGuards.throttle(...)`。

### TrMenu 风格 YAML 菜单格式（`menus/main.yml`）

```yaml
# 支持单行字符串或列表（列表配合 Options.Title-Update 启用动画标题）
Title: '<gradient:#5eead4:#38bdf8><bold>主菜单</bold></gradient> <gray>({player})'

Options:
  Title-Update: 0          # 标题刷新间隔（tick），0 表示静态
  Min-Click-Delay: 150     # 全局默认点击节流（毫秒）
  Back-On-Close: false     # 按 ESC 关闭时是否自动回到上一级窗口
  Shared-Pane: true        # 开启跨玩家共享冻结 Pane（极致性能，默认 true）

# 支持 TrMenu 反引号写法 '`#########`' 或普通字符串 '#########'
Layout:
  - '`#########`'
  - '`#..A.B..#`'
  - '`#...C...#`'
  - '`####X####`'

Icons:
  # 纯静态装饰：自动共享为全局唯一 StaticItem，零额外内存开销
  '#':
    display:
      material: GRAY_STAINED_GLASS_PANE
      name: ' '
      hide-tooltip: true

  # 动态图标 + 条件优先级子图标（icons:）+ 分点击类型动作（actions:）
  A:
    update: 20             # 可选：每 20 tick 局部刷新该槽位（不写或 0 则按 Signal/静态渲染）
    refresh-on-click: true # 可选：点击后立即局部重绘该槽位
    throttle: 250          # 可选：覆盖全局点击节流（毫秒）
    display:
      material: EMERALD
      amount: 1
      name: '<green>道具商店 <gray>(余额: {balance})'
      shiny: true          # 等价于 glow: true（1.21+ 附魔光效）
      item-model: 'myplugin:shop_icon'
      custom-model-data: 1001
      flags: [HIDE_ATTRIBUTES]
      lore:
        - '<gray>左键：快速购买'
        - '<gray>右键：查看详情'
    # TrMenu 风格条件子图标：按顺序匹配首个满足 condition 的变体，均不满足则回退到主 display
    icons:
      - condition: 'perm:myplugin.vip && !context:locked'
        display:
          material: DIAMOND
          name: '<aqua>VIP 专属商店 <gray>(8折)'
          shiny: true
          lore:
            - '<yellow>已激活 VIP 折扣！'
        actions:
          all:
            - 'sound: ui.button.click:0.8:1.2'
            - 'open: vip_shop'
    actions:
      left:
        - 'sound: ui.button.click:0.8:1.0'
        - 'call: buy_item'
      right:
        - 'tell: <yellow>正在打开预览...'
        - 'open: shop_preview'
      shift_left:
        - 'console: give {player} emerald 1'

  B:
    display:
      material: PLAYER_HEAD
      skull: 'player:{player}' # 支持 player:<名> / base64:<纹理> / 原始 Base64
      name: '<aqua>个人资料'
    actions:
      all:
        - 'command: profile'

  C:
    display:
      material: LEATHER_CHESTPLATE
      color: '#38BDF8'         # 支持皮革甲、药水、地图十六进制染色
      name: '<gold>外观设置'
    actions:
      all:
        - 'open: cosmetics'

  X:
    display:
      material: BARRIER
      name: '<red>返回 / 关闭'
    actions:
      left:
        - 'back'               # 返回 Sparrow-UI 上一级窗口（若为根窗口则关闭）
      right:
        - 'close'              # 直接关闭窗口
```

### 内置动作前缀速查

| 前缀 | 作用 |
| :--- | :--- |
| `close` | 关闭当前窗口 |
| `back` | 返回上一级导航窗口（若无上一级则关闭） |
| `refresh` | 立即局部重绘当前被点击的槽位 |
| `sound: <key[:vol[:pitch]]>` | 播放 Adventure 音效 |
| `tell: <minimessage>` | 向玩家发送 MiniMessage 消息（自动替换会话占位符） |
| `open: <menuId>` | 使用 Sparrow-UI 导航栈切换到注册表中的目标菜单 |
| `command: <cmd>` / `console: <cmd>` | 以玩家或控制台身份执行命令（支持 `{player}`） |
| `call: <handlerId>` | 触发通过 `TrMenuRegistry#registerAction` 注册的 Java 回调 |

### Java 接入示例

```java
TrMenuRegistry menus = new TrMenuRegistry()
    .registerCondition("has_money", (player, arg) -> vaultBridge.has(player, Double.parseDouble(arg)))
    .registerAction("buy_item", (click, session) -> handleBuy(click.player()))
    .bindSignals("main", 'A', balanceSignal);

// 加载并预编译（生成共享 Structure、共享 Item、共享冻结 Pane）
menus.loadAndCompile("main", mainYamlSection);
menus.loadAndCompile("vip_shop", vipShopYamlSection);

// 极速打开（复用共享 Pane，仅传入轻量会话上下文）
menus.open("main", player, MenuSessionData.ofContext(
    "normal",
    AetherMessageService.placeholder("balance", NumberFormatUtil.formatCompact(balance))
));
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
        .executesPlayer((player, ctx) -> menus.open("main", player))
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
