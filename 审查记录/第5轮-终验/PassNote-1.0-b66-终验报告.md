# PassNote 1.0 · b66 代码级终验报告

> 审查对象：`PassNote-源码-1.0-b66-20261130-0308.zip`（`Signature.kt:118` → `BUILD = 66`）
> 对照：`PassNote-1.0-第三轮验收意见.md` 的 10 项终验清单 + A1–A7 + 三个取舍；`passnote1/PassNote-1.0/`（1.0 终版）作为改动前基线
> 实测：151 个 `.kt` / 31962 行，`@Test` = **564**；新增 5 个文件、修改 25 个
> **性质：代码级静态终验。** 仍未编译、未跑测试、未连真机 WebDAV；「560/564 条全绿、三端编译通过」无法核验，见第五节。
> 路径与行号均以 `PassNote-b66/` 为根。

---

## 一、结论

**上一轮列的 10 项终验清单，9 项通过、1 项部分通过；三个取舍两个采纳、一个只做了一半。核心安全问题全部修好，可以准备开源——但本轮修 P3 / P8 时引入了一个新的中危 bug（B1），必须先修掉。**

B1 是「冷却中验密抛 `PasswordThrottledException`，三个新验密入口没接住」，属于典型的「修 A 引入 B」：把限速下沉到 store（`verifyPassword` 从静默 `false` 改成抛异常）+ 新增主密码确认框，两者组合出了未捕获异常。**改动量是 4 处 `catch`，不需要再来一轮完整审查；修完 + 跑一遍 564 条测试即可发版。**

---

## 二、上一轮 10 项终验清单 · 逐项结果

| # | 要核的 | 结果 | 证据 |
|---|---|---|---|
| 1 | TLS 真握手的断言与 TrustManager 构造 | ✅ **通过，且优于建议** | `TlsHostnameVerificationTest.kt:35-158`：客户端用 `trustAllChains`（`:96-107`）绕开证书链、`SSLParameters.endpointIdentificationAlgorithm = "HTTPS"`（`:119-121`）只留主机名校验；**对照组** `localhost` 必须成功（`:128-133`），被测 `127.0.0.1` 必须失败（`:136-141`），并钉住异常 message 含 `No subject alternative` / `No name matching` / `SSLPeerUnverifiedException` / `hostname`（`:144-153`）。服务端改成 `accept() → startHandshake() → read()`（`:81-92`），修掉了之前 `unexpected_message: client_hello` 的握手死锁。A1 完全闭环。 |
| 2 | `VaultSync` 下载前检查 / `get()` 流式 | ✅ **通过** | `VaultSync.kt:257-266` 先 `client.stat(path)` 取 `contentLength` 拦截，`:268` 才 `client.get(path)`，`:271` 兜底 `checkSize`。`InputSizeLimitsTest.kt:75-88` 甚至加了源码守卫，断言 `MAX_VAULT_BYTES` 检查出现在 `client.get(path)` **之前**。A2 闭环。 |
| 3 | `allowInsecure` 是否区分 Level | ✅ **通过** | `DesktopSync.kt:236-252` 改成 `when (SyncUrlCheck.check(base))`：`OK` 放行、`PLAINTEXT_HTTP` 仅在 `!allowInsecure` 时拒绝、`NOT_HTTP` **始终**拒绝。`SyncDialog.kt:60,225-245` 的 `insecureConfirmed` 二次点击也落地了。A3 闭环。 |
| 4 | `Pulled` 分支的 `writeLocal` | ✅ **通过** | `VaultSync.kt:288-297` 包了 `runCatching`，失败返回 `LocalWriteFailed(underlying = Pulled(...))`。`VaultSyncTest.kt:505-557` 新增**两条**回归（上传路径 + 拉取路径），都断言了 `underlying` 类型，上传路径还断言「远端确实已更新」。A4 + 我上一轮点的测试盲区一起补上了。 |
| 5 | `StoreDiagnostics.trace` 签名 | ✅ **通过** | `StoreDiagnostics.kt:51` 改成 `trace(event: StoreEvent, e: Throwable)`，`StoreEvent` 是 enum（`:64-70`），输出只取 `e.javaClass.simpleName`（`:54`）。KDoc 第 43-46 行主动承认 b64 那句「从签名上堵死」是假的。`SchemaMigration.kt:83,94` 两处调用都不含 message。A5 闭环。 |
| 6 | `Kdf.argon2id` 运行时堆检查 | ✅ **通过，且更周全** | `Kdf.kt:64-70` 用 `Runtime.maxMemory()` 动态判断，并加了 `withinDefault`（`params.memoryKib <= DEFAULT_MEMORY_KIB` 无条件放行），避免 128 MiB heap 的低端机上「64 MiB 刚好卡线」被误拒——这一层是我上一轮没考虑到的。A6 闭环。 |
| 7 | `MainActivity` 导出清理时机 | ✅ **通过** | `MainActivity.kt:74-94`：`onStart` 起 60 秒定时扫描（`:80-81`）、`onStop` 停表并清一次、`onDestroy` 摘回调；`exportCleanTask`（`:108-114`）前台循环，`clearStaleExports()`（`:60-72`）只删 `lastModified < now - 5min`。取舍 2 的效果承诺现在成立了。 |
| 8 | 两端 `stepUp` 的 `NoHardware` 分支 | ✅ **通过，取舍被采纳** | 新增 `MasterPasswordConfirmDialog.kt`（176 行）与 `AndroidMasterPasswordConfirmDialog.kt`（147 行）。`VaultApp.kt:452-495`：`wrapped == null` 和 `NoVerifierAvailable` **两条路径**都回退到 `pendingStepUp`（`:469`、`:488`），`VaultScreen.kt:321,341` 对称。`VaultApp.kt:1176-1191` / `VaultScreen.kt:945-959` 渲染确认框，`verify` 走 `store.verifyPassword`。理由也写进了 KDoc（`VaultApp.kt:457-467`）。 |
| 9 | `KdfPasswordEncodingTest` 逐字节比对 | ✅ **通过** | `KdfPasswordEncodingTest.kt:43-49` 保留 `legacyEncode`（经 String）作对照，`:51-71` 用 `assertContentEquals` 对 ASCII / 中文 / 混排逐字节比对，失败文案直接写「存量库会打不开」。这个意识比修 bug 本身更值钱。 |
| 10 | 560 条测试全绿 / 三端编译 | ⚠️ **无法核验** | `@Test` 计数 564（比说明多 4 条），但没编译、没跑。`bcpkix-jdk18on:1.79` 确实只在 `testImplementation`（`core/build.gradle.kts:23-25`），没进生产包 ✅。 |

**额外确认落地**：`MAX_VAULT_BYTES` 从 64 MiB 降到 **12 MiB**（`VaultFile.kt:61`），并按「读入后约 5 份复制」算了峰值表（`:42-59`）——比我上一轮只说「降到 8–16 MiB」更严谨；`Argon2Params` 上限 `262_144 / 8 / 8`（`:90,98,106`）；`Base32.MAX_SECRET_CHARS = 1024`、`OtpAuthUri.MAX_URI_CHARS = 8192`；`VaultExporter.kt:69,71` username / password 两列都豁免公式前缀；`VaultApp.kt:259` / `VaultScreen.kt:223` 的 `lockNow()` 都清了 `showChangePassword`；`VaultSyncTest.kt:559-596` 补了首推锁收支平衡测试；`WindowsHelloPort.kt:119` / `AndroidBiometricPort.kt:332` 的 `removeKey()` 都改成失败抛异常；`HttpWebDavClient.kt:125` 保留单实例 `SSLParameters`、`:133` 说明全局属性已删；`AndroidWebDavClient.kt:128` 的 `hostnameVerifier` 仍在有指纹分支内。TLS 主路径没有被改坏。

---

## 三、三个取舍的最终落地

| 取舍 | 我的意见 | b66 实际 | 判定 |
|---|---|---|---|
| #1 P3 拒绝 vs 主密码回退 | 不同意全量拒绝，请补确认框 | 两端各新增确认框，两条路径都回退；`verifyPassword` 现成、调用点零改动 | ✅ **采纳**，且把我给的两条理由写进了组件 KDoc |
| #2 P15 `onStop` vs 5 分钟清理 | 同意你的判断（我上一轮建议有误），但补前台定时 | 5 分钟 stale + `onStart` 60 秒前台扫描 + `onStop`/`onDestroy` 收尾 | ✅ **采纳**，效果承诺现在成立 |
| #3 P9 只修 KDF 一半 | 同意范围，但要求两个零成本缓解 | KDF 侧修得干净；**「缩小明文 String 作用域 + README 如实写」两件都没做** | ⚠️ **只做一半** |

取舍 #3 的缺口：`README.md` 不在本轮 25 个改动文件里，第 35 行仍是「密钥驻留 | 只在内存，用完显式擦除」；`VaultFile.write/read` 的明文 String 作用域也没见调整。`Kdf.kt:127-131` 倒是如实写了「ByteBuffer 擦了也不保证独占，这是减少暴露面不是彻底消除」——代码注释做到了，README 没有。**改一行字的事，开源前补掉**，不阻断验收。

---

## 四、本轮新引入 / 仍遗留的问题

### B1 · 🟠 中危（必须修）· `PasswordThrottledException` 在三个验密入口未捕获

**位置**：抛出点 `desktop/.../DesktopVaultStore.kt:80-84`、`android/.../VaultDiskStore.kt:83-86`；异常定义 `core/.../store/UnlockThrottle.kt:125-127`；**未接住的调用点** `desktop/.../MasterPasswordConfirmDialog.kt:73-88`、`android/.../AndroidMasterPasswordConfirmDialog.kt:67-78`、`desktop/.../ChangePasswordDialog.kt:98-108`、`android/.../AndroidChangePasswordDialog.kt`。全项目只有两处 `catch (e: PasswordThrottledException)`：`VaultApp.kt:1069`、`VaultScreen.kt:1247`（都是「清除所有数据」的第二道验证）。

**现状代码**：
```kotlin
// DesktopVaultStore.kt:80-84
fun verifyPassword(password: CharArray): Boolean {
    if (pwThrottle.isCoolingDown()) {
        throw vault.store.PasswordThrottledException(pwThrottle.remainingSeconds() * 1000)
    }
    ...
}
```
```kotlin
// MasterPasswordConfirmDialog.kt:73-88（AndroidMasterPasswordConfirmDialog.kt:67-78 逐字相同）
val chars = input.toCharArray()
val ok = try {
    verify(chars)                       // ← verify = { store.verifyPassword(pw) }
} finally {
    chars.fill('\u0000')                // 只有 finally，没有 catch
}
```
```kotlin
// ChangePasswordDialog.kt:98-108
if (!onVerifyOld(oldPw.toCharArray())) { error = ... }   // 没有 try/catch
```

**问题**：`verifyPassword` 在冷却中从「静默返回 false」改成「抛异常」，但新增的主密码确认框和原有的改密码框都按「返回 Boolean」写的。`PasswordThrottledException` 是普通 `Exception`（`UnlockThrottle.kt:125`），会一路冒出 Compose 的 `onClick` 回调，没有人接。而 `VaultApp.kt:1198-1199` / `VaultScreen.kt:966-967` 的注释还写着「冷却中被限速拦住时，异常会冒给 ChangePasswordDialog，那边会显示 e.message」——**`ChangePasswordDialog` 里没有 catch，也没有显示 e.message**。`VaultApp.kt:1185` 的「verifyPassword 内部已经处理了限速和冷却」同样具有误导性：它处理了计数，把冷却以异常形式甩给了调用方。又是「注释描述不存在的代码」。

**后果**：用户连续 5 次输错主密码后（无论是在改密码框、导出确认框还是清除数据框），第 6 次点确认 → 抛未捕获异常 → 桌面端界面异常、安卓端可能直接崩溃；用户既看不到「请等待 N 秒」，也拿不到任何可操作提示。更糟的是 `pwThrottle` 是 store 实例成员，冷却状态还在，用户重开对话框再点还是崩，直到冷却结束。不泄露数据，但验密路径崩溃对密码管理器不可接受。这是**修 P8（限速下沉）+ 修 P3（新增确认框）共同引入**的，正是这个项目自己在说明里强调要警惕的链路。

**修复建议**：四处调用点统一 catch，复用已有的 `PW_THROTTLED` 文案（`VaultApp.kt:1071-1074` 已经在用）：
```kotlin
// MasterPasswordConfirmDialog / AndroidMasterPasswordConfirmDialog 的 submit()
val ok = try {
    verify(chars)
} catch (e: vault.store.PasswordThrottledException) {
    error = String.format(s.of(StringKey.PW_THROTTLED), e.remainingMs / 1000)
    return
} finally {
    chars.fill('\u0000')
}
```
```kotlin
// ChangePasswordDialog / AndroidChangePasswordDialog 的确认按钮
val ok = try {
    onVerifyOld(oldPw.toCharArray())
} catch (e: vault.store.PasswordThrottledException) {
    error = String.format(s.of(StringKey.PW_THROTTLED), e.remainingMs / 1000)
    return@TextButton
}
```
更彻底的做法是让 `verifyPassword` 返回 `VerifyResult.Ok / Wrong / Throttled(seconds)` 而不是抛异常——但那要改 4 个调用点的签名，本轮用 catch 即可。补一条测试：`repeat(5) { verifyPassword(wrong) }` 后第 6 次调用，断言抛 `PasswordThrottledException` 且 UI 层能显示等待秒数。顺带把 `VaultApp.kt:1185,1198-1199`、`VaultScreen.kt:966-967` 那三句注释改对。

---

### B2 · 🟢 轻微 · 限速仍是两套独立计数器

**位置**：`DesktopVaultStore.kt:73-78`、`VaultDiskStore.kt:70-79`；对照 `VaultApp.kt:93` / `VaultScreen.kt:121` 的 UI `throttle`

**现状代码**：
```kotlin
// DesktopVaultStore.kt:73-76
 * 解锁走的是 `unlock()`（另一个方法），界面层自己管 throttle。
 * 这里只管 `verifyPassword`，两者互不干扰。
private val pwThrottle = vault.store.UnlockThrottle()
```

**问题**：`verifyPassword` 的 4 个调用点确实共享了 `pwThrottle`（这比 b33 好得多），但它和解锁页 UI 的 `remember { UnlockThrottle() }` 是**两个独立实例**。注释第 71 行写「在哪试都算」，实际只在 verifyPassword 那 4 处算，解锁页不算。攻击者仍可「解锁页试 5 次 + 改密码框试 5 次」，稀释从「无限」收敛到「2 倍」，没有完全消除。我上一轮报告 P8 的中危因此只是收敛，不算闭环。

**修复建议**：把 `UnlockThrottle` 做成 store 的成员并让解锁页复用（或由 UI 注入同一个实例），`unlock()` 也走它。若刻意为之，请把第 71 行「在哪试都算」改成「在 verifyPassword 的调用点之间共享」，别让它读起来像全局。

---

### B3 · 🟢 轻微 · 六处注释/文档与 b66 实现不一致（开源前顺手改）

| 位置 | 写的是 | 实际是 |
|---|---|---|
| `VaultFile.kt:28` | 「库文件大小上限：**64 MiB**」 | `:61` `MAX_VAULT_BYTES = 12L * 1024 * 1024`；同一段 KDoc `:42` 又写「为什么是 **12 MiB**（而不是最初定的 64 MiB）」——**自己打自己** |
| `Argon2Params.kt:104` | 「**16 条线程**在低端机上反而拖慢」 | `MAX_PARALLELISM = 8`（16 是旧上限残留） |
| `SchemaMigration.kt:81` | 「它**只接受 Throwable**、只输出类名」 | `trace(event: StoreEvent, e: Throwable)` 两个参数（意思能懂，但字面不准） |
| `MainActivity.kt:58` | 「残留窗口缩到『最多 5 分钟 + **一次切后台**』」 | 新增了 60 秒前台定时（`:74-82`），应是「最多 5 分钟 + 60 秒」 |
| `VaultApp.kt:1198-1199` / `VaultScreen.kt:966-967` | 「异常会冒给 ChangePasswordDialog，那边会显示 e.message」 | 对话框里没有 catch、没有显示 e.message（见 B1） |
| `e2e/PutMinimal.kt:19-20` | 「关键：程序里设置了 `disableHostnameVerification`，这里也设」+ `System.setProperty(..., "true")` | 生产代码 `HttpWebDavClient.kt:133` 早已删除该属性。e2e 不进产品包，但开源后别人照着跑会关掉自己 JVM 的全局主机名校验，注释更是明晃晃的错误陈述 |

另：`README.md:35` 的「密钥驻留 | 只在内存，用完显式擦除」未按取舍 #3 补正（见第三节）。

> 这个项目已经因为「注释描述理想行为」翻过三次车了。这些都不影响运行，但既然要开源，建议一次性清掉——尤其 `VaultFile.kt` 那处同一个 KDoc 里两个数字。

---

### B4 · 🟢 轻微 · 两处「诚实标注但未闭环」的残留

- **`Kdf.kt:64-70` 的堆检查抛 `IllegalArgumentException`**，而解锁路径 `catch (Throwable)` 按取舍 #1 统一报「主密码不对」。用户拿到一个来自更高参数设备的**合法**库时，会误以为密码错了。建议把这个异常单独识别，给「这个库要求的内存超过本机能力」的中性提示（仍不区分密码错/文件坏）。
- **`VaultSyncTest.kt:559-596` 的「两台设备先后首推」是顺序执行**，注释 `:564` 自己写了「真并发在单测里难稳定复现，这里验的是『第二次发现远端已有会走合并』」。所以「两台设备同时抢同一把哨兵锁」仍无真并发覆盖。诚实标注了，可以接受，记进 backlog 即可。
- **TLS 行为层测的是裸 `SSLSocket`，不是 `HttpWebDavClient` 实例**（`TlsHostnameVerificationTest.kt:116-124`）。它证明「JDK 主机名校验机制有效」+ 源码断言证明「我们没放宽」，但**没有**验证「有指纹 + IP 直连的自签 NAS 到底能不能连上」——也就是上一轮列的「`builder.sslParameters(endpointIdentificationAlgorithm = null)` 在 JDK 21 是否生效」仍未闭环。不影响安全（不生效只是功能连不上），但请真机验一次。

---

## 五、无法核验的部分（必须说清楚）

- **没有编译、没有运行 564 条测试、没有连真机 WebDAV**。说明里的「BUILD 64 / 560 条全绿」与本包 `BUILD = 66 / @Test 564` 也不完全一致（应为 b65/b66 又补了 4 条），建议以本包为准重新跑一遍并更新文档。
- **未验证 `HttpWebDavClient` 在 JDK 21 上的 `sslParameters` 行为**（见 B4）。
- **未验证 Android Keystore 双 alias 在真机上的行为**（`AndroidBiometricPort.kt` 本轮又改了 `removeKey`，仍需真机确认删除失败路径）。
- 未逐行复核：`VaultApp.kt`（2481 行）、`VaultScreen.kt`（1806 行）的界面排版代码；`i18n/Strings.kt` 与 `StringKey.kt` 的全文；`e2e/` 11 个脚本正文；资源 XML / PNG / ICO / `.ps1` / `.cs` / `icons_final.py`；四个模块的 `.dsh-project-memory/*.json`（**开源前请人工过一遍或直接删除**，上一轮已提，本包仍在）。
- 本报告对「代码写了什么」负责，不对「运行时一定如何」负责。

---

## 六、做得好的地方（终验版）

- **A1 的对照组设计**：`localhost` 成功 + `127.0.0.1` 失败 + 钉死异常关键词，让这条测试真正具备鉴别力；`trustAllChains` 精确地把「证书链」这一关隔离掉，只留主机名校验。比我上一轮建议的「把证书装进自定义信任库」更干净。
- **上限按放大系数定**：`VaultFile.kt:42-59` 把「文件 12 MiB × 5 份复制 = 60 MiB < 低端安卓允许的一半」写成表格，而不是拍一个数字。
- **`InputSizeLimitsTest.kt:75-88` 的源码守卫**：断言 `MAX_VAULT_BYTES` 检查出现在 `client.get(path)` 之前，专防后人把检查挪回下载后。虽然又是文本断言，但这次有行为测试配合，且防的是一个极易复发的错误，值得保留。
- **P2 的两条回归测试**：不只断言返回 `LocalWriteFailed`，还断言 `underlying` 类型、断言「远端确实已更新」——把「远端成功、本地失败」这个前提一起钉住了。
- **`verifyPassword` 限速下沉到 store**：把「在哪试都算」从 UI 层挪到数据层，方向正确（共享问题见 B2）。
- **`bcpkix` 严格限定 `testImplementation`**、**`KdfPasswordEncodingTest` 逐字节比对旧实现**、**P9 的 KDoc 主动标注「减少暴露面，不是彻底消除」**——这三处都是「知道自己解决了什么、没解决什么」的表现，比盲目宣称修好了可信得多。
- 新增组件 `MasterPasswordConfirmDialog` 里 `try/finally` 擦 `CharArray`、`action.label/reason` 真正显示给用户、`PasswordVisualTransformation` 默认隐藏——细节到位（唯一缺的是 B1 那个 catch）。

---

## 七、可直接转发给开发者的一段话

> b66 代码级终验完成：**上一轮 10 项清单 9 项通过、1 项无法核验（编译/测试），三个取舍两个采纳一个只做一半。核心安全问题全部修好，可以准备开源。**
> 但有一条必须先修：`verifyPassword` 冷却时抛 `PasswordThrottledException`，而**主密码确认框（两端）、改密码框（两端）四处都没 catch**，只有「清除所有数据」那两处接住了。连输 5 次错密码后第 6 次点确认会冒未捕获异常，桌面异常、安卓可能崩，而且 `VaultApp.kt:1198` 那句「那边会显示 e.message」描述的是不存在的代码。四处加 catch + 用现成的 `PW_THROTTLED` 文案即可，不用再走一轮完整审查。
> 顺手清掉：`VaultFile.kt:28` 写 64 MiB 但常量是 12 MiB、`Argon2Params.kt:104` 写 16 线程但上限是 8、`MainActivity.kt:58` 还写「一次切后台」（已加 60 秒前台定时）、`e2e/PutMinimal.kt:19-20` 还在设 `disableHostnameVerification` 并说「程序里也设了」、README 第 35 行按取舍 #3 补一句 String 生命周期的实话。
> 最后：本包是 BUILD 66 / 564 条 `@Test`，和说明里的 64 / 560 对不上，请按本包重跑并更新文档；我这边没编译、没跑测试、没连真机，这几项仍需你那边出结果。

---

**终验结论：有条件通过。** 修掉 B1（4 处 catch）、跑一遍 564 条测试、真机验一次 IP 直连自签证书，即可发版。B2–B4 与 README/注释清理建议同批提交，不阻断。
