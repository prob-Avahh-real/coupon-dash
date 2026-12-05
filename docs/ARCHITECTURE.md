# 架构与设计取舍

## 1. 为什么是原生 Android

抢券的物理约束决定了形态：

| 候选 | 能否做到 | 结论 |
|---|---|---|
| 网页 / PWA | 不能跨 App 点击，浏览器定时器在后台被节流到 1 次/分钟 | 否 |
| Capacitor / Flutter | 最终仍是 Android，但多一层 WebView，冷启动更慢、无障碍树更脆 | 否 |
| 桌面脚本 + ADB | 需要常开电脑和 USB 调试，`adb shell input tap` 无法可靠命中 Compose 渲染的按钮 | 仅调试用 |
| iOS 自动化 | 无第三方 App 可用的跨 App 点击 API | 否 |
| **原生 Android + AccessibilityService** | 唯一能「读屏 + 定时 + 点击」且不需要 root 的路径 | **是** |

目标平台判定（遵循仓库 Target 规则）：

- **手机：必选**，主交付物。
- **手表：不单独开发。** 结果通知会自动镜像到 Wear OS 并震动，这已经覆盖「抢完告诉我」；为倒计时做一个独立 Wear APK 成本高、价值低。
- **桌面：不做。** 抢券必须发生在装了电商 App 的那台手机上。

## 2. 分层与依赖方向

```
MainActivity ──► ArmService ──► ClickService（无障碍）
      │              │
      │              ├──► ClockSource ──► 网络（仅 Date 头）
      │              ├──► AlarmScheduler ──► AlarmManager
      │              └──► Prefs ──► runs.jsonl
      │
      └──► StrategyAssets ──► core/StrategyRepo ──► core（纯 JVM）

core/ 不 import 任何 android.*；android 层依赖 core，反向不成立。
```

`core` 零 Android 依赖是有意的：时间与策略是最容易出错、也最需要回归保护的部分，把它们放进纯 JVM 才能在 5 秒内跑完 30 个测试。

## 3. 时间模型（三层时钟）

| 层 | 来源 | 用途 | 误差 |
|---|---|---|---|
| 墙钟 | `System.currentTimeMillis()` | 计算「今天 08:00 对应的 epoch」 | 可能被用户/NTP 改动 |
| 单调钟 | `SystemClock.elapsedRealtime()` | 测量 HTTP 往返、服务内等待 | 不受改时间影响 |
| 服务器钟 | HTTPS `Date` 头 | 估算 `offset = server − local` | ≈ RTT/2，20–200 ms |

采样与估计：

1. 对 3 个源各取 2 次 `HEAD`，记录 `send/recv` 的 `elapsedRealtime`。
2. 只保留 RTT 最小的那一半样本（RTT 越小，服务器时间落点越紧）。
3. 取这半数的偏移中位数。
4. `confident` 要求 ≥3 个样本、最佳 RTT ≤ 400 ms、离散 ≤ 120 ms；不满足时**照样用，但 UI 明确标「低置信」**。

触发时刻：

```
localFire = targetLocalEpoch − leadMs − offset
fireDelay = localFire − nowLocal
```

方向很容易写反，单测里用 ±300 ms 两个用例把它钉死：本机快 300 ms → 要多等 300 ms。

**为什么闹钟粗、服务内精：** `setExactAndAllowWhileIdle` 在 Doze 下仍会被抖动数秒，放在 T−4min 完全无害；T−0.25s 的落点由前台服务内的 `postDelayed` 决定，此时 CPU 被 WakeLock 钉住，误差在毫秒级。

## 4. 状态机

```
onStartCommand
   │
   ├─ 策略不存在 ──────────────────────────────► 通知 + stopSelf
   │
   ├─ startForeground（5s 内，否则系统杀）
   ├─ WakeLock（CPU）+ 屏幕常亮（覆盖整个 warmup）
   ├─ 后台线程校准时钟（预算 3.5s，全失败则 offset=0）
   │
   ├─ dryRun ──► 拉起 App → 4s → 读屏 → 报告「找到/没找到」+ 当前屏文案 ──► 结束
   │
   └─ 正式
        ├─ delay > warmup+20s → 被提前唤醒，重排，退出
        ├─ delay < −20s      → 迟到，跳过（不假装赶上了）
        ├─ kind != in_app    → 拉起 + 通知人工
        ├─ 无障碍未开 / 未装 App / 锁屏 → 明确失败
        └─ 拉起 → T−60s 预导航 → T−lead 连点 → 判定 → 通知 → 重排
```

所有出口都走同一个 `finish()`：写一条 `RunResult`、发一条通知、释放 WakeLock、`rescheduleAll`。用 `AtomicBoolean` 保证只执行一次——超时兜底和正常结束可能同时到达。

## 5. 失败模型

| RunStatus | 触发条件 | 用户该做什么 |
|---|---|---|
| `SUCCESS` | 页面出现「已领取/领取成功/恭喜」 | 去下单，名额已占 |
| `ALREADY_CLAIMED` | 「已达上限/已参与/已享受」 | 今年这一类已用掉 |
| `SOLD_OUT` | 「已抢光/领完/无库存/已结束」 | 明天再来，或换平台 |
| `BLOCKED` | 无障碍未开、锁屏、窗口不可读 | 按通知里的具体原因修 |
| `NOT_FOUND` | 按钮文案一个都没匹配上 | 跑演练，照屏幕文案改 `matchAny` |
| `UNCONFIRMED` | 点满了但没出现任何确认文案 | 自己打开 App 核对；不要相信「应该成了」 |
| `DRY_RUN` | 演练 | 看报告里的按钮名与屏幕文案 |
| `ABORTED` | 提前唤醒、迟到、仅提醒平台、App 未安装 | 看 reason |
| `ERROR` | 策略无时间窗等配置错误 | 改配置 |

**不存在「乐观成功」这条路径。** 没有确认文案就是 `UNCONFIRMED`，宁可让用户多看一眼，也不写一条假的成功记录。

## 6. 策略契约

`core/Strategy.kt` 是唯一真相：

- 解析：`MiniJson`（自带，避免 `org.json` 在 JVM 单测里抛 `Stub!`）
- 校验：每个字段都产出**可读的中文原因**，一次收集全部错误而不是首错即停
- 去重：同 `id` 保留第一个，后面的记进 `errors`
- 加载：`StrategyRepo` 返回 `(strategies, errors)`，`MainActivity` 会把 `errors` 显示出来——坏策略不会静默消失

扩展点：新增平台 = 加 JSON + 跑测试。`kind` 分流（`in_app` / `manual` / `web`）让「不能自动点」的平台也有明确行为，而不是塞进主循环里做 if。

## 7. 测试策略

| 层 | 覆盖 | 手段 |
|---|---|---|
| core | JSON 解析、策略校验与拒绝原因、窗口滚动、偏移方向、闹钟计划、6 个真实策略文件 | JUnit4，30 个用例，5 秒 |
| Android 行为 | 无障碍匹配、闹钟、锁屏检测、通知 | **必须真机**，见 MILESTONES M1 |
| 端到端 | 真实账号在真实页面抢一次 | 人工，至少一次演练 + 一次正式 |

一条刻意的 Sensor：`BundledStrategyTest` 读的是 `src/main/assets/strategies/` 真文件，不是测试里复制的一份。改坏 JSON 会让 CI 红，而不是装上一个永远点不到的 App。

## 8. 还没验证的部分（不要当成已完成）

- 京东/淘宝当前版本的**按钮文案与页面层级**：来自公开报道与常见文案，未在真机上校准。`prep` 步骤是兜底，不是保证。
- **无障碍能否命中 Compose/RN 渲染的按钮**：通常可以（节点带 text），但存在只有 canvas 绘制的页面。演练就是用来发现这种情况的。
- **小米 HyperOS 的省电策略**对前台服务 + WakeLock 的实际影响：需要在目标机上跑一周看日志。
- 时钟校准的实际精度：HTTP `Date` 只有秒级+网络抖动，真实偏移可能在 ±100 ms；如果目标平台在整点瞬间切换库存，这个误差会吃掉一部分优势。
