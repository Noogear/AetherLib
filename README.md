# AetherLib

[![Java](https://img.shields.io/badge/Java-21-orange.svg)](https://adoptium.net/)
[![Platform](https://img.shields.io/badge/Platform-Paper%201.21.4%E2%80%9326.3%20%7C%20Folia-blue.svg)](https://papermc.io/)

Paper / Folia 1.21.4–26.3 插件模块化基础库。所有模块独立拆分，按需引入。

## 模块列表

| 模块 | 说明 |
| :--- | :--- |
| `aether-bom` | 统一版本管理（BOM） |
| `aether-config-core` | 注解式配置绑定、校验、插值与版本迁移（零平台依赖） |
| `aether-config-yaml` | YAML 配置读写支持 |
| `aether-config-paper` | Paper 配置扩展、诊断输出与 MiniMessage `MessageBundle` |
| `aether-protection` | 领地与保护插件权限探测 |
| `aether-command` | Paper 原生 Brigadier 命令注册与补全封装 |
| `aether-runtime` | Folia 调度器、异步任务、分片循环、区块索引与插件加载器 |
| `aether-database` | SQLite / MySQL / MariaDB / PostgreSQL 统一存储与表结构迁移 |
| `aether-item` | 零 SparrowUI 依赖的声明式物品规格、`GuiItems` 与 `CompiledItemTemplate` |
| `aether-gui` | 基于 YAML 的 SparrowUI 声明式菜单引擎与 Paper 1.21.8+ 原生 Dialog 适配 |
| `aether-packet` | 虚拟实体、元数据、发包分发与空间视野管理 |
| `aether-hologram` | 基于 `aether-packet` 的纯发包全息系统 |
| `aether-hook` | Vault、LuckPerms、SkinsRestorer 等软依赖桥接 |
| `aether-common` | 数字格式化、冷却、物品序列化、快速三角函数、更新检查等工具 |
| `aether-math` | 基于 ASM 字节码生成的高性能数学表达式引擎 |

## 引入依赖

```bash
./gradlew publishToMavenLocal
```

在插件 `build.gradle.kts` 中按需引入：

```kotlin
dependencies {
    implementation(platform("com.aether:aether-bom:1.0.0-SNAPSHOT"))
    implementation("com.aether:aether-item")       // 仅需物品构建时无需引入 aether-gui / sparrow-ui
    implementation("com.aether:aether-gui")        // 需要 SparrowUI 声明式菜单时引入
    implementation("com.aether:aether-hologram")   // 仅依赖 aether-packet 与 aether-runtime
}
```

## YAML 菜单写法（`aether-gui`）

所有键名采用严格小写形式，支持 MiniMessage 与 `{placeholder}` 占位符：

```yaml
title: '<gradient:#5eead4:#38bdf8>主菜单</gradient> <gray>({player})'
title-update: 0          # 标题刷新间隔（tick），title 为列表时生效

options:
  min-click-delay: 150   # 全局最小点击间隔（ms）
  back-on-close: false   # 按 ESC 关闭时是否返回上一级菜单
  shared-pane: true      # 是否启用组件共享（默认 true）

events:
  open:
    - 'sound: minecraft:block.chest.open'
  close:
    - 'sound: minecraft:block.chest.close'

layout:
  - '`#########`'
  - '`#..A.B..#`'
  - '`#...C...#`'
  - '`####X####`'

icons:
  '#':
    display:
      material: GRAY_STAINED_GLASS_PANE
      name: ' '
      hide-tooltip: true

  A:
    update: 20           # 定时刷新间隔（tick）
    refresh: true        # 点击后刷新当前槽位
    throttle: 250        # 单独设置点击间隔（ms）
    display:
      material: EMERALD
      amount: 1
      name: '<green>商店 <gray>({balance})'
      glow: true
      item-model: 'myplugin:shop_icon'
      custom-model-data: 1001
      flags: [HIDE_ATTRIBUTES]
      lore:
        - '<gray>左键购买'
        - '<gray>右键预览'
    icons:
      - condition: 'perm:myplugin.vip && !context:locked'
        display:
          material: DIAMOND
          name: '<aqua>VIP 商店'
          glow: true
        actions:
          all:
            - 'sound: minecraft:ui.button.click:0.8:1.2'
            - 'open: vip_shop'
    actions:
      left:
        - 'sound: minecraft:ui.button.click:0.8:1.0'
        - 'call: buy_item'
      right:
        - 'tell: <yellow>进入预览'
        - 'open: shop_preview'
      shift-left:
        - 'console: give {player} emerald 1'

  B:
    display:
      material: PLAYER_HEAD
      head: 'player:{player}' # 支持 player:<名> / base64:<纹理> / 原始 Base64，也支持 material: head:...
      name: '<aqua>个人资料'
    actions:
      all:
        - 'command: profile'

  C:
    display:
      material: LEATHER_CHESTPLATE
      color: '#38BDF8'
      trim:
        material: gold
        pattern: coast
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

- **条件语法（`condition`）**：支持 `&&`、`||`、`!`、`(...)`、数值/字符串比较（`==`, `!=`, `>=`, `<=`, `>`, `<`）、集合判断（`in a,b,c`）、`perm:<权限>`、`context:<标签>` 以及自定义评估器。
- **点击类型（`actions` 键名）**：`all`、`left`、`right`、`shift-left`、`shift-right`、`middle`、`drop`、`offhand`/`swap`、`number`/`hotbar`、`double`。
- **内置动作**：`close`、`back`、`refresh`、`sound:`、`tell:`、`actionbar:`、`title: <主>|<副>`、`delay: <ticks>`、`open: <menuId>`、`page: next|prev`、`command:`、`console:`、`call: <handlerId>`。

### 加载与打开

```java
MenuRegistry menus = new MenuRegistry(plugin)
    .registerCondition("has_money", (player, arg) -> economy.has(player, Double.parseDouble(arg)))
    .registerAction("buy_item", (click, session) -> handleBuy(click.player()));

new MenuDirectoryLoader(menusDir, configManager, menus, resourceProvider, defaultMenus).loadAll();
menus.open("main", player, MenuSession.ofContext("normal", MessageBundle.unparsed("balance", "1.2K")));
```

## 构建

```bash
./gradlew build test
```
