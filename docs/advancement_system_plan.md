# AetherTrigger × AetherAdvancement 通用规则底座与成就引擎 —— 最终架构设计方案（v3 定稿）

> **核心定位**：在 `AetherLib` 中分两层建设可被全生态复用的共享基建：
> 1. **`AetherLib:aether-trigger`**：统一事件触发总线、区域感知、防刷守卫、通用目标匹配、持久化 Flag/变量（`ScopedStateStore`）、团队域与奖励交付 SPI——既服务成就系统，又为未来**服主自编任务系统、邮件系统与 Typewriter NPC 剧情集成**打通零重构底座。
> 2. **`AetherLib:aether-advancement`**：消费 `aether-trigger` + `aether-action` + `aether-packet` 的零污染成就引擎，像素级还原原版 `L` 键紧凑排版，由 `AetherLib:aether-plugin` 统一承载总览入口与全服主线，各业务插件（`AetherWeave` / `AetherSky` 等）薄适配接入并暴露专属子入口与 PAPI。

---

## 1. 整体四层解耦架构

```mermaid
flowchart TD
    subgraph L4["Layer 4 · 业务插件与未来生态（极薄适配，30~100 行）"]
        W["AetherWeave\n织脉投影 + weave:* 信号 + /weave adv + %aetherweave_adv_*%"]
        S["AetherSky\nSkyIslandScopeProvider + sky:* 信号 + /is adv + %aethersky_adv_*%"]
        H["AetherLib:aether-plugin（统一宿主）\n/aether adv（+ 可配别名）· /aether trigger/state · 全服主线 YAML · %aether_adv_*%"]
        FUT["未来扩展（零重构直连底座）\nAetherQuests 任务编排 · 邮件系统(mail渠道) · Typewriter NPC/Facts 桥接"]
    end

    subgraph L3["Layer 3 · 成就表现与进度层（新增 AetherLib:aether-advancement）"]
        ADV["AdvancementEngine（AetherServiceHub 单例）\nOwner/Tab/Tag 三维索引 · 4 档可见性 · 点数与榜单"]
        LAY["TreeLayoutEngine\n复刻 Mojang TreeNodePosition（spacing=1.0, min≥0）+ 可选 pos 覆盖"]
        LDR["DeclarativeLoader & Validator\ntiers 阶梯展开 · attach-to-tab · 循环/碰撞校验 · JSON Schema"]
        ADB["AdvancementStorage & ClaimService\n4 张 adv_* 表 · 双锁防刷领奖 · 点数里程碑 · 惰性补算"]
        AUI["AchievementUiHost & PAPI\nSparrowUI 面板 + Paper Dialog + %aether_adv_*% / %<plugin>_adv_*%"]
    end

    subgraph L2["Layer 2 · 通用规则与状态底座（新增 AetherLib:aether-trigger + 增强 aether-action）"]
        BUS["TriggerBus & BuiltinChannels\n按需单监听 MONITOR 总线 · 原版事件 · AsyncSpatial 区域到达\nsubmit_item / checkmark · 低开销 papi_compare · external:signal"]
        ABU["AntiAbuseGuard & ChunkPlacedBitset\n区块 PDC 位图防自放自挖 · 刷怪笼标记 · 忽略创造 · 世界黑名单"]
        OBJ["ObjectiveMatcher & ActionDict\n复用 ConditionExpr + ReactionPlan · 补齐通用原版谓词与物品/经济/变量动作"]
        SPI["生态解耦 SPI 集合\nTeamScopeProvider · ScopedStateStore（aether_state_kv）· RewardDeliveryChannel"]
    end

    subgraph L1["Layer 1 · 既有底层基础（AetherLib）"]
        BASE["aether-packet (PacketAdvancementService) · aether-action · aether-database\naether-gui · aether-dialog · aether-text (AetherPlaceholders) · aether-runtime"]
    end

    W & S & H --> ADV
    W -.->|"仅 publish 结果信号\n战斗热路径留在插件内"| BUS
    S -.->|"注册 ISLAND 域\n& publish 信号"| SPI & BUS
    FUT -.-> BUS & SPI & ADV

    ADV --> LAY & LDR & ADB & AUI
    ADV --> BUS & OBJ & SPI
    BUS --> ABU & OBJ
    L2 --> BASE
    L3 --> BASE
```

### 核心架构边界（守住 4 条工程红线）

1. **战斗热路径绝不下沉**：`AetherWeave` 的微秒级战斗改伤/符文触发链保留在其内部，不强行并入 `TriggerBus`；仅将确认完成的业务结果（技能施放、共鸣激活、织造符文、技能升级）`publish` 到共享 `TriggerBus`。
2. **规则表达力强但不做图灵完备脚本**：严守 `Trigger` + `ConditionExpr`（编译期布尔 AST）+ `Objective` + `ReactionPlan`（`condition/actions/deny`、`delay`、`return`）+ `ScopedStateStore`（KV Flag/数值 + TTL），零运行时解析开销。
3. **严格零反向依赖**：`aether-trigger` 与 `aether-advancement` 绝不依赖任何业务插件、邮件插件或 Typewriter；所有外部联动均通过 `AetherServiceHub` SPI 或标准信号/指令解耦。
4. **生命周期自动回收**：所有插件向 `TriggerBus`、`Action.Registry`、`TeamScopeProvider`、`AdvancementEngine` 注册的句柄统一挂载到 `AetherServiceHub` 的 `PluginScope`，禁用或重载时由 `AetherLibPlugin` 自动解绑，零内存泄漏。

---

## 2. 模块一：`AetherLib:aether-trigger`（通用规则与状态底座）

### 2.1 五大核心子系统

| 子系统 | 设计职责 | 关键性能 / 架构特性 |
| :--- | :--- | :--- |
| **`TriggerBus` 按需事件总线** | 统一接管原版事件并标准化为只读 `TriggerSignal(triggerId, actor, variables, contextTags, attachments)`；支持业务插件 `publish(...)` 与外部信号 `external:signal`。 | 借鉴 `AetherWeave` 的 `EventSubscriptionHub`：**按需注册**（无订阅者时 0 Bukkit 监听器）、`MONITOR + ignoreCancelled=true` **全局单次监听多系统扇出**。 |
| **内置 4 类核心触发原语** | ① **原版高频动作**：挖矿、放方块、击杀、钓鱼、合成、附魔、冶炼、消费、驯服、繁殖等；<br>② **空间到达/区域进出**：`vanilla:enter_region` / `vanilla:reach_location`；<br>③ **互动型目标**：`builtin:submit_item`（提交物品，可选消耗）与 `builtin:checkmark`（点击确认）；<br>④ **第三方 PAPI 状态源**：`builtin:papi_compare`。 | 空间到达直接订阅 `AetherLib` 既有 **`AsyncSpatialEngine`**（**零 `PlayerMoveEvent` 卡顿**）；`papi_compare` 使用 `LockFreePapiEngine` 走**登录 + 打开面板 + 低频分片轮转（每 tick ≤ 2 人）**。 |
| **`AntiAbuseGuard` 通用防刷** | 从 `AetherWeave` 下沉 **`ChunkPlacedBitset`（区块 PDC 紧凑位图）** + `BreakTickStampCache`；配套刷怪笼生成标记（仅在存在 `ignore-spawner` 需求时注册 `CreatureSpawnEvent`）、创造/旁观模式忽略、世界黑名单。 | 全服只维护 1 份区块自放位图，成就、未来任务、空岛、技能共用同一份防刷结果，CPU 与内存开销降到最低。 |
| **`ObjectiveMatcher` + `aether-action` 词典扩充** | 将“触发器 → `ConditionExpr` 过滤 → 增量计数/状态比对 → 达标回调”抽象为与玩法无关的 `ObjectiveSpec`；向 `Action.Registry` 公共扩展集补齐原版状态谓词（`is_night`/`is_raining`/`biome:`/`has_item:`/`money:`/`flag:`/`var:`）与动作（`give_item`/`take_item`/`money`/`set_flag`/`set_var`/`add_var`/`emit_trigger`/`toast`）。 | 同时支持**新手语法糖**（如 `blocks: [COBBLESTONE, STONE]` 自动编译为 `ConditionExpr`）与**高级布尔表达式**（`condition: "{block} in [GOLD_ORE] && !{player_placed} && is_night"`）。 |
| **`ScopedStateStore` 持久化变量与 Flag** | 统一存储跨成就/任务/剧情复用的轻量键值状态（支持 `PLAYER / ISLAND / TEAM / SERVER` 四域 + 可选 TTL 自动过期，如每日冷却标记）。 | 仅新增 **1 张轻量表 `aether_state_kv`**，内存热缓存 + `WriteBehindBatcher` 异步合批；天然接入 `ConditionExpr`（`flag:met_blacksmith`、`{var:rep} >= 100`）与 PAPI。 |

### 2.2 面向未来生态的 3 个标准 SPI 接缝（零耦合预留）

```java
/** 1. 团队域提供者：AetherSky / 公会 / 队伍插件按需注册。 */
public interface TeamScopeProvider {
    String scopeType();                                         // "ISLAND" / "GUILD" / "PARTY"
    @Nullable String resolveScopeId(UUID playerId);             // 正式所属团队 ID（排除 Coop 访客）
    long memberJoinedAtMs(String scopeId, UUID playerId);       // 入队时间戳（防跳槽蹭奖）
    Collection<UUID> onlineMembers(String scopeId);             // 在线成员（实时发包 + Toast）
    boolean canClaimTeamReward(UUID playerId, String scopeId);  // 是否有权领取 PER_TEAM 公共奖励
    String displayName(String scopeId);                         // 团队展示名（播报/首杀榜）
}

/** 2. 可插拔奖励交付网关：当前内置 direct + claim_box，未来邮件系统只需注册 "mail" 渠道！ */
public interface RewardDeliveryChannel {
    String channelId();                                         // "direct" | "claim_box" | "mail"
    DeliveryResult deliver(DeliveryRequest request);            // 支持背包预检、满包返回 OVERFLOW 触发兜底渠道
}

/** 3. 持久化状态读写器：成就、未来任务、Typewriter Facts 双向互通。 */
public interface ScopedStateStore {
    boolean hasFlag(ScopeType scope, String scopeId, String key);
    double getNumber(ScopeType scope, String scopeId, String key, double fallback);
    @Nullable String getString(ScopeType scope, String scopeId, String key);
    void setFlag(ScopeType scope, String scopeId, String key, boolean value, @Nullable Duration ttl);
    void setNumber(ScopeType scope, String scopeId, String key, double value, @Nullable Duration ttl);
    double addNumber(ScopeType scope, String scopeId, String key, double delta, @Nullable Duration ttl);
}
```

#### 未来邮件系统 & Typewriter 无痛对接路径

1. **未来邮件系统**：
   - 配置拆为两项：`claim-mode: auto | claim | mail`（默认 `auto` 自动发奖）与 `overflow-channel: claim_box | mail | drop`（默认 `claim_box` 满包兜底待领箱）。
   - 以后接入 `AetherMail` 或第三方邮件插件时，只需注册 `RewardDeliveryChannel("mail")`，把 `overflow-channel` 或 `claim-mode` 切为 `mail`，**满包/离线奖励自动发邮件，成就核心零改动**。
2. **未来 Typewriter NPC / 剧情集成**：
   - **免代码即插即用**：`AetherLib:aether-plugin` 内置 `/aether trigger emit <player> <signal_id> [k=v ...]` 与 `/aether state set|add|clear <player> <key> [val] [ttl]`，在 Typewriter 的 Action Entry 里写一行命令即可直接推进成就或写入剧情 Flag；
   - **后续原生 Extension 零延迟双向互通**：写一个轻量 Typewriter Extension 即可把 `ScopedStateStore` 与 `AdvancementEngine.hasCompleted(...)` 直接桥接为 Typewriter **Facts**（NPC 根据玩家成就/Flag 走不同对话分支），并把 Typewriter 的 NPC 交互/对话选择直接 `publish` 进 `TriggerBus`（如 `typewriter:dialogue_choice`）。

---

## 3. 模块二：`AetherLib:aether-advancement`（原版级成就引擎）

### 3.1 像素级原版 `L` 键体验与排版机制

- **原版 `TreeNodePosition` 算法复刻**：
  - 原版客户端 `AdvancementWidget` 直接将网络包 `DisplayInfo` 的浮点 `(x, y)` 乘以固定像素 **`28.0 × 27.0 px`**（图标框 26×26 px），本身不做排版。
  - `TreeLayoutEngine` 直接复刻 Mojang `TreeNodePosition`（Walker 紧凑树算法），**默认 `spacing: { x: 1.0, y: 1.0 }`**（一屏可视 8 列 × 4 行，紧促零重叠），并自动将整棵树归一化至 **`minX = 0, minY = 0`**（杜绝负坐标在第三方客户端 Mod 下的错位）。
  - 服主常规配置**无需填写 `pos` 与 `spacing`**，只写 `parent:` 即可长出和原版一模一样的树；需要特殊排版时再用可选整数格 `pos: [col, row]` 或调宽 `spacing`（校验器禁止 `spacing < 1.0`）。
- **4 档可见性 + 剪影**：`VANILLA`（默认，逐层揭雾） / `PARENT_GRANTED` / `ALWAYS`（技能树/教程页） / `HIDDEN`（彩蛋）；可叠加 `silhouette: true` 在未解锁前显示 `???` 与悬念线索。
- **原版页签与登录安全发包**：默认保留原版 5 页签，提供 `hide-vanilla-tabs: false` 可选开关；玩家登录等待 Netty 通道就绪后一次性静默 `syncNamespace(..., showToasts = false)`，避免丢包或刷屏。
- **双引擎并轨**：支持 **投影型**（`ProjectionProvider`，如 `AetherWeave` 技能树零建表实时投影）与 **独立型**（`Tracked`，4 张表持久化）。

### 3.2 极简声明式 YAML 示例（服主配置体验）

```yaml
# plugins/AetherLib/advancements/tabs/sky_island.yml
tab:
  id: sky_island
  owner: aethersky                  # 强归属插件（对应 %aethersky_adv_*% 与菜单筛选）
  title: "<gradient:#4ade80:#fbbf24>空岛拓荒</gradient>"
  icon: "ce:sky_island_badge"
  fallback-icon: GRASS_BLOCK
  background: "minecraft:gui/advancements/backgrounds/adventure"
  order: 10
  discover-on-trigger: false
  default-scope: ISLAND             # PLAYER | ISLAND | TEAM | SERVER
  default-visibility: VANILLA       # VANILLA | PARENT_GRANTED | ALWAYS | HIDDEN
  # spacing: { x: 1.0, y: 1.0 }     # 默认即原版 1.0/1.0，可省略

nodes:
  root:
    title: "<green>浮空起点</green>"
    description: ["<#cbd5e1>创建或加入一座空岛，开启团队拓荒</#cbd5e1>"]
    icon: OAK_SAPLING
    visibility: ALWAYS
    points: 5
    objective: { trigger: "sky:has_island" }

  guide_rules:
    parent: root
    scope: PLAYER
    title: "<aqua>阅读空岛须知</aqua>"
    description: ["<#cbd5e1>打开成就面板点击确认已了解空岛规则</#cbd5e1>"]
    icon: WRITABLE_BOOK
    points: 5
    objective: { trigger: "builtin:checkmark" }
    player-rewards: ["give_item: BREAD 8", "set_flag: sky_guide_read = true"]

  # tiers: 阶梯简写，自动展开为 cobble_1 -> cobble_2 -> cobble_3 首尾相连的父子链
  cobble:
    parent: root
    title: "<white>全岛碎石机 {tier_roman}</white>"
    description: ["<#cbd5e1>空岛成员共同挖掘 {target} 块圆石或石头</#cbd5e1>"]
    icon: IRON_PICKAXE
    solo-policy: FALLBACK_PLAYER
    reward-scope: BOTH
    claim-policy: JOINED_BEFORE_COMPLETE
    objective:
      trigger: "vanilla:block_break"
      condition: "{block} in [COBBLESTONE, STONE] && !{player_placed}"
    tiers:
      - { id: cobble_1, target: 100,   frame: TASK,      points: 5,  team-rewards: ["sky_bank: +500"],   player-rewards: ["give_item: IRON_INGOT 8"] }
      - { id: cobble_2, target: 1000,  frame: GOAL,      points: 15, icon: DIAMOND_PICKAXE, team-rewards: ["sky_bank: +2500"], player-rewards: ["give_item: DIAMOND 4"] }
      - { id: cobble_3, target: 10000, frame: CHALLENGE, points: 30, icon: NETHERITE_PICKAXE, announce: server, team-rewards: ["sky_bank: +15000"], player-rewards: ["give_item: NETHERITE_SCRAP 2"] }

  supply_wood:
    parent: cobble_1
    title: "<yellow>基建补给</yellow>"
    description: ["<#cbd5e1>在成就面板提交 64 块橡木原木换取资金</#cbd5e1>"]
    icon: OAK_LOG
    points: 10
    objective: { trigger: "builtin:submit_item", item: "OAK_LOG", amount: 64, consume: true }
    player-rewards: ["money: +1200"]

  explore_portal:
    parent: cobble_1
    scope: PLAYER
    title: "<light_purple>初探主城神殿</light_purple>"
    description: ["<#cbd5e1>前往主城神殿坐标区域</#cbd5e1>"]
    icon: COMPASS
    points: 10
    objective: { trigger: "vanilla:reach_location", world: "spawn", x: 0, y: 80, z: 120, radius: 12 }
    player-rewards: ["money: +500"]

  island_lv50:
    parent: cobble_2
    title: "<gold>天空之城</gold>"
    description: ["<#cbd5e1>将空岛等级提升至 Lv.50</#cbd5e1>"]
    icon: BEACON
    frame: CHALLENGE
    silhouette: true
    silhouette-hint: "<#64748b>当浮空岛屿耸入云端之时…</#64748b>"
    points: 50
    announce: server
    first-clear: true
    objective: { trigger: "sky:island_level", target: 50 }
    reward-scope: PER_PLAYER
    player-rewards: ["console: weave give-dust {player} 15", "set_flag: sky_lv50_veteran = true"]
```

> 跨插件热插拔分支同样支持 `attach-to-tab: sky_island` + `owner: aetherweave` + 多前置 `parents: [island_lv50, ...]`；挂接进来的节点在页签视图中计入 `sky_island` 完成度，但在插件维度仍严格归属 `aetherweave`。

---

## 4. 数据库存储模型（1 + 4 共 5 张精炼表）

全部基于 `AetherLib:aether-database`（SQLite + MySQL/MariaDB + `SchemaMigrator` + `WriteBehindBatcher`）：

```mermaid
erDiagram
    aether_state_kv {
        varchar16 scope_type PK "PLAYER | ISLAND | TEAM | SERVER"
        varchar64 scope_id PK "UUID / Island ID / global"
        varchar96 state_key PK "如 sky_guide_read / faction_rep"
        varchar12 value_type "FLAG | NUMBER | STRING"
        double num_val "数值或 0/1"
        text str_val "字符串值"
        bigint expires_at "过期时间戳 ms（0=永久）"
        bigint updated_at "更新时间戳 ms"
    }

    adv_progress {
        varchar16 owner_type PK "PLAYER | ISLAND | TEAM | SERVER"
        varchar64 owner_id PK "Player UUID / Island UUID / global"
        varchar96 node_id PK "namespace:node_key"
        tinyint completed "0=进行中, 1=已完成"
        bigint completed_at "完成时间戳 ms"
        char36 completed_by "触发完成的玩家 UUID"
        text criteria_json "未完成时的子条件进度 JSON"
        bigint version "乐观锁/脏版本"
    }

    adv_claims {
        varchar16 claim_scope PK "PLAYER | ISLAND | TEAM | MILESTONE"
        varchar64 claimer_id PK "Player UUID 或 Island UUID"
        varchar96 node_id PK "namespace:node_key 或 milestone:500"
        bigint claimed_at "领奖时间戳 ms"
        char36 claimed_by "实际领取玩家 UUID"
        varchar64 source_owner_id "完成该成就时的团队/源 ID"
        varchar16 delivery_channel "direct | claim_box | mail"
    }

    adv_player_profile {
        char36 player_uuid PK "玩家 UUID"
        varchar32 last_name "最近玩家名（离线榜单展示）"
        int total_points "总成就点数（降序索引，支撑 top 排行）"
        int completed_count "已完成成就数"
        varchar96 pinned_node_id "钉选追踪的成就 ID"
        text discovered_tabs_json "已点亮页签 ID 列表"
        tinyint toast_muted "是否静音普通 Toast"
    }

    adv_first_clears {
        varchar96 node_id PK "namespace:node_key"
        varchar16 winner_owner_type "PLAYER | ISLAND | TEAM"
        varchar64 winner_owner_id "获胜者 ID"
        varchar64 winner_display_name "获胜者展示名"
        bigint achieved_at "达成时间戳 ms"
    }
```

### 团队 7 大防刷边界与领奖事务

- **双锁领奖防刷**：执行 `RewardDeliveryChannel` 前先校验背包空间（或由 `mail` 渠道接管）；在事务中以 `INSERT IGNORE INTO adv_claims` 抢占主键，**仅当影响行数 == 1 时才执行奖励动作**；`auto` 模式下若发生满包且 `overflow-channel: claim_box`，则不写入 `adv_claims`，成就自动留在待领箱提示补领。
- **团队共享 7 项铁律**：
  1. **多人合做**：写同一 `(ISLAND, islandId, nodeId)`，完成时给所有 `onlineMembers` 同步差量包与 Toast。
  2. **离线队友上线**：静默拉取团队快照同步 `L` 键（`showToasts=false`），聊天栏聚合提醒待领项或自动按配置交付。
  3. **防跳槽白嫖**：`adv_claims(PLAYER, uuid, node_id)` 终身唯一主键 + `JOINED_BEFORE_COMPLETE` 校验 `memberJoinedAtMs <= completed_at`。
  4. **排除 Coop 访客**：`SkyIslandScopeProvider.resolveScopeId` 仅返回正式成员岛屿，忽略临时 Coop。
  5. **退岛/踢人/换岛**：监听事件即时对玩家重同步 `L` 键命名空间，旧岛进度卸载、新岛进度加载，个人 `adv_claims` 永久保留。
  6. **岛屿重置/解散**：清理 `adv_progress` 团队进度，**绝不清理 `adv_claims` 个人领奖记录**，彻底封死重置无限刷。
  7. **单人无队玩家**：按节点 `solo-policy` 执行 `LOCKED` 或 `FALLBACK_PLAYER`。

---

## 5. 宿主承载、归属模型与去 `ach` 化 PAPI 规范

### 5.1 宿主归属与入口设计

- **统一宿主：`AetherLib:aether-plugin`**
  - 配置目录：`plugins/AetherLib/advancements/`（`config.yml`、`tabs/*.yml`、`attach/*.yml`、`menus/*.yml`、`dialogs/*.yml`、`lang/*.yml`）。
  - 主命令：`/aether adv`（打开总览面板）、`/aether adv claim-all`、`/aether adv pin <node|clear>`、`/aether adv top`、`/aether adv admin <grant|revoke|progress|reset|inspect|reload|schema>`；同时支持在 `config.yml` 配置顶级快捷别名（如默认开放 `/adv` 方便玩家直达，可自由改名或关闭）。
  - 规则与状态管理命令：`/aether trigger emit <player> <signal> [k=v ...]`、`/aether state get|set|add|clear ...`（兼顾服主运维与 Typewriter 联动）。
- **业务插件专属子入口**：
  - `AetherWeave` 可注册 `/weave adv`、`AetherSky` 可注册 `/is adv`，直接调用 `AchievementUiHost.openForOwner(player, "aetherweave")` 打开预筛选好对应插件页签的界面。

### 5.2 三维强归属与去 `ach` 化 PAPI 规范（基于 `AetherPlaceholders`）

每个成就节点强制绑定 `ownerPlugin`（Java API 注册自动绑定插件名 / YAML 显式 `owner:` / 默认 `server`）、`tabId`、`tags`，底层维护 O(1) 无锁统计快照。**绝不虚构独立的 `aetherach` 插件前缀**：

| 挂载位置 | PAPI 占位符 | 说明 |
| :--- | :--- | :--- |
| **业务插件自有前缀**<br>(`bindPlaceholders(plugin, exp, "adv_")`) | `%aetherweave_adv_completed%` / `_total%` / `_pct%` / `_points%` / `_unclaimed%`<br>`%aethersky_adv_completed%` / `_team_completed%` / `_pct%` / `_unclaimed%`<br>`%<plugin>_adv_node_<key>_done%` / `_cur%` / `_target%` / `_pct%` | 精确查询归属该插件（`ownerPlugin == <plugin>`）的成就数据，与插件原有变量自然融为一体 |
| **全服汇总与跨插件反查**<br>(`AetherLib` 自有 `aether` 扩展) | `%aether_adv_completed%` / `_total%` / `_pct%` / `_points%` / `_unclaimed%` / `_rank%`<br>`%aether_adv_plugin_<pluginId>_pct%` / `_completed%` / `_points%`<br>`%aether_adv_tab_<tabId>_pct%` / `%aether_adv_tag_<tag>_pct%`<br>`%aether_adv_node_<ns:key>_owner%` / `_done%` / `_pct%`<br>`%aether_adv_pinned_title%` / `_cur%` / `_target%` / `_pct%` / `_owner%`<br>`%aether_adv_top_<名次>_name%` / `_points%` | 全服总览、跨插件统计、单节点归属反查、钉选追踪与全服排行 |
| **持久化 Flag / 变量**<br>(`ScopedStateStore` 共享暴露) | `%aether_state_flag_<key>%` / `%aether_state_var_<key>%` | 供菜单、计分板、CustomNameplates 与外部插件读取共享状态 |

### 5.3 全生态定制与零硬编码保障

- **100% 声明式 UI**：总览面板（支持按「全部 / 来源插件 / 页签 / 待领」切换筛选、点击提交物品、点击确认 Checkmark、一键补领、钉选追踪）与详情弹窗全部基于 `aether-gui`（SparrowUI）与 `aether-dialog`，零硬编码文案（双语 `<lang:key>`）。
- **CraftEngine + CustomNameplates 原生兼容**：图标走 `CustomItemRegistry`（支持 `ce:<id>` 并接入 `CustomContentReloadBridge` 热刷新）；页签提示沿用非静默 ActionBar 策略，追踪目标走上述 PAPI。

---

## 6. 分阶段实施路线图

| 阶段 | 核心交付 | 验收标准 |
| :--- | :--- | :--- |
| **Phase 1：`AetherLib:aether-trigger` 共享底座** | 新建 `aether-trigger` 子模块：实现按需单监听 `TriggerBus` + 原版高频事件通道 + `AsyncSpatialEngine` 区域/坐标到达通道 + `submit_item`/`checkmark` + 低开销时间片 `papi_compare`；下沉 `ChunkPlacedBitset` 与 `AntiAbuseGuard`；扩充 `aether-action` 公共原版谓词与物品/经济/变量动作；实现 `ObjectiveMatcher`、`TeamScopeProvider` SPI、`RewardDeliveryChannel` SPI 与 `ScopedStateStore`（`aether_state_kv` 表）。 | 单元测试覆盖：按需注册零冗余、`ChunkPlacedBitset` PDC 序列化与防自放自挖、`ConditionExpr` 复合过滤、`ScopedStateStore` 四域读写与 TTL 过期、`RewardDeliveryChannel` 满包切换兜底渠道。 |
| **Phase 2：`AetherLib:aether-advancement` 核心引擎与宿主 UI** | 新建 `aether-advancement` 子模块：复刻 Mojang `TreeNodePosition`（`spacing=1.0`, `min≥0`, 可选 `pos`）、实现 `DeclarativeLoader`（`tiers:` 展开、`attach-to-tab`、4 档 `visibility` + 剪影、强归属三维索引与校验器 + Schema 导出）、4 张 `adv_*` 表与双锁防刷/点数里程碑/排行榜、去 `ach` 化 PAPI 双入口、全声明式 SparrowUI/Dialog 面板；在 `AetherLib:aether-plugin` 挂接 `/aether adv`、`/aether trigger`、`/aether state` 与默认主线配置。 | 全量单元与集成测试：`TreeNodePosition` 零重叠与 `min≥0`、SQLite 4 表并发双领幂等、满包兜底待领箱、`JOINED_BEFORE_COMPLETE` 与岛屿重置防刷、`%aether_adv_*%` 与 `%<plugin>_adv_*%` 归属隔离、菜单/弹窗零警告校验。 |
| **Phase 3：`AetherWeave` 率先接入（吃狗粮重构）** | 将 `AetherWeave` 的 `AdvancementTrackerService` 瘦身为 `WeaveProjectionProvider`，`GraphCompiler` 复用 `TreeLayoutEngine`；在关键节点 `publish` 领域信号（`weave:skill_cast` / `weave:resonance_activate` / `weave:rune_forge` / `weave:skill_level`）；接入 `/weave adv` 与 `%aetherweave_adv_*%`；新增一套 **「以太织机之旅与符文图鉴」** 可领奖成就树（含 `tiers:`、独立图标与隐藏共鸣彩蛋），并把重复的 `ChunkPlacedBitset` 切换为复用 `aether-trigger`。 | `AetherWeave` 全量 `gradlew build` 绿灯，零功能回退，战斗热路径性能无回归。 |
| **Phase 4：`AetherSky` 空岛团队域接入与全家桶扩展** | 在 `AetherSky` 新增 `SkyIslandScopeProvider`（监听入岛/离岛/踢人/重置/解散，排除 Coop）、`sky:*` 信号、`/is adv` 与 `%aethersky_adv_*%`，上线空岛团队共享成就示例包；沉淀 50 行标准接入模板供 `AetherShop` / `AetherPets` / `AetherMinions` 以及后续邮件系统、Typewriter 扩展复用。 | 模拟多人同岛合做、离线同步、跳槽拦截、Coop 隔离、岛屿重置防刷全链路测试通过。 |
