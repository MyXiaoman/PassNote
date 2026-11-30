# PassNote b67 · B1 修复核验（第四轮 / 收尾）

> 审查对象：`PassNote-源码-1.0-b67-20261130-0330.zip`（`Signature.kt:118` → `BUILD = 67`）
> 对照：`passnote66/PassNote-b66/` 与 `PassNote-1.0-b66-终验报告.md`
> 实测：152 个 `.kt` / 32193 行，`@Test` = **567**；新增 1 个测试文件、修改 12 个 `.kt` + `README.md` + `构建说明.md`
> **仍是代码级静态核验，未编译、未跑测试、未连真机。**

---

## 结论：**B1 已修好，放行。**

上一轮终验唯一的中危阻断项 `PasswordThrottledException` 未捕获，四处调用点全部接住，且退出逻辑、`finally` 擦除、文案都正确；同时把 B3 的注释清理和取舍 #3 的 README 说明也一并做完了。剩下的三处都是文档/注释层面的不一致，不影响运行，**不需要第五轮审查**。

---

## 一、B1 逐处核验

| 调用点 | catch | 退出 | 擦除 | 判定 |
|---|---|---|---|---|
| `desktop/.../MasterPasswordConfirmDialog.kt:83-102` | `:85` `catch (PasswordThrottledException)` → `error = PW_THROTTLED` | `:98` `return` | `:99-102` `finally { chars.fill(0) }`，`return` 仍执行 | ✅ |
| `android/.../AndroidMasterPasswordConfirmDialog.kt:73-82` | `:75` 同上 | `:78` `return` | `:79-82` `finally` | ✅ |
| `desktop/.../ChangePasswordDialog.kt:106-111` | `:108` 同上 | `:110` `return@TextButton`，**不会**继续 `onConfirm`（`:116`） | — | ✅ |
| `android/.../AndroidChangePasswordDialog.kt:90-95` | `:92` 同上 | `:94` `return@TextButton` | — | ✅ |

四个都是精确 `catch` 单一异常类型（没有吞掉别的异常），文案统一用现成的 `PW_THROTTLED` + `e.remainingMs / 1000`。`VaultApp.kt:1198-1199` / `VaultScreen.kt:966-967` 那两句「异常会冒给 ChangePasswordDialog，那边会显示 e.message」的错误注释也已删除。**B1 闭环。**

> 一个极小的残留（不新增风险）：改密码框 `oldPw.toCharArray()` 在冷却异常路径不会被擦除——擦除写在 `onVerifyOld` lambda 里、位于 `store.verifyPassword(pw)` 之后，抛异常就跳过了。但 `oldPw` 本身是不可擦除的 `String`（P9 已在 README 如实声明），多一个临时 `CharArray` 不改变暴露面，归入已知残留即可。

**新增 `ThrottledPasswordHandlingTest.kt`（3 条）**：分别断言桌面/安卓所有验密入口附近都有 `catch`，以及 store 层确实「抛」而不是「静默 false」（避免 catch 变死代码而测试仍绿）。第三条这个前提断言设计得不错。

两点值得表扬、也值得留意：
- 注释 `:33-44` 明确写出「core 的单测读 desktop/android 源码，Gradle 不知道这个依赖，改了源码不加 `--rerun-tasks` 会 `UP-TO-DATE` 跳过，**看起来是绿的但其实没跑**」——这个洞察比测试本身更有价值。**但也意味着这条守卫在默认 CI 里可能被跳过**，建议按注释里说的挪到根项目的 `check` 任务。
- 断言是「调用点前后 20 行内出现 `PasswordThrottledException` 字样」+ `codeOnly` 剥注释，能防「新增加密入口忘了 catch」，但正则 `^\s*store\.verifyPassword\(pw\)$` 较窄，改写成 `val ok = ...` 就漏检。源码断言的固有局限，注释 `:31` 也承认了「不能证明异常处理是对的」——可接受。

---

## 二、B3 与取舍 #3 的清理结果

| 上一轮指出 | b67 状态 |
|---|---|
| `VaultFile.kt:28` 写 64 MiB、常量 12 MiB | ✅ 改为「**12 MiB**（见下方『为什么是 12 MiB』）」，同一段 KDoc 不再自相矛盾 |
| `Argon2Params.kt:104`「16 条线程」 | ✅ 已改 |
| `MainActivity.kt:58`「最多 5 分钟 + 一次切后台」 | ✅ 已改（前台 60 秒定时已落地） |
| `SchemaMigration.kt:81`「只接受 Throwable」 | ✅ 已改 |
| `VaultApp/VaultScreen` 改密码框的错误注释 | ✅ 已删 |
| `e2e/PutMinimal.kt:19-20` 设全局 `disableHostnameVerification` + 注释说「程序里也设了」 | ✅ **改成单实例 `SSLParameters`（`:31-37`），并写明「那是 JVM 全局的，生产代码早就不用它了」**，另加 `VAULT_TEST_TRUSTSTORE` 说明。改得比要求更到位 |
| README 第 35 行「用完显式擦除」 | ✅ 新增完整章节 `:37-53`：区分 KEK/DEK/Argon2 输出可擦、UI `TextField` 的 String 与全库明文 JSON 不可擦，还纠正了「JIT 常量折叠 / 字符串驻留」的错误说法。**取舍 #3 现在算做完了** |
| 版本号 / 测试数同步 | ⚠️ 部分（见下） |

---

## 三、剩余三处不阻断的小问题（发版前顺手改）

1. **`Argon2Params.kt:39-45` 仍是一段旧注释**：
```kotlin
// ### 上限取值
// 按「合法场景不会超」定，留足余量：
//   memoryKib  1 GiB —— 默认 64 MiB 的 16 倍
//   iterations 16    —— 默认 3 的 5 倍多
//   parallelism 16   —— 大于 CPU 核数没意义
```
而实际常量是 `262_144 / 8 / 8`，且「按合法场景不会超」正是 P4 批评过的错误依据（这些值来自外部输入）。上一轮只点了 `:104` 那处，这段 `init` 块里更明显的旧说明漏了。**建议改成与 `:71-106` 的 KDoc 一致的表述**，别让同一文件里两套取值并存。

2. **`构建说明.md` 同一份文档两个测试数**：`:15` 与 `:46` 已改成 **567 条**，`Signature.BUILD = 67` 也同步了，但 `:150` 仍写「**564 条**」。改一个数字即可。

3. **B2 未处理**：`pwThrottle`（store 成员）与解锁页 `remember { UnlockThrottle() }` 仍是两套独立计数器，`DesktopVaultStore.kt:71` 的「在哪试都算」仍不准确。上一轮已标为不阻断——稀释从「无限」收敛到「2 倍」，可接受；若顺手改，把 `UnlockThrottle` 注入 store 并让 `unlock()` 也复用即可，否则把那句注释改成「在 verifyPassword 的调用点之间共享」。

---

## 四、仍无法核验 / 建议发版前做的三件事

1. **跑一遍 `:core:test`（567 条）**，并确认 `ThrottledPasswordHandlingTest` 真的执行了（加 `--rerun-tasks`，否则 Gradle 可能跳过）。
2. **三端编译通过**；本轮仍未编译。
3. **真机验一次「有指纹 + IP 直连自签证书」**：`HttpWebDavClient` 的 `builder.sslParameters(endpointIdentificationAlgorithm = null)` 在 JDK 21 上是否真的生效仍未闭环（b33 与 1.0 注释说法相反）。不影响安全，只影响这类 NAS 能否连上。

另：`.dsh-project-memory/`（四个模块共 16 个文件）仍在包里，`.gitignore` 未排除——**开源前删掉**，这是从 b33 提到现在的最后一项发布卫生。

---

## 五、给开发者的一句话

> b67 核验通过：B1 四处 catch 都正确（含 `finally` 擦除与 `return` 退出），新增的跨模块守卫测试连 `--rerun-tasks` 陷阱都写清楚了，README 的擦除边界章节也补得很实在。**可以发版。** 只剩三个小动作：`Argon2Params.kt:39-45` 的旧上限注释、`构建说明.md:150` 的 564→567、以及删掉 `.dsh-project-memory/`；再跑一遍 567 条测试（带 `--rerun-tasks`）和真机 IP 直连验证即可。

---

**最终结论：通过。** 从 b33 的两条致命 TLS 问题到 b67，四轮审查里真正的安全阻断项已全部关闭；这一轮的补丁也没有引入新的「修 A 引 B」。可以收工了。
