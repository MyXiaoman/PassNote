import vault.store.VaultFile
import vault.store.VaultKeyring
import vault.sync.HttpWebDavClient
import vault.sync.SyncConfig
import vault.sync.VaultSync
import vault.sync.WebDavException
import java.io.File
import java.time.Duration
import java.util.Properties

fun main() {
    val dir = File(System.getenv("LOCALAPPDATA") ?: ".", "vault-desktop")
    val vaultDb = File(dir, "vault.db")
    val p = Properties().apply { File(dir, "sync.properties").inputStream().use { load(it) } }
    val url = p.getProperty("url")!!
    val user = p.getProperty("user")!!

    val file = VaultFile()
    val bytes = vaultDb.readBytes()
    val (parts, _) = vault.store.VaultHeader.decode(bytes)
    val keyring = VaultKeyring.unlock(
            parts,
            (System.getenv("VAULT_TEST_MASTER") ?: error("需要 VAULT_TEST_MASTER 环境变量")).toCharArray(),
        )
    val dek = keyring.requireDek()
    val pass = String(vault.crypto.AesGcm.decrypt(dek, java.util.Base64.getDecoder().decode(p.getProperty("pass_enc"))), Charsets.UTF_8)
    dek.fill(0)

    // 和桌面端完全一样的拆分逻辑
    val base = url.trimEnd('/')
    val uri = java.net.URI(base)
    val origin = buildString {
        append(uri.scheme).append("://").append(uri.host)
        if (uri.port > 0) append(":").append(uri.port)
    }
    val dirPath = (uri.path ?: "/").trimEnd('/')

    println("origin  = $origin")
    println("dirPath = $dirPath")

    val client = HttpWebDavClient(origin, user, pass, Duration.ofSeconds(30), null)
    val cfg = SyncConfig(
        vaultPath = "$dirPath/vault.db",
        historyDir = "$dirPath/history",
        lockPath = "$dirPath/.sync.lock",
    )
    println("vaultPath = ${cfg.vaultPath}")

    val payload = file.read("vault.db", bytes, keyring)
    println("本地: ${payload.passwords.size} 密码 / ${payload.otpEntries.size} OTP")

    runCatching { VaultSync(client, cfg).sync(payload, keyring) { m -> println("合并回调: ${m.passwords.size} 条") } }
        .onSuccess { println("\n✓ 同步结果: ${it::class.simpleName}") }
        .onFailure { e ->
            println("\n✗ 失败: ${e.message}")
            if (e is WebDavException) println("  status=${e.status}")
        }
    keyring.close()
}
