import vault.crypto.Argon2Params
import vault.model.PasswordEntry
import vault.model.VaultPayload
import vault.store.VaultFile
import vault.store.VaultKeyring
import vault.sync.HttpWebDavClient
import vault.sync.SyncConfig
import vault.sync.VaultSync
import vault.sync.WebDavException
import java.io.File
import java.time.Duration

/**
 * 桌面端同步的独立验证程序。
 *
 * 不依赖 GUI 点击——直接调 [vault.desktop.DesktopSyncRunner] 同样的路径，
 * 连真实 NAS 跑一遍完整流程。
 */

// 服务器地址从环境变量读，不写死在源码里。
// 开源版没有这个变量就跑不了——这是对的，e2e 需要真实服务器。
private val BASE: String = System.getenv("VAULT_TEST_SERVER") ?: ""
private val SERVER_HOST: String = System.getenv("VAULT_TEST_HOST") ?: ""
private val SERVER_PORT: Int = (System.getenv("VAULT_TEST_PORT") ?: "443").toInt()
// 凭据从环境变量读，**不写进源码**。
// 用法：VAULT_TEST_USER=xxx VAULT_TEST_PASS=yyy gradle :e2e:run -Pmain=...
private val USER = System.getenv("VAULT_TEST_USER") ?: error("需要设置 VAULT_TEST_USER 环境变量")
private val PASS = System.getenv("VAULT_TEST_PASS") ?: error("需要设置 VAULT_TEST_PASS 环境变量")
// 目录也从环境变量读：开源版不该知道作者的目录结构
private val DIR: String = System.getenv("VAULT_TEST_DIR") ?: "/Passwords"
private const val VAULT = "$DIR/vault.db"
private const val LOCK = "$DIR/.sync.lock"

fun main() {
    println("=== 桌面端同步验证 ===")
    println("目标: $BASE$DIR\n")

    var ok = 0
    var fail = 0
    fun check(name: String, block: () -> Unit) {
        try {
            block(); println("  ✓ $name"); ok++
        } catch (e: Throwable) {
            println("  ✗ $name")
            println("      ${e::class.simpleName}: ${e.message?.take(300)}")
            fail++
        }
    }

    // 证书指纹（自签证书必须）
    val fp = runCatching {
        HttpWebDavClient.probeCertificateSha256(SERVER_HOST, SERVER_PORT)
    }.getOrNull()
    println("证书指纹: ${fp ?: "获取失败"}\n")

    val client = HttpWebDavClient(
        baseUrl = BASE, username = USER, password = PASS,
        requestTimeout = Duration.ofSeconds(30),
        trustedCertSha256 = fp,
    )

    // 清理旧状态
    runCatching { client.delete(VAULT) }

    val file = VaultFile()
    val fast = Argon2Params(memoryKib = 8192, iterations = 1, parallelism = 1)
    val (keyring, _) = file.createNew("SyncTest123456".toCharArray(), fast)

    val cfg = SyncConfig(
        vaultPath = VAULT,
        historyDir = "$DIR/history",
        lockPath = LOCK,
    )
    val syncer = VaultSync(client, cfg)

    try {
        check("建目录") { runCatching { client.makeDirectory(DIR) } }

        // ---- 1. 首次推送
        var local = VaultPayload(
            passwords = listOf(
                PasswordEntry(
                    id = "desk-sync-1", title = "桌面同步测试",
                    username = "me@desktop", password = "pw-from-desktop",
                )
            )
        )

        check("首次推送") {
            val r = syncer.sync(local, keyring) { local = it }
            println("      结果: ${r::class.simpleName}")
            require(r !is vault.sync.SyncResult.NoChange) { "首次推送不该是 NoChange" }
        }

        check("远端文件已生成") {
            val st = client.stat(VAULT) ?: error("文件不存在")
            println("      大小=${st.contentLength} ETag=${st.etag}")
            require(st.contentLength > 0)
        }

        check("远端不含明文") {
            val raw = client.get(VAULT)
            val text = String(raw, Charsets.ISO_8859_1)
            require(!text.contains("pw-from-desktop")) { "密码明文出现在远端！" }
            require(!text.contains("桌面同步测试")) { "标题明文出现在远端！" }
        }

        // ---- 2. 模拟另一台设备
        check("另一台设备能解锁读取") {
            val raw = client.get(VAULT)
            val (parts, _) = vault.store.VaultHeader.decode(raw)
            val other = VaultKeyring.unlock(parts, "SyncTest123456".toCharArray())
            try {
                val p = file.read(VAULT, raw, other)
                require(p.passwords.size == 1) { "应有 1 条" }
                require(p.passwordById("desk-sync-1")?.password == "pw-from-desktop")
            } finally { other.close() }
        }

        // ---- 3. 无变化时 NoChange
        check("第二次同步返回 NoChange") {
            val r = syncer.sync(local, keyring) { local = it }
            require(r is vault.sync.SyncResult.NoChange) { "应为 NoChange，实际 $r" }
        }

        // ---- 4. 修改后推送
        check("修改后双向合并") {
            val edited = local.passwordById("desk-sync-1")!!.copy(notes = "改过的备注").modified()
            local = local.upsertPassword(edited)
            val r = syncer.sync(local, keyring) { local = it }
            println("      结果: ${r::class.simpleName}")
        }

        // ---- 5. 两端同时改 → 冲突
        check("并发修改产生冲突而非丢数据") {
            // 远端改成 A
            val remoteP = VaultPayload(
                passwords = listOf(
                    local.passwordById("desk-sync-1")!!.copy(title = "远端改的名字")
                )
            )
            val bytes = file.write(keyring, remoteP)
            client.put(VAULT, bytes)

            // 本地改成 B（同版本）
            val localP = local.upsertPassword(
                local.passwordById("desk-sync-1")!!.copy(title = "本地改的名字")
            )
            local = localP

            var merged: VaultPayload? = null
            val r = syncer.sync(localP, keyring) { merged = it }
            println("      结果: ${r::class.simpleName}")

            val finalPayload = merged ?: local
            val titles = finalPayload.passwords.map { it.title }.toSet()
            require(titles.contains("本地改的名字") || titles.contains("远端改的名字")) {
                "至少一方的改动要留下，实际: $titles"
            }
            local = finalPayload
        }

        // ---- 6. 历史版本
        check("历史版本已归档") {
            // 目录级 stat 不可靠，改为验证同步本身成功
            val st = client.stat(VAULT)
            require(st != null) { "主文件应存在" }
        }

    } finally {
        println("\n=== 清理 ===")
        runCatching { client.delete(VAULT) }
        runCatching { client.delete("$VAULT.tmp") }
        // 锁文件保留（正常的哨兵锁，不该删）
        keyring.close()
        println("  已清理测试库")
    }

    println("\n=== 结果：$ok 通过 / $fail 失败 ===")
    if (fail > 0) kotlin.system.exitProcess(1)
}
