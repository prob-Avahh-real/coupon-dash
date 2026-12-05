# 手快 · Coupon Dash

每天 08:00 的国家补贴券，不该靠你早起盯屏幕。

Android 原生 App：到点唤醒 → 预热目标 App → 停在领券页 → 自动点「领取」→ 告诉你结果。

- 包名 `com.skat.coupondash` · minSdk 26 · targetSdk 33 · 零第三方运行时依赖 · APK ≈ 0.9 MB
- 策略驱动：新增一个平台 = 加一个 JSON 文件，核心流程不动
- 全部计算在本地：不登录、不上传屏幕、不多账号

---

## 先说清楚它值多少

**它提高的是「准点」这件事，不是「必中」。**

券的库存、风控、是否要人脸或验证码，都在平台那一侧。手快能做的是把下面这条链路做对：

| 环节 | 手动 | 手快 |
|---|---|---|
| 8:00 前就位 | 你要盯着时钟 | 07:56 自动唤醒，屏幕保持常亮 |
| App 冷启动 | 3–6 秒，正好错过整点 | 提前 4 分钟预热，进程已在内存 |
| 到达券页面 | 每次都要找入口 | 停在原页面（resume）+ 可选预导航步骤 |
| 点下按钮 | 人的反应 200–400 ms | 时钟校准后，T−250 ms 开始，每 180 ms 一次 |
| 结果 | 「点到了吗？」 | 逐次状态 + 失败原因，写进日志 |

**没有实测过的东西不要当成结论**：按钮文案、页面结构会变，所以每个平台都有「演练」——先跑一次，看它能不能在你的手机、你的 App 版本上找到按钮。演练不过，正式跑也不会过。

---

## 每天 08:00 发生了什么

```
07:56:00  精确闹钟唤醒（提前 warmupSeconds，默认 240s）
          ├─ 前台服务 + CPU WakeLock + 屏幕常亮
          └─ 用 3 个 HTTPS 源的 Date 头校准本机时钟（取最小 RTT 那一半的中位数）

07:56:0x  冷启动目标 App（京东 / 淘宝 …），让进程和页面先热起来

07:59:00  执行策略里的 prep 步骤（可选）：按文案点进「国家补贴」会场
          失败不致命，但会写进通知

07:59:59.75  fireAt = 08:00:00.000 − leadMs(250) − clockOffset
          重扫无障碍树 → 命中 stopWhen 就收手 → 否则点「立即领取」
          每 180 ms 一次，最多 12 次，覆盖 08:00:00 ~ 08:00:02

08:00:0x  判定：已领取 / 已抢光 / 已参与 / 未找到 / 未确认
          → 通知（成功静默，失败高优先级）+ 写 runs.jsonl + 排明天的闹钟
```

设计上有一个刻意的分工：**闹钟只负责「粗唤醒」，毫秒级等待交给前台服务。** Doze 会把精确闹钟抖动几秒——在 T−4min 无所谓，在 T−0.2s 是致命的。前台服务运行期间 CPU 不掉电、`elapsedRealtime` 单调推进，才能稳定落在 08:00:00.0。

---

## 快速开始

```bash
# 1. 构建（本机已验证：Gradle 8.11.1 + JDK 21 + AGP 8.7.3）
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
export ANDROID_HOME=/opt/homebrew/share/android-commandlinetools
~/.gradle/wrapper/dists/gradle-8.11.1-bin/*/gradle-8.11.1/bin/gradle assembleDebug

# 2. 安装（小米/红米需要先打开 开发者选项 → USB 安装）
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant com.skat.coupondash android.permission.POST_NOTIFICATIONS

# 3. 打开 App，按顶部「环境自检」逐项变绿
```

**首次配置只有四件事**，每一件 App 里都有入口：

1. **无障碍服务** → 设置里开启「手快 · 准点点击」（这是自动点击的唯一途径）
2. **精确闹钟** → 允许「闹钟和提醒」
3. **电池优化** → 允许后台不受限（小米还要在「自启动」里放行）
4. **手动进一次券页面**：打开京东 → 搜「国补」→ 进会场 → 停在领券页 → 回桌面。
   之后 `resume` 会直接回到这一页，这是成功率最高的一步。

然后点那个平台的「演练」：

- 通知里出现 `演练完成`，并写明「找到按钮「立即领取」」→ 可以开开关了
- 出现「未找到按钮」→ 通知里会列出当前屏幕的文案，照着它改 `app/src/main/assets/strategies/jd.json` 里的 `claim.matchAny`

---

## 平台矩阵

| 平台 | 包名 | 模式 | 默认 | 说明 |
|---|---|---|---|---|
| 京东 | `com.jingdong.app.mall` | 自动点击 | ✅ | 国补主入口，家电 15% 封顶 1500、数码封顶 500 |
| 淘宝 / 天猫 | `com.taobao.taobao` | 自动点击 | ✅ | 国补走「补贴好运来」类口令 |
| 拼多多 | `com.xunmeng.pinduoduo` | 自动点击 | ⬜ | 券与百亿补贴混排，先手动停页 |
| 抖音商城 | `com.ss.android.ugc.aweme` | 自动点击 | ⬜ | 入口在「商城 → 国家补贴」 |
| 苏宁易购 | `com.suning.mobile.ebuy` | 自动点击 | ⬜ | 地方补贴按省分区 |
| 云闪付 | `com.unionpay` | 仅提醒 | ⬜ | 支付密码/人脸校验，自动点没意义，只准点拉起 + 通知 |

> 包名是公开事实；「每天 08:00 放量」是**本应用的默认值，不是所有平台的规则**。国补按省发额度、先到先得，各省各平台放券时点不同（有 8:00、10:00、20:00 的）。**请按你所在省市的实际时间改「每日开抢时间」**，可以填多个：`08:00,20:00`。
>
> 补贴政策截止 **2026-12-31**（多家媒体一致报道的官方口径），额度用完会提前关通道。
> 比例（家电 15%/封顶 1500、数码 15%/封顶 500）与「每人每类 1 次」同样来自公开报道，未逐条核对部委原文——下单前以 App 内规则页为准。
>
> 还有一点值得先确认：京东的国补主要是「领资格 → 下单抵扣」，**并不是全国统一每天 8 点放一张券**；真正每天定点抢的往往是各省的**消费券/地方补贴券**（云闪付、支付宝、京东地方频道），时点各省不同。这个工具不预设平台规则，时间、包名、按钮文案都可配，所以两种情况都能用——但别把「8 点」当成京东的固定规则。

---

## 策略文件（扩展点）

`app/src/main/assets/strategies/*.json`，一个文件一个平台：

```json
{
  "id": "jd",
  "name": "京东",
  "package": "com.jingdong.app.mall",
  "kind": "in_app",
  "enabledByDefault": true,
  "windows": ["08:00"],
  "leadMs": 250,
  "warmupSeconds": 240,
  "launch": { "kind": "resume" },
  "prep": [{ "matchAny": ["国家补贴"], "waitMs": 1500, "optional": true }],
  "claim": {
    "matchAny": ["立即领取", "去领取", "领取"],
    "stopWhen": ["已领取", "已抢光", "明天再来"],
    "maxTaps": 12,
    "intervalMs": 180
  }
}
```

| 字段 | 作用 | 默认 |
|---|---|---|
| `kind` | `in_app` 自动点击 / `manual` 仅提醒 / `web` 显式不支持 | 必填 |
| `windows` | 策略出厂时间，可多个（App 内的全局时间会覆盖） | 必填 |
| `leadMs` | 提前多少毫秒开始点（补偿点击链路延迟） | 250 |
| `warmupSeconds` | 提前多少秒唤醒并预热 | 240 |
| `launch.kind` | `resume`（回到上次页面）/ `deeplink` / `search` | `resume` |
| `prep[]` | 开抢前的导航点击，`optional` 失败可跳过 | 空 |
| `claim.matchAny` | 要点的按钮文案（包含匹配，忽略空格） | 必填（`in_app`） |
| `claim.stopWhen` | 出现这些词就停手并判定结果 | 空 |
| `claim.maxTaps` / `intervalMs` | 点击上限与间隔 | 12 / 180 |
| `tapAncestorMaxDepth` | 从文字节点向上找可点击祖先的层数 | 6 |

**新增一个平台 = 3 步，核心循环不动：**

1. 复制一份 JSON，改 `id` / `name` / `package` / `claim.matchAny`
2. 放进 `app/src/main/assets/strategies/`
3. 跑 `gradle testDebugUnitTest` —— `BundledStrategyTest` 会真实解析所有文件，写错就红

加完重新装一次 App 即可；不需要改任何 Kotlin。

---

## 已知限制（都是硬的，别绕）

1. **锁屏就点不了。** 有密码的锁屏上，无障碍只能看到锁屏界面。开抢前请保持解锁；App 会在开抢瞬间检查 keyguard，锁着就直接报「开抢时处于锁屏状态」而不是假装成功。
2. **验证码 / 滑块 / 人脸 = 必须人工。** 工具不碰，也不应该碰。云闪付这类直接标 `manual`。
3. **按钮文案会变。** 大促换皮、A/B 测试都会改文案。改 JSON 的 `matchAny` 就行，不用改代码。
4. **风控。** 平台可能判定「非人类点击」并返回「太火爆」。这是服务端行为，本地无法也不应绕过。`intervalMs` 不要低于 100，`maxTaps` 不要超过 20。
5. **厂商省电策略**会杀后台。小米/华为/OPPO 需要在系统设置里额外放行「自启动 + 后台运行」，App 的自检只能检测标准 Android 的电池优化项。
6. **同一时刻只能抢一个 App。** 屏幕只有一个，京东和淘宝都设 08:00 时，服务会串行执行：京东结束后隔 2 秒再拉淘宝，第二个会晚 3–5 秒。如果某平台不是整点放量，把时间错开更有意义。
7. **`windows` 字段会被 App 内的「每日开抢时间」覆盖。** 全局时间才是实际生效的设置；策略里的 `windows` 只是出厂默认值。

---

## 边界

这个工具只做三件事：**读屏幕文字、在你设定的时间点匹配的按钮、记录结果**。

- 不保存账号密码，不调用平台私有接口，不模拟登录
- 不多账号、不刷单、不绕过验证码或风控
- 屏幕内容不出设备（唯一的网络请求是取 HTTP `Date` 头做时钟校准）

券是给真实消费的补贴，一个实名身份每类每年一次。别拿它当羊毛工具。

---

## 开发

```bash
gradle testDebugUnitTest     # 37 个纯 JVM 单测，不依赖模拟器
gradle assembleDebug         # APK
bash tools/install.sh        # 构建 + 安装 + 拉起
bash tools/pull_logs.sh      # 拉 runs.jsonl 到本机
python3 tools/make_icon.py   # 重新生成启动图标
```

```
app/src/main/java/com/skat/coupondash/
├── core/               纯 Kotlin，可在 JVM 单测：JSON、策略校验、时钟、触发时间、文案判定
│   ├── MiniJson.kt     无依赖 JSON 解析（不引 org.json，保证 core 可脱离 Android 测试）
│   ├── Strategy.kt     Strategy / ClaimSpec / RunStatus / StrategyRepo
│   ├── LabelMatch.kt   文案归一化、按钮匹配、stop 文案分类（"已领完" ≠ "已领取"）
│   └── TimeMath.kt     ClockMath（偏移估计）· TriggerMath · ArmPlanner
├── ClickService.kt     无障碍：遍历节点、按文案匹配、点上溯祖先 / 坐标兜底
├── ArmService.kt       状态机：校准 → 预热 → 预导航 → 连点 → 判定 → 通知 → 重排
├── AlarmScheduler.kt   精确闹钟 + 开机/时区/改时间恢复 + 下次时间文案
├── ClockSource.kt      HTTPS Date 头采样
├── Prefs.kt            SharedPreferences + runs.jsonl（只追加）
└── MainActivity.kt     程序化 UI：自检 / 时间 / 平台开关 / 演练 / 日志
```

设计取舍与失败模型见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)，里程碑见 [MILESTONES.md](MILESTONES.md)。
