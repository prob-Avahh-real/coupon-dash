# 手快

国家补贴券准点助手：到点唤醒、预热目标 App、停在领券页并记录点击结果。它提高准点，不保证领到。

## 用途与 Target 判定

| 平台 | 需要? | 方式 |
|------|-------|------|
| 移动端 | 需要 | Android 原生 app 模块，策略放在 JSON |
| 智能硬件 | 可选 | 没有穿戴输入 |

## 命令

```bash
./gradlew test
```

## Harness / Loop（助手）

- 遵循根 `/Users/skat/AGENTS.md` Harness + Loop
- Guide = 本文件；Sensor = `./gradlew test`
- 同类失误第二次 → 规则或测试（棘轮）

## 验证环 / Done

```bash
./gradlew test
```

**Done 示例**：上面的验证命令通过。目标表里标成可选或未实现的壳可以搁置。
