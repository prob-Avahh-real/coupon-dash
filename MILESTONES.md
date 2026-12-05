# 里程碑

## M0 · 原型（已完成 2026-12-05）

交付物：可编译的 Android APK + 纯逻辑单测。

- [x] 零 AndroidX 工程骨架（AGP 8.7.3 / Kotlin 2.0.21 / Gradle 8.11.1 / compileSdk 34 / targetSdk 33）
- [x] `core`：MiniJson、策略解析与校验、ClockMath、TriggerMath、ArmPlanner
- [x] `core` 单测 37 个，全绿（含 6 个真实策略文件的解析）
- [x] Android 层：无障碍点击、精确闹钟、前台服务状态机、通知、日志、程序化 UI
- [x] 6 个平台策略（京东/淘宝默认开）
- [x] 启动图标（5 个 mipmap 桶，48px 可辨）
- [x] `assembleDebug` 成功，APK 949 KB

验收证据：`gradle testDebugUnitTest` BUILD SUCCESSFUL；`aapt2 dump badging` 包名/权限/图标正确；APK 内含 6 个 assets 策略文件。

## M1 · 单平台真机闭环（待设备）

验收标准（全部满足才算过）：

1. 装到目标机，四项自检全绿（无障碍 / 精确闹钟 / 电池 / 通知）
2. 京东手动停在领券页 → 「演练」通知里出现「找到按钮「…」」
3. 把时间改成 3 分钟后的某一刻，开关打开，**不做任何操作**，到点后：
   - 屏幕自动亮起
   - 京东被拉到前台
   - 通知出现 `已领取 / 未确认 / …`，且 `runs.jsonl` 有对应一行
4. 第二天早上 08:00 再来一次，验证闹钟在真实待机状态下没有丢

## M2 · 多平台校准（需要真实账号）

- 淘宝、拼多多、抖音、苏宁逐个跑演练，回填 `claim.matchAny` 真实文案
- 记录每个平台的 `stopWhen` 实际用词（「已领取」还是「明日再来」）
- 至少一次真实的失败分类验证（抢光/已参与），确认不会误报成功
- 观察 7 天，统计：唤醒成功率、按钮命中率、`UNCONFIRMED` 比例

## M3 · 可发布

- 电池优化/自启动的厂商引导页（小米/华为/OPPO 各一屏）
- release 签名 + `isMinifyEnabled = true` + 资源裁剪
- 策略热更新（从用户选的 URL 拉 JSON，签名校验）——可选，先确认 M2 稳定
