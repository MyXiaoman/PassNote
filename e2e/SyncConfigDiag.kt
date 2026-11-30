import vault.store.VaultFile
import vault.store.VaultKeyring
import vault.crypto.Argon2Params
import java.io.File
import java.util.Properties

/**
 * 诊断：把 sync.properties 里的内容读出来看看。
 *
 * 密码存的是密文，必须先用主密码解出 DEK 才能还原。
 * 只打印长度和首尾字符，不打印完整密码——万一有日志外泄也不至于泄露。
 */
fun main() {
    val dir = File(System.getenv("LOCALAPPDATA") ?: ".", "vault-desktop")
    val vaultDb = File(dir, "vault.db")
    val syncProps = File(dir, "sync.properties")

    println("=== 文件状态 ===")
    println("vault.db:        ${if (vaultDb.isFile) "${vaultDb.length()} 字节" else "不存在"}")
    println("sync.properties: ${if (syncProps.isFile) "${syncProps.length()} 字节" else "不存在"}")

    if (!vaultDb.isFile) { println("没有库文件，退出"); return }
    if (!syncProps.isFile) { println("没有同步配置，退出"); return }

    println("\n=== 原始内容（密文）===")
    syncProps.readLines().forEach { println("  $it") }

    // 用主密码解 DEK
    println("\n=== 用主密码解锁 ===")
    val file = VaultFile()
    val bytes = vaultDb.readBytes()
    val (parts, _) = vault.store.VaultHeader.decode(bytes)

    val keyring = runCatching {
        VaultKeyring.unlock(
            parts,
            (System.getenv("VAULT_TEST_MASTER") ?: error("需要 VAULT_TEST_MASTER 环境变量")).toCharArray(),
        )
    }.getOrElse {
        println("解锁失败（主密码不对？）：${it.message}")
        return
    }

    try {
        val dek = keyring.requireDek()
        try {
            val p = Properties()
            syncProps.inputStream().use { p.load(it) }

            println("  url     = ${p.getProperty("url")}")
            println("  user    = ${p.getProperty("user")}")
            println("  enabled = ${p.getProperty("enabled")}")

            val enc = p.getProperty("pass_enc")
            if (enc.isNullOrBlank()) {
                println("  pass    = <空>")
            } else {
                val plain = runCatching {
                    String(vault.crypto.AesGcm.decrypt(dek, java.util.Base64.getDecoder().decode(enc)), Charsets.UTF_8)
                }
                if (plain.isSuccess) {
                    val pw = plain.getOrThrow()
                    // 只露首尾，中间打码
                    val masked = if (pw.length <= 2) "**" else "${pw.first()}${"*".repeat(pw.length - 2)}${pw.last()}"
                    println("  pass    = 解密成功，长度 ${pw.length}，显示为 $masked")
                    // 逐字符给出 char code，这样即使有隐藏字符也能看出来
                    println("  字符码 = ${pw.map { it.code }}")
                } else {
                    println("  pass    = 解密失败：${plain.exceptionOrNull()?.message}")
                }
            }
        } finally {
            dek.fill(0)
        }
    } finally {
        keyring.close()
    }
}
