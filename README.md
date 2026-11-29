# AetherLib

[![Java](https://img.shields.io/badge/Java-21-orange.svg)](https://adoptium.net/)
[![Platform](https://img.shields.io/badge/Platform-Paper%201.21.4%2B%20%7C%20Folia-blue.svg)](https://papermc.io/)

Paper / Folia 插件模块化基础库。所有模块独立拆分，按需引入。

## 模块列表

| 模块 | 说明 |
| :--- | :--- |
| `aether-bom` | 统一版本管理（BOM） |
| `aether-config-core` | 注解式配置绑定、校验、插值与版本迁移 |
| `aether-config-yaml` | YAML 配置读写支持 |
| `aether-config-paper` | Paper 配置扩展、诊断输出与 MiniMessage 消息服务 |
| `aether-protection` | 领地与保护插件权限探测 |
| `aether-command` | Paper 原生 Brigadier 命令注册与补全封装 |
| `aether-runtime` | Folia 调度器、异步任务、分片循环与区块索引 |
| `aether-database` | SQLite / MySQL / MariaDB / PostgreSQL 统一存储与表结构迁移 |
| `aether-gui` | 基于 YAML 的声明式菜单引擎 |
| `aether-packet` | 虚拟实体、元数据与视野管理 |
| `aether-hook` | Vault、LuckPerms、SkinsRestorer 等软依赖桥接 |
| `aether-common` | 数字格式化、冷却、物品序列化、滑动统计、更新检查等常用工具 |
| `aether-math` | 高性能数学表达式解析与求值引擎 |

## 引入依赖

先在本地安装依赖（或通过 Gradle `includeBuild` 直接引用）：

```bash
./gradlew publishToMavenLocal
```

在插件的 `build.gradle.kts` 中添加仓库与所需模块：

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

    // 按需引入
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
    implementation("com.aether:aether-math")
}
```

> 打包时建议在 `shadowJar` 中对 `com.aether` 做 relocate。

## YAML 菜单写法（`aether-gui`）

菜单配置支持 MiniMessage 与 `{placeholder}` 占位符。

### 基础示例

```yaml
Title: '<gradient:#5eead4:#38bdf8>主菜单</gradient> <gray>({player})'

Options:
  Title-Update: 0          # 标题刷新间隔（tick），Title 为列表时生效
  Min-Click-Delay: 150     # 全局最小点击间隔（ms）
  Back-On-Close: false     # 按 ESC 关闭时是否返回上一级菜单
  Shared-Pane: true        # 是否启用组件共享（默认 true）

# 每行 9 个字符，支持反引号包裹或普通字符串
Layout:
  - '`#########`'
  - '`#..A.B..#`'
  - '`#...C...#`'
  - '`####X####`'

Icons:
  '#':
    display:
      material: GRAY_STAINED_GLASS_PANE
      name: ' '
      hide-tooltip: true

  A:
    update: 20             # 定时刷新间隔（tick），不填则不定时刷新
    refresh-on-click: true # 点击后刷新当前槽位
    throttle: 250          # 单独设置点击间隔（ms）
    display:
      material: EMERALD
      amount: 1
      name: '<green>商店 <gray>({balance})'
      shiny: true
      item-model: 'myplugin:shop_icon'
      custom-model-data: 1001
      flags: [HIDE_ATTRIBUTES]
      lore:
        - '<gray>左键购买'
        - '<gray>右键预览'
    # 条件子图标：按顺序匹配首个满足条件的项，都不满足时显示上方默认 display
    icons:
      - condition: 'perm:myplugin.vip && !context:locked'
        display:
          material: DIAMOND
          name: '<aqua>VIP 商店'
          shiny: true
        actions:
          all:
            - 'sound: ui.button.click:0.8:1.2'
            - 'open: vip_shop'
    actions:
      left:
        - 'sound: ui.button.click:0.8:1.0'
        - 'call: buy_item'
      right:
        - 'tell: <yellow>进入预览'
        - 'open: shop_preview'
      shift_left:
        - 'console: give {player} emerald 1'

  B:
    display:
      material: PLAYER_HEAD
      skull: 'player:{player}' # 支持 player:<玩家名> / base64:<纹理> / 原始 Base64
      name: '<aqua>个人资料'
    actions:
      all:
        - 'command: profile'

  C:
    display:
      material: LEATHER_CHESTPLATE
      color: '#38BDF8'         # 支持皮革甲、药水、地图染色
      name: '<gold>外观'
    actions:
      all:
        - 'open: cosmetics'

  X:
    display:
      material: BARRIER
      name: '<red>关闭'
    actions:
      left:
        - 'back'
      right:
        - 'close'
```

### 字段速查

- **条件语法（`condition`）**：支持 `&&`、`||`、`!` 取反，内置 `perm:<权限>`、`context:<标签>`，其余可在代码中自定义注册。
- **点击类型（`actions` 键名）**：`all`、`left`、`right`、`shift_left`、`shift_right`、`middle`、`drop`、`offhand`。
- **内置动作**：
  - `close` — 关闭菜单
  - `back` — 返回上一级菜单（无上一级则关闭）
  - `refresh` — 刷新当前点击的槽位
  - `sound: <key[:volume[:pitch]]>` — 播放音效
  - `tell: <text>` — 发送消息
  - `open: <menuId>` — 跳转到其他菜单
  - `command: <cmd>` / `console: <cmd>` — 以玩家或控制台身份执行命令
  - `call: <handlerId>` — 触发代码注册的自定义回调

### 加载与打开

```java
MenuRegistry menus = new MenuRegistry()
    .registerCondition("has_money", (player, arg) -> economy.has(player, Double.parseDouble(arg)))
    .registerAction("buy_item", (click, session) -> handleBuy(click.player()));

menus.loadAndCompile("main", mainMenuSection);
menus.open("main", player, MenuSession.ofContext(
    "normal",
    AetherMessageService.placeholder("balance", "1.2K")
));
```

## 构建

```bash
./gradlew build test
```
