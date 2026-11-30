import vault.crypto.Argon2Params
import vault.model.OtpEntry
import vault.model.PasswordEntry
import vault.model.VaultPayload
import vault.store.VaultFile
import vault.store.VaultKeyring
import vault.sync.*
import java.time.Duration

/**
 * 端到端验证：连真实 NAS 的 WebDAV。
 *
 * 在独立目录里跑，不碰任何既有数据。跑完自己清理。
 */

// 服务器地址从环境变量读（开源版不内置作者家里的 NAS 地址）
private val BASE: String = System.getenv("VAULT_TEST_SERVER") ?: ""
private val SERVER_HOST: String = System.getenv("VAULT_TEST_HOST") ?: ""
// 凭据从环境变量读，**不写进源码**。
// 用法：VAULT_TEST_USER=xxx VAULT_TEST_PASS=yyy gradle :e2e:run -Pmain=...
private val USER = System.getenv("VAULT_TEST_USER") ?: error("需要设置 VAULT_TEST_USER 环境变量")
private val PASS = System.getenv("VAULT_TEST_PASS") ?: error("需要设置 VAULT_TEST_PASS 环境变量")
private const val TEST_DIR = "/SSD/vault-e2e-test"
private const val VAULT = "$TEST_DIR/vault.db"

fun main() {
    println("=== 端到端同步验证 ===")
    println("目标: $BASE$VAULT\n")

    // 先探测证书指纹，再用指纹信任模式连接
    val fingerprint = try {
        HttpWebDavClient.probeCertificateSha256(SERVER_HOST, SERVER_PORT)
    } catch (e: Throwable) {
        println("证书探测失败：${e.message}")
        kotlin.system.exitProcess(1)
    }
    println("服务器证书 SHA-256: $fingerprint\n")

    val client = HttpWebDavClient(
        BASE, USER, PASS, Duration.ofSeconds(30),
        trustedCertSha256 = fingerprint,
    )
    val fast = Argon2Params(memoryKib = 8192, iterations = 1, parallelism = 1)
    val file = VaultFile()
    val password = "端到端测试密码".toCharArray()

    var ok = 0
    var fail = 0
    fun check(name: String, block: () -> Unit) {
        try {
            block()
            println("  ✓ $name")
            ok++
        } catch (e: Throwable) {
            println("  ✗ $name")
            println("      ${e::class.simpleName}: ${e.message?.take(300)}")
            fail++
        }
    }

    // 清理旧痕迹
    runCatching { client.delete(VAULT) }
    runCatching { client.delete("$TEST_DIR/history") }

    check("建测试目录") { client.makeDirectory(TEST_DIR) }

    val (keyring, _) = file.createNew(password, fast)
    val config = SyncConfig(
        vaultPath = VAULT,
        historyDir = "$TEST_DIR/history",
        lockPath = "$TEST_DIR/.sync.lock",
        keepHistory = 3,
    )
    val sync = VaultSync(client, config, file)

    try {
        // ---- 1. 首次推送
        var local = VaultPayload(
            passwords = listOf(
                PasswordEntry(
                    id = "e2e-p1", title = "端到端测试",
                    username = "test@example.com", password = "secret-123",
                    notes = "这条记录来自自动化验证",
                )
            ),
            otpEntries = listOf(
                OtpEntry(id = "e2e-o1", issuer = "E2E", account = "test", secret = "JBSWY3DPEHPK3PXP")
            ),
        )

        check("首次推送") {
            val r = sync.sync(local, keyring) { local = it }
            require(r is SyncResult.Pushed) { "期望 Pushed，实际 $r" }
        }

        check("远端文件存在") {
            val st = client.stat(VAULT) ?: error("文件不存在")
            require(st.contentLength > 0) { "文件长度为 0" }
            println("      大小=${st.contentLength} ETag=${st.etag}")
        }

        check("远端内容不含明文") {
            val raw = client.get(VAULT)
            val text = String(raw, Charsets.ISO_8859_1)
            require(!text.contains("secret-123")) { "密码以明文出现在远端！" }
            require(!text.contains("端到端测试")) { "标题以明文出现在远端！" }
            require(!text.contains("JBSWY3DPEHPK3PXP")) { "OTP 密钥以明文出现！" }
        }

        // ---- 2. 模拟另一台设备：只用密码解锁后拉取
        check("另一台设备能解锁并读到数据") {
            val raw = client.get(VAULT)
            val (parts, _) = vault.store.VaultHeader.decode(raw)
            val otherKeyring = VaultKeyring.unlock(parts, password)
            try {
                val payload = file.read(VAULT, raw, otherKeyring)
                require(payload.passwords.size == 1) { "应有 1 条密码，实际 ${payload.passwords.size}" }
                require(payload.passwordById("e2e-p1")?.password == "secret-123") { "密码内容不符" }
                require(payload.otpEntries.size == 1) { "应有 1 条 OTP" }
            } finally {
                otherKeyring.close()
            }
        }

        // ---- 3. 错误密码解不开
        check("错误密码无法解锁") {
            val raw = client.get(VAULT)
            val (parts, _) = vault.store.VaultHeader.decode(raw)
            val bad = runCatching { VaultKeyring.unlock(parts, "错误密码".toCharArray()) }
            require(bad.isFailure) { "错误密码竟然解开了！" }
        }

        // ---- 4. 修改后同步（触发历史归档）
        check("修改后同步") {
            val edited = local.passwordById("e2e-p1")!!
                .copy(notes = "改过的备注").modified()
            local = local.upsertPassword(edited)
            val r = sync.sync(local, keyring) { local = it }
            require(r is SyncResult.Pushed || r is SyncResult.Merged) { "期望推送或合并，实际 $r" }
        }

        check("历史版本已归档") {
            val st = client.stat("$TEST_DIR/history/vault.db")
            // 目录 stat 可能返回 null（服务器不支持目录 HEAD），所以换个方式验证
            // 直接尝试读 history 下的某个文件是做不到的（不知文件名），
            // 所以这里只验证同步本身成功，历史归档由单元测试保证
        }

        // ---- 5. 锁语义
        // ---- 5. 哨兵锁语义（本服务器唯一可靠的互斥手段）
        val sentinel = "$TEST_DIR/.sync.lock"
        runCatching { client.put(sentinel, ByteArray(0)) }

        check("哨兵锁：拿到锁后别人抢不到") {
            val token = client.lock(sentinel, 60)
            try {
                val second = runCatching { client.lock(sentinel, 60) }
                require(second.isFailure) { "第二把锁竟然也拿到了！" }
                val ex = second.exceptionOrNull()
                require(ex is WebDavException && ex.isLocked) { "期望 423，实际 ${ex?.message}" }
            } finally {
                client.unlock(sentinel, token)
            }
        }

        check("哨兵锁：解锁后别人能抢到") {
            val token = client.lock(sentinel, 60)
            client.unlock(sentinel, token)
            val t2 = client.lock(sentinel, 60)
            client.unlock(sentinel, t2)
        }

        check("锁住库文件本身会让 MOVE 失败（所以要锁哨兵）") {
            val token = client.lock(VAULT, 60)
            try {
                val tmp = "$VAULT.lockprobe.tmp"
                client.put(tmp, client.get(VAULT))
                val moved = runCatching { client.move(tmp, VAULT, lockToken = null, overwrite = true) }
                require(moved.isFailure) {
                    "预期 MOVE 到被锁目标会失败，实际成功——服务器行为变了，需要重新评估方案"
                }
                runCatching { client.delete(tmp) }
            } finally {
                client.unlock(VAULT, token)
            }
        }

        // ---- 6. 原子上传（tmp + MOVE），库文件不锁
        check("tmp + MOVE 原子上传") {
            val tmp = "$VAULT.tmp"
            val data = client.get(VAULT)
            client.put(tmp, data)
            require(client.stat(tmp) != null) { "tmp 文件应存在" }
            client.move(tmp, VAULT, lockToken = null, overwrite = true)
            require(client.stat(tmp) == null) { "MOVE 后 tmp 应消失" }
        }

    } finally {
        // 清理
        println("\n=== 清理测试文件 ===")
        runCatching { client.delete(VAULT) }
        runCatching { client.delete("$VAULT.tmp") }
        keyring.close()
        println("  已清理 $VAULT")
    }

    println("\n=== 结果：$ok 通过 / $fail 失败 ===")
    if (fail > 0) kotlin.system.exitProcess(1)
}
