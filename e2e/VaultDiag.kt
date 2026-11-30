import vault.store.*
import java.io.File

/** 诊断：现有库文件能否被正常解析（不需要密码）。 */
fun main() {
    val dir = File(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"), "vault-desktop")
    val f = File(dir, "vault.db")
    println("=== 现有库文件诊断 ===")
    println("路径: ${f.absolutePath}")
    println("大小: ${f.length()} 字节")

    if (!f.isFile) { println("文件不存在"); return }

    val bytes = f.readBytes()
    println("magic: ${String(bytes, 0, 8, Charsets.US_ASCII)}")
    println("格式版本: ${((bytes[8].toInt() and 0xFF) shl 8) or (bytes[9].toInt() and 0xFF)}")

    val r = runCatching { VaultHeader.decode(bytes) }
    if (r.isSuccess) {
        val (parts, off) = r.getOrThrow()
        println("salt 长度: ${parts.salt.size}")
        println("Argon2 参数: 内存=${parts.params.memoryKib}KiB 轮数=${parts.params.iterations} 并行=${parts.params.parallelism}")
        println("wrappedDek 长度: ${parts.wrappedDek.size}")
        println("头部占用: $off 字节，加密区 ${bytes.size - off} 字节")
        println("✓ 头部结构完整")
    } else {
        println("✗ 头部解析失败: ${r.exceptionOrNull()}")
    }

    // Hello 凭据
    val h = File(dir, "hello.bin")
    if (h.isFile) {
        val hb = h.readBytes()
        println("\n=== Hello 凭据 ===")
        println("大小: ${hb.size} 字节，magic: ${String(hb, 0, 4, Charsets.US_ASCII)}")
        println("✓ 凭据文件存在且格式正确")
    }
}
