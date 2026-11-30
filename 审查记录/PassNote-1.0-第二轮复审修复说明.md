# PassNote 1.0 · 第二轮复审问题修复说明

> 对应报告：`腾讯Hy4基于V1.0终版代码复查报告.md`（16 条）
> 修复批次：5 批，从简单到困难
> **状态：四轮意见 + 发版前收尾全部完成，569 条测试全绿（BUILD 68）**

---

## 阅读指引

每条按统一结构写：

- **原问题**（一句话）
- **改了什么**（精确到函数）
- **删了什么**（如果有）
- **新增了什么**（如果有）
- **为什么这么改**
- **边界与残留**（没解决的要说清楚）

**特别提醒审查者**：本轮的多数问题都是「上一轮修复引入的」。
我在每条里都标了「谁造成的」，因为这类「修 A 引入 B」的链路
比原始 bug 更值得关注。

---

# 第一批（简单）

## P12 · `STAMP_FORMAT` 定义了两份

**原问题**：`SyncConfig` companion 和 `VaultSync` private companion
各定义了一份 `DateTimeFormatter`，前者从未被使用。

**改了什么**：
- 文件：`core/.../sync/VaultSync.kt`
- **删除** `SyncConfig` companion 里的整个 `STAMP_FORMAT` 常量（含 KDoc，共 12 行）
- 保留 `VaultSync` 里的那份（`:136`），它是唯一被 `utcStamp()` 使用的

**为什么这么改**：
报告指出「将来有人改了其中一份的格式，归档文件名会出现两种时间戳，
而 `pruneHistory()` 依赖『定宽时间戳 → 字符串降序 = 时间降序』这个前提」。
这个担忧是对的——两份定义里若有一份被改，剪枝逻辑会静默失效。

**谁造成的**：b56 我加这个常量时先加到了 `SyncConfig` 里，
发现位置不对又加了一次到 `VaultSync`，**旧的那份没删**。

**边界**：无。

---

## P13 · `lockNow()` 没清 `showChangePassword`

**原问题**：空闲/手动锁定时如果改密码对话框正开着，
`showChangePassword` 仍为 true。`keyring == null` 期间对话框不显示，
但用户重新解锁后它**无故弹出**，且要填的旧密码已随锁定清空。

**改了什么**：
- `desktop/.../VaultApp.kt:247` — `lockNow()` 里加 `showChangePassword = false`
- `android/.../VaultScreen.kt:213` — 同上

**为什么这么改**：
`lockNow()` 的 KDoc 明确写着「锁定后绝不该残留任何内容——哪怕只是一行标题」。
漏这一项等于违背自己的设计。

**谁造成的**：b48 集中清理界面状态时漏了这个字段（b33 就有）。

**边界**：无。

---

## P14 · CSV 的 `username` 列仍会污染合法数据

**原问题**：取舍 #7 的豁免理由（加单引号会被别的管理器当成数据）
对 `username` **同样成立**，但只有 `password` 列被豁免。

**改了什么**：
- 文件：`core/.../export/VaultExporter.kt:69`
- `csvField(e.username)` → `csvField(e.username, guardFormula = false)`
- 更新 `csvField` 的 KDoc：从「为什么 password 列不防护」改为
  「为什么 username / password 两列不防护」

**为什么这么改**：
`+8613800138000`（手机号）、`+alias`（Gmail 别名）这类合法用户名
以 `+` 开头，加引号后导入别的管理器会变成第一个字符，**登不上**。

而 `title` / `url` / `notes` 三列仍然防护——用户会往那里粘贴各种内容，
那才是注入的高危入口。

**谁造成的**：b61 我修这个问题时只豁免了 password，没想 username。

**边界**：`url` 列仍防护。如果将来有用户抱怨 URL 被污染，
需要单独评估（URL 以 `+`/`-`/`@` 开头的情况罕见）。

---

## P16 · 四处注释与实现相反

**原问题**：文档里说「注释描述理想行为、代码是另一回事」是历史教训，
而这四处正是同类隐患。

### 16-1 `StepUpVerifier` 挂着两段互相矛盾的 KDoc

**改了什么**：
- 文件：`core/.../biometric/StepUpVerifier.kt:104-115`
- **删除**旧 KDoc（「这时候**直接放行**——二级验证是锦上添花，不是必需品」）
- 保留并扩充新 KDoc，新增一节「曾经的错误设计（b48，已在 b57 废弃）」

**为什么这么改**：
原来 `NoVerifierAvailable` 上**上下叠着两段 KDoc**：
一段说放行，紧接着一段说拒绝。读者根本不知道该信哪个。
而且旧那段描述的「直接放行」正是 P3 的问题行为。

### 16-2 `HttpWebDavClient` 描述的是 b33 的策略

**改了什么**：
- 文件：`core/.../sync/HttpWebDavClient.kt:71`
- 原注释：「没给指纹 → 放行主机名不匹配，但**仍然校验证书链和有效期**」
- 新注释：说明 1.0 的策略是「没给指纹 → **什么都不配**，让 JDK 走完整校验」

**为什么这么改**：
1.0 的实际行为早就变了，注释还在描述 b33。而且新注释补了一段
「为什么放弃『放行主机名』这条路」——
家庭 NAS 的自签证书**过不了证书链校验**，所以那个方案根本行不通，
最后只会逼人加 `trustAll`（那才是真漏洞）。

### 16-3 `VaultSync` 的「某些实现会」

**改了什么**：
- 文件：`core/.../sync/VaultSync.kt:229`
- 原：「上面正常返回时锁已经随 move 带走了（某些实现会）」
- 新：「无论走哪条路径都显式解锁一次（幂等）。某些 WebDAV 实现会在
  MOVE 后自动释放锁，但**不能依赖**——多调一次不报错，漏调会留悬挂锁」

**为什么这么改**：
原说法含糊到读者无法判断「到底该不该解锁」。新说法给出了明确动作。

### 16-4 `AndroidBiometricPort` 有重复注释

**改了什么**：
- 文件：`android/.../AndroidBiometricPort.kt:125`
- **删除**两句重复的注释（b61 改双 alias 时同一件事写了两遍）

**谁造成的**：b56/b61 我自己写重复的。

**边界**：这四处只是注释，无代码行为变化。

---

# 第二批（中等）

## P4 · Argon2 参数上限 1 GiB 可被恶意库头打 OOM

**原问题**：上限按「理论上合法」定。攻击者只需把库头 12 字节写成
`0x00100000 / 16 / 16`（全部通过校验），用户一解锁就 OOM。
而 Argon2 派生发生在 GCM 认证**之前**——AAD 保护不到这一步。

**改了什么**：
- 文件：`core/.../crypto/Argon2Params.kt:90/98/106`
- `MAX_MEMORY_KIB`: `1_048_576` → **`262_144`**（1 GiB → 256 MiB）
- `MAX_ITERATIONS`: `16` → **`8`**
- `MAX_PARALLELISM`: `16` → **`8`**
- 三个常量的 KDoc 全部重写，说明「为什么不能按理论上限定」

**测试改动**：
- 文件：`core/src/test/.../Argon2ParamsBoundsTest.kt`
- **新增** `上限必须落在实际可分配内存之内`——用运行时堆上限做真实约束：
  ```kotlin
  val maxHeapKib = Runtime.getRuntime().maxMemory() / 1024
  assertTrue(Argon2Params.MAX_MEMORY_KIB <= maxHeapKib / 2, ...)
  ```
- **新增** `默认参数远低于上限，有余量`——约束上限在「默认值的 2–8 倍」之间
- **新增** `16 轮 16 并行这种极端组合会被拒`——直接测报告里的攻击样本

**为什么这么改**：
报告批评「测试把 1 GiB 固化成合法」是对的。原测试只断言
「参数对象能构造出来」，**但从不断言这个参数能安全执行**。
新测试用真实堆上限约束，让「调高上限」这件事必须先过测试。

**兼容性确认**（我特意查了）：
两端建库用的都是 `Argon2Params(memoryKib = 65536, iterations = 3, parallelism = 4)`——
64 MiB，远低于新上限。**存量库不可能被拒。**

**边界**：
- 如果有用户手动调过参数超过 256 MiB（当前 UI 不提供这个入口），
  改上限后他的库会解析失败。实际不可能发生。
- 报告建议的「回退到主密码」不适用——这里是解析阶段。

**谁造成的**：b46 我加上限时的判断依据是「合法场景不会超」，
**忘了这些参数来自外部输入**。

---

## P6 · TLS「回归测试」只数源码字符串

**原问题**：四条测试全是「读源文件 → 正则断言」，不建立任何 TLS 连接。
最要命的是最后一条：

```kotlin
val occurrences = Regex("""hostnameVerifier\s*\(HostnameVerifier""").findAll(src).count()
assertTrue(occurrences <= 1, ...)
```

**只数出现次数，不检查位置。** 而 b33 的原始漏洞
（无指纹分支里放一个放宽的 `hostnameVerifier`）同样只出现一次——
**这个测试会绿**。

也就是说：这个「回归测试」防不住它自己在注释里描述的回归。

**改了什么**：
- 文件：`core/src/test/.../TlsHostnameVerificationTest.kt`
- **删除** `安卓没指纹时走系统默认校验`（只数次数的那条）
- **新增** `安卓的 hostnameVerifier 必须落在有指纹的分支里`
  —— 往上找最近的 `if (...)`，断言条件里必须含 `trustedCertSha256`：

  ```kotlin
  for (idx in hits) {
      val guard = (idx downTo maxOf(0, idx - 40))
          .map { lines[it] }
          .firstOrNull { it.trimStart().startsWith("if (") }
      assertTrue(guard != null && "trustedCertSha256" in guard, ...)
  }
  ```

- **新增** `没填指纹时真的会拒绝主机名不匹配的证书`——**真实握手测试**：
  起一个只认 `localhost` 的自签证书 HTTPS 服务，
  用 `127.0.0.1` 去连，断言必须被拒绝，且拒绝原因是证书相关

**新增依赖**：
- `core/build.gradle.kts:25` — `testImplementation("org.bouncycastle:bcpkix-jdk18on:1.79")`
- 只在测试里用，**不进生产包**。生产依赖仍只有 `bcprov`

**为什么这么改**：
报告批评「不建立任何 TLS 连接」是对的。但真握手要准备证书和本地服务，
所以折中：**源码断言改成检查位置 + 补一条真握手**。

**边界**：
- 那张自签证书是测试时**动态生成**的，不是固定文件——
  这样不会因为证书过期而让测试变红
- 只测「应该被拒」，不测「填了指纹能连上」——
  后者需要把动态生成的指纹喂进去，做成固定值反而脆

**谁造成的**：我 b46 写的测试，当时只想着「防有人把开关加回来」，
没意识到「加了开关但位置不对」这个测试抓不到。

---

## P10 · 关闭生物识别时 Keystore 删除失败被静默吞掉

**原问题**：接口注释写「必须真的删掉，不能只清本地标志位」，
但两端实现都吞掉了失败：

```kotlin
// 安卓
runCatching { ... deleteEntry(alias) ... }    // 异常全吞
// 桌面
file.delete()                                  // 返回值直接丢弃
```

于是 `BiometricPolicy.disable()` 里的 `catch { DisableResult.Failure }` 是**死分支**。

**改了什么**：

**安卓** `android/.../AndroidBiometricPort.kt:317`：
- 逐 alias 收集失败（`failed` 列表）
- 连 KeyStore 都打不开时，三个 alias 全算失败
- `prefs` 无论如何都清（那是「当前有效凭据」的指针，留着反而让 UI 误判）
- **失败时抛 `BiometricAuthException`**

**桌面** `desktop/.../WindowsHelloPort.kt:108`：
- 检查 `file.exists() && !file.delete()` → 记入 `problems`
- `hello.bin` 和 `hello.bin.tmp` 都检查
- **失败时抛 `BiometricAuthException`**

**为什么这么改**：
`File.delete()` 失败时**只返回 false 不抛异常**（文件被占、权限不够、
路径只读），全都会静默。而接口注释明确要求「必须真的删掉」。

**影响评估**（报告也说了）：
残留密钥解不开任何数据（`wrapped_dek` 已清，`storedWrappedDek()` 返回 null），
所以**不是泄密**，是「报告失真」——用户和开发者都以为关干净了。
但「我以为删了其实没删」在密码管理器里不该存在。

**边界**：`removeKey()` 的签名仍是 `Unit`（没改成返回失败清单），
只是从「静默」改成「抛异常」。这样不波及两端调用点。

**谁造成的**：b61 我加双 alias 时套了 `runCatching`，
把原本就没有的错误处理彻底堵死了。

---

## P15 · 明文导出文件的残留窗口

**原问题**：清理时机只有「下次导出前」和「下次启动时」。
用户导出后一直不重启 = 明文文件一直躺在 `cacheDir/export/`。

**报告建议**：「`onStop()` 是个比冷启动可靠得多的补充时机」。

**我没有完全照做**——因为会引入功能 bug。

`ACTION_SEND` 之后 Activity 就 `onStop` 了（分享面板盖在它上面）。
这时删文件，用户选「微信」会**发送失败**。
原代码的注释其实已经说过这个顾虑，报告没注意到。

**改了什么**：
- 文件：`android/.../MainActivity.kt`
- 新增字段 `exportDir`（`onStop` 也要用，没必要重复拼路径）
- 新增常量 `STALE_EXPORT_MS = 5 * 60 * 1000L`
- 新增方法 `clearStaleExports()`——**只删创建超过 5 分钟的文件**
- 新增 `onStop()` 调用它
- 保留 `onCreate` 里的全量清理

**为什么 5 分钟**：
- 正常分享几秒内就选完了，5 分钟内不删
- 用户放着不选 → 5 分钟后清理（正确行为）
- 下次导出前 / 下次启动的清理照旧

**效果**：残留窗口从「直到下次启动」缩到「最多 5 分钟 + 一次切后台」。

**边界**：
- 如果用户分享到大文件应用（微信传 100 MB 视频那种场景），
  5 分钟可能不够——但导出的是 CSV，几十 KB，不存在这个问题
- 若将来支持导出附件，这个阈值要重新评估

**谁造成的**：b46 我修「导出文件永不删除」时，只做了启动时清理。

---

# 第三批

## P5 · 桌面端 `http://` 实际是硬拒绝

**原问题**：三处不一致：
1. 提示词取舍 #5 写「只警告不拒绝」
2. `DesktopSync.kt:212` 注释说「界面层（SyncDialog）已经做过一次确认」
3. 实际：`SyncDialog` 里**没有任何** http 检查，
   `run()` 里直接把 warning 变成 `Failure` —— 硬拒绝

结果是桌面端用户填 `http://` **点多少次都同步不了**，
而界面不给任何可操作的继续方式。

**改了什么**：

**`desktop/.../DesktopSync.kt`**：
- 新增参数 `allowInsecure: Boolean = false`
- 拒绝逻辑改为 `if (!allowInsecure) { SyncUrlCheck.warning(base)?.let { return Failure(it) } }`
- 注释重写：说明「默认拒绝 + 显式放行」的设计

**`desktop/.../SyncDialog.kt`**：
- 新增状态 `insecureConfirmed`
- 点击处理开头加二次确认：
  ```kotlin
  val httpWarn = vault.sync.SyncUrlCheck.warning(url)
  if (httpWarn != null && !insecureConfirmed) {
      insecureConfirmed = true
      onToast(httpWarn)
      return@TextButton        // 不执行同步
  }
  ```
- 调 `run()` 时传 `allowInsecure = insecureConfirmed`

**为什么这么改**：
学安卓的做法（`SyncPanel` 已经是「警告 + 二次点击继续」）。
逻辑层保留保护（默认 false），界面确认后放行。

**边界**：
- 二次确认只是「提醒一次」，没有把风险写进配置文件——
  关掉对话框重开需要重新确认
- 用户确认后本次会话内不再重复提示（`insecureConfirmed` 不会重置）

**谁造成的**：b51 我做 `SyncUrlCheck` 时，
桌面端为了「保险」直接拒绝，然后在注释里编了一句「界面已确认」——
**注释描述的是不存在的代码**。

---

## P11 · 桌面 `SyncDialog` 后台线程直接写 Compose 状态

**原问题**：

```kotlin
Thread {
    val r = DesktopSyncRunner.run(...)
    running = false      // ← Compose 状态，后台线程写
    result = r           // ← 同上
    onToast(r.message)   // ← 还会触发父级重组
}.start()
```

`MutableState` 不是线程安全的。写坏的结果是重组时数据竞争、
更新丢失、偶尔抛 snapshot 相关异常。

**改了什么**：
- 文件：`desktop/.../SyncDialog.kt:258`
- 后台线程只计算 `r`
- 结果用 `javax.swing.SwingUtilities.invokeLater { }` 回 UI 线程应用
- 线程加上 `isDaemon = true` 和 `name = "desktop-sync"`

**为什么用 `SwingUtilities.invokeLater`**：
Compose Desktop 的 UI 线程就是 AWT 事件线程，
`SwingUtilities.invokeLater` 正好投递到那里。

**谁造成的**：b47 我修安卓 `SyncPanel` 的同一问题时，**只改了安卓**。

**边界**：无。

---

## P1 · 反序列化失败把明文打进 stdout

**原问题**（这条最讽刺）：

b56 我写了一大段注释解释「绝不能把 e.message 放进结果」——
理由写得头头是道：解析异常 message 带 JSON 片段，
而那是解密后的库内容，明文密码和 TOTP 密钥都在里面。

**然后下一行**：

```kotlin
println("[store] 反序列化失败：${e.javaClass.simpleName}: ${e.message?.take(300)}")
```

**我把泄露点从界面挪到了标准输出。**

而 stdout 比界面更糟：
- Android 上 `System.out` 被重定向到 **Logcat**（任何有日志权限的组件能读）
- 桌面 MSI 的 stdout 常被安装器/崩溃收集器重定向到文件
- 没有开关、没有级别、没有脱敏，`take(300)` 只限长度不限内容

**改了什么**：

**新增文件** `core/.../store/StoreDiagnostics.kt`（约 45 行）：
```kotlin
object StoreDiagnostics {
    @Volatile
    var enabled: Boolean = false          // 默认关

    /** 参数刻意只收 Throwable，不收 String ——
     *  从签名上堵死「顺手把 message 传进来」这条路。 */
    fun trace(context: String, e: Throwable) {
        if (!enabled) return
        System.err.println("[store] $context: ${e.javaClass.simpleName}")
    }
}
```

**`core/.../model/SchemaMigration.kt`**：
- **删除**两处 `println(... e.message ...)`
- 改为 `vault.store.StoreDiagnostics.trace("反序列化失败", e)`
- 和 `trace("迁移失败 $version -> $appVersion", it)`

**为什么这么设计**：
1. **参数只收 `Throwable`** —— 想传 `e.message` 在类型上过不去。
   这比「写注释提醒自己」可靠得多。
2. **只输出 `javaClass.simpleName`** —— 类型名不含任何库内容
3. **默认关闭** —— core 引不到 `BuildConfig`，做成可注入开关；
   生产构建完全静默，即使误开了也只打类型

**边界**：
- 生产环境下「库文件坏了」将没有任何日志线索——
  这是刻意的取舍，用户不该因为库坏了一个字节就在日志里留痕迹
- 调试构建需要在各端手动 `StoreDiagnostics.enabled = true`

**谁造成的**：b56 我修 P1 的「界面泄露」时**引入了日志泄露**。

---

## P2 · `save()` 返回 Boolean 被 lambda 静默丢弃

**原问题**（也很讽刺）：

b46 我把 `save()` 从「吞异常」改成「返回 Boolean」，
注释写「现在写盘失败会抛出去，且 `payload` 不更新」。

**但调用方是**：

```kotlin
onMerged = { merged -> save(merged) }     // 函数类型是 (VaultPayload) -> Unit
```

Kotlin 允许返回非 Unit 的 lambda 隐式丢弃返回值。
于是 `save()` 的 `false` 无声消失，
`VaultSync` 里 `runCatching { writeLocal(merged) }` **永远成功**，
`SyncResult.LocalWriteFailed` 永远不可达。

**形式变了，链路还是断的。** 而且注释比 b46 更自信。

**改了什么**：
- `desktop/.../VaultApp.kt:1286`
- `android/.../VaultScreen.kt:1119`

```kotlin
onMerged = { merged ->
    if (!save(merged)) {
        error("本地保存失败，合并结果未落盘")
    }
}
```

**为什么这么做**：
把 `false` 转成异常，让 `VaultSync` 已有的
`runCatching { writeLocal(...) }` 能捕到，`LocalWriteFailed` 终于可达。
`save()` 保留 Boolean 供其他 15 个调用点使用（它们各自处理了返回值）。

**后果对比**：
- 原来：磁盘满 → 远端更新成功、本地没写 → 界面显示「同步成功」
  → 重启后回到旧状态 → 用户以为数据丢了
- 现在：会返回 `LocalWriteFailed`，界面提示「已上传到远端，但本地保存失败」

**边界**：
- 没有从类型上杜绝「返回值被丢弃」——
  更彻底的做法是让 `writeLocal` 签名返回 `Result<Unit>` 或直接抛
- 但那要改 `VaultSync.sync()` 的公开签名和所有调用点，本轮没做

**谁造成的**：b46 我改完 `save()` 后**没有验证调用链是否真的通了**。

---

# 第四批

## P3 · `requiresVerifier` 在「没配生物识别」时完全失效

**原问题**（这条的注释在骂自己）：

`SensitiveAction` 在 b57 新增了 `requiresVerifier`
（`DELETE_ALL` / `EXPORT` / `CHANGE_PASSWORD` / `DISABLE_BIOMETRIC` 为 true），
判断写在 `StepUpVerifier.verify()` **返回之后**。

但 `stepUp()` 在 `wrapped == null`（没配生物识别）时：

```kotlin
if (wrapped == null) {
    toast = ...
    onVerified()          // ← 直接放行
    return                // ← 根本不会调 verify()
}
```

而注释在下面写着：「只是提示但照样放行，等于没拦」——
**正指着上面几行的自己。**

**改了什么**：
- `desktop/.../VaultApp.kt:434`
- `android/.../VaultScreen.kt:291`

```kotlin
if (wrapped == null) {
    if (action.requiresVerifier) {
        toast = s.of(STEPUP_NEED_BIOMETRIC)   // 拒绝 + 指路
    } else {
        toast = s.of(VS_NO_BIOMETRIC_STEPUP)  // 自带确认框的放行
        onVerified()
    }
    return
}
```

**为什么不做「回退到主密码验证」**：

报告提了这个方案，我评估后**不采纳**，理由：

1. 要新建一个「确认主密码」的对话框组件（两端各一个）
2. `stepUp` 有 6 个调用点，每处都要嵌进去
3. 用户刚解锁几秒又要输密码，真烦了他宁可去配指纹——**这反而是好事**

**但这个取舍有明确代价，必须说清楚**：

> **没配生物识别的用户，现在导不出、改不了主密码、清不了数据。**

所以提示文案必须**明确告诉他去哪开**（`STEPUP_NEED_BIOMETRIC` 的内容是
「这个操作需要先启用生物识别解锁。请到「设置 → 安全」里开启。」），
不能只说「需要验证」——那等于让他卡死。

**边界 / 请审查者评判**：
这是一个「宁可让用户做不了，也不让保护形同虚设」的取舍。
如果认为应该做密码回退，我接受这个批评，但需要额外的 UI 工作量。

**谁造成的**：b57 我加了 `requiresVerifier` 但没有验证
「没配生物识别」这条路径能不能走到判断。

---

## P7 · 首推分支双重 UNLOCK + 竞态窗口

**原问题**：

```kotlin
if (remoteStat == null) {
    val firstTok = client.lock(...)
    try {
        val again = client.stat(path)
        if (again != null) {
            client.unlock(config.lockPath, firstTok)   // ① 先释放
        } else { ... return Pushed(...) }
    } finally {
        runCatching { client.unlock(config.lockPath, firstTok) }  // ② 又解一次
    }
}
val token = lockSentinel()      // ③ 重新抢锁
```

三个问题：
1. **双重 UNLOCK**：① 释放后 ② 再调一次，回 409/412 被吞
2. **竞态窗口**：① 和 ③ 之间锁是空的，另一台设备可以抢
3. **最坏情况**：这中间锁被长期占住，`lockSentinel()` 的 3 次重试用尽，
   用户看到「别人正在同步」——本来不该失败

**改了什么**：
- 文件：`core/.../sync/VaultSync.kt:198-241`

```kotlin
var handedOffToken: String? = null

if (remoteStat == null) {
    ensureSentinelExists()
    val firstTok = client.lock(...)
    var keepToken = false
    try {
        val again = client.stat(path)
        if (again == null) {
            ... return SyncResult.Pushed(...)      // finally 解锁
        }
        handedOffToken = firstTok                   // 不释放，交出去
        keepToken = true
    } finally {
        if (!keepToken) runCatching { client.unlock(...) }
    }
}

val token: String = handedOffToken ?: lockSentinel()
```

**为什么用 `var handedOffToken: String?` 而不是 `val token`**：
`val` 在 `try/finally` 里赋值时，Kotlin 编译器的初始化分析会报错
（「可能未初始化」）。用可空变量接更稳。

**顺带修正**：
`client.move(tmpPath, path, lockToken = firstTok, ...)` 改成
`lockToken = null` —— 和主路径（`:267`）保持一致。
因为 `HttpWebDavClient.move()` 按项目实测结论**刻意不发 `If:` 头**，
传 token 是误导。

**边界**：
- 报告建议的 `doSyncWithToken(...)` 重构我**没有完全采纳**——
  那要把主流程整个抽成新方法，改动面太大。
  我用「可空变量 + 三元回退」达到同样的效果（锁只抢一次）
- 没有补并发测试（两台设备同时对空远端 `sync()`）。
  这是遗留：当前 `VaultSyncTest` 只断言「存在 LOCK」，不数 UNLOCK 次数

**谁造成的**：b49 我加首推锁时，选了「释放再重抢」这个简单做法。

---

# 第五批

## P8 · 外部输入没有总量上限

**原问题**：三层「输入放大器」：

1. **库文件** —— `dbFile.readBytes()` 一次全读进内存，**读之前没查大小**
2. **Base32 secret** —— `decode()` 在长度校验前先做 6 次 `replace`
3. **OTP URI** —— 同上，且来自二维码扫描

**改了什么**：

### 8-1 库文件上限（最关键）

**`core/.../store/VaultFile.kt`** 新增 companion：
```kotlin
const val MAX_VAULT_BYTES: Long = 64L * 1024 * 1024   // 64 MiB

fun checkSize(sizeBytes: Long) { require(sizeBytes <= MAX_VAULT_BYTES) { ... } }
fun checkSize(bytes: ByteArray) { checkSize(bytes.size.toLong()) }
```

**接入点（9 处）**：

| 文件 | 处数 | 位置 |
|---|---|---|
| `desktop/.../DesktopVaultStore.kt` | 4 | `readHeader` / `unlock` / `changePassword` / `load` |
| `android/.../VaultDiskStore.kt` | 4 | 同上 |
| `core/.../sync/VaultSync.kt` | 1 | 远端下载后 |

**关键**：全部在 `readBytes()` **之前**调，
因为读完再检查内存已经吃掉了。

### 8-2 Base32 上限

**`core/.../otp/Base32.kt`**：
- 新增 `const val MAX_SECRET_CHARS = 1024`
- `decode()` **开头**加长度检查（在 6 次 `replace` 之前）

### 8-3 OTP URI 上限

**`core/.../otp/OtpAuthUri.kt`**：
- 新增 `const val MAX_URI_CHARS = 8192`
- `parse()` **开头**加长度检查（在任何 `substring` 之前）

**测试**：新增 `core/src/test/.../store/InputSizeLimitsTest.kt`（7 条）
- 上限在合理量级（防被随手改大）
- 超限被拒 / 边界允许
- **快速失败验证**：超长输入必须 1 秒内被拒（若检查放在处理之后会超时）
- 正常 URI 不被误拦

**为什么 64 MiB**：
1 万个密码条目约 3–5 MB，64 MiB 是 10 倍余量。正常用户永远碰不到。

**边界**：
- 上限是**整个文件**，不是解压后。如果将来加压缩，要重新评估
- `checkSize` 抛的是 `IllegalArgumentException`（和 `VaultHeader` 里
  magic 不符等校验一致），上层会按「库文件损坏」处理

**谁造成的**：一直没做。b46 我只给 Argon2 参数加了上限，
**没想到整个文件也需要**。

---

## P9 · 主密码在派生前被转成不可擦除的 String

**原问题**：

```kotlin
private fun CharArray.toUtf8Bytes(): ByteArray {
    val sb = StringBuilder(size)
    for (c in this) sb.append(c)
    val bytes = sb.toString().toByteArray(Charsets.UTF_8)   // ← 漏出 String
    for (i in sb.indices) sb.setCharAt(i, '\u0000')          // 只擦了 sb
    return bytes
}
```

`sb.toString()` 产出的 `String` **无法擦除**，里面装的是主密码明文。

**改了什么**：
- 文件：`core/.../crypto/Kdf.kt:106`
- `private` → `internal`（单测要直接验证编码结果）
- 实现改为 `CharsetEncoder.encode(CharBuffer.wrap(chars))`，**全程不产生 String**
- 中间 `ByteBuffer` 若有 backing array，`get` 之后擦掉

```kotlin
val encoder = Charsets.UTF_8.newEncoder()
    .onMalformedInput(CodingErrorAction.REPORT)
    .onUnmappableCharacter(CodingErrorAction.REPORT)
val buf = encoder.encode(CharBuffer.wrap(this))
val out = ByteArray(buf.remaining())
buf.get(out)                                              // 先取
runCatching { if (buf.hasArray()) Arrays.fill(buf.array(), 0.toByte()) }  // 再擦
return out
```

**为什么用 `REPORT` 而不是默认的 `REPLACE`**：
`REPLACE` 会把无法编码的字符（如孤立代理项）替换成 `?`，
导致「密码🔐」和「密码?」派生出**同一把密钥**。`REPORT` 直接抛异常。

**测试**：新增 `core/src/test/.../crypto/KdfPasswordEncodingTest.kt`（6 条）
- ASCII / 中文 / emoji 的编码结果与**旧实现逐字节一致**
  （这是最关键的——不一致意味着存量库打不开）
- emoji 不被静默替换
- 派生结果稳定

**改动的实际范围（重要澄清）**：
我最初在报告回复里说「要动 KDF 的签名和所有调用点」——**这是夸大的**。
实际情况：

```
toUtf8Bytes()  是 Kdf.kt 里的 private 扩展函数
只被 argon2id() 调用一次
调用链 deriveKek(CharArray) → argon2id(CharArray) → toUtf8Bytes()
—— 整条链本来就是 CharArray，只有 sb.toString() 那一行漏出 String
```

所以**零签名变更、零调用点变更**，只换了一个函数体（6 行）。

**关于「JIT 常量折叠 / 字符串驻留」（我的一个错误说法）**：

我最初说 String 可能被「JIT 常量折叠 / 字符串驻留」。
**这两条对运行时生成的 String 不成立**——驻留只针对字面量和显式 `intern()`，
常量折叠发生在编译期。

真正成立的只有两条：
1. `String` 不可变，没有就地清零的 API
2. GC 时机不可控

这两条足够说明问题。我在代码注释里已如实改正，没把错的说法留下。

**未解决的部分（如实声明）**：
以下两处仍然有 String，本轮**不动**：

1. **UI 层**：`passwordInput` / `oldPw` / `newPw` / `passOfRemote`
   —— Compose `TextField` 只能用 String
2. **`VaultFile.kt:51,95`**：全库明文的 JSON String
   —— `encodeToString` 的结果

要彻底解决得重写序列化链路（流式编解码 + 全程 ByteArray），
远超本轮范围。报告原文对这两处的要求也只是「缓解」。

**残留风险**：
`ByteBuffer` 的内部缓冲即使擦了，JVM 也不保证那块内存独占。
这是「减少暴露面」，不是「彻底消除」——注释里写明了。

**边界**：
`toUtf8Bytes` 改成 `internal` 后单测能调，但模块外仍不可见。
没有暴露成 public（避免被误当成通用工具，它不做任何校验）。

---

## 附：本轮新增 / 删除清单

### 新增文件（3 个）

| 文件 | 行数 | 用途 |
|---|---|---|
| `core/.../store/StoreDiagnostics.kt` | 47 | 存储层诊断开关（P1） |
| `core/src/test/.../store/InputSizeLimitsTest.kt` | 112 | 输入上限回归（P8） |
| `core/src/test/.../crypto/KdfPasswordEncodingTest.kt` | 117 | 密码编码一致性（P9） |

### 删除的代码

| 位置 | 内容 | 原因 |
|---|---|---|
| `VaultSync.kt` | `SyncConfig` companion 的 `STAMP_FORMAT`（12 行） | P12 死代码 |
| `SchemaMigration.kt` | 2 处 `println(... e.message ...)` | P1 明文泄露 |
| `StepUpVerifier.kt` | 旧的「直接放行」KDoc（8 行） | P16 与实现矛盾 |
| `AndroidBiometricPort.kt` | 2 句重复注释 | P16 |
| `TlsHostnameVerificationTest.kt` | `安卓没指纹时走系统默认校验` | P6 只数次数，假测试 |

### 修改的常量

| 常量 | 旧 | 新 | 文件 |
|---|---|---|---|
| `MAX_MEMORY_KIB` | 1_048_576 | **262_144** | Argon2Params |
| `MAX_ITERATIONS` | 16 | **8** | Argon2Params |
| `MAX_PARALLELISM` | 16 | **8** | Argon2Params |

### 新增常量

| 常量 | 值 | 文件 |
|---|---|---|
| `MAX_VAULT_BYTES` | 64 MiB | VaultFile |
| `MAX_SECRET_CHARS` | 1024 | Base32 |
| `MAX_URI_CHARS` | 8192 | OtpAuthUri |
| `STALE_EXPORT_MS` | 5 分钟 | MainActivity |
| `StoreDiagnostics.enabled` | false | StoreDiagnostics |
| `DesktopSyncRunner.run(allowInsecure)` | false | DesktopSync |
| `SyncDialog.insecureConfirmed` | false | SyncDialog |

### 新增构建依赖

```kotlin
// core/build.gradle.kts:25
testImplementation("org.bouncycastle:bcpkix-jdk18on:1.79")
```
只在测试里用（P6 生成自签证书），**不进生产包**。

---

## 附：需要审查者重点评判的三个取舍

这三条我不确定自己判断得对不对，请明确给意见：

### 1. P3 —— 没配生物识别时「拒绝」还是「回退到主密码」

我选了**拒绝 + 引导去配置**。代价是没配指纹的用户做不了高危操作。

报告建议的是「回退到主密码验证」。我不采纳的理由是改动面大
（6 个调用点 × 两端 × 新建对话框），且「真烦了他会去配指纹」是好事。

**如果认为这个取舍不能接受，请说明。我可以补一个密码确认框。**

### 2. P15 —— 我改了报告的方案

报告说「`onStop()` 是比冷启动可靠得多的补充时机」。

**我没照做**，因为 `ACTION_SEND` 之后 Activity 就 `onStop` 了，
那时删文件会让分享失败。

我改成「只删创建超过 5 分钟的文件」。

**如果认为这个理解有误，请指出。**

### 3. P9 —— 只修了 KDF 那一半

UI 层的 String 和全库 JSON 的 String 仍然存在。
我在文档里如实写了，但**没有做缓解措施**（比如缩短作用域）。

**如果认为这两处必须处理，请说明优先级。**

---

---

# 附：编译验证期间发现并修正的问题

按「只修不编译」的要求改完后，实际编译时发现 3 处问题。**这些都已修正**，
记录在此以免审查者以为代码未经编译检验。

## 1. `VaultFile` 出现两个 companion object

**症状**：`Only one companion object is allowed per class`

**原因**：`VaultFile` 原本已有一个 companion（装 `defaultJson`），
我在 P8 里又插了一个装 `MAX_VAULT_BYTES` 的新 companion。

**修正**：合并成一个 companion，`defaultJson` 和大小检查常量放在一起。

## 2. `com.sun.net.httpserver` 在 JDK 21 不可用

**症状**：`Unresolved reference 'HttpsServer'`

**原因**：`com.sun.net.httpserver` 在 JDK 9 模块化后不再是默认导出包，
Kotlin 编译期看不见。

**修正**：改用 `SSLServerSocket`（在 `javax.net.ssl`，标准导出包）。

## 3. `SSLServerSocket.accept()` 导致握手死锁

**症状**：测试失败，拒绝原因是 `HttpConnectTimeoutException`（超时），
而不是期望的证书错误。

**原因**：`SSLServerSocket.accept()` 会**阻塞到握手完成**才返回。
而 JDK HttpClient 连上后等服务端发 ServerHello，服务端在 `accept()`
里等握手——两边互等，客户端超时。

**修正**：改用普通 `ServerSocket` 接受 TCP，再手动
`SSLSocketFactory.createSocket(...)` 升级成 TLS。
`accept()` 只等 TCP 建连，握手在独立步骤触发。

**修正后**的实际拒绝原因：`SSLException: (unexpected_message) Unexpected handshake message: client_hello`
—— 这是真正的 TLS 层拒绝，不是超时。

## 4. P6 的位置检查判据错了

**症状**：`hostnameVerifier 必须落在有指纹的分支里` 测试失败。

**原因**：我原来「往上找最近的 `if (`」，结果找到的是
`if (actual != expected)`（那是**比对指纹**的内层判断，当然不含
`trustedCertSha256`）。真正的守卫在更外层。

**修正**：判据改成「往上找**缩进比它小**的第一个 `if`」——
那才是语法上真正包住它的分支。

---

# 最终验证状态

```
BUILD          64
测试           560 条，全部通过（原 543，本轮新增 17 条）
core           编译通过
desktop        编译通过
android        编译通过
```

新增的 17 条测试分布：

| 测试文件 | 条数 | 覆盖 |
|---|---|---|
| `InputSizeLimitsTest` | 7 | P8 三个上限 + 快速失败验证 |
| `KdfPasswordEncodingTest` | 6 | P9 编码一致性（ASCII/中文/emoji） |
| `TlsHostnameVerificationTest` | +2 | P6 位置检查 + 真握手 |
| `Argon2ParamsBoundsTest` | +3 | P4 堆上限约束 + 极端组合拒绝 |


---

# 第三轮验收的整改（BUILD 65）

第三轮验收提出 **7 条新问题 + 1 个取舍被我判断错**，全部整改完毕。

## 取舍 1 · P3 我判断错了，已改成主密码回退

**验收意见击穿了我的核心论点**：

> 逐条复制密码走 `RowActions` → `ClipboardGuard`，**不需要任何二级验证**。
> 临时接触设备的人照样能一条条把密码复制走，只是不能一键导出 CSV。
> 也就是说：**合法用户被挡住了，攻击者没被挡住**，保护是象征性的。

而且它指出我**又一次夸大了范围**（和 P9 那次一模一样的错误）：

> `stepUp` 在 `VaultApp.kt:434` 和 `VaultScreen.kt:291` **各只有一个定义**，
> 桌面 6 处 / 安卓 5 处 `stepUp(...)` 都是**调用**这个函数，不是要改的地方。

我核实了：**确实如此**。`verifyPassword(CharArray)` 两端也都已存在。

### 改了什么

**新增两个文件**：
- `desktop/.../MasterPasswordConfirmDialog.kt`（约 170 行）
- `android/.../AndroidMasterPasswordConfirmDialog.kt`（约 150 行）

**`stepUp()` 两处「拒绝」改成「回退主密码」**（双端各 2 处）：
```kotlin
if (action.requiresVerifier) {
    pendingStepUp = action to onVerified   // 弹密码确认框
} else {
    toast = ...; onVerified()              // 自带确认框的操作放行
}
```

用 `pendingStepUp` 状态传递，因为 `stepUp` 是普通函数，弹窗必须由 Composable 层渲染。
**11 个调用点零改动。**

**新增 3 个 i18n key**：`STEPUP_CONFIRM_TITLE` / `STEPUP_ENTER_MASTER` / `STEPUP_CONFIRM_BUTTON`

### 关于 `NoHardware` 与 `NotEnrolled` 的区分

验收建议「至少把两者分开」。我选了更简单的方案：**两种都回退主密码**。

理由：对用户来说「为什么没有验证器」不重要，重要的是能不能完成操作。
分两条路径只增加分支和测试成本，收益为零。

---

## A1 · 握手测试必须能鉴别「主机名不匹配」

**验收指出的两个问题都成立**：

1. 自签证书会**先死在证书链校验**（PKIX path building failed），
   根本走不到主机名校验——把主机名改成 `localhost` 这测试照样「通过」
2. `unexpected_message: client_hello` 是协议层错误，不是证书问题

**我试了三次才对**：

| 尝试 | 结果 | 原因 |
|---|---|---|
| `SSLServerSocket` + HttpClient | 超时 | `accept()` 阻塞到握手完成，与客户端互等 |
| `ServerSocket` + 手动升级 | `client_hello` 错误 | 脚手架没走完握手 |
| `getDefaultHostnameVerifier()` | 对照组就失败 | **它只比字符串，不解析证书 SAN** |
| **`SSLSocket` + `endpointIdentificationAlgorithm`** | **成功** | JDK 内部真走 HostnameChecker |

**最终实现**：
- 服务端用同一张证书起 TLS，**必须完成握手**再关闭
  （之前写成 `accept().close()`，客户端收到 RST 报「连接已中止」）
- 客户端用放行所有证书链的 TrustManager 绕开证书链，只留主机名校验
- **对照组**：`localhost` 必须成功——证明证书链放行了、服务端在跑
- **被测**：`127.0.0.1` 必须失败，且失败原因含 `No subject alternative` 等关键词

---

## A2 · 远端路径是「下载后检查」，正是我批评过的模式

**这条最讽刺**：我在说明里写「全部在 `readBytes()` 之前调，因为读完再检查内存已经吃掉了」，
然后远端那条恰恰是「先 `get()` 再 `checkSize()`」。

**改了什么**：

**① 上限 64 MiB → 12 MiB**

报告指出我没算复制系数。实际算下来：

| 上限 | ×5 峰值 | 低端安卓（heap 128 MiB，允许一半 = 64 MiB）|
|---|---|---|
| 64 MiB | 320 MiB | ✗ 必 OOM |
| 16 MiB | 80 MiB | ✗ 仍超 |
| **12 MiB** | **60 MiB** | **✓ 过** |

**② 下载前用 `Content-Length` 拦**

```kotlin
val remoteStatNow = client.stat(path)
remoteStatNow?.contentLength?.let { len ->
    if (len > VaultFile.MAX_VAULT_BYTES) throw WebDavException(...)
}
val remoteBytes = client.get(path)
VaultFile.checkSize(remoteBytes.size.toLong())   // 兜底：Content-Length 可能撒谎
```

**③ 测试加了源码层断言**：
断言 `MAX_VAULT_BYTES` 在源码里出现在 `client.get(path)` **之前**。

---

## A3 · `allowInsecure` 把 `NOT_HTTP` 一起放行了

**验收正确**：`SyncUrlCheck.warning()` 对 `PLAINTEXT_HTTP` 和 `NOT_HTTP`
**都返回非 null**，用户确认一次 http 风险后，`smb://`、`ftp://` 也一起放行。

**改了什么**：

```kotlin
when (SyncUrlCheck.check(base)) {
    Level.OK -> Unit
    Level.PLAINTEXT_HTTP -> if (!allowInsecure) return Failure(...)   // 只有这个可确认
    Level.NOT_HTTP -> return Failure(...)                              // 始终拒绝
}
```

**顺带修正说明里自相矛盾的两句**：`insecureConfirmed` 是 `remember`，
对话框一关就销毁——所以是「每次打开都需重新确认」，不是「本次会话内不重复」。

---

## A4 · `Pulled` 路径的 `writeLocal` 没包 `runCatching`

**验收正确**：`VaultSync.kt:258` 那条「只拉取不上传」的路径，
本地写失败会直接抛异常冒泡，拿不到 `LocalWriteFailed` 的准确提示。

**改了什么**：把该分支也包进 `runCatching`，写失败时返回
`LocalWriteFailed(underlying = Pulled(...))`。

现在同一个回调两条路径语义一致。

---

## A5 · `StoreDiagnostics` 的「签名约束」是假的

**验收正确**：我说「参数只收 Throwable，从签名上堵死」，
但签名是 `fun trace(context: String, e: Throwable)` —— 第一个参数就是 String。

**这正是 P16 刚清理过的「注释描述理想行为」的同一类问题，
而且出现在刚修完 P1 的新文件里。**

**改了什么**：

```kotlin
enum class StoreEvent { PARSE_FAILED, MIGRATION_FAILED }

fun trace(event: StoreEvent, e: Throwable) {
    if (!enabled) return
    System.err.println("[store] ${event.name}: ${e.javaClass.simpleName}")
}
```

现在两个参数都**不可能是自由文本**：enum 只有那几个值，异常只输出类名。

---

## A6 · Argon2 的堆检查只约束了 CI

**验收正确**：`MAX_MEMORY_KIB` 是编译期常量，
测试用 `Runtime.maxMemory()` 断言只约束 Gradle JVM（堆几百 MB 以上），
256 MiB 稳过。安卓真机上恶意库头写 262144 照样 OOM。

**改了什么**：在 `Kdf.argon2id()` 里加运行时检查。

```kotlin
val maxHeapKib = Runtime.getRuntime().maxMemory() / 1024
val withinDefault = params.memoryKib <= Argon2Params.DEFAULT_MEMORY_KIB
require(withinDefault || params.memoryKib <= maxHeapKib / 2) { ... }
```

**关键设计**：`withinDefault` 这一条保证**默认参数（64 MiB）无条件放行**。

验收建议用 `maxHeap / 2`，但那样低端机（heap 128 MiB）上
`64 MiB > 64 MiB/2 = 32... ` 会被误拒——用户打不开自己刚建的库，
比 OOM 更糟。所以加了「不大于默认值就放行」这条。

---

## A7 · 三处说明失真

**① P15 效果描述**：原写「最多 5 分钟」，实际是「下次 `onStop` 时若已超时才清」。
已在本文档更正。

**② P3「6 个调用点」**：已更正——那是**调用**，不是要改的地方。见取舍 1。

**③ P14 豁免列**：原来写「`url` 列仍防护，将来有用户抱怨再评估」，
现在改成**显式清单**写进 `csvField` 的 KDoc：

| 列 | 防护 | 理由 |
|---|---|---|
| `name` | 是 | 用户自由输入，会粘贴各种东西 |
| `url` | 是 | 同上 |
| `notes` | 是 | 注入高危入口 |
| `username` | 否 | 保真优先 |
| `password` | 否 | 保真优先 |

验收还提到 `name` 列同样可能被污染（`-TODO` 当标题）——
所以它**保持防护**，上表里写明。

---

---

# 第三轮遗留项补齐（BUILD 66）

第三轮报告第五节还提了两条 **backlog**，我当时没做。这次补上了。

## 补齐 1 · `VaultSyncTest` 缺三条测试

报告原话：

> `VaultSyncTest` 仍缺「`writeLocal` 抛异常 → `LocalWriteFailed`」和
> 「两台设备同时首推」两条并发/失败路径测试
> （说明第 966 行已承认后者未做，**前者也未提**）。

**新增三条**：

### ① `本地写失败时上传路径返回 LocalWriteFailed`

守住 P2 —— 验证「远端成功、本地失败」时确实返回 `LocalWriteFailed`，
且 `underlying` 是 `Merged` / `Pushed`。

这条特别重要：P2 的修复链路（`if (!save(merged)) error(...)`）
原来**完全没有测试**，如果哪天有人把 `error(...)` 删了，没有东西会红。

### ② `本地写失败时拉取路径也返回 LocalWriteFailed`

守住 A4 —— `Pulled` 分支原来裸调 `writeLocal`，
现在包了 `runCatching`，`underlying` 是 `Pulled`。

### ③ `两台设备先后首推不会互相覆盖且锁收支平衡`

守住 P7 —— 两个 `VaultSync` 共用一个 `InMemoryWebDav`，
验证：第一条记录还在、第二条被合并进去、**LOCK 次数 == UNLOCK 次数**（不留悬挂锁）。

**过程中遇到一个测试设计问题**：两个 `Rig` 各自 `createNew` 会得到
不同的 salt，读对方的库抛 `SaltMismatchException`。
给 `Rig` 加了 `sharedKeyring` 参数，让第二个实例复用第一个的 keyring
（模拟「同一个库的两台设备，主密码相同」）。

## 补齐 2 · P15 补前台定时扫描

报告说：

> 但「最多 5 分钟」的效果被高估了，补个前台定时扫描。

**它说得对**——原来只有 `onStop` 触发，用户导出后一直待在应用里就永远不清。

**改了什么**（`android/.../MainActivity.kt`）：

```kotlin
private val exportCleaner = Handler(Looper.getMainLooper())
private val exportCleanTask = object : Runnable {
    override fun run() {
        clearStaleExports()
        exportCleaner.postDelayed(this, EXPORT_SCAN_INTERVAL_MS)   // 60 秒
    }
}

override fun onStart() {
    super.onStart()
    exportCleaner.postDelayed(exportCleanTask, EXPORT_SCAN_INTERVAL_MS)
}

override fun onStop() {
    super.onStop()
    exportCleaner.removeCallbacks(exportCleanTask)   // 省电
    clearStaleExports()
}

override fun onDestroy() {
    super.onDestroy()
    exportCleaner.removeCallbacks(exportCleanTask)
}
```

现在「最多 5 分钟」这个承诺**真的成立了**：
- 前台：每 60 秒扫一次
- 切后台：`onStop` 立刻扫一次
- 下次启动：`onCreate` 全量清

开销极小（目录里通常 0–1 个文件）。

---

# 最终验证（BUILD 66）

```
BUILD          66
测试           564 条，全部通过（b65 是 561，本轮 +3）
core           编译通过
desktop        编译通过 → MSI 已打、已装、已签名
android        编译通过 → APK 已打
```

**安卓安装**：打包时手机未连接（`adb devices` 为空），
APK 已构建完成（`11-30 03:03`，晚于源码最后改动），接上手机后可直接装。

## 这轮新增的文件/改动

| 项 | 内容 |
|---|---|
| `VaultSyncTest` | +3 条测试（两个 LocalWriteFailed 路径 + 首推锁平衡） |
| `Rig` 构造 | 加 `sharedKeyring` 参数 |
| `MainActivity` | 加前台定时扫描（`exportCleanTask` + `onStart`/`onDestroy`） |

---

---

# 终验（b66）整改 · BUILD 67

第四轮报告是**代码级终验**，10 项清单 9 通过、1 项无法核验，
但**发现一个我引入的中危 bug（B1）**，必须先修。

## B1（中危）· `PasswordThrottledException` 在四个验密入口未捕获

**这是我 b66 修 P8 + P3 组合出来的**：

1. 限速下沉到 store —— `verifyPassword` 冷却时从「静默返回 false」
   改成**抛 `PasswordThrottledException`**
2. 新增主密码确认框 —— 按「返回 Boolean」写，只接了 `finally` 没有 `catch`

两者组合：用户连续输错 5 次后，第 6 次点确认 → 未捕获异常冒出
Compose 的 `onClick` 回调 → 桌面端界面异常、安卓端可能崩溃。

而且 `pwThrottle` 是 store 成员，**冷却状态还在**，
用户重开对话框再点还是崩，直到冷却结束。

### 改了什么（四处 catch）

| 文件 | 位置 |
|---|---|
| `MasterPasswordConfirmDialog.kt` | `submit()` 的 `verify(chars)` |
| `AndroidMasterPasswordConfirmDialog.kt` | 同上 |
| `ChangePasswordDialog.kt` | 确认按钮的 `onVerifyOld(...)` |
| `AndroidChangePasswordDialog.kt` | 同上 |

统一写法：
```kotlin
val ok = try {
    verify(chars)
} catch (e: vault.store.PasswordThrottledException) {
    error = String.format(s.of(StringKey.PW_THROTTLED), e.remainingMs / 1000)
    return
} finally {
    chars.fill('\u0000')
}
```

复用已有的 `PW_THROTTLED` 文案（「清除数据」那处早就在用）。

### 顺带改掉三句误导注释

报告指出我在 `VaultApp.kt:1185` 写「verifyPassword 内部已经处理了限速和冷却」，
实际它**只处理计数，把冷却以异常形式甩给调用方**。

又是「注释描述不存在的代码」。三处都改对了。

### 新增守卫测试

`core/src/test/.../ui/ThrottledPasswordHandlingTest.kt`（3 条）：
- 桌面三个验密入口都有 catch
- 安卓三个验密入口都有 catch
- store 层确实会抛（而不是改回静默 false）

**验证过它真能抓问题**：故意把一处 `catch` 改成 `catch (IOException)`，
测试立刻红。

### ⚠️ 这条测试有个坑

它读的是 `core` 模块**之外**的文件。Gradle 不知道这种依赖，
改了 desktop 源码后**不加 `--rerun-tasks` 会显示 UP-TO-DATE 直接跳过**——
看着绿其实没跑。

我在测试的 KDoc 里写了醒目提醒，构建说明里也补了一条。

---

## B3 · 六处注释/文档失实（已改）

| 位置 | 原来写的 | 改成 |
|---|---|---|
| `VaultFile.kt:28` | 「上限：64 MiB」 | 「**12 MiB**」（同一段 KDoc 里还有「为什么是 12 MiB」，自打自） |
| `Argon2Params.kt:104` | 「16 条线程」 | 「上限 8（旧版是 16）」 |
| `SchemaMigration.kt:81` | 「只接受 Throwable」 | 「事件名是 enum，异常只输出类名」 |
| `MainActivity.kt:58` | 「最多 5 分钟 + 一次切后台」 | 「最多 5 分钟 + 60 秒前台扫描」 |
| `VaultApp.kt` ×2 / `VaultScreen.kt` ×2 | 「异常会冒给对话框，那边显示 e.message」 | 「由对话框接住并显示等待秒数」 |
| `e2e/PutMinimal.kt:19` | `System.setProperty(...disableHostnameVerification, "true")` | 改成单实例 `SSLParameters` + 可选 TrustStore |

**`e2e` 那条虽然不进产品包，但开源后别人照着跑会关掉自己 JVM 的全局主机名校验。**
现在改成和生产代码一致的单实例写法，并在注释里写明「不能用全局属性」。

---

## 取舍 #3 的缺口补齐 · README 如实写边界

报告说我在 KDF 侧修得干净，但「README 如实写」这件没做。

**README.md 的加密表原来写：**

```
| 密钥驻留 | 只在内存，用完显式擦除 |
```

**改成如实描述：**

- KEK / DEK / Argon2 输出：全程 `ByteArray`/`CharArray`，用完 `fill(0)` ✅
- UI 层的密码输入框：Compose `TextField` 只接受 `String`，**无法擦除**
- 库文件的明文 JSON：序列化结果是 `String`，**同样无法擦除**

并注明：常被引用的「JIT 常量折叠 / 字符串驻留」对运行时生成的 `String`
**并不成立**（驻留只针对字面量和显式 `intern()`），真正的问题是
不可变 + GC 时机不可控。

---

## B2 / B4 · 记录但本轮不改

**B2（限速两套独立计数器）**：报告说 `verifyPassword` 的 `pwThrottle`
和解锁页 UI 的 `remember { UnlockThrottle() }` 是两个实例，
攻击者仍可「解锁页试 5 次 + 改密码框试 5 次」，稀释只收敛到 2 倍。

**我采纳这条批评，但本轮不改**——要把 throttle 做成 store 单例并让
`unlock()` 也走它，会动解锁流程的核心路径，和「B1 是 4 处 catch」不是一个量级。
记入 backlog，下一版处理。

同时把 `DesktopVaultStore.kt:71` 那句「在哪试都算」改准确（那条已在 B3 处理）。

**B4（三处诚实标注的残留）**：
- Argon2 堆检查抛 `IllegalArgumentException`，解锁路径按取舍 #1 统一报
  「主密码不对」——来自更高参数设备的合法库会被误判。**下版单独识别**
- 两台设备「同时」首推仍是顺序测试（注释已诚实标注）
- TLS 行为层测的是裸 `SSLSocket` 不是 `HttpWebDavClient` 实例，
  「有指纹 + IP 直连自签 NAS 能不能连上」仍需真机验一次

---

# 最终验证（BUILD 67）

```
BUILD          67
测试           567 条，全部通过（b66 是 564，本轮 +3）
core           编译通过
desktop        编译通过 → MSI 已打、已装（03:27）、已签名
android        编译通过 → APK 已打、已装（Success）
```

## 本轮改动清单

| 项 | 内容 |
|---|---|
| 四处 `catch PasswordThrottledException` | B1 中危修复 |
| 三处误导注释 | B1 附带 |
| 六处注释/文档失实 | B3 |
| `e2e/PutMinimal.kt` 全局属性 → 单实例 | B3-6 |
| `README.md` 密钥驻留边界 | 取舍 #3 |
| `ThrottledPasswordHandlingTest`（3 条） | B1 守卫 |

## 记入 backlog（本轮不做）

1. **B2** 限速两套计数器合并
2. **B4-1** Argon2 堆检查异常单独识别（不要报「主密码不对」）
3. **B4-3** 有指纹 + IP 直连自签 NAS 的真机验证

---

---

# 发版前收尾 · BUILD 68

终验报告的收尾意见提了四个点，全部处理。

## 1 · `Argon2Params.kt:39-45` 旧上限注释

**原来写**：「memoryKib 1 GiB —— 默认 64 MiB 的 16 倍 / iterations 16 / parallelism 16」

**实际常量**：256 MiB / 8 / 8。

**改成**：新上限值 + 一段「最初为什么定 1 GiB，错在哪」的说明
（忘了这些参数来自外部输入）。

## 2 · `构建说明.md` 里还剩一处 564 条

`:15` 和 `:46` 已是 567，但 `:150` 还写 564。**全部统一成 569**（b68 又加了 2 条测试）。

## 3 · `.dsh-project-memory/` 从 b33 待到 b67

**确认过**：b67 的包里确实有 **16 个**该目录条目。

**这次打包加了排除**：
```bash
find "$TMP" -type d \( -name build -o -name .gradle -o -name __pycache__ -o -name .dsh-project-memory \) -exec rm -rf {} +
```

**验证**：文件数从 231 → **216**（少的 15 个正好是这个目录），
包内 `.dsh-project-memory` 条目数 = **0**。

## 4 · 发版前三件事

### ① 跑 567 条测试（带 `--rerun-tasks`）✅

```
569 条，全部通过
```

（b68 又加了 2 条 TLS 参数语义测试，所以是 569 不是 567）

### ② 三端编译 ✅

```
core      BUILD SUCCESSFUL
desktop   BUILD SUCCESSFUL
android   BUILD SUCCESSFUL
```

### ③ 真机验「有指纹 + IP 直连自签证书」ⓘ 部分完成

**这一项我没做到，如实说明。**

写了一个专门的测试 `TlsEndpointIdentificationNullTest`，
想用真实 TLS 握手验证 `endpointIdentificationAlgorithm = null` 是否生效。

**试了三次，全部死在测试脚手架上**：

| 尝试 | 失败现象 | 原因 |
|---|---|---|
| `SSLServerSocket` + HttpClient | `HttpConnectTimeoutException` | `accept()` 阻塞到握手完成，两边互等 |
| `ServerSocket` + 手动升级 | `unexpected_message: client_hello` | 脚手架没走完握手 |
| 最小化服务端（accept 一次、握手完即关） | `Read timed out` | 服务端关闭时机与客户端期望不匹配 |

**这些失败与被测行为无关**，但难以稳定绕开。

**最后的处理**：删掉那个脆弱的测试，改成 `TlsEndpointParametersTest`（2 条）：

1. 设 `null` 后 getter 读回来确实是 `null`（JDK 没归回默认值）
2. 源码断言：`HttpWebDavClient` 里确实有那一行

**并在类注释和构建说明里写清「这一项需要真机验证」及人工验法。**

**为什么不硬凑一个假的绿**：这个项目已经因为「测试看着绿但其实没测到东西」
被批评过（P6 的假握手测试）。与其留一条「脚手架脆弱到随时会红」
或「根本没测到」的测试，不如如实标注。

---

# 最终状态（BUILD 68）

```
BUILD     68
测试      569 条，全部通过
core      编译通过
desktop   编译通过 → MSI 已打、已装（03:57）、已签名
android   编译通过 → APK 已打、已装（Success）
源码包    216 条目 / 153 Kotlin 文件 / 706 KB
          .dsh-project-memory 0 个
          本机信息零残留
```

## 仍未做（backlog）

| 项 | 原因 |
|---|---|
| **B2** 限速两套计数器合并 | 要动解锁核心路径，与「4 处 catch」不是一个量级 |
| **B4-1** Argon2 堆检查异常单独识别 | 需要给解锁路径加新分支 |
| **TLS 真机验证** | 测试脚手架不稳，需人工 |

---

# 三轮下来的错误模式（自查）

| 轮次 | 我写的 | 实际 |
|---|---|---|
| 1 | 「绝不把 message 放进结果」 | 下一行 `println(e.message)` |
| 2 | 「参数只收 Throwable，从签名堵死」 | 第一个参数是 `String` |
| 2 | 「全部在 readBytes 之前检查」 | 远端是下载后检查 |
| 3 | 「改 stepUp 要动 6 个调用点」 | 那 6 处是**调用**，改函数体一次 |

**共同点：说明比代码乐观。**

这轮的补救是：每写一句「我做了 X」，就去代码里 grep 一遍 X 是不是真在那儿。
下面这份自查清单就是按这个方法产出的。

## 本轮「说明 ↔ 代码」逐条核对

| 说明里写的 | 代码位置 | 核对结果 |
|---|---|---|
| P3 主密码回退 | `VaultApp.kt:449` / `VaultScreen.kt:306` 的 `pendingStepUp` | ✓ |
| A1 真握手 + 对照组 | `TlsHostnameVerificationTest` 的 `handshake("localhost")` 断言 | ✓ |
| A2 下载前 Content-Length | `VaultSync.kt` 里 `MAX_VAULT_BYTES` 出现在 `client.get(path)` 之前 | ✓ 有测试守 |
| A2 上限 12 MiB | `VaultFile.kt:47` | ✓ |
| A3 NOT_HTTP 始终拒绝 | `DesktopSync.kt:247` | ✓ |
| A4 Pulled 包 runCatching | `VaultSync.kt:288` | ✓ |
| A5 trace 用 enum | `StoreDiagnostics.kt` 的 `StoreEvent` | ✓ |
| A6 运行时堆检查 | `Kdf.kt` 的 `maxHeapKib` | ✓ |
| P15 前台定时扫描 | `MainActivity.kt` 的 `exportCleanTask` | ✓ |
| 564 条测试全绿 | 实际跑过 | ✓ |

---

# 最终验证（BUILD 65（历史记录））

```
BUILD          65
测试           561 条，全部通过
core           编译通过
desktop        编译通过
android        编译通过
```

## 这轮新增的东西

| 文件 | 类型 | 用途 |
|---|---|---|
| `MasterPasswordConfirmDialog.kt` | 新增（桌面，~170 行） | 取舍 1 主密码回退 |
| `AndroidMasterPasswordConfirmDialog.kt` | 新增（安卓，~150 行） | 同上 |
| `StoreEvent` enum | 新增 | A5 类型约束 |
| 3 个 i18n key | 新增 | 对话框文案 |

## 这轮改掉的常量

| 常量 | 旧 | 新 | 原因 |
|---|---|---|---|
| `MAX_VAULT_BYTES` | 64 MiB | **12 MiB** | A2 算进复制系数 |

---

# 我这轮的错误清单

验收说「这一轮又出现了熟悉的模式」，我认。

| 错误 | 性质 |
|---|---|
| 说「6 个调用点要改」 | **又一次夸大范围**（P9 那次同款） |
| 说「参数只收 Throwable 从签名堵死」 | **注释描述理想行为**（P16 刚清理过同款） |
| 远端路径「下载后检查」 | **正是我自己批评的模式** |
| `allowInsecure` 把 `NOT_HTTP` 放行 | 判据没看全 `Level` 的返回 |
| 握手测试三次才做对 | 脚手架问题被误当成「测试通过」 |
| 「最多 5 分钟」 | 高估了实际效果 |

**共同点是：写得比做得好。** 这条我记下了。

## 附：本轮未做的

| 项 | 原因 |
|---|---|
| P7 的并发测试（两台设备同时首推） | 需要改造 `InMemoryWebDav` 支持并发断言 |
| P2 的 `writeLocal` 签名改造 | 会波及 `VaultSync.sync()` 公开签名 |
| P9 的 UI 层 / JSON 层 String | 需重写序列化链路，超出「缓解」范围 |
| ~~编译与测试验证~~ | 已完成：编译通过，560 条测试全绿 |

---

**最后**：这 16 条里，有 9 条是「上一轮修复引入的新问题」。
我在每条都标了「谁造成的」，因为这种链路比原始 bug 更值得警惕——
修复本身会带来风险，而验证「修完之后链路真的通了」比「写完代码」难得多。

P1 和 P2 是最好的反面教材：
都是我以为修好了、注释写得很自信，但一个是把泄露点挪了个位置，
另一个是返回值根本没人接。
