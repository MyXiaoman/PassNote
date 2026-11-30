# PassNote 代码审查报告

> **审查对象**：`PassNote-源码-b44-20261129-0139`（V1.0 / Build 44）  
> **审查依据**：`审查白皮书.md`（v2）  
> **审查日期**：2026-11-29  

---

## 摘要

PassNote 的核心密码学与存储设计非常扎实（Argon2id + AES-256-GCM + DEK/KEK 分离 + 头部 AAD 防换头攻击 + 墓碑与哨兵锁同步），且源码中已清理开发机路径与测试凭据。但本次审查仍发现若干**高危与中危工程/安全问题**：最严重的是 WebDAV 客户端在未填证书指纹时放开了主机名校验（安卓端甚至默认放行且桌面端通过 JVM 全局属性关闭校验），存在中间人窃取 WebDAV 凭据的风险；此外双端 `save()` 吞掉了磁盘写入异常、安卓与桌面同步后台线程直接跨线程写 Compose 状态、`SyncPanel` 成功判定逻辑恒为假，以及 `Strings.kt` 中多处 `\\n` 导致界面直接打印字面量 `\n`。**建议修复高危问题（TLS 主机名校验、异常吞并、跨线程状态更新、明文导出残留清理）后再公开发布 1.0。**

---

## 速查表

| # | 严重性 | 位置 | 一句话描述 | 建议 |
|---|---|---|---|---|
| P1 | 🟠 高危 | `android/.../AndroidWebDavClient.kt:110-133` | 未填证书指纹时默认关闭主机名校验，可被任意合法域名证书中间人攻击 | 默认严格校验主机名，仅对字面 IP 直连或显式开关放行 |
| P2 | 🟠 高危 | `core/.../HttpWebDavClient.kt:115` | 全局设置 `disableHostnameVerification=true`，关闭全进程主机名校验 | 仅在指纹固定或 IP 直连时局部放行，不设全局 JVM 属性 |
| P3 | 🟠 高危 | `android/.../VaultScreen.kt:340-344` / `desktop/.../VaultApp.kt:382-386` | `save()` 吞掉写盘异常并继续更新内存状态，导致假成功与 `LocalWriteFailed` 失效 | 移除 `runCatching` 吞异常，让写盘失败抛出并阻断假成功 |
| P4 | 🟠 高危 | `android/.../SyncPanel.kt:297-385` / `desktop/.../SyncDialog.kt:203-220` | 后台 `Thread` 直接读写 Compose 状态并调用 `save()`，存在线程竞争与自动锁定打断风险 | 回切主线程（`runOnUiThread` / `SwingUtilities.invokeLater`）更新 UI 与状态 |
| P5 | 🟡 中危 | `core/.../DataWiper.kt:86-92` / `android/.../VaultScreen.kt:947-949` | 「清除所有数据」未清理安卓 `cacheDir/export/` 下残留的明文导出文件 | 将 `cache/export` 加入清理目标 |
| P6 | 🟡 中危 | `desktop/.../VaultApp.kt:149-151` | `keyring?.requireDek()` 取出的 DEK 副本未擦除 | 增加无需 DEK 的 `clockSkewSeconds()` 方法或 `finally { dek.fill(0) }` |
| P7 | 🟡 中危 | `core/.../VaultMerger.kt:78-97` | `passwordContentEquals` 与 `otpContentEquals` 漏比较 `pinned` 字段 | 补上 `a.pinned == b.pinned` |
| P8 | 🟡 中危 | `core/.../VaultSync.kt:158-164` | 远端首次建库（`remoteStat == null`）未加哨兵锁，双端并发首推会报错失败 | 将首次创建分支纳入 `lockSentinel()` 保护并二次 `stat` |
| P9 | 🟡 中危 | `android/.../SyncPanel.kt:382` | `resultOk = r.startsWith("同步完成")` 恒为 `false`，成功消息也显示红色 | 根据 `SyncResult` 类型判断 `resultOk` 而非匹配字符串前缀 |
| P10 | 🟡 中危 | `desktop/.../VaultApp.kt:311-330` | `helloUnlock()` 在 UI 线程同步阻塞等待 PowerShell（最长 90 秒），冻结桌面窗口 | 移至后台 `Thread` 执行，用 `SwingUtilities.invokeLater` 回写 |
| P11 | 🟡 中危 | `android/.../VaultScreen.kt:498-529` | 安卓解锁/建库在主线程同步运行 Argon2id（64 MiB），低端机有卡顿与 ANR 风险 | 放到后台线程执行，保持 `busy = true` 动画可渲染 |
| P12 | 🟡 中危 | `android/.../AndroidBiometricPort.kt:76-97` | `wrapDek` 在用户通过指纹认证前先 `removeKey()`，取消认证会破坏原有生物凭据 | 认证成功后再删除/替换旧密钥与偏好项 |
| P13 | 🟡 中危 | `core/.../BiometricPolicy.kt:19-102` | `BiometricPolicy` 与 `BiometricUnlock` 未接入双端 UI，5 次失败冷却策略未生效 | 接入 `BiometricUnlock` 或在 UI 中使用 `BiometricPolicy` |
| P14 | 🔵 低危 | `android/.../VaultScreen.kt:381` / `desktop/.../VaultApp.kt:424` | 编辑已有密码记录绕过 `PasswordEditor`，未校验 `username`/`password` 最大长度 | 为 `PasswordEditor` 增加 `update(...)` 方法并统一走它 |
| P15 | 🔵 低危 | `core/.../Strings.kt:548-556,1035...` | 多处字符串字面量写了 `\\n` 而非 `\n`，界面直接显示 `\n` | 将 `\\n` 修正为 `\n` |
| P16 | 🔵 低危 | `desktop/resources/hello_verify.ps1:60` | 忽略传入的本地化提示参数，Windows Hello 弹窗硬编码英文 | 传参并正确解码后传入 `RequestVerificationAsync` |
| P17 | 🔵 低危 | `core/.../HttpWebDavClient.kt` / `android/.../AndroidWebDavClient.kt` | 未禁止或警示 `http://` 明文传输 Basic Auth 凭据 | 非 `https://` 时要求用户确认或拒绝发送凭据 |

---

## 一、致命问题

**未发现致命问题。**

加密原语（Argon2id 参数与 BouncyCastle 调用、AES-256-GCM 随机 96-bit nonce 且不可外部传入、头部 AAD 绑定 salt/Argon2 参数/格式版本、DEK/KEK 分离、主密码不落盘）均设计正确，无已知致命密码学缺陷或必然导致不可逆全库损坏的逻辑漏洞。

---

## 二、高危问题

### P1 · 🟠 高危 · 安卓 WebDAV 客户端在未配置指纹时默认禁用主机名校验

**位置**：`android/src/main/kotlin/vault/android/AndroidWebDavClient.kt:110-133`

**现状代码**：
```kotlin
            } else if (allowIpMismatch) {
                val defTmf = javax.net.ssl.TrustManagerFactory.getInstance(
                    javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()
                ).apply { init(null as java.security.KeyStore?) }
                val defTm = defTmf.trustManagers
                    .filterIsInstance<X509TrustManager>()
                    .firstOrNull()
                    ?: throw java.security.cert.CertificateException("找不到系统 TrustManager")

                val ctx = SSLContext.getInstance("TLS")
                ctx.init(null, arrayOf<TrustManager>(defTm), java.security.SecureRandom())
                sslSocketFactory(ctx.socketFactory, defTm)
                hostnameVerifier(HostnameVerifier { _, _ -> true })
            }
```

**问题**：`allowIpMismatch` 默认值为 `true`（第 58 行），且当用户未填写 `trustedCertSha256`（使用域名访问公网或反向代理 WebDAV）时，客户端直接将 `hostnameVerifier` 设为恒返回 `true`，完全跳过证书 SAN/CN 与请求主机名的比对。

**后果**：攻击者（例如同一公共 Wi-Fi 下的中间人、或劫持了 DNS/路由的攻击者）只需持有任意一张受系统 CA 信任的合法域名证书（如攻击者自己的 `evil.com` Let's Encrypt 证书）进行 TLS 拦截，即可通过 `defTm` 证书链校验，随后获取请求头中的 `Authorization: Basic ...`（**直接拿到用户的 NAS/WebDAV 明文账号与密码**）以及加密库文件。

**修复建议**：
```kotlin
            } else if (allowIpMismatch) {
                val host = runCatching { java.net.URI(base).host }.getOrNull().orEmpty()
                val isIpLiteral = host.matches(Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$")) || host.contains(":")
                if (isIpLiteral) {
                    val defTmf = javax.net.ssl.TrustManagerFactory.getInstance(
                        javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()
                    ).apply { init(null as java.security.KeyStore?) }
                    val defTm = defTmf.trustManagers
                        .filterIsInstance<X509TrustManager>()
                        .firstOrNull()
                        ?: throw java.security.cert.CertificateException("找不到系统 TrustManager")
                    val ctx = SSLContext.getInstance("TLS")
                    ctx.init(null, arrayOf<TrustManager>(defTm), java.security.SecureRandom())
                    sslSocketFactory(ctx.socketFactory, defTm)
                    hostnameVerifier { _, _ -> true }
                }
            }
```

**为什么这条是高危**：可被公共网络下的主动中间人直接窃取 WebDAV 账号密码，且用户完全无感知。

---

### P2 · 🟠 高危 · 桌面 WebDAV 客户端通过 JVM 全局属性关闭主机名校验

**位置**：`core/src/main/kotlin/vault/sync/HttpWebDavClient.kt:110-117`

**现状代码**：
```kotlin
        // 无论有没有指纹都关掉主机名校验：
        // - 有指纹时，指纹才是真正的信任锚，主机名是多余的
        // - 没指纹时，证书链校验仍在，只是不比对 CN/IP
        //
        // 这个属性必须在 HttpClient 创建前设置，且是 JVM 全局的。
        System.setProperty("jdk.internal.httpclient.disableHostnameVerification", "true")

        return builder.build()
```

**问题**：与 P1 相同，在未提供 `trustedCertSha256` 时同样关闭了主机名校验；且使用的是 JVM 全局系统属性 `jdk.internal.httpclient.disableHostnameVerification`，会影响同一 JVM 进程内所有后续 `HttpClient` 实例。

**后果**：使用域名访问 Nextcloud / 坚果云 / 公网 WebDAV 且未填指纹时，任何持有任意合法 CA 证书的中间人均可冒充服务器截获 `Basic` 认证凭据与密文库。

**修复建议**：
当未传 `trustedCertSha256` 且访问主机不是内网 IP 时，不应设置该全局属性；或者在桌面端对需要指纹固定/IP 直连的场景改用 OkHttp（仅针对单个 client 实例配置 `HostnameVerifier`），避免污染全局 JVM TLS 行为。

**为什么这条是高危**：同等条件下的 TLS 中间人凭据窃取风险，且影响范围为整个 JVM 进程。

---

### P3 · 🟠 高危 · 双端 `save()` 吞掉磁盘写入异常，造成假保存与同步误判

**位置**：`android/src/main/kotlin/vault/android/VaultScreen.kt:340-344`、`desktop/src/main/kotlin/vault/desktop/VaultApp.kt:382-386`

**现状代码**：
```kotlin
    fun save(p: VaultPayload) {
        val k = keyring ?: return
        runCatching { store.save(k, p) }
        payload = p
    }
```

**问题**：`store.save(k, p)` 被包裹在 `runCatching { ... }` 中且未检查异常，无论磁盘写入成功与否，都会继续执行 `payload = p`，且调用方（新建/编辑/删除/恢复/同步）会继续提示 `"已保存"`。

**后果**：
1. 当设备存储空间已满、`vault.db` 被杀毒软件/备份工具占用或权限异常时，用户看到 `"已保存"`，锁定或重启应用后所有新增/修改的密码全部丢失。
2. 同步流程中 `VaultSync.kt:201` 专门捕获 `writeLocal(merged)` 异常以返回 `SyncResult.LocalWriteFailed`；由于 `save()` 吞掉了异常，该保护机制永远不会触发。

**修复建议**：
```kotlin
    fun save(p: VaultPayload) {
        val k = keyring ?: return
        store.save(k, p) // 写入失败直接抛出，由调用方处理或交给 VaultSync.LocalWriteFailed
        payload = p
    }
```
在 UI 的新建/编辑/删除等调用 `save(...)` 处用 `runCatching` 捕获并弹出明确的错误提示，不关闭编辑页、不更新内存 `payload`。

**为什么这条是高危**：静默丢失用户刚录入的密码数据，并使核心模块的 `LocalWriteFailed` 保护失效。

---

### P4 · 🟠 高危 · 同步后台线程直接更新 Compose 状态与写入本地库

**位置**：`android/src/main/kotlin/vault/android/SyncPanel.kt:297-385`、`desktop/src/main/kotlin/vault/desktop/SyncDialog.kt:203-220`

**现状代码**（`SyncPanel.kt:325-328, 381-385`）：
```kotlin
                        Thread {
                            val r = runCatching {
                                ...
                                val outcome = syncer.sync(payload, keyring) { merged ->
                                    // 合并结果落盘由调用方负责
                                    onSynced(merged)
                                }
                                ...
                            }
                            syncing = false
                            resultOk = r.startsWith("同步完成")
                            resultMsg = r
                            onToast(r)
                        }.start()
```

**问题**：
1. `onSynced(merged)` / `onMerged(merged)` 内部调用 `save(merged)`，在后台 `Thread` 中直接修改 Compose `mutableStateOf`（`payload`、`syncing`、`resultMsg`、`toast` 等）。
2. `payload` 是在点击按钮时捕获的快照；同时在安卓端，如果同步耗时较长触发了 `LaunchedEffect(keyring)` 闲置自动锁定（`VaultScreen.kt:207-216`），`lockNow()` 会调用 `keyring.close()` 擦除 DEK，导致后台同步线程在 `file.write(keyring, merged)` 时崩溃。

**后果**：后台线程写 Compose Snapshot 状态在并发下可能触发状态撕裂或崩溃；若自动锁定在同步中途触发，会中断同步甚至在远端已上传但本地尚未保存时被锁出。

**修复建议**：
1. 同步开始前调用 `touch()` 并在 `syncing`/`running` 为 `true` 时暂停闲置自动锁定计数；
2. `onSynced`/`onMerged` 及 `syncing`/`resultMsg`/`toast` 全部通过 `activity.runOnUiThread { ... }`（安卓）或 `SwingUtilities.invokeLater { ... }`（桌面）切回主线程更新。

**为什么这条是高危**：涉及跨线程修改 UI 状态与密钥生命周期竞争，可能导致同步异常或数据状态不一致。

---

## 三、中危问题

### P5 · 🟡 中危 · 「清除所有数据」未清理安卓明文导出缓存目录

**位置**：`core/src/main/kotlin/vault/store/DataWiper.kt:86-92`、`android/src/main/kotlin/vault/android/VaultScreen.kt:946-955`

**现状代码**：
```kotlin
    fun androidTargets(filesDir: File, prefsDir: File): List<File> = listOf(
        File(filesDir, "vault.db"),
        *filesDir.listFiles { f -> f.name.startsWith("vault.db.bak") }.orEmpty(),
        File(prefsDir, "vault_sync.xml"),
        File(prefsDir, "vault_settings.xml"),
        File(prefsDir, "vault_biometric.xml"),
    )
```

**问题**：安卓明文导出（CSV/JSON）会把明文文件写入 `File(activity.cacheDir, "export")`（`VaultScreen.kt:947`），但 `DataWiper.androidTargets` 没有包含该目录，导致执行高危操作「清除所有数据」后，明文导出文件依然残留在设备 `cache/export/` 中。

**后果**：用户以为已彻底抹除本机所有敏感数据，实际明文 CSV/JSON 仍留在应用缓存目录里。

**修复建议**：为 `DataWiper.androidTargets` 增加 `cacheDir: File? = null` 参数，将 `File(cacheDir, "export")` 纳入清理清单。

**为什么这条是中危**：高危数据擦除功能存在明文敏感文件残留盲区。

---

### P6 · 🟡 中危 · 桌面端读取同步配置后未擦除 DEK 副本

**位置**：`desktop/src/main/kotlin/vault/desktop/VaultApp.kt:146-153`

**现状代码**：
```kotlin
    androidx.compose.runtime.LaunchedEffect(showSync) {
        if (!showSync) {
            // 同步面板关掉时重新读一次（用户在面板里刚同步完）
            syncSkewSeconds = runCatching {
                syncSettings.load(keyring?.requireDek() ?: ByteArray(0)).clockSkewSeconds
            }.getOrDefault(0L)
        }
    }
```

**问题**：`keyring?.requireDek()` 每次都会返回一份新的 32 字节 DEK 副本，此处未用 `try/finally` 调用 `dek.fill(0)` 擦除，且事实上读取 `clockSkewSeconds` 本身根本不需要解密 `pass_enc`（它是明文存在 `sync.properties` 里的）。

**后果**：DEK 副本残留在 JVM 堆内存中直到 GC 回收。

**修复建议**：为 `DesktopSyncSettings` 增加无需 DEK 的 `clockSkewSeconds(): Long` 方法（与安卓 `SyncSettings.clockSkewSeconds()` 一致），或使用 `try { ... } finally { dek.fill(0) }` 擦除。

**为什么这条是中危**：违反项目自身「DEK 副本用完必须显式擦除」的安全约定。

---

### P7 · 🟡 中危 · 合并内容比较漏掉 `pinned`（置顶）字段

**位置**：`core/src/main/kotlin/vault/merge/VaultMerger.kt:78-97`

**现状代码**：
```kotlin
    fun passwordContentEquals(a: PasswordEntry, b: PasswordEntry): Boolean =
        a.deleted == b.deleted &&
            a.title == b.title &&
            a.username == b.username &&
            a.password == b.password &&
            a.url == b.url &&
            a.notes == b.notes &&
            a.tags == b.tags
```

**问题**：`PasswordEntry` 和 `OtpEntry` 都有 `pinned: Boolean` 字段，且修改置顶状态会递增 `version`。但 `passwordContentEquals` 与 `otpContentEquals` 均未比较 `pinned`。

**后果**：若两台设备在相同 `version` 下仅 `pinned` 状态不同（或解决冲突时），`Merger` 会判定内容相同，直接保留 `local` 而忽略 `remote` 的置顶状态，且 `VaultSync.isSameContent` 也会误判为无变更。

**修复建议**：在 `passwordContentEquals` 和 `otpContentEquals` 中补充 `&& a.pinned == b.pinned`。

**为什么这条是中危**：影响双端置顶状态同步的正确性与冲突检测完备性。

---

### P8 · 🟡 中危 · 首次同步远端建库未加哨兵锁

**位置**：`core/src/main/kotlin/vault/sync/VaultSync.kt:158-164`

**现状代码**：
```kotlin
        val remoteStat = client.stat(path)
        if (remoteStat == null) {
            val bytes = file.write(keyring, local)
            client.put(tmpPath, bytes)
            client.move(tmpPath, path, lockToken = null, overwrite = false)
            return SyncResult.Pushed(client.stat(path)?.etag)
        }
```

**问题**：当远端尚无 `vault.db` 时，直接跳过 `lockSentinel()` 上传并 `MOVE(overwrite = false)`。若两台设备同时首次同步，两台都会看到 `remoteStat == null`，随后同时写同一个 `tmpPath` 并 `MOVE`，其中一台会失败抛异常（甚至可能覆盖 `tmpPath`）。

**后果**：双端并发首次同步时其中一端报错失败，无法自动合并两端的初始记录。

**修复建议**：在 `remoteStat == null` 时也先获取 `lockSentinel()`，持锁后再 `stat(path)` 确认一次，若仍为 `null` 再推送。

**为什么这条是中危**：破坏了并发同步互斥假设，在首次多端同步并发场景下会失败。

---

### P9 · 🟡 中危 · 安卓同步面板成功判定恒为假，成功也显示红色错误色

**位置**：`android/src/main/kotlin/vault/android/SyncPanel.kt:382`

**现状代码**：
```kotlin
                            syncing = false
                            resultOk = r.startsWith("同步完成")
                            resultMsg = r
                            onToast(r)
```

**问题**：同步成功分支（第 348-355 行）返回的文案是 `DS_UP_TO_DATE`（`"远端已是最新，无需改动"`）、`DS_PUSHED`（`"已上传到远端"`）、`DS_PULLED`（`"已从远端拉取"`）、`DS_MERGED`（`"已双向合并"`）等，**没有任何一条以 `"同步完成"` 开头**，且英文模式下更不可能匹配。

**后果**：安卓端同步成功后，界面上结果文字永远显示为 `c.danger`（红色），误导用户以为同步失败。

**修复建议**：不要用字符串前缀判断，在 `runCatching` 中返回 `Pair<Boolean, String>`（例如 `SkippedLocked` 与 `LocalWriteFailed` 为 `false`，其余成功结果与 `NoChange` 为 `true`）。

**为什么这条是中危**：直接误导用户的核心功能状态反馈，且在双语下必现。

---

### P10 · 🟡 中危 · 桌面端 Windows Hello 解锁在 UI 线程同步阻塞

**位置**：`desktop/src/main/kotlin/vault/desktop/VaultApp.kt:311-330`

**现状代码**：
```kotlin
    fun helloUnlock() {
        busy = true
        try {
            val wrapped = helloPort.readStored() ?: error("没有 Windows Hello 凭据")
            val header = store.readHeader() ?: error("库文件不存在")
            val dek = helloPort.unwrapDek(wrapped)
```

**问题**：`helloPort.unwrapDek(wrapped)` 会启动 `powershell.exe` 并阻塞等待（最长 90 秒）用户完成 Windows Hello 验证。`stepUp()` 已经知道要放到后台 `Thread`，但 `helloUnlock()` 直接跑在 Compose UI 线程上。

**后果**：弹出 Windows Hello 对话框期间，整个桌面端主窗口完全冻结、无法重绘或响应移动/关闭。

**修复建议**：将 `helloUnlock()` 的解码逻辑放入后台 `Thread`，通过 `SwingUtilities.invokeLater` 更新 `keyring`、`payload`、`errorMsg` 与 `busy`。

**为什么这条是中危**：主线程长时间阻塞（最高 90 秒）导致桌面界面无响应。

---

### P11 · 🟡 中危 · 安卓端主密码解锁/建库在主线程同步执行 Argon2id

**位置**：`android/src/main/kotlin/vault/android/VaultScreen.kt:498-529`

**现状代码**：
```kotlin
                                busy = true
                                try {
                                    val existed = store.exists()
                                    val (k, p) = if (existed) {
                                        store.unlock(passwordInput.toCharArray())
                                    } else {
                                        store.create(
                                            passwordInput.toCharArray(),
                                            Argon2Params(memoryKib = 65536, iterations = 3, parallelism = 4),
                                        )
                                    }
```

**问题**：在安卓主线程（UI 线程）同步执行 64 MiB / 3 轮的 Argon2id 密钥派生与文件读写。不仅 `busy = true` 的状态切换在同一次同步调用结束时已被重置（用户看不到 `"处理中…"`），在性能较弱的安卓设备上还可能造成明显掉帧甚至 ANR。

**后果**：低端安卓机解锁/建库卡死界面，且主密码 `toCharArray()` 在 `unlock`/`create` 后未清零。

**修复建议**：在后台 `Thread` 或协程 `Dispatchers.Default` 中执行 `store.unlock`/`create`，在 `finally` 中擦除临时 `CharArray`，再切回主线程更新状态。

**为什么这条是中危**：移动端主线程执行高内存/高耗时 KDF，直接影响可用性与稳定性。

---

### P12 · 🟡 中危 · 安卓端开启/重包生物识别前提前删除旧密钥

**位置**：`android/src/main/kotlin/vault/android/AndroidBiometricPort.kt:76-97`

**现状代码**：
```kotlin
    override fun wrapDek(dek: ByteArray): ByteArray {
        removeKey()
        val key = generateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)

        val authorized = authorizeCipher(cipher)
```

**问题**：`removeKey()` 在 `authorizeCipher(cipher)`（系统指纹弹窗）之前执行，一旦用户调起指纹框后点「取消」或验证失败，原有的 Keystore 密钥和 `SharedPreferences` 中的 `wrapped_dek` 已经被不可逆地删掉了。

**后果**：取消操作会意外导致原本可用的生物识别凭据丢失。

**修复建议**：先生成临时别名的密钥完成 `authorizeCipher(cipher)` 与加密，确认成功后再覆盖 `PREF_WRAPPED` 并清理旧密钥；或在确认成功后再写入偏好并替换。

**为什么这条是中危**：取消操作产生破坏性副作用。

---

### P13 · 🟡 中危 · `BiometricPolicy`（5 次失败冷却）未接入双端实际解锁流程

**位置**：`core/src/main/kotlin/vault/biometric/BiometricPolicy.kt`、`android/src/main/kotlin/vault/android/VaultScreen.kt:291-327`、`desktop/src/main/kotlin/vault/desktop/VaultApp.kt:311-330`

**问题**：`core` 中精心编写并带完整单测的 `BiometricPolicy` 和 `BiometricUnlock`（含连续失败 5 次触发 30 秒冷却回落主密码的策略）在 `android` 和 `desktop` 中完全未被调用，双端均直接调用底层 `BiometricPort.unwrapDek()`。

**后果**：生物识别失败后的应用层冷却策略成为死代码（虽然系统自身通常有生物识别失败次数限制，但策略层与核心单测脱节）。

**修复建议**：在 `VaultScreen` 与 `VaultApp` 中通过 `remember { BiometricUnlock(BiometricPolicy(port), port) }` 统一接管生物识别解锁与启用/关闭流程。

**为什么这条是中危**：安全策略层实现与实际 UI 路径脱节。

---

## 四、低危问题

### P14 · 🔵 低危 · 编辑已有密码记录绕过 `PasswordEditor` 校验

**位置**：`android/src/main/kotlin/vault/android/VaultScreen.kt:375-389`、`desktop/src/main/kotlin/vault/desktop/VaultApp.kt:418-431`

**现状代码**：
```kotlin
                                EditResult.Success(
                                    payload.upsertPassword(
                                        cur.copy(
                                            title = t.trim(), username = u, password = pw,
                                            url = url.ifBlank { null }, notes = notes.ifBlank { null },
                                        ).modified()
                                    ),
                                    cur,
                                )
```

**问题**：新建密码走了 `PasswordEditor.create()`，但编辑已有密码直接手写了 `cur.copy(...).modified()`，绕过了 `PasswordEditor` 对 `username`、`password` 最大长度（`MAX_FIELD_LEN = 2000`）的校验。

**修复建议**：在 `PasswordEditor` 中新增统一的 `update(...)` 方法供双端编辑页调用。

**为什么这条是低危**：仅影响超长字段编辑的规则一致性，不影响加密或同步核心安全。

---

### P15 · 🔵 低危 · `Strings.kt` 中 8 个键包含双反斜杠 `\\n` 导致字面输出 `\n`

**位置**：`core/src/main/kotlin/vault/i18n/Strings.kt:548, 551-553, 556, 1035, 1038, 1079, 1094, 1106, 1109-1114`

**现状代码**：
```kotlin
        StringKey.VS_EMPTY_PW -> "还没有密码记录\\n点右下角「+ 新建」"
        StringKey.OT_EMPTY -> "还没有 OTP 条目\\n点右下角「+ 新建」，或粘贴 otpauth:// 链接"
        StringKey.RB_PURGE_WARN -> "「%s」将被永久删除，无法恢复。\\n\\n注意：..."
        StringKey.AW_FP_MISMATCH -> "证书指纹不匹配。\\n  期望: %s\\n  实际: %s\\n"
```

**问题**：以上 8 个键（`VS_EMPTY_PW`、`OT_EMPTY`、`RB_PURGE_WARN`、`QI_SUPPORT_1`、`AW_FP_MISMATCH`、`ACP_IMMEDIATE`、`ACP_BACKUP`、`MAIN_ALREADY_RUNNING`）在中文或英文中误写了 `\\n`，导致界面上直接渲染出 `\n` 字符而不是换行。

**修复建议**：全部替换为单反斜杠 `\n`。

**为什么这条是低危**：仅影响文本换行展示，不引发崩溃或安全风险。

---

### P16 · 🔵 低危 · Windows Hello 提示脚本硬编码英文，忽略传入的本地化参数

**位置**：`desktop/resources/hello_verify.ps1:60`、`desktop/appresources/common/hello_verify.ps1:60`

**现状代码**：
```powershell
    $result = Await-WinRt ($ucv::RequestVerificationAsync("Verify identity to unlock the vault")) ([Windows.Security.Credentials.UI.UserConsentVerificationResult]) 120000
```

**问题**：`WindowsHelloPort.kt:126` 传入了本地化的 `WH_VERIFY_REASON`，但脚本第 60 行未使用 `$args[0]`，而是写死了英文文案。

**修复建议**：若需保持脚本纯 ASCII 避免 PowerShell 5.1 编码问题，可通过环境变量或 Base64 UTF-8 传参解码后传入 `RequestVerificationAsync`。

**为什么这条是低危**：仅影响中文用户 Windows Hello 系统弹窗的提示语言。

---

### P17 · 🔵 低危 · 未限制或警示 `http://` 明文 WebDAV 地址

**位置**：`core/src/main/kotlin/vault/sync/HttpWebDavClient.kt:46-57`、`android/src/main/kotlin/vault/android/AndroidWebDavClient.kt:47-66`

**问题**：当用户输入 `http://...` 而非 `https://...` 时，客户端会直接通过明文 HTTP 发送 `Authorization: Basic ...` 请求头，WebDAV 账号密码以 Base64 明文在网络上传输。

**修复建议**：在保存或同步前检测协议头，非 `https` 时弹出明确的风险确认或拒绝同步。

**为什么这条是低危**：虽然库本身仍是密文，但 WebDAV 凭据会明文暴露在局域网或公网中。

---

## 五、隐私泄露专项

### 1. 数据出境路径
- **联网入口**：全项目仅 `HttpWebDavClient`（桌面）和 `AndroidWebDavClient`（安卓）发起网络请求，均为用户手动配置的 WebDAV 地址，**无任何遥测、统计、崩溃上报或自动更新检查**。
- **第三方依赖**：`build.gradle.kts` 中的依赖（`bcprov-jdk18on`、`kotlinx-serialization-json`、`zxing:core/javase`、`okhttp`、`androidx.camera`、`androidx.biometric`、`jna`）均无内置后台遥测行为。
- **请求头**：`User-Agent` 为固定值 `vault-sync/1.0`（桌面）和 `vault-android/1.0`（安卓），不含设备型号、系统版本或机器名。

### 2. 日志与异常
- **生产日志**：未发现打印主密码、DEK、KEK、密码明文或 TOTP secret 的 `println` / `Log.*`。
- **路径日志**：桌面端 `Main.kt:118, 179` 打印了临时目录与数据目录绝对路径（含当前系统用户名），仅输出到标准输出控制台；安卓端 `VaultScreen.kt:1104` 在删除失败时打印 `Log.w("wipe", "删除失败: $it")`（文件路径）。

### 3. 剪贴板
- **定时清除**：`ClipboardGuard` 默认 30 秒自动清除，且清除前会比对 `port.read() == expected`，避免误清用户新复制的内容。
- **敏感标记**：
  - 安卓端 `AndroidClipboardPort` 正确设置了 `ClipDescription.EXTRA_IS_SENSITIVE = true`。
  - 桌面端 `Win32Clipboard` 正确注册并写入了 `ExcludeClipboardContentFromMonitorProcessing` 与 `CanIncludeInClipboardHistory = 0`，并在 `Main.kt:207` 注册了退出时的 `ShutdownHook` 清空剪贴板。

### 4. 界面暴露面
- 安卓 `MainActivity.kt:33-36` 全局设置了 `WindowManager.LayoutParams.FLAG_SECURE`，覆盖所有界面与后台缩略图。
- 列表页使用 `RowProjector` 单向投影成不含密码明文的 `PasswordRow`，列表界面拿不到密码明文。
- 明文查看（点击眼睛图标）在切换页面或锁定时状态会被销毁；但编辑页停留时若不锁定不会自动超时收回明文显示（可接受，有闲置自动锁定兜底）。

### 5. 存储残留
- 锁定时 `lockNow()` 会调用 `keyring?.close()` 擦除 DEK 并重置 `payload = VaultPayload()` 及全部 UI 状态。
- **遗漏点**：见 **P5**，安卓端明文导出写入 `cacheDir/export/` 的临时文件未被 `DataWiper.androidTargets` 清理。
- `AndroidManifest.xml` 已设置 `android:allowBackup="false"`、`android:fullBackupContent="false"` 及 `data_extraction_rules.xml` 全域排除，可防止系统云备份和迁移带走 `vault.db` 和 `shared_prefs`。
- `SyncSettings`（安卓）和 `DesktopSyncSettings`（桌面）均使用 DEK 对 WebDAV 密码进行 AES-GCM 加密后才写入 `vault_sync.xml` / `sync.properties`。

### 6. 元数据泄露
- 远端 WebDAV 上可见文件名为 `vault.db`、`.sync.lock` 和 `history/vault-<UTC时间戳>.db`（最多 5 份），会暴露「这是密码库」「何时修改」「大概条目规模」。对于自建 NAS / 私有 WebDAV 场景属**可接受范围**；若面对高威胁对手（如公网托管 WebDAV），可通过在设置中允许自定义远端文件名（而非固定 `vault.db`）低成本降低特征暴露。

### 7. 本机信息与作者个人信息
- **本机信息**：已全量扫描 `core/`、`desktop/`、`android/`、`e2e/` 与构建文档，**未发现**开发者的真实内网 IP、NAS 域名、`C:/Users/<用户名>` 绝对路径硬编码或真实账号密码（`e2e/` 已全部改为读取 `VAULT_TEST_SERVER` / `VAULT_TEST_PASS` 环境变量）。
- **作者信息**：`LICENSE`、`Legal.kt`、`Signature.kt`、`README.md`、`desktop/build.gradle.kts` 中包含作者署名「黄小满」及验收人「水星 (Mercury)」、B 站主页链接与内部构建号 `BUILD = 44`。

---

## 六、错误消息泄露专项

1. **解锁失败区分**：`VaultScreen.kt:516-526` 与 `VaultApp.kt:542-553` 在库存在时，无论是密码错误（`AEADBadTagException`）还是文件损坏，统一走 `throttle.recordFailure()` 返回 `"主密码不正确"` 或冷却提示，**不会**向本地攻击者区分「密码错」与「密文篡改」，设计合理。但限速提示 `UnlockThrottle.message()` 会提示 `"还可以试 X 次"`，在本地物理接触场景下可接受。
2. **证书指纹不匹配提示**：`HttpWebDavClient.kt:89-92` 与 `AndroidWebDavClient.kt:98-99` 在指纹不匹配时，会将**期望指纹**与**服务端实际指纹**同时输出给用户，便于排查自签证书轮换；但若错误截图发给他人会暴露 NAS 证书指纹（低风险）。
3. **原始异常 `e.message` 直出界面**：
   - 多处 UI 直接将 `e.message?.take(120/150/180)` 拼入界面提示（如 `DesktopSync.kt:261, 285, 294`、`SyncPanel.kt:371, 375, 378`、`RemoteVaultImporter.kt:77, 79, 103, 114`、`VaultScreen.kt:313, 525, 564, 819, 966`、`VaultApp.kt:326, 552, 587, 1022, 1072`）。
   - `RemoteVaultImporter.kt:114` 会将 `backupPath`（设备私有路径）拼入错误提示；`HttpWebDavClient.kt:159` 与 `AndroidWebDavClient.kt:199` 会将服务器响应体前 200 字符放入 `WebDavException.message`。建议仅记录 HTTP 状态码与方法名到界面异常，服务器响应体仅写调试日志。

---

## 七、端到端流程断点

### F1 · 主线程解锁与建库（安卓）
**流程**：安卓首启同意协议 → 输入主密码 → 点击创建/解锁  
**断在哪**：`android/src/main/kotlin/vault/android/VaultScreen.kt:498-529`  
**用户看到什么**：点击按钮后界面卡顿（无法渲染 `"处理中…"` 状态），低端机可能触发系统无响应弹窗。  
**实际数据状态**：原子写入 `writeAtomic` 保证了建库失败不会留下半个 `vault.db`；但主密码 `CharArray` 未擦除。  
**建议**：将 `store.unlock` / `store.create` 移至后台线程，并在 `finally` 中擦除 `CharArray`。

### F2 · 修改主密码后生物识别与多端同步
**流程**：设备 A 修改主密码 → 同步到远端 → 设备 B 同步  
**断在哪**：设计闭环基本完整，但若设备 A 与设备 B **同时各自修改了不同的新主密码**，A 先同步上去，B 后同步时会因 `SaltMismatchException` 无法合并，且由于双方都换了 KEK/salt，B 无法直接通过 `alignWithRemote` 对齐，只能从远端重新接管或手动迁移。  
**用户看到什么**：单端改密码时，另一端明确看到 `"远端的主密码已经被改过"` 及操作引导。  
**实际数据状态**：本地修改前有 `vault.db.bak-<时间戳>` 备份，原子写入不会损毁本地库。

### F3 · 并发编辑同一条记录与置顶同步
**流程**：设备 A 置顶某条记录（或修改置顶） → 设备 B 同步  
**断在哪**：`core/src/main/kotlin/vault/merge/VaultMerger.kt:78-97`  
**用户看到什么**：表面同步成功，但若双方版本号相同且仅 `pinned` 不同，置顶状态丢失。  
**实际数据状态**：`Merger` 仅比较正文未比较 `pinned`，`local` 静默覆盖 `remote` 的置顶状态。  
**建议**：在 `passwordContentEquals` 与 `otpContentEquals` 中加入 `pinned` 比较（见 **P7**）。

### F4 · 首次双端并发同步建库
**流程**：两台设备均已录入初始数据，远端为空 → 同时点击同步  
**断在哪**：`core/src/main/kotlin/vault/sync/VaultSync.kt:158-164`  
**用户看到什么**：后完成 `MOVE` 的设备收到 HTTP 412/409 错误提示同步失败。  
**实际数据状态**：先完成 `MOVE` 的设备数据在远端，后失败的设备数据留在本地；用户再次点击同步即可正常合并。  
**建议**：对首次建库分支也加哨兵锁（见 **P8**）。

### F5 · 同步完成后的本地落盘与状态反馈（安卓）
**流程**：安卓 `SyncPanel` 点击「保存并同步」 → 远端合并成功 → 回调 `onSynced`  
**断在哪**：`android/src/main/kotlin/vault/android/SyncPanel.kt:325-385` 与 `VaultScreen.kt:340-344`  
**用户看到什么**：即使同步完全成功，界面文字依然是**红色**（因为 `r.startsWith("同步完成")` 永远为 `false`）；若本地磁盘满导致写盘失败，依然提示成功，重启后合并结果丢失。  
**实际数据状态**：后台线程直接改写 Compose 状态；若写盘失败，内存与磁盘不一致。  
**建议**：修复 **P3**、**P4**、**P9**。

### F6 · 「清除所有数据」链路（安卓）
**流程**：设置 → 数据 → 清除所有数据 → 验证生物识别与主密码 → 擦除  
**断在哪**：`core/src/main/kotlin/vault/store/DataWiper.kt:86-92`  
**用户看到什么**：应用退出，重启后正常进入首次使用协议与建库页。  
**实际数据状态**：`vault.db`、`vault.db.bak-*` 与三个 `shared_prefs` XML 被删除；但之前若做过明文导出，`cache/export/` 下的 CSV/JSON 明文文件仍然存在。  
**建议**：将 `cacheDir/export` 加入 `DataWiper.androidTargets`（见 **P5**）。

---

## 八、i18n 专项

| # | 类型 | 位置 | 现状 | 问题 | 建议 |
|---|---|---|---|---|---|
| I1 | 漏翻 | `VaultApp.kt:977-978` | `"清理后如果某台很久没同步的设备重新上线..."` | 桌面端清理确认弹窗硬编码中文 | 复用 `StringKey.VS_PRUNE_WARN_A` + `VS_PRUNE_WARN_B` |
| I2 | 漏翻 | `VaultApp.kt:1114, 1119-1120` / `VaultScreen.kt:879` | `"「${target.title}」将被删除。"` 等 | 双端删除确认弹窗硬编码中文 | 改用 `StringKey.DELETE_BODY` 或新增占位符 key |
| I3 | 漏翻 | `VaultScreen.kt:1387` | `"还没有密码记录\n点右下角「+ 新建」"` | 安卓密码空态硬编码中文 | 改用 `s.of(StringKey.VS_EMPTY_PW)`（先修复其 `\\n`） |
| I4 | 漏翻 | `OtpTab.kt:139` | `"还没有 OTP 条目\n点右下角「+ 新建」..."` | 安卓 OTP 空态硬编码中文 | 改用 `s.of(StringKey.OT_EMPTY)`（先修复其 `\\n`） |
| I5 | 漏翻 | `SyncDialog.kt:59, 70, 109` | `"填你自己 NAS 的 WebDAV 地址..."` / `"上次同步：$ago"` / `"隐藏"` | 桌面同步弹窗多处硬编码中文 | 改用 `SP_ADDR_HINT`、`SP_LAST_SYNC`、`PW_HIDE`/`PW_SHOW` |
| I6 | 漏翻 | `SyncPanel.kt:371, 373-375, 378, 382, 458` | `"连不上：..."` / `"账号密码不对"` / `"隐藏"` / `startsWith("同步完成")` | 安卓同步面板错误分支与按钮硬编码中文 | 改用 `DS_ERR_*`、`PW_HIDE`/`PW_SHOW` 及类型判断 |
| I7 | 漏翻 | `AndroidRecycleBinPage.kt:85, 93, 164-165` / `RecycleBinPane.kt:97, 106, 180` | `" · 密码"` / `" · 验证码"` / `"「$title」将被永久删除..."` | 回收站列表副标题与彻底删除弹窗硬编码中文 | 改用 `RB_PW_SUFFIX`、`RB_OTP_SUFFIX`、`RB_PURGE_WARN` |
| I8 | 漏翻 | `QrImportDialog.kt:82` | `"支持 otpauth:// 链接..."` | 桌面扫码导入弹窗硬编码中文 | 改用 `s.of(StringKey.QI_SUPPORT_1)`（先修复其 `\\n`） |
| I9 | 漏翻 | `Main.kt:192` | `"PassNote 已经在运行了。..."` | 单实例弹窗硬编码中文 | 改用 `AppStrings.of(StringKey.MAIN_ALREADY_RUNNING)` |
| I10 | 漏翻 | `AndroidBiometricPort.kt` / `WindowsHelloPort.kt` / `HttpWebDavClient.kt` / `AndroidWebDavClient.kt` | `"验证未完成"` / `"Windows Hello 不可用：$avail"` / `"服务端未提供证书"` 等 | 异常消息直接抛中文，英文模式下会穿透到 UI Toast | 异常消息统一走 `AppStrings.of(...)` |
| I11 | 漏翻 | `LicenseGate.kt:75,149,169` / `AndroidLicenseGate.kt:72,149,172` | `if (english) "Continue" else s.of(...)` | 绕过 `StringKey` 手写 `if (english)` 双语分支 | 直接调用 `s.of(StringKey.LG_READ_HINT)`、`LG_AGREE`、`LG_AGREE_BUTTON` |
| I12 | 占位符 | `Strings.kt:548,551-553,556,1035,1038,1079,1094,1106,1109-1114` | `\\n` 双反斜杠 | 8 个 key 界面上直接显示 `\n` 字符而非换行 | 全部改为 `\n` |
| I13 | 格式 | `EditScreen.kt:294` | `String.format(s.of(GENERATOR_STRENGTH), length, bits)` | `length` 为 `Float`，显示为 `10.0 位` | 传 `length.toInt()`（与桌面 `VaultApp.kt:1912` 一致） |
| I14 | 格式 | `RemoteVaultImporter.kt:114` | `String.format(..., backupPath)` | `backupPath` 为 `null` 时界面会显示 `"null"` | `backupPath ?: ""` 或仅在非 null 时拼接备份提示 |
| I15 | 格式 | `RelativeTime.kt:26-44` | `"从未"` / `"刚刚"` / `"$minutes 分钟前"` | 相对时间手写中文，英文模式下同步时间仍显示中文 | 将相对时间文案纳入 `StringKey` + `AppStrings` |
| I16 | 翻译质量 | `Strings.kt:950` (`ST_DANGER`) | `"Dangerous"` | 英文设置页作为节标题不如 `"Danger zone"` 自然 | 建议改为 `"Danger zone"` |
| I17 | 翻译质量 | `Strings.kt:756` (`MSG_NO_VERIFIER`) / `1017` (`VS_NO_BIOMETRIC_STEPUP`) | 两处类似文案 | 文案重复且略有差异 | 统一使用 `VS_NO_BIOMETRIC_STEPUP` |
| I18 | 复数 | `Strings.kt:633, 865, 866, 868, 872, 876, 895, 943, 1029, 1033, 1074, 1105` | `"%s entries"` / `"%s records"` / `"%s files..."` / `"%s min"` | 英文在数量为 1 时会显示 `"1 records"` 等语法错误 | 对数量类 key 增加单复数分支 |
| I19 | 布局 | `VaultScreen.kt:643-688` | 顶栏 `PassNote` + `Password` + `OTP` + `Lock` + `Settings` | 已加 `maxLines = 1, softWrap = false` 与缩减间距，但在大字体下右端仍有挤压风险 | 极窄屏/大字体下可考虑将 `Lock`/`Settings` 改为图标按钮 |
| I20 | 可维护性 | `StringKey.kt` | 共 531 个枚举值，其中 **156 个未被任何主代码引用** | 第一批/第二批重构后大量旧 key 成为死代码 | 清理未使用的 156 个 `StringKey` 及对应翻译分支 |
| I21 | 测试 | `StringsTest.kt` | 仅检查非空、无残留中文、少量抽查 | 未校验中英文 `%s` 占位符数量一致性与 `\\n` 误写 | 在 `StringsTest` 中增加全量 `%s` 数量对齐校验与禁止 `\\n` 断言 |

---

## 九、可优化项（性能 / 代码 / 逻辑）

### O1 · 收益大 / 成本小 · 建议现在做
**位置**：`android/.../OtpTab.kt:56-63, 241`、`desktop/.../VaultApp.kt:1568-1575, 2183`  
**现状**：每秒刷新一次 `now` 都会让每张可见 OTP 卡片调用 `OtpList.stateOf(row, now)`，重复执行 `Base32.decode(secret)` 与 HMAC 计算；`ClockSkew.message(...)` 也在每秒重算。  
**建议**：按 `step = now / row.period` 用 `remember(row.id, row.secret, step) { row.code(now) }` 缓存验证码（或在 `OtpRow` 预解码密钥）；`skewMsg` 用 `remember(clockSkewSeconds, s)` 缓存。  
**收益**：每秒 HMAC 计算从 $N$ 次降为 0 次（仅每 30/60 秒跳变时算一次），降低发热与掉帧。  
**成本**：改动约 10 行，无风险。  
**时机**：现在做。

### O2 · 收益大 / 成本小 · 建议现在做
**位置**：`android/.../VaultScreen.kt:1345, 1416`、`android/.../OtpTab.kt:172`、`desktop/.../VaultApp.kt:1349, 1495, 1715`  
**现状**：1) 密码列表每次 `query` 变化都重跑 `RowProjector.project(payload)`（含 `URI(url)` 解析）；2) `LazyColumn` 使用位置索引 `idx` 作为 `key`。  
**建议**：先 `val allRows = remember(payload) { RowProjector.project(payload) }`，再 `remember(allRows, query)` 过滤；`LazyColumn` 改用稳定 `id` 组合作为 `key`。  
**收益**：几千条记录下搜索无卡顿，增删/置顶时列表动画与节点复用不再错位。  
**成本**：改动约 10 行，无风险。  
**时机**：现在做。

### O3 · 收益大 / 成本小 · 建议现在做
**位置**：`core/src/main/kotlin/vault/i18n/StringKey.kt`、`Strings.kt`、`StringsTest.kt`  
**现状**：531 个 `StringKey` 中有 156 个死代码，且 `StringsTest` 未校验占位符对齐与 `\\n`。  
**建议**：删除未使用的 156 个 key，将硬编码中文（I1–I11）统一收敛到剩余 key，并在 `StringsTest` 中增加全量 `%s` 数量对齐和禁止 `\\n` 的单测。  
**收益**：减少约 30% 的翻译维护成本，自动化拦截运行时格式化崩溃与换行 Bug。  
**成本**：约 15 分钟清理 + 15 行测试代码，风险极低。  
**时机**：现在做。

### O4 · 收益中 / 成本小 · 建议现在做
**位置**：`android/.../VaultDiskStore.kt`、`desktop/.../DesktopVaultStore.kt`、`android/.../SyncPanel.kt`、`desktop/.../DesktopSync.kt`  
**现状**：双端本地存储与同步协调/异常翻译逻辑高度重复，且已出现提示文案分叉。  
**建议**：将 `VaultDiskStore`/`DesktopVaultStore` 下沉为 `core` 的 `LocalVaultStore(dir: File)`；将 URI 拆分、配置构造、偏差探测与异常翻译抽进 `core` 的 `SyncCoordinator`。  
**收益**：消除双端平行重复代码，根治双端同步错误提示不一致。  
**成本**：纯代码搬迁重构，无行为变更风险。  
**时机**：现在做（或 1.0 后首个重构）。

### O5 · 收益中 / 成本小 · 建议现在做
**位置**：`desktop/.../VaultApp.kt:286-293, 648`、`desktop/.../DesktopSettings.kt`  
**现状**：1) 桌面端只要窗口在前台（`activeWindow != null`）就每 2 秒重置 `lastActivity`，导致人离开电脑但窗口在前台时永不自动锁定；2) `syncConfigured` 只检查 `sync.properties` 是否存在；3) `DesktopSettings` 每次读写单个属性都全量读/写磁盘。  
**建议**：1) 改用 `Toolkit.addAWTEventListener` 监听真实的鼠标/键盘输入事件重置 `lastActivity`；2) 与安卓对齐检查 `url` 和 `user` 非空；3) 内存缓存 `Properties`。  
**收益**：修复桌面端前台挂机不自动锁定的安全体验漏洞，并减少启动磁盘 I/O。  
**成本**：改动均在 15 行以内，风险低。  
**时机**：现在做。

### O6 · 收益中 / 成本小 · 建议以后做
**位置**：`core/src/main/kotlin/vault/export/VaultExporter.kt:81-111`、`core/src/main/kotlin/vault/model/VaultPayload.kt:67-72`  
**现状**：`VaultExporter.toJson` 手工拼接 JSON 字符串且漏掉了 `OtpEntry` 的 `notes` 和 `tags`；`visibleOtpEntries()` 在 `sortOrder` 相同时缺少确定性兜底排序字段。  
**建议**：改用 `kotlinx-serialization-json` 序列化导出 DTO；OTP 排序补上 `.thenBy(String.CASE_INSENSITIVE_ORDER) { it.issuer }.thenBy { it.id }`。  
**收益**：导出字段完整无转义隐患，双端 OTP 排序完全确定。  
**成本**：改动约 25 行，需同步更新对应单测。  
**时机**：以后做（或顺手修）。

---

## 十、开源发布前补充清单

1. **Git 历史清洗（关键）**：虽然当前源码已移除开发者 NAS 路径与测试凭据，但公开仓库前务必检查历史提交（`git log -S`），如有敏感地址/凭据残留应清洗历史或以干净快照重新初始化仓库。
2. **移除内测常量**：按 `Signature.kt:98-101` 的约定，发布 1.0 正式版前移除 `Signature.BUILD = 44` 与关于页中的 `buildLine()` 显示。
3. **密码生成器默认值**：目前双端默认生成 10 位密码（`EditScreen.kt:263`、`VaultApp.kt:1886`，范围 4–16），熵约 63 bit，导致每次打开默认就触发 `< 80 bit` 黄色警告。建议将默认长度调至 14–16 位，滑块上限放宽至 32 位。
4. **桌面端单实例锁位置**：`Main.kt:187` 将 `.instance.lock` 放在 `appHome/tmp`。若同时存在安装版与便携版，两者 `appHome` 不同但共用 `%LOCALAPPDATA%\vault-desktop`。建议当 `dataDir` 可写时优先将锁文件放在 `dataDir`。
5. **`AndroidWebDavClient.list()` 异常封装**：`AndroidWebDavClient.kt:328` 的 `list(dir)` 未捕获 `IOException` 转为 `WebDavException(NETWORK_ERROR)`，建议与 `execute()` / `stat()` 保持一致。
6. **值得保留的工程亮点（建议在开源 README / 贡献指南中延续）**：
   - **实测驱动的注释文化**：`Signature.kt`、`HttpWebDavClient.kt`、`QrScanSheet.kt` 中将「为什么不用 `If-Match`」「为什么不能锁库文件本身」「为什么 `PreviewView` 必须用 `COMPATIBLE`」等真实踩坑因果写得非常透彻，对开源协作者极有价值。
   - **克制的边界设计**：`SchemaMigration` 拒绝未来版本、`RowProjector` 单向投影隔离明文、`PasswordEditor` 强制递增版本号等约束稳健清晰，建议在后续重构中继续保留。

---

## 十一、未发现问题的类别

以下类别已逐项核查代码，**未发现实质性问题**：

1. **AES-GCM Nonce 管理**：`AesGcm.kt` 内部强制通过 `SecureRandom` 生成 12 字节随机 nonce，外部无法传入或复用。
2. **AAD 绑定**：`VaultFile.kt` 将 `salt`、`Argon2Params` 与 `formatVersion` 全部绑定进 AES-GCM AAD，有效防御换头/降级攻击。
3. **Argon2id 参数与原语**：`Argon2Params.kt` 使用 BouncyCastle `ARGON2_id`（v1.3，64 MiB / 3 轮 / 并行度 4），安全强度充足且兼容 `minSdk = 31` 移动设备。
4. **并发与 `ClipboardGuard`**：`ClipboardGuard.kt` 使用 `@Volatile` + `synchronized(lock)` 保护定时器调度，清除前比对内容；`AppStrings.current` 使用 `@Volatile`。
5. **CSV 导出与注入防护**：`VaultExporter.kt` 输出 UTF-8 BOM、遵循 RFC 4180 转义，并对 `= + - @` 开头单元格前置单引号防御公式注入。
6. **TOTP / Base32 / 整数溢出 / 版本兼容**：`Totp.kt` 遵循 RFC 6238 / 4226；`TombstonePruner.kt` 已使用 `Long` 计算保留时间；`SchemaMigration.kt` 明确拒绝未来版本库。
7. **冲突副本去重与 ID 碰撞**：`Merger.kt` 通过 `findExistingConflictCopy` 和 `uniqueConflictId` 防止重复生成冲突副本或 ID 冲突。
8. **安卓备份隔离与截图防护**：`AndroidManifest.xml` 与 `data_extraction_rules.xml` 已禁用全部云备份与设备迁移，`MainActivity.kt` 已全局开启 `FLAG_SECURE`。

---

## 十二、总体评价与 Coding 能力评估

### 1. 回答白皮书五个核心问题

1. **能不能安全地开源给公众使用？**  
   **修复高危问题后可以。** 核心加密层无后门、无遥测、无开发者本机敏感信息硬编码，具备开源条件；但需先修复 **P1/P2（TLS 主机名校验）** 和 **P3/P4（写盘异常吞并、同步跨线程写状态）**。
2. **最关键的三个问题是什么？**  
   - WebDAV TLS 主机名校验被默认放开（P1、P2）；
   - `save()` 吞异常与同步后台线程跨线程写状态（P3、P4）；
   - `SyncPanel` 成功判定恒为假、8 处 `\\n` 字面量与多处 i18n 漏翻（P9、P15、I1–I11）。
3. **如果只能做三件事提升质量，建议做哪三件？**  
   - 收紧 `AndroidWebDavClient` 与 `HttpWebDavClient` 的主机名校验策略并限制明文 HTTP；
   - 移除 `save()` 的异常吞并，将同步回调统一回切主线程；
   - 修复 `SyncPanel.resultOk`、`Strings.kt` 的 `\\n`，清理 156 个死 key 并补齐 `StringsTest` 占位符断言。
4. **和 1Password / Bitwarden 相比，安全设计上最大的差距是什么？**  
   - **通信认证与服务端隔离**：1Password（Secret Key + SRP）和 Bitwarden（零知识服务端校验）不传输静态登录明文凭据；PassNote 依赖 WebDAV `Basic Auth`（每次请求带 Base64 凭据）。
   - **桌面端生物识别保护边界**：Windows 端用 DPAPI 保护 DEK，同账户恶意进程可直接调用 `CryptUnprotectData` 解密 `hello.bin` 而绕过 Windows Hello。
   - **JVM 内存驻留**：受限于 Kotlin/Compose `String` 不可变性，主密码输入与 JSON 序列化明文在 GC 前无法即时彻底擦除。
5. **如果用户是记者 / 活动人士，最可能暴露他的那一处是哪里？**  
   - **网络侧**：通过域名使用公网 WebDAV 且未配证书指纹时，攻击者可利用 P1/P2 中间人截获 WebDAV 账号密码，并通过 `history/` 与 `vault.db` 体积/时间戳分析活跃规律。
   - **终端侧**：若开启了 Windows Hello，同账户恶意软件可直接通过 DPAPI 解密 `hello.bin` 获取 DEK；解锁状态下内存转储可直接读取堆上的明文 `VaultPayload` JSON。

### 2. 项目 Coding 能力评估

整体而言，**核心工程与安全设计能力明显高于普通个人开源项目（8.5 / 10），外围界面与双端胶水层处于「快速迭代、实测驱动成型」的阶段（7.0 / 10）**：

- **突出优势**：密码学边界克制且专业（API 设计层防 nonce 复用、AAD 防换头、单向投影隔离明文）；注释质量极高，完整记录了真机踩坑的因果（WebDAV 怪癖、CameraX `SurfaceView`、JNA `tmpdir`、`jpackage` 裁剪等），对后续维护极其友好；对 CSV 注入、剪贴板历史排除、墓碑防复活等边缘场景考虑周全。
- **主要短板**：UI 与平台层大量使用裸 `Thread` 导致跨线程写 Compose 状态与主线程阻塞 KDF；`core` 里精心设计的安全策略（`BiometricPolicy`、`PasswordEditor`、`LocalWriteFailed`）在 UI 胶水层存在「未接入或被绕过」的断层；`VaultScreen.kt` / `VaultApp.kt` 单文件膨胀，且双端存在平行重复的存储与同步封装代码。

---

## 附录：本次审查范围说明

- **已完整阅读**：`core/src/main` 全部源文件、`shared-ui/src/main` 全部源文件、`android/src/main` 全部源文件与 XML 配置、`desktop/src/main` 全部源文件与 PowerShell 脚本、`StringsTest.kt`、根目录构建文件与 `README.md`；并通过脚本全量扫描了 `e2e/` 与全部源码的日志、异常、敏感路径与 i18n 键。
- **未逐行通读**：`core/src/test/` 下的其余 37 个单元测试文件、`e2e/` 的完整测试流程细节（已扫描敏感信息）、以及 `icons_final.py` / `CHANGELOG.md` / `构建说明.md`。
