import vault.sync.HttpWebDavClient
import java.time.Duration

/**
 * 定位 PUT 403 的原因。
 *
 * 已知：
 *   - curl 用同样凭据 PUT 同一路径 → 201 成功
 *   - 程序里 PUT → 403
 *
 * 所以不是 NAS 权限问题，是程序发出的请求哪里不一样。
 * 这里逐个变量试：路径、内容大小、是否先 LOCK。
 */
fun main() {
    val base = (System.getenv("VAULT_TEST_SERVER") ?: "") + "/Passwords"
    val client = HttpWebDavClient(
        baseUrl = base,
        username = System.getenv("VAULT_TEST_USER") ?: error("需要 VAULT_TEST_USER"),
        password = System.getenv("VAULT_TEST_PASS") ?: error("需要 VAULT_TEST_PASS"),
        requestTimeout = Duration.ofSeconds(30),
        trustedCertSha256 = null,
    )

    fun tryPut(label: String, path: String, data: ByteArray) {
        val r = runCatching { client.put(path, data, null) }
        if (r.isSuccess) println("  ✓ $label")
        else {
            val e = r.exceptionOrNull()!!
            println("  ✗ $label -> ${e.message?.take(150)}")
        }
    }

    println("=== 1. 各种路径 PUT ===")
    tryPut("diag1.txt (简单名)", "$base/diag1.txt", "hello".toByteArray())
    tryPut("diag2.tmp (带 .tmp)", "$base/diag2.tmp", "hello".toByteArray())
    tryPut("vault.db.tmp (目标名)", "$base/vault.db.tmp", "hello".toByteArray())

    println("\n=== 2. 不同大小 ===")
    tryPut("1 字节", "$base/diag3.txt", byteArrayOf(1))
    tryPut("1KB", "$base/diag4.txt", ByteArray(1024) { 7 })
    tryPut("100KB", "$base/diag5.txt", ByteArray(100 * 1024) { 7 })

    println("\n=== 3. 先 LOCK 再 PUT ===")
    val lockPath = "$base/.sync.lock"
    val r = runCatching {
        val token = client.lock(lockPath, 60)
        println("  LOCK 成功, token=${token.take(20)}…")
        try {
            client.put("$base/diag6.txt", "hello".toByteArray(), token)
            println("  ✓ 持锁 PUT 成功")
        } finally {
            runCatching { client.unlock(lockPath, token) }
        }
    }
    if (r.isFailure) println("  ✗ 失败: ${r.exceptionOrNull()?.message?.take(200)}")

    println("\n=== 4. HEAD 确认连通性 ===")
    val st = runCatching { client.stat("$base/diag1.txt") }
    println("  HEAD diag1.txt -> ${st.getOrNull()?.let { "${it.contentLength} 字节" } ?: "不存在"}")

    println("\n=== 清理 ===")
    listOf("diag1.txt", "diag2.tmp", "diag3.txt", "diag4.txt", "diag5.txt", "diag6.txt",
           "vault.db.tmp", "vault.db", "testwrite.txt", "diag1.txt").forEach {
        runCatching { client.delete("$base/$it") }
    }
    println("  已尝试清理测试文件")
}
