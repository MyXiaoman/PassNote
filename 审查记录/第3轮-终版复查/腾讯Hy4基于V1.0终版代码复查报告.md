# PassNote 1.0 审查报告

> 审查对象：`PassNote-源码-1.0-终版-20261130-0059.zip`
> 审查方式：静态源码审查 + 与 b33 版逐文件比对；**未编译、未运行测试、未连真机 WebDAV**
> 实测规模：146 个 `.kt` / 30265 行，`@Test` = 543，与提示词一致
> 比对基线：`PassNote-源码-b33-20261128-0229.zip`（137 个 `.kt` / 26025 行 / 482 条测试）；本轮新增 9 个 `.kt`、修改 58 个
> 所有「现状代码」均为源码原文，行号以解压后 `PassNote-1.0/` 为根的相对路径为准

---

> **最前面单独提一句（我认为作者完全没想到的角度）**：`SchemaMigration.kt` 为了防止明文密码出现在界面上，专门把 `e.message` 从返回结果里拿掉了——却在**下一行**用 `println` 把最多 300 字符的 `e.message` 打进 stdout。修复只是把解密后的库内容从「用户眼前」搬到了「进程输出流」：Android 上 `System.out` 会进 Logcat，桌面打包后 stdout 常被日志/崩溃采集收走。这个出口比界面提示更持久、更容易被自动上传，而且不需要用户截图。堵住了前门，顺手开了后窗。

---

## 一、总体评价

整体质量在个人项目里属于第一梯队：密码学原语全部交给 BouncyCastle/JDK，库头解析的长度字段先在分配前校验，nonce 生成被封死在唯一入口，AAD 绑定完整，543 条测试覆盖密度高，注释把「为什么这么写」交代得比大多数商业代码还清楚。**最值得称赞的是这一轮真修掉了一批硬问题**：双端 TLS 主机名校验恢复了默认严格、Java 侧改用单实例 `SSLParameters` 而非 JVM 全局开关、安卓导出明文会在冷启动/下次导出时清理、`ClipboardGuard` 读不到内容时改为无条件清除、自动锁定从「窗口在前台就永不锁」改成只认真实输入、`BiometricPrompt` 的 `CountDownLatch` 加了 60 秒超时、`VaultMerger` 保留 `schemaVersion` 并把 `pinned` 纳入内容比较、冲突副本改为两边都查、CSV 的 password 列不再被公式防护污染。

**最需要担心的是「修复只落到注释里」这个模式仍在继续**：`save()` 的注释说「写盘失败会抛出去」，实际是 `catch → return false`，导致 `SyncResult.LocalWriteFailed` 依旧不可达；`stepUp()` 加了 `requiresVerifier` 判断，却在 `wrapped == null` 时提前 `onVerified()` 直接放行；`Argon2Params` 的「上限」定成 1 GiB，恶意头部仍能打 OOM，而新增的边界测试还把 1 GiB 断言成合法值。另外 `TlsHostnameVerificationTest` 用正则数源码字符串，是「测试通过但什么都没验证」的典型。

结论：**加密本身没有致命缺陷，TLS 主路径已经可以放心；但数据落盘失败与敏感操作验证这两条链没接通，明文日志泄漏是新引入的**。这三类都属于改动很小、不换架构就能修的问题，建议在开源前处理。

---

## 二、严重问题（会导致数据泄露或数据丢失）

### P1 · 反序列化失败时把解密后的库内容明文打进 stdout / Logcat

- **位置**：`core/src/main/kotlin/vault/model/SchemaMigration.kt:79`、`:89`

- **现状代码**：
```kotlin
// ---- 绝不把 e.message 放进结果 ----
//
// kotlinx-serialization 的解析异常 message 里**会带 JSON 片段**，
// 而这个 JSON 是**解密后的库内容**——明文密码、TOTP 密钥全在里面。
//
// 这个字符串最终会显示到界面上（或者被用户截图发出去）。
// 只给一句指向明确的话，细节写日志。
println("[store] 反序列化失败：${e.javaClass.simpleName}: ${e.message?.take(300)}")
```
```kotlin
println("[store] 迁移失败 $version -> $appVersion：${it.javaClass.simpleName}: ${it.message?.take(300)}")
```

- **问题**：注释的判断完全正确——kotlinx-serialization 的异常 message 会带出错点附近的 JSON 输入，而这里的输入是 `VaultFile.read()` 刚解密出来的全库明文。但「细节写日志」被实现成了 `println` 到**标准输出**，不是可控的日志门面：Android 会把 `System.out` 重定向到 Logcat，桌面 MSI 的 stdout 常被安装器、崩溃收集器或用户重定向到文件。更糟的是，注释明说「这个字符串最终会显示到界面上（或者被用户截图发出去）」是**要避免**的风险，结果下一行就把它交给了一个比界面更持久、更可能被自动上传的通道。且 `println` 没有开关、没有级别、没有脱敏，`take(300)` 只限制长度，不限制内容。

- **后果**：只要库文件有一个字节损坏（或用户拿到一个畸形/未来版本的库），解密后的账号密码、TOTP secret 片段就会被写进进程输出流；在 Android 上同机具备 Logcat 读取能力的组件、ADB 日志、崩溃上报 ZIP 都可能拿到。这类泄漏不需要攻击者猜密码，也不需要用户主动截图，且事后无法擦除。这是本轮**新引入**的问题：b33 版只是把 message 放进返回字符串（会被 UI 展示），1.0 版为了修它反而开了日志出口。

- **修复建议**：删掉两处 `println`，只保留异常类型与一句中性提示；如果确实要保留诊断信息，写入一个只在 debug 构建开启、且明确脱敏的通道。

```kotlin
} catch (e: Throwable) {
    // 绝不输出 e.message：它可能包含解密后的库内容（明文密码 / TOTP secret）。
    // 只记类型，且只在 debug 构建输出；生产构建完全静默。
    if (BuildConfig.DEBUG) System.err.println("[store] 反序列化失败：${e.javaClass.simpleName}")
    return Result.Failed(vault.i18n.AppStrings.of(vault.i18n.StringKey.STORE_PARSE_FAIL))
}
```
```kotlin
}.getOrElse {
    if (BuildConfig.DEBUG) System.err.println("[store] 迁移失败：$version -> $appVersion (${it.javaClass.simpleName})")
    Result.Failed(vault.i18n.AppStrings.of(vault.i18n.StringKey.STORE_MIGRATE_FAIL))
}
```
并补一条测试：捕获 stdout，构造一个 `password = "S3cr3t-DO-NOT-LOG"` 的畸形 JSON，断言输出里**不含**该字符串。

---

### P2 · `save()` 吞掉写盘失败，`LocalWriteFailed` 第二次成为死代码

- **位置**：`desktop/src/main/kotlin/vault/desktop/VaultApp.kt:487-508`、`android/src/main/kotlin/vault/android/VaultScreen.kt:407-422`；接入点 `VaultApp.kt:1286`、`VaultScreen.kt:1114`；被架空的逻辑 `core/src/main/kotlin/vault/sync/VaultSync.kt:273`

- **现状代码**：
```kotlin
// VaultApp.kt:483-485（注释）
 * 现在写盘失败会抛出去，且 **`payload` 不更新**。

// VaultApp.kt:487-507（代码）
fun save(p: VaultPayload): Boolean {
    val k = keyring ?: return false
    return try {
        store.save(k, p)
        payload = p
        true
    } catch (e: Throwable) {
        toast = String.format(..., e.message?.take(80) ?: e.javaClass.simpleName)
        false          // ← 不抛，只返回 false
    }
}
```
```kotlin
// VaultApp.kt:1286 / VaultScreen.kt:1114
onMerged = { merged -> save(merged) }        // Boolean 被函数类型 (VaultPayload) -> Unit 丢弃
onSynced = { merged -> save(merged) }
```
```kotlin
// VaultSync.kt:273 —— 唯一能产生 LocalWriteFailed 的地方
val localWriteError = runCatching { writeLocal(merged) }.exceptionOrNull()
```

- **问题**：`save()` 的注释说「会抛出去」，代码却把 `Throwable` 全部 catch 成 `false`。`writeLocal` 的类型是 `(VaultPayload) -> Unit`，Kotlin 允许返回非 Unit 的 lambda 隐式丢弃返回值，于是 `save()` 的 `false` 悄无声息地消失。`runCatching { writeLocal(merged) }` 永远成功，`SyncResult.LocalWriteFailed` 永远不可达，两端 `DesktopSync.kt:292` / `SyncPanel.kt:410` 里那段「已上传到远端，但本地保存失败」的提示也永远不会出现。b33 版是 `runCatching { store.save(...) }` 吞异常，1.0 版换成 `try/catch + Boolean`——**形式变了，链路还是断的**，而且注释比 b33 更自信。

  顺带产生一个新矛盾：`save()` 失败时弹 toast「保存失败」，但 `VaultSync` 照常返回 `Merged`/`Pushed`，同步面板又弹「已双向合并」。同一时刻两条相反的消息，用户无从判断该信哪个。

- **后果**：磁盘满、文件被占用、`Files.move` 失败、Windows 权限异常时，远端已经更新成功，本地没写进去，界面显示同步成功；重启后本机回到旧状态，用户以为数据丢了或同步把数据改坏了。`VaultApp.kt` 的墓碑清理、记录编辑等所有走 `save()` 的路径都会出现「假成功」。这类静默丢失是密码管理器最不能接受的错误，且**没有任何现有测试能发现它**（见第四节补充）。

- **修复建议**：两端各改一行，把 `false` 转换成异常，让已有的 `LocalWriteFailed` 机制真正生效；`save()` 保留 Boolean 供其他 15 个调用点使用。

```kotlin
// VaultApp.kt:1286（VaultScreen.kt:1114 同理）
onMerged = { merged ->
    if (!save(merged)) error("本地保存失败，合并结果未落盘")
},
```
更彻底的做法是让 `writeLocal` 的签名返回 `Result<Unit>` 或直接抛 `IOException`，从类型上杜绝「返回值被丢弃」；但上面这一行改动最小、能立刻让现有机制生效。同时补测试：`writeLocal` 抛异常 → 断言 `sync()` 返回 `LocalWriteFailed` 且 `underlying` 为 `Merged`/`Pushed`。

---

### P3 · `stepUp()` 提前放行，`requiresVerifier` 对未配生物识别的用户完全失效

- **位置**：`desktop/src/main/kotlin/vault/desktop/VaultApp.kt:434-441`、`android/src/main/kotlin/vault/android/VaultScreen.kt:291-297`；被绕过的判断 `VaultApp.kt:450-459`、`VaultScreen.kt:306-313`

- **现状代码**：
```kotlin
fun stepUp(action: vault.biometric.SensitiveAction, onVerified: () -> Unit) {
    val wrapped = helloPort.readStored()
    if (wrapped == null) {
        // 没配生物识别 → 直接放行，但要明确告诉用户这次没验
        toast = s.of(vault.i18n.StringKey.NO_HELLO_NO_STEPUP)
        onVerified()                    // ← 提前返回，根本不调 verify()
        return
    }
    ...
    when (r) {
        is StepUpResult.NoVerifierAvailable -> {
            // 高危操作**拒绝执行**并引导去配置——
            // 只是提示但照样放行，等于没拦。
            if (action.requiresVerifier) { toast = ... } else { onVerified() }
        }
    }
}
```

- **问题**：`SensitiveAction` 新增了 `requiresVerifier` 字段（`DELETE_ALL` / `EXPORT` / `CHANGE_PASSWORD` / `DISABLE_BIOMETRIC` 为 `true`），`NoVerifierAvailable` 也带上了 `action`，判断逻辑写在 `StepUpVerifier.verify()` **返回之后**。但 `stepUp()` 在 `wrapped == null` 时直接 `onVerified()` 返回，压根不会调用 `verify()`，因此 `NoVerifierAvailable` 分支在「没配生物识别」这个最常见的场景下**永远走不到**。注释第 452-453 行刚说完「只是提示但照样放行，等于没拦」，而上面第 439 行做的正是「照样放行」。两端代码一致，说明是复制粘贴的同源问题。

- **后果**：对没有启用 Windows Hello / 指纹的用户（很可能是多数），导出全库明文、清除所有数据、修改主密码这三个「不可逆」操作全部零验证。场景：用户解锁后短暂离开电脑/把手机递给别人，对方进设置直接导出一份含全部密码与 TOTP secret 的明文 CSV，或点「清除所有数据」把库、备份、配置一次删光。用户甚至不会看到指纹框，只看到一句 toast。产品把这些操作列为需要拦截的高危项，实现却没有任何拦截。

- **修复建议**：把 `requiresVerifier` 的判断提到最前面，未配验证器时**拒绝或回退到主密码**，不要静默放行。

```kotlin
fun stepUp(action: SensitiveAction, onVerified: () -> Unit) {
    val wrapped = helloPort.readStored()
    if (wrapped == null) {
        if (action.requiresVerifier) {
            // 没有生物识别 → 回退到「重新输入主密码」，而不是放行
            showMasterPasswordConfirm(
                title = action.label,
                reason = action.reason,
                onVerified = { pw -> if (store.verifyPassword(pw)) onVerified() },
                onCancel = { toast = s.of(StringKey.STEPUP_NEED_BIOMETRIC) },
            )
        } else {
            toast = s.of(StringKey.NO_HELLO_NO_STEPUP)
            onVerified()
        }
        return
    }
    ... // 其余不变
}
```
如果暂时不想做主密码确认框，最小改动是在 `wrapped == null && action.requiresVerifier` 时直接拒绝并显示 `STEPUP_NEED_BIOMETRIC`（宁可让没配指纹的用户做不了导出，也不要让保护形同虚设），并在设置页说明「启用生物识别后才能导出/清除数据」。补测试：`wrappedDek = null` + `EXPORT` → 断言 `onVerified` 未被调用。

---

## 三、中等问题（功能缺陷或可被利用的弱点）

### P4 · Argon2 参数上限 1 GiB，恶意库头仍能打 OOM，且测试把 1 GiB 固化成合法

- **位置**：`core/src/main/kotlin/vault/crypto/Argon2Params.kt:76-82`、`:46-54`；执行点 `core/src/main/kotlin/vault/crypto/Kdf.kt:40-46`；测试 `core/src/test/kotlin/vault/crypto/Argon2ParamsBoundsTest.kt:62-71`

- **现状代码**：
```kotlin
const val MAX_MEMORY_KIB = 1_048_576   // 1 GiB
const val MAX_ITERATIONS = 16
const val MAX_PARALLELISM = 16
require(memoryKib <= MAX_MEMORY_KIB) { "内存参数过大：...（疑似恶意文件）" }
```
```kotlin
// Argon2ParamsBoundsTest.kt:62-71
@Test fun `边界值本身是允许的`() {
    val p = Argon2Params(
        memoryKib = Argon2Params.MAX_MEMORY_KIB,
        iterations = Argon2Params.MAX_ITERATIONS,
        parallelism = Argon2Params.MAX_PARALLELISM,
    )
    assertEquals(Argon2Params.MAX_MEMORY_KIB, p.memoryKib)
}
```

- **问题**：b33 版没有上限，1.0 版加了——**方向完全正确，`init` 里校验也覆盖了所有构造路径**（包括 `fromHeaderBytes`），这一点值得肯定。但上限按「理论上合法」而不是「实际可用内存」来定：BouncyCastle 的 `withMemoryAsKB(1_048_576)` 会尝试在 JVM 堆里分配约 1 GiB，桌面默认堆通常远小于此，安卓更是必被 LMK 杀掉；`iterations = 16` 是默认值的 5 倍多，`parallelism = 16` 起 16 条线程。攻击者只需把库头 12 字节写成 `0x00100000 / 0x10 / 0x10`（全部**通过校验**），用户解锁或同步时就会触发 OOM/长时间冻结。而 Argon2 派生发生在任何 GCM 认证之前，AAD 保护不到这一步。

  更麻烦的是测试：`边界值本身是允许的` 只断言「参数对象能构造」，从不断言「这个参数能安全执行」，等于把 1 GiB 这个危险值钉成了规格。提示词说「测试通过不代表正确」，这里是标准案例。

- **后果**：12 字节、不需要主密码、不需要网络凭据，就能让桌面端崩溃、安卓端 ANR/被杀；配合取舍 #1（所有失败都报「主密码不对」），用户会反复试密码甚至以为库坏了去删库重来。

- **修复建议**：按目标平台的最坏可用堆定上限，而不是按「合法场景不会超」。默认 64 MiB，给 4 倍余量已经很宽：

```kotlin
const val MAX_MEMORY_KIB = 262_144       // 256 MiB = 默认值的 4 倍
const val MAX_ITERATIONS = 8
const val MAX_PARALLELISM = 8
```
把 `边界值本身是允许的` 改成「边界值构造成功 **且** 该参数下 Argon2 能在内存受限环境完成」，或至少把上限测试与「内存预算」常量关联起来（例如断言 `MAX_MEMORY_KIB <= Runtime.getRuntime().maxMemory() / 1024 / 2`），让测试真正约束住风险。

---

### P5 · 桌面端 `http://` 实际是硬拒绝，与取舍 #5 和代码注释都不一致

- **位置**：`desktop/src/main/kotlin/vault/desktop/DesktopSync.kt:207-220`、`desktop/src/main/kotlin/vault/desktop/SyncDialog.kt:201-225`；对照 `android/src/main/kotlin/vault/android/SyncPanel.kt:308-324`

- **现状代码**：
```kotlin
// DesktopSync.kt:212-220
// 界面层（SyncDialog）已经做过一次确认，但这里再挡一道：
// `run()` 是公共入口，可能被别的地方调用（比如将来的自动同步）。
// 逻辑层不该假设调用方一定做过检查。
vault.sync.SyncUrlCheck.warning(base)?.let { w ->
    return DesktopSyncResult.Failure(w)      // ← 无条件拒绝，同步根本不执行
}
```
```kotlin
// SyncPanel.kt:316-324（安卓）
val httpWarn = vault.sync.SyncUrlCheck.warning(url)
if (httpWarn != null && !httpWarningShown) {
    httpWarningShown = true
    resultMsg = httpWarn
    return@TextButton                        // 第一次拦下，再点一次继续
}
```

- **问题**：提示词取舍 #5 明确写「`http://` 只警告不拒绝，理由：局域网内确实有用户用无证书的老 NAS，硬拒绝会让这些用户完全无法使用」。安卓端实现符合这个描述（警告 + 二次点击继续）；桌面端 `run()` 却把 `warning()` 直接变成 `Failure` 返回，**点多少次都同步不了**。而且 `DesktopSync.kt:212` 的注释声称「界面层（SyncDialog）已经做过一次确认」，但 `SyncDialog.kt` 的确认按钮里没有任何 http 确认状态或 `allowInsecure` 参数，直接 `settings.save` + `run()`——这句注释描述的是不存在的界面。全局搜索 `SyncUrlCheck` 在桌面 UI 里零命中，可以确认没有第二道确认。

- **后果**：用老 NAS / HTTP 反向代理的用户在 Windows 端完全无法同步，且错误信息只是一句警告文案，没有「再点一次继续」的引导；安卓端却能用。同一个产品双端行为分叉，而 README 宣称双端一致。这不是安全漏洞，是实打实的功能缺陷 + 文档失真。

- **修复建议**：两条路选一条，别让文档和代码各说各话。若要保留取舍 #5，给 `run()` 增加一个显式的确认参数并与安卓对齐：

```kotlin
fun run(..., allowPlaintextHttp: Boolean = false, ...): DesktopSyncResult {
    ...
    val warn = SyncUrlCheck.warning(base)
    if (warn != null && !allowPlaintextHttp) {
        return DesktopSyncResult.Failure(warn, needsHttpConfirmation = true)
    }
    ...
}
```
`SyncDialog` 收到 `needsHttpConfirmation` 后显示警告框，用户点「仍然继续」再以 `allowPlaintextHttp = true` 重调。若决定改成硬拒绝，则更新提示词、README 和 `SyncUrlCheck.kt:21-26` 的注释，并让安卓端也照做——**但请先确认这确实是产品决定**。

---

### P6 · TLS「回归测试」只数源码字符串，检不出它声称要防的那个 bug

- **位置**：`core/src/test/kotlin/vault/sync/TlsHostnameVerificationTest.kt:41-49`、`:63-119`；注释 `:25-30`

- **现状代码**：
```kotlin
// 为什么不用真的 TLS 握手
// 那需要准备测试证书、起本地 HTTPS 服务，成本高。
private fun readCodeOnly(relPath: String): String { /* 读源码、剥注释 */ }
```
```kotlin
@Test fun `安卓没指纹时走系统默认校验`() {
    val occurrences = Regex("""hostnameVerifier\s*\(HostnameVerifier""").findAll(src).count()
    assertTrue(occurrences <= 1,
        "hostnameVerifier 出现 $occurrences 次——只允许在有指纹分支里出现一次。")
}
```

- **问题**：四个测试全部是「读源文件 → 正则/contains 断言」，不建立任何 TLS 连接。最要命的是最后一条：注释写「**必须**只出现在 pinned 那个 if 块里」，实际断言只数了**出现次数 ≤ 1**，完全没检查位置。b33 版的原始漏洞正是「无指纹分支里放了一个 `hostnameVerifier { _,_ -> true }`」——那种代码里 `hostnameVerifier` 也只出现一次，这个测试会**绿**。换句话说，这个回归测试防不住它自己在注释里描述的回归。此外 `readSource()` 从 `user.dir` 向上遍历找文件，测试工作目录一变就抛 `AssertionError`（与被测行为无关），路径写死也让它随重构而红。

  另有两处小瑕疵：`import kotlin.test.assertTrue` 在第 5、6 行重复导入；`有指纹时用单实例 SSLParameters` 只断言字符串存在，不验证 JDK 是否真的尊重 `endpointIdentificationAlgorithm = null`（b33 的注释曾说「JDK 内部会覆盖，不受 sslParameters 控制」，两版说法相反，我没能静态确认，见文末「未验证项」）。

- **后果**：543 条测试全绿给人「TLS 已锁死」的错觉；将来有人为了修「IP 直连连不上」把放宽加回无指纹分支，测试照样通过。这是提示词注意事项第 3 条最典型的实证。

- **修复建议**：保留源码断言做「防手滑」的补充，但必须补一条**行为测试**：用本地 `HttpsServer` + 一张 CN/SAN 为 `wrong.example` 的合法自签证书，分别构造「无指纹」和「有指纹」两个客户端，断言前者握手失败（主机名不匹配）、后者在指纹匹配时成功、指纹不匹配时失败。JDK 侧另测 `builder.sslParameters(...)` 在目标 JDK 21 上是否真的生效。

---

### P7 · `VaultSync` 首推分支会双重 UNLOCK，并在「释放 → 重新抢锁」之间留竞态窗口

- **位置**：`core/src/main/kotlin/vault/sync/VaultSync.kt:209-236`

- **现状代码**：
```kotlin
if (remoteStat == null) {
    ensureSentinelExists()
    val firstTok = client.lock(config.lockPath, config.lockTimeoutSeconds)
    try {
        val again = client.stat(path)
        if (again != null) {
            client.unlock(config.lockPath, firstTok)          // ① 显式解锁
        } else {
            ...
            client.move(tmpPath, path, lockToken = firstTok, overwrite = false)
            return SyncResult.Pushed(...)
        }
    } finally {
        runCatching { client.unlock(config.lockPath, firstTok) }   // ② 又解锁一次
    }
}
// 掉出 if，继续走 lockSentinel() 重新抢锁
val token = lockSentinel()
```

- **问题**：① `again != null` 时解锁两次，第二次 UNLOCK 对已释放的锁通常回 409/412，被 `runCatching` 吞掉，多一次无谓请求。② 成功 `return Pushed` 时 finally 也会执行一次 UNLOCK，而第 229 行注释说「正常返回时锁已经随 move 带走了（某些实现会）」——WebDAV 的 LOCK token 不会随 MOVE 释放，这行注释是错的，不过 finally 里的解锁反而是必要的。③ 真正的竞态：`again != null` 分支先释放锁，然后掉到下面 `lockSentinel()` 重新抢，中间有个窗口；另一台设备可以在这个窗口抢到锁并推送，本机再 `stat/get/合并` 时看到的是对方刚推的版本。合并本身能处理，但 `lockSentinel()` 有 3 次重试上限，若锁恰好被长时间占住，用户会看到「别人正在同步，稍后再试」而不是正常完成。

  顺带：`client.move(..., lockToken = firstTok, ...)` 传了 token，但 `HttpWebDavClient.move()` 按项目实测结论**刻意不发 `If:` 头**，token 参数被忽略（`VaultSync.kt:262` 的主路径更是直接传 `null`）。哨兵锁是**协作式**互斥，不覆盖 `vault.db` 本身；这是取舍 #3 的固有边界，我不当 bug 报，见第五节。

- **后果**：多一台设备并发首推时，出现一次多余的失败请求、一次可能的 423 提示；极端情况下同步被推迟一轮。不丢数据，但并发路径的正确性没被钉死（`VaultSyncTest.kt:84` 只断言「存在 LOCK」，不数 UNLOCK 次数、不模拟两台设备）。

- **修复建议**：用单一持有状态，避免「解锁后重新抢」：

```kotlin
val firstTok = client.lock(config.lockPath, config.lockTimeoutSeconds)
var tokenReleased = false
try {
    val again = client.stat(path)
    if (again == null) {
        val bytes = file.write(keyring, local)
        client.put(tmpPath, bytes)
        client.move(tmpPath, path, lockToken = null, overwrite = false)
        return SyncResult.Pushed(client.stat(path)?.etag)
    }
    // 远端已存在：把 firstTok 直接带到下面的主流程，不释放、不重抢
    return doSyncWithToken(again, firstTok, local, keyring, writeLocal)
} finally {
    if (!tokenReleased) runCatching { client.unlock(config.lockPath, firstTok) }
}
```
即把「抢锁」与「持锁执行」合成一条路径；`doSyncWithToken` 复用现有 `try/finally` 的解锁逻辑。补一条并发测试：两个 `VaultSync` 实例共享同一个 `InMemoryWebDav`，同时对空远端 `sync()`，断言只有一次 MOVE、且 UNLOCK 次数等于 LOCK 次数。

---

### P8 · 外部输入（库文件 / Base32 / OTP URI）没有总量上限，多层复制放大内存

- **位置**：`core/src/main/kotlin/vault/store/VaultHeader.kt:95-137`、`core/src/main/kotlin/vault/store/VaultFile.kt:70-93`、`core/src/main/kotlin/vault/otp/Base32.kt:39-79`

- **现状代码**：
```kotlin
// VaultHeader.kt:115-122 —— 单个长度字段的校验是**对的**
val dekLen = readUInt16(bytes, off); off += 2
require(dekLen in 1..65535) { "wrappedDek 长度非法：$dekLen" }
require(bytes.size >= off + dekLen) { "文件被截断：..." }
val wrappedDek = bytes.copyOfRange(off, off + dekLen); off += dekLen
```
```kotlin
// VaultFile.kt:71, 93, 95
val (parts, _, encrypted) = VaultHeader.split(fileBytes)   // ① copyOfRange 出 encrypted
val plain = AesGcm.decrypt(dek, encrypted, aad)            // ②③ 内部又 copyOfRange 两次 + doFinal
val text = plain.toString(Charsets.UTF_8)                 // ④ 不可擦除的 String
```
```kotlin
// Base32.kt:40-47 —— 无长度上限
val cleaned = input.replace(" ", "").replace("-", "")...replace("=", "").uppercase()
```

- **问题**：**先说没问题的部分**：`wrapped_dek_len` 是 uint16，且 `require(bytes.size >= off + dekLen)` 在 `copyOfRange` 之前，不存在「`Length = Int.MAX_VALUE` 直接分配」的漏洞；`Argon2Params` 的边界也在构造时校验；`SchemaMigration` 会拒绝未来版本；OTP URI 的 UTF-8 编解码不对称在本轮已修（新 `OtpAuthUriTest` 覆盖）。这些都是对的。

  剩下的问题是**总量**：`client.get(path)` 把远端文件整个读进 `ByteArray`，`split` 又复制一份加密区，`AesGcm.decrypt` 内部再切出 nonce/ct 两份，`doFinal` 产生明文，最后 `toString` 生成一个 `String`——峰值约 4~5 倍文件大小，且没有任何 `MAX_VAULT_FILE_BYTES` 约束。`Base32.decode` 也没有输入长度上限，一串来自二维码的 10 MB 字符串会触发多次 `replace` 全量复制 + `ByteArrayOutputStream` 线性增长。这两处都属于「单字段校验正确、整体输入无边界」。

  另外 `Base32.kt:46` 的 `.replace("=", "")` 移除的是**任意位置**的 `=`，而文件头注释第 13-14 行写着「允许**尾部** `=` 填充」「遇到非法字符必须报错，不能静默跳过」——中间夹一个 `=` 会被静默吞掉，产出「看起来正常但解不开」的密钥，正是注释说要避免的情况。

- **后果**：恶意/损坏的超大库文件（WebDAV 服务器可投放）能让桌面 OOM、安卓被 LMK 杀掉；畸形二维码密钥会被静默接受再导致 TOTP 一直不对。都不泄露数据，但属于外部输入健壮性缺口。

- **修复建议**：
```kotlin
// VaultHeader.kt
const val MAX_FILE_BYTES = 64 * 1024 * 1024   // 64 MiB，远超正常密码库
fun decode(bytes: ByteArray): Pair<Parts, Int> {
    require(bytes.size <= MAX_FILE_BYTES) { "库文件过大：${bytes.size} 字节" }
    ...
}
```
`Base32.decode` 加 `require(input.length <= 8192)`（TOTP secret 实际不超过几百字符），并把填充处理改成只去尾部：
```kotlin
val cleaned = input.trim().replace(" ", "").replace("-", "")
    .replace("\n", "").replace("\r", "").replace("\t", "")
    .trimEnd('=').uppercase()
```

---

### P9 · 主密码在派生前被转成不可擦除的 `String`

- **位置**：`core/src/main/kotlin/vault/crypto/Kdf.kt:62-69`；另见 `core/src/main/kotlin/vault/store/VaultFile.kt:51`、`:95`

- **现状代码**：
```kotlin
private fun CharArray.toUtf8Bytes(): ByteArray {
    val sb = StringBuilder(size)
    for (c in this) sb.append(c)
    val bytes = sb.toString().toByteArray(Charsets.UTF_8)   // ← String 无法擦除
    for (i in sb.indices) sb.setCharAt(i, '\u0000')          // 只清了 StringBuilder
    return bytes
}
```

- **问题**：提示词第一优先级第 4 点专门问「有没有把密钥放进 `String`（不可擦除）」。答案是**有**：`sb.toString()` 生成的主密码 String 留在堆里直到 GC，`pwBytes.fill(0)` 只擦掉了由它派生的 `ByteArray`。同理 `VaultFile.write` 的 `json.encodeToString(...)` 和 `read` 的 `plain.toString(...)` 会把**全库明文 JSON**变成不可擦除的 String，而 `finally` 里的 `plainBytes.fill(0)` / `plain.fill(0)` 只擦了字节数组。注释第 66 行自己标了「尽力而为，JVM 不保证」，态度是诚实的，但 README「密钥用完显式擦除」的表述对主密码和明文数据并不成立。

  DEK 本身的擦除大部分路径是对的（`requireDek()` 返回副本、`fromDek()` 复制持有、`finally` 成片覆盖），这一点**没问题**；问题只在「密码/明文经过 String」这条链。

- **后果**：能读进程内存的东西（heap dump、崩溃转储、调试器、Android 内存取证）可以从堆里捞到主密码或全库明文 JSON，绕开加密。需要本地内存读取能力，不是远程漏洞，但对密码管理器属于纵深防御缺口。

- **修复建议**：这是 JVM 的固有限制，不要为了「彻底」去换序列化框架。可做的是：① 主密码转字节不经 String，直接按 UTF-8 编码写进 `ByteArray`（手写编码或用 `CharsetEncoder` 对 `CharBuffer.wrap(password)` 编码），避免 `sb.toString()`；② 把明文 JSON 的持有范围缩到最小作用域，**绝不放进异常 message 或日志**（P1）；③ 在 README 把「密钥驻留」改成「DEK 用完显式擦除；主密码与明文数据的生命周期受 JVM String 限制」。

```kotlin
private fun CharArray.toUtf8Bytes(): ByteArray {
    val encoder = Charsets.UTF_8.newEncoder()
    val bb = encoder.encode(java.nio.CharBuffer.wrap(this))
    val out = ByteArray(bb.remaining())
    bb.get(out)
    return out            // 全程不产生 String
}
```

---

### P10 · 关闭生物识别时，Keystore 删除失败会被静默吞掉

- **位置**：`android/src/main/kotlin/vault/android/AndroidBiometricPort.kt:317-327`；依赖方 `core/src/main/kotlin/vault/biometric/BiometricPolicy.kt:140-149`

- **现状代码**：
```kotlin
override fun removeKey() {
    runCatching {
        val ks = java.security.KeyStore.getInstance(ANDROID_KEYSTORE)
        ks.load(null)
        listOf(LEGACY_ALIAS, ALIAS_A, ALIAS_B).forEach { alias ->
            if (ks.containsAlias(alias)) ks.deleteEntry(alias)
        }
    }                                  // ← 异常被完全吞掉
    prefs.edit().remove(PREF_WRAPPED).remove(PREF_ALIAS).apply()
}
```
```kotlin
// BiometricPolicy.kt:140-149
fun disable(): DisableResult {
    return try {
        port.removeKey()               // 返回 Unit，永远不抛
        ...
        DisableResult.Success
    } catch (e: Exception) {
        DisableResult.Failure("关闭失败，密钥可能仍在系统里：${e.message}")
    }
}
```

- **问题**：`BiometricPolicy.disable()` 的注释明确写「**必须真的删掉系统里的密钥**，只清本地标志位是不够的」，并用 catch 来报告删除失败。但 `removeKey()` 是 `Unit`、整个 Keystore 操作包在 `runCatching` 里且不检查返回值，所以异常永远不会冒泡，`DisableResult.Failure` 是死分支。用户看到「已关闭生物识别」，而 Keystore 里可能还留着密钥。

  好消息是：即使密钥残留，`prefs` 里的 `wrapped_dek` 和 `PREF_ALIAS` 都清了，`storedWrappedDek()` 返回 null，UI 不会显示生物解锁按钮，残留密钥解不开任何数据——**不会导致库被打开**。所以这是「报告失真」而非直接泄密。

- **后果**：用户/开发者误以为「关闭」是可靠的；在「新增指纹导致密钥失效」后的清理路径（`unwrapDek` 的 catch 也调 `removeKey()`）同样可能留下孤儿密钥。

- **修复建议**：让 `removeKey()` 返回失败清单并在 `BiometricPort` 接口上体现，或至少把异常重抛给策略层：
```kotlin
override fun removeKey() {
    val ks = java.security.KeyStore.getInstance(ANDROID_KEYSTORE)
    ks.load(null)
    val failed = mutableListOf<String>()
    listOf(LEGACY_ALIAS, ALIAS_A, ALIAS_B).forEach { alias ->
        runCatching { if (ks.containsAlias(alias)) ks.deleteEntry(alias) }
            .onFailure { failed += alias }
    }
    prefs.edit().remove(PREF_WRAPPED).remove(PREF_ALIAS).apply()
    if (failed.isNotEmpty()) throw BiometricAuthException("密钥删除失败：$failed")
}
```

---

### P11 · 桌面端 `SyncDialog` 后台线程直接回写 Compose 状态

- **位置**：`desktop/src/main/kotlin/vault/desktop/SyncDialog.kt:208-225`；安卓同类 `android/src/main/kotlin/vault/android/SyncPanel.kt:293-381`（b33 已报，本轮仍在）

- **现状代码**：
```kotlin
Thread {
    val r = DesktopSyncRunner.run(...)
    running = false          // 后台线程直接写 mutableStateOf
    result = r
    when (r) { ... onToast(r.message) ... }
}.start()
```

- **问题**：`mutableStateOf` 的写有 Snapshot 内部同步，不至于立刻崩，但从非 Compose 主线程写状态并在该线程触发重组，不在 Compose 的保证范围内；`Thread` 没有保存句柄、没有随 Composition 销毁取消。用户点「同步」后立刻关掉对话框，线程回来仍会写 `running`/`result` 并触发 `onToast`，可能表现为「关掉的面板又弹提示」或状态错乱。桌面端 `VaultApp.stepUp` 用了 `SwingUtilities.invokeLater`，方向是对的，同步面板没有跟上。

- **后果**：快速开关同步面板时界面状态错乱、提示出现在错误的页面；多次点击会叠多个线程同时跑同步，增加远端锁竞争。不涉及数据竞争或丢失。

- **修复建议**：用 `rememberCoroutineScope()` + `withContext(Dispatchers.Main)` 回写，作用域随 Composition 销毁自动取消；`running` 置 false 放进 `finally`。安卓 `SyncPanel` 两处 `Thread {}` 同样处理。

---

## 四、轻微问题（代码质量、可维护性）

### P12 · `SyncConfig.STAMP_FORMAT` 是复制粘贴产生的死代码

- **位置**：`core/src/main/kotlin/vault/sync/VaultSync.kt:91-94`（`SyncConfig` companion）与 `:150-153`（`VaultSync` private companion）；实际使用点 `:432`

- **现状代码**：两处各定义一份完全相同的 `DateTimeFormatter`，连 8 行注释都逐字复制；`utcStamp()` 用的是 `VaultSync` 里那份，`SyncConfig.STAMP_FORMAT` 无人引用。

- **问题**：新增「复用 DateTimeFormatter」时把常量写了两遍，一份成为死代码。将来有人改了其中一份的格式，归档文件名会出现两种时间戳，而 `pruneHistory()` 依赖「定宽时间戳 → 字符串降序 = 时间降序」这个前提。

- **后果**：目前无功能影响，属于维护陷阱。
- **修复建议**：删掉 `SyncConfig` 里那份，只保留 `VaultSync` 的 private companion 常量；或反过来把它提到唯一一处并加注释说明是唯一来源。

---

### P13 · `lockNow()` 没清 `showChangePassword`

- **位置**：`desktop/src/main/kotlin/vault/desktop/VaultApp.kt:224-255`、`android/src/main/kotlin/vault/android/VaultScreen.kt:196-217`

- **现状代码**：锁定时清了 `inEdit` / `showSettings` / `showSync` / `showExportConfirm` / `showPruneConfirm` / `pendingDelete` / `showAutoLockMenu` 等一整串状态，也包括 `passwordInput`，但列表里没有 `showChangePassword`（两端一致）。

- **问题**：空闲锁定或手动锁定时，如果改密码对话框正开着，状态仍为 true。`keyring == null` 期间对话框不显示，但用户重新解锁后 `keyring` 一恢复就会**无故弹出改主密码框**，且此时输入框里的旧密码已随锁定清空。b33 版已存在，本轮集中清理状态时没补上。

- **后果**：一次令人困惑的界面状态残留，可能被误当成「自动锁定没真的锁」。
- **修复建议**：在两端 `lockNow()` 的状态清理块里各加一行 `showChangePassword = false`。注意这**不同于**已知未完成项 #2（清除所有数据没把 keyring 置 null），是另一处遗漏。

---

### P14 · CSV 的 `username` 列仍会污染合法数据

- **位置**：`core/src/main/kotlin/vault/export/VaultExporter.kt:59-66`、`:178-190`

- **现状代码**：
```kotlin
sb.append(csvField(e.title)).append(',')
sb.append(csvField(e.url ?: "")).append(',')
sb.append(csvField(e.username)).append(',')          // 默认 guardFormula = true
sb.append(csvField(e.password, guardFormula = false)).append(',')
```

- **问题**：取舍 #7 的理由是「加 `'` 会被别的密码管理器当成数据第一个字符」——这个理由对 `username` 列**完全成立**（以 `+`、`-`、`@` 开头的用户名/别名并不罕见，例如 `+alias`、手机号 `+86...`），但只有 `password` 列被豁免。前导空白的处理（`:183-184`）本轮已改进，值得肯定。

- **后果**：导出后导入别的管理器，部分账号的用户名多一个 `'`，导致登录失败。
- **修复建议**：`csvField(e.username, guardFormula = false)`；或把「哪些列豁免」写成一个显式常量列表，避免以后新增列时再漏。

---

### P15 · 明文导出文件的残留窗口仍可缩短

- **位置**：`android/src/main/kotlin/vault/android/MainActivity.kt:41-53`、`android/src/main/kotlin/vault/android/VaultScreen.kt:1057-1075`

- **现状代码**：冷启动 `deleteRecursively()` + 每次导出前 `dir.deleteRecursively(); dir.mkdirs()`；注释明确写了「靠『下次导出前』和『下次启动时』两个时机清」。

- **问题**：比 b33 版（永不删除）好得多，且 `DataWiper.androidTargets()` 也把 `cacheDir/export` 纳入了「清除所有数据」——修得扎实。但如果用户导出后一直不重启、不再导出，全库明文文件会一直躺在 `cacheDir/export/` 里。注释解释了「分享目标需要读完才能删」，这个顾虑是对的，但 `onStop()` 是一个比冷启动可靠得多的补充时机（Activity 退到后台绝大多数会走）。

- **后果**：长时间前台使用时明文窗口被拉长；`allowBackup=false` / `data_extraction_rules` 只挡备份，不管本地残留。
- **修复建议**：在 `MainActivity.onStop()` 里也调一次清理，并 `revokeUriPermission`；注意别在 `startActivity` 之后立刻删（会破坏分享）。

---

### P16 · 注释里留着与实现相反的旧描述

- **位置**：`core/src/main/kotlin/vault/biometric/StepUpVerifier.kt:104-111`、`core/src/main/kotlin/vault/sync/HttpWebDavClient.kt:71-79`、`core/src/main/kotlin/vault/sync/VaultSync.kt:229`、`android/src/main/kotlin/vault/android/AndroidBiometricPort.kt:125`

- **现状代码**（节选）：
```kotlin
// StepUpVerifier.kt:107-110 —— 已废弃的旧 KDoc 仍挂在文件里
 * 这时候**直接放行**——不能因为用户没配生物识别就让他
 * 永久做不了敏感操作。二级验证是「锦上添花」，不是必需品。
```
```kotlin
// HttpWebDavClient.kt:78-79 —— b33 的结论，1.0 已改成「什么都不配」
//   没给指纹 → 放行主机名不匹配，但**仍然校验证书链和有效期**
```
```kotlin
// AndroidBiometricPort.kt:125  「// 编译期就挡住：else 分支不能出现」——实际没有编译期约束
```

- **问题**：1.0 版的行为已经和这些文字相反，而提示词反复强调「注释写得很详细，曾经出现注释描述理想行为、代码是另一回事」。这几处是同类隐患：`StepUpVerifier` 的旧 KDoc 甚至还紧挨着新的 `NoVerifierAvailable(action)` 定义，读者会以为「没验证器就放行」仍是设计（**也确实是 P3 的行为**，但和 `requiresVerifier` 的意图冲突）。

- **后果**：维护者按注释改代码会改错方向；审查者容易被误导。
- **修复建议**：删除或改写为「曾经……已改为……」并标注版本；`HttpWebDavClient` 那段处理策略改成与 1.0 一致的三行说明。

---

### 四·补充：我认为「这里应该有测试但没有」的地方

按提示词注意事项第 4 条，逐条列清楚（已用 Grep 全量 + 抽样 Read 核对 `core/src/test/kotlin` 下 45 个文件）：

| 场景 | 现状 | 建议补的断言 |
|---|---|---|
| 写盘失败 → `LocalWriteFailed` | 全目录 **零命中** `LocalWriteFailed`；`VaultSyncTest` 的 `writeLocal` 默认是 `{}` 或 `{ written += it }`，从不抛异常 | `writeLocal` 抛 `IOException` → 断言返回 `LocalWriteFailed` 且 `underlying` 正确 |
| 明文不进 stdout/Logcat | 无 stdout 捕获测试；`PinnedAndSchemaTest` 只断言 `Ok`/`TooNew` | 构造含哨兵密码的畸形 JSON，捕获输出断言不含哨兵 |
| Argon2 上限的可执行性 | `Argon2ParamsBoundsTest:63` 只断言 1 GiB **能构造** | 断言上限不超过目标平台可用堆的一半，并实际跑一次边界参数 |
| TLS 主机名校验 | 仅 `TlsHostnameVerificationTest` 的源码正则 | 本地 HTTPS + CN 不匹配的合法证书，断言无指纹时握手失败 |
| 双 alias / 老数据兼容 | Grep `alias` / `KeyStore` 零命中；`BiometricUnlockTest`、`BiometricPolicyTest` 都是内存假实现 | 用 Robolectric 或真机测：取消认证后旧凭据仍可用、老 `LEGACY_ALIAS` 数据可读、两个 alias 都被删时不崩 |
| 两台设备并发首推 / 抢锁 | `VaultSyncTest:84` 只断言「存在 LOCK」；无 `Thread`/`latch` | 两个实例共享 `InMemoryWebDav` 同步，断言只有一次 MOVE、UNLOCK 次数 = LOCK 次数 |
| 回滚检测 / 三方合并 | Grep `rollback` / `ancestor` / `base` 三方语义零命中 | 这两项是已知未完成项 #3/#4，**不要求现在有**；但建议在 README 里明确列为「当前不防护的威胁」 |
| CSV 合法数据不被污染 | `CsvInjectionTest` 只测单字段、只测「加没加 `'`」 | 密码 `-Kf9!x`、用户名 `+8613800...` 导出后解析回来逐字相等 |
| `requiresVerifier` 生效 | `StepUpVerifierTest:103-108` 只断言**枚举字段值**，不测 UI 的 `stepUp` 分支 | `wrappedDek = null` + `EXPORT` → 断言 `onVerified` 未被调用（P3） |

另：`MergerTest.kt:71,82,177` 把「version 大者直接胜出、冲突判定只看 version」固化成预期；`ClipboardGuardTest` 靠 `fireAll()` 触发清除，无法验证「未到点不该清」。这些不是缺测试，是**测试把设计取舍钉死了**，改动前要连测试一起改。

---

## 五、我不同意作者取舍的地方

逐条表态。同意的也写明理由，便于作者判断我是不是理解错了。

**1. 解锁失败不区分「密码错误」和「文件损坏」——同意。**
理由：区分会让持有文件的人判断「这份是不是有效库」，属于不必要的信息泄漏；AES-GCM 无 padding，本来也没有 padding oracle 可用。唯一建议：在**不区分**的前提下给一句中性但可操作的引导（「若多次失败，请尝试用备份恢复」），并且不要 `catch (Throwable)` 吞掉 `OutOfMemoryError` 这类 `Error`（b33 已提，本轮仍在）。另外 P1 的日志泄漏与这条取舍无关，不能拿它当理由。

**2. 证书指纹不匹配时显示两个指纹——同意，但要补一句。**
用户确实需要「实际值」才能判断是不是换了证书，只说「连接失败」没法决策。要补的是：指纹属于 **TOFU（首次信任）**，`HttpWebDavClient.kt:91` 还提示用户「把上面的『实际』值填进配置」——如果首次探测时正被中间人劫持，用户会把攻击者的指纹正式写进信任配置，之后永久受控。建议 UI 明确写「请通过另一条可信渠道核对这串指纹后再填」，而不是「如确认这台服务器可信」这种循环论证。

**3. 同步不使用 `If-Match` / ETag——同意。**
实测多个 WebDAV 实现会忽略假 ETag，用它做乐观锁等于没有保护，改用哨兵锁是对的。但要明确它的**边界**：`lockToken` 在 `HttpWebDavClient.put/move` 里被刻意忽略（实测 `If:` 头一律 412），而 `VaultSync.kt:262` 主路径干脆传 `null`；锁的是 `.sync.lock`，不是 `vault.db`。按 `HttpWebDavClient.kt:32-34` 的实测结论「锁只作用到目标文件本身，同目录其他文件仍可 PUT」，这个锁**只防遵守同一协议的双端客户端**，不防恶意服务器、第三方 WebDAV 客户端或旧版 App 直接覆盖主库。这不是 bug，是协作式互斥的固有代价，建议在 README 的「服务器只存密文」旁边写清楚：服务器能读不懂，但能改。

**4. 密码生成器默认 16 位——同意。** 10 位约 63 bit 低于界面 80 bit 阈值，前后不一致会更糟。

**5. `http://` 只警告不拒绝——我同意这个产品判断，但不同意桌面端的实现（P5）。**
理由：局域网老 NAS 确实存在，硬拒绝会让这些用户完全用不了；「警告 + 二次确认」是合理的折中。问题是 `DesktopSync.kt:218-220` 把 `warning()` 直接变成 `Failure` 返回、`SyncDialog` 里并没有注释声称的那次确认，桌面端事实上是**硬拒绝**，而安卓端是「第一次拦下、再点继续」。取舍描述与一半的代码相反，双端还不一致。请二选一：要么给 `run()` 加 `allowPlaintextHttp` 参数与安卓对齐，要么把取舍 #5 和 README 改成「强制 HTTPS」。这个不一致比取舍本身更值得修。

**6. 合并冲突保留两份、不静默覆盖——部分不同意：描述比实现乐观。**
`Merger.kt:68-69` 在 **version 不同**时仍是「大者直接胜、无冲突提示」，只有「version 相同 + 内容不同」才保留两份。两边都离线改过、但改动次数不等时（A 改两次 v3、B 改一次 v2），B 的修改会被静默丢弃且 `hasConflict = false`。取舍 #6 的字面意思覆盖了所有冲突场景，实际只覆盖了一半。提示词把「未实现三方合并（需要 base 祖先）」列为已知未完成项 #3，所以我不把它当 bug 报；但**表述应该改成「同版本内容冲突保留两份；无共同祖先时的高 version 覆盖是已知限制」**，否则用户会误以为任何并发修改都不会丢。这是我认为作者判断错的一处，理由是描述与代码不符，而不是设计本身不能接受。

**7. CSV 的 password 列不做公式注入防护——同意，但漏了 `username`（P14）。**
理由完全成立：CSV 里的 `'` 是数据本身，会污染合法密码；title / notes 才是用户粘贴外部内容的高危入口。但同样的理由对 `username` 列成立，`VaultExporter.kt:62` 仍传默认 `guardFormula = true`。建议一并豁免。前导空白的处理本轮已修，这点做得好。

**8. 英文界面中作者名「黄小满」保持中文——同意。** 人名不翻译，`AppStrings` / `I18nStructureTest` 把它们集中管理也合理。

---

## 六、性能与资源

**内存峰值**：`VaultFile.read()` 对库文件会同时持有「原始字节 + `split` 出的 encrypted + `AesGcm.decrypt` 内部的 nonce/ct 两份 + `doFinal` 明文 + `toString` 的 String」，约 4~5 倍文件大小，且 String 不可擦除（P8）。正常库几十 KB 无感，但没有总量上限时，一个恶意/损坏的大文件会放大成 OOM。安卓上尤其吃紧：`Argon2Params` 允许的 1 GiB 内存参数（P4）与 64 MiB 默认值共存在同一条解锁路径上，而 `minSdk 31` 设备的 heap 通常只有 128~256 MiB。

**启动与阻塞**：桌面端解锁在 UI 线程跑 Argon2 是已知技术债（b33 实测 152–462 ms，可接受）；安卓端 `VaultScreen.kt` 的 `store.unlock` / `verifyPassword` / `changePassword` 也仍在 onClick 主线程，手机 CPU 上 64 MiB + 3 轮可能超过 ANR 线，本轮未见改动。`BiometricPrompt` 的两处 `latch.await(60s)` 已加超时（比 b33 的无限等待好很多）。

**大库表现**：`VaultExporter.toJson()` 本轮改成先算一次 `visiblePasswords()` / `visibleOtpEntries()` 再循环（b33 是每轮重排全表，O(n² log n)），几千条记录的导出明显改善——这一条修得很实在。`VaultSync.isSameContent()` 用 `associateBy` 建两次索引，是线性的，没问题。

**每轮同步的固定开销**：`ensureDirectories()` 两次 MKCOL + 锁内一次 `pruneHistory()` PROPFIND + `archiveOldVersion` 里再一次 PROPFIND + 收尾一次 HEAD/STAT；手动触发的同步，这个量级可以接受。`STAMP_FORMAT` 提到 companion 复用（虽然复制了两份，见 P12）是对的。

**超时**：桌面 `connectTimeout 10s` + `requestTimeout 30s`、安卓 `connectTimeout 15s` + read/write 30s，对几 KB 的库够用；但 `HttpRequest.timeout` 覆盖的是整个请求（含 body 传输），慢网 + 大库（P8 允许到 64 MiB）时 30s 会偏紧，且失败后没有重试。建议把超时与文件大小关联，或至少给大库一个更长的上限。

---

## 七、我认为做得好的地方

**密码学核心（这里没问题，别改坏）**：`AesGcm.kt:27-41` 把 12 字节 `SecureRandom` nonce 生成封死在 `encrypt` 内部，API 不接受外部传入；全项目所有 AES-GCM 调用（DEK 包装、数据区、同步密码、`hello.bin`）都走这唯一入口，各自独立随机，**未发现复用风险**。`VaultFile.headerAad()` 把 salt / Argon2 三参数 / formatVersion 绑进数据区 AAD，改任一字段都会导致 GCM 认证失败；且 KEK 也用头部参数派生，「把头部参数调低以加速离线爆破」这条路走不通（`wrappedDek` 会先解不开），**降参数攻击不成立**。`VaultHeader.decode` 的 `wrapped_dek_len` 是 uint16，且 `require(bytes.size >= off + dekLen)` 严格在 `copyOfRange` 之前，不存在「长度字段直接拿去分配内存」的问题。`Argon2Params` 把上下界校验放在 `init` 而不是只在 `fromHeaderBytes`，覆盖了所有构造路径——这个位置选对了（虽然上限取值见 P4）。

**TLS 主路径（这里没问题）**：`AndroidWebDavClient.kt:53-68` 删掉了默认 `allowIpMismatch = true`，无指纹时**什么都不配**，OkHttp 默认的 TrustManager + HostnameVerifier 全开；`HttpWebDavClient.kt:122-133` 删掉了 JVM 全局 `disableHostnameVerification`，无指纹时同样不配 sslContext / sslParameters，JDK 默认全校验；有指纹时才用 `builder.sslParameters(...)` 单实例放宽，指纹是比主机名更强的信任锚。b33 的两条致命问题**确实修好了**。

**重定向带不带凭据（这里没问题，我单独查证过）**：两端都开了自动重定向、每个请求都手动加 `Authorization`，听起来很危险，但底层库已经处理：OpenJDK 的 `HttpRequestImpl.newInstanceForRedirection()` 在目标 `scheme`/`rawAuthority` 变化时套用 `Utils.ALLOWED_REDIRECT_HEADERS`，而 `Utils.DISALLOWED_REDIRECT_HEADERS_SET` 明确包含 `Authorization`（大小写不敏感）；OkHttp 4.12 的 `RetryAndFollowUpInterceptor.buildRedirectRequest()` 里有 `if (!userResponse.request.url.canReuseConnectionFor(url)) requestBuilder.removeHeader("Authorization")`。跨主机重定向不会把 Basic 凭据送过去。

**证书指纹用 `!=` 而不是恒定时间比较（这里没问题）**：提示词特别问了这点，我的判断是**不需要改**。证书指纹是公开值（从证书本身就能算出来），攻击者不需要通过计时侧信道去「猜」它；恒定时间比较是为 MAC/HMAC/口令这类秘密值准备的，用在这里没有安全收益，反而增加认知负担。

**Android Keystore 双 alias（大体没问题）**：`AndroidBiometricPort.kt:102-136` 先在新 alias 上生成密钥、认证成功后才写 `prefs` 并删旧 alias，用户取消时旧凭据原封不动；`nextAlias()` / `currentAlias()` 对老数据退回 `LEGACY_ALIAS` 的兼容路径是正确的；`removeKey()` 一次删三个 alias 并清两个 pref，「两个 alias 都被删」是正常终态而不是卡死状态；`isKeyValid()` 用 `Cipher.init` 捕获 `KeyPermanentlyInvalidatedException`，失败即回落主密码，是安全的失败方向。两处 `latch.await(60, SECONDS)` 补上超时也补得对。唯一弱点是 `removeKey()` 吞异常（P10）和 `wrapDek` 没有同步（并发双击可能算出同一个 newAlias，需真机确认 Keystore 对同名 alias 的行为，我不把它当确定 bug 报）。

**界面层安全**：`ClipboardGuard.kt:109-146` 把 `read()` 返回 null 从「直接放弃」改成「宁可误伤也要清」，这个取舍对密码管理器是对的；两端 `lockNow()` 都会调 `guard.clearNow()` 并清掉输入框里的半截主密码。桌面自动锁定（`VaultApp.kt:299-349`）改成 AWT 全局事件监听只认真实鼠标/键盘输入，并在 `onDispose` 里摘监听器 + cancel ticker，修掉了「窗口在前台就永不锁」且没有泄漏——这段代码写得干净。

**同步与数据清理**：`VaultSync.kt:198-233` 给「远端不存在」的首推分支补了锁（b33 是裸推），并把 `pruneHistory()` 从锁外挪到锁内（`:239`）；`archiveOldVersion()` 改为返回 `Boolean` 且 `lastArchiveOk` 暴露给 UI，用户不会再误以为「一定有 5 份备份」。`Merger.findExistingConflictCopy()` 改成查 local + remote 两边，`VaultMerger` 保留 `maxOf(schemaVersion)` 并把 `pinned` 纳入内容比较——这三处都是我上一轮提的，改得准确。`DataWiper.kt` 把「清除所有数据」跨平台统一到 core，收集失败项而不是中途抛，且明确把 `cacheDir/export` 列进安卓目标清单，思路很稳。

**工程习惯**：`SyncUrlCheck` 做成 core 里的纯逻辑 + i18n 文案，不把 UI 塞进 core；`StepUpVerifier` 终于把 `action.label` 用进失败提示（b33 里 `label`/`reason` 是死文案）；新增的 `Argon2ParamsBoundsTest` / `SyncUrlCheckTest` / `DataWiperTest` / `AboutTextTest` / `I18nStructureTest` 说明作者确实在按审查意见补测试——方向完全正确，只是个别用例的断言方式值得改（P4、P6、第四节补充）。

---

## 八、如果只能改一处，改哪里

**把两端 `onMerged` / `onSynced` 里的 `save(merged)` 改成 `if (!save(merged)) error("本地保存失败")`**（`VaultApp.kt:1286`、`VaultScreen.kt:1114`），各一行，立刻让已经写好的 `LocalWriteFailed` 链路真正生效，把「界面说成功、重启数据没了」这个最坏的失败模式堵住。

---

## 附：复审对照、审查范围与未验证项

**与 b33 的复审结论**（用户要求「复审」，故附此表；本报告主体仍是对 1.0 的独立审查）：

| b33 问题 | 1.0 状态 |
|---|---|
| P1 安卓默认关闭主机名校验 | ✅ 已修（`allowIpMismatch` 删除，无指纹走默认） |
| P2 桌面 JVM 全局关主机名校验 | ✅ 已修（改用单实例 `SSLParameters`） |
| P3 Argon2 参数无上限 | ⚠️ 加了上限，但 1 GiB 仍可 OOM（本轮 P4） |
| P4 允许 `http://` 无警告 | ⚠️ 加了 `SyncUrlCheck`，但桌面变成硬拒绝（本轮 P5、取舍 #5） |
| P5 Windows Hello 只是应用层门锁 | ❗ 未改动（`WindowsHelloPort.kt` 与 b33 逐字相同）；1.0 提示词未列其为取舍，建议至少在 README 如实说明 |
| P6 安卓明文导出文件不删除 | ✅ 已修（冷启动 + 导出前清理 + `DataWiper` 纳入），残留窗口见 P15 |
| P7 `save()` 吞写盘异常 | ❌ **未真修**（换成 `catch → false`，`LocalWriteFailed` 仍是死代码，本轮 P2） |
| P8 失败限速可绕过 | ⚠️ 部分：`UnlockThrottle` 加了 `startAfter` 参数，但改密码框/远端接管路径本轮未复核 |
| P9 合并无共同祖先 | ℹ️ 已列为已知未完成项 #3，不重复报；取舍 #6 描述偏乐观（第五节） |
| P10 冲突副本只查本地 | ✅ 已修（查 local + remote） |
| P11 无回滚检测 / 改密码旧副本仍可解 | ℹ️ 已列为已知未完成项 #4，不重复报 |
| P12 剪贴板读失败放弃清除 | ✅ 已修（无条件 clear） |
| P13 二级验证放行 + 漏同步配置 | ⚠️ 加了 `requiresVerifier`/`DELETE_ALL`，但被提前 return 绕过（本轮 P3）；`CHANGE_SYNC_CONFIG` 仍未加入枚举，**修改 WebDAV 地址/证书指纹仍无任何二次验证** |
| P14 明文/密钥进 String | ❗ 仍在（`Kdf.toUtf8Bytes`、`VaultFile`，本轮 P9） |
| P15 原子写 fallback 非原子 | ✅ 已修（`DesktopVaultStore.kt` / `VaultDiskStore.kt` 改为 `ATOMIC_MOVE` + `fd.sync()`，无直写回退） |
| P16 安卓 UI 线程跑 Argon2 | ❗ 仍在（见第六节） |
| P17 `latch.await()` 无超时 | ✅ 已修（两处 60 秒） |
| P18 CSV 防注入污染合法密码 | ✅ 已修（password 列豁免 + 前导空白处理），`username` 列遗漏见 P14 |
| P19 所有异常报「主密码不对」 | ℹ️ 已列为取舍 #1，本报告不误报 |
| P20 反序列化异常 message 带明文 | ❌ **修出了更糟的 P1**（从 UI 泄漏改道 stdout） |
| P21 安卓同步面板后台线程回写状态 | ❗ 仍在（本轮 P11） |
| P22 `resultOk` 永假 | ✅ 已修（`SyncPanel.kt:400` 改为按 `outcome` 类型判成功） |
| P23 OTP URI 中文编解码 / UTC 日期 | ✅ 已修（`OtpAuthUri`/`RelativeTime` 均有改动且新增测试） |
| P24 清空同步密码不删旧密文 / e2e 打印密码字符码 | ✅ `SyncSettings.kt:123` 已改为 `remove`；e2e 脚本本轮未复核 |

**未执行的验证**：纯静态审查，**没有编译、没有运行 543 条测试、没有连真实 WebDAV、没有在 Windows/Android 真机上验证运行时行为**。因此：① 桌面 `builder.sslParameters(endpointIdentificationAlgorithm = null)` 在构建所用的 JDK 21 上是否真的生效，我未能静态确认——b33 的注释说「JDK 内部会覆盖、不受 sslParameters 控制」，1.0 的注释说这是「JDK 官方支持的单实例做法」，两版说法相反；这一点**必须真机验证**（用 IP 直连 + 自签证书的 NAS）。无论结果如何都不影响安全性（不生效只是 IP 直连连不上），但影响功能可用性，且 `TlsHostnameVerificationTest` 只断言字符串存在、验证不了它。② `Android Keystore.generateKey()` 对同名 alias 是覆盖还是抛异常，未验证，故「并发双击启用生物识别」只作为可疑点提出，未列为确定 bug。③ `isKeyValid()` 用 `Cipher.init(ENCRYPT_MODE)` 是否在认证必需密钥上抛异常，依赖具体 Android 版本，未验证。

**完整逐行读过的文件**（我本人）：`core/src/main/kotlin/vault/` 下 `crypto/{Argon2Params,Kdf,AesGcm}.kt`、`store/{VaultFile,VaultHeader,DataWiper}.kt`、`model/SchemaMigration.kt`、`otp/Base32.kt`、`otp/OtpAuthUri.kt`(局部)、`sync/{VaultSync,HttpWebDavClient,SyncUrlCheck}.kt`、`merge/{Merger,VaultMerger}.kt`、`export/VaultExporter.kt`(40-215)、`clipboard/ClipboardGuard.kt`(100-165)、`biometric/StepUpVerifier.kt`；`android/.../` 下 `AndroidWebDavClient.kt`(1-165)、`AndroidBiometricPort.kt`、`MainActivity.kt`(28-68)、`VaultScreen.kt`(196-235/288-318/395-430/1050-1095)、`SyncPanel.kt`(308-340)、`SyncSettings.kt`(95-133)、`VaultDiskStore.kt`(局部)；`desktop/.../` 下 `VaultApp.kt`(220-350/430-510)、`DesktopSync.kt`(186-245)、`SyncDialog.kt`(190-230)；测试 `Argon2ParamsBoundsTest.kt`、`TlsHostnameVerificationTest.kt`、`SyncUrlCheckTest.kt`(Grep)。另用文件哈希比对了两版全部 146 个 `.kt`，确认改动清单。

**由辅助审查完整读过、我核对了本报告引用的行号**：`core/src/test/kotlin/` 下 6 个（`VaultSyncTest`、`TlsHostnameVerificationTest`、`MergerTest`、`VaultMergerTest`、`Argon2ParamsBoundsTest`、`PinnedAndSchemaTest`）与抽样 3 个；其余 36 个测试文件仅 Grep 覆盖、未读正文。

**未完整读 / 未读**：`HttpWebDavClient.kt` 176-384 行、`AndroidWebDavClient.kt` 166-374 行（HTTP 方法实现、PROPFIND、错误处理）；`VaultApp.kt` 的 1-219、351-429、511-1285、1287-2411 行区间与 `VaultScreen.kt` 的大部分界面排版代码（提示词标注「可略」）；`core/src/main/kotlin/vault/i18n/{Strings,StringKey,AppStrings}.kt`、`edit/`、`model/` 其余、`otp/` 其余；`e2e/` 全部 11 个 `.kt`；`shared-ui/`；`desktop/` 与 `android/` 的其余 UI 文件；资源 XML / PNG / ICO / `.ps1` / `.cs` / `icons_final.py` / 各 `build.gradle.kts` / `CONTRIBUTING.md` / `LICENSE`；四个模块的 `.dsh-project-memory/*.json`（只看了首个文件开头，**不能排除这些内部索引含不应公开的路径信息**，开源前请人工过一遍或直接删除）。

**结论适用范围**：本报告对「代码写了什么」负责，不对「运行时一定如何」负责。所有 P 编号建议在修复时用对应的回归测试锁住，尤其是 P2、P3、P1 这三条——它们都属于「改动一两行、但没有测试会拦住回归」的类型。
