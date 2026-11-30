package vault.store

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 外部输入的大小上限（P8）。
 *
 * ### 为什么需要这些测试
 *
 * 三层「输入放大器」都可能被恶意数据触发：
 *
 * 1. **库文件** —— 从 WebDAV 下载，`readBytes()` 一次全读进内存
 * 2. **Base32 secret** —— 来自二维码，`decode` 前会复制 6 次
 * 3. **OTP URI** —— 同上
 *
 * 这些上限如果被随手改大（"反正 64 MiB 也够"），就等于没设。
 * 所以用测试把「合理量级」钉住。
 */
class InputSizeLimitsTest {

    @Test
    fun `库文件上限按放大后的峰值定，不是按文件大小定`() {
        // ---- 这条是第三轮 A2 的核心 ----
        //
        // 最初定 64 MiB 时只算了「文件本身多大」，
        // 忘了 `VaultFile.read()` 里 split 复制一份、解密再复制一份。
        //
        // 峰值 ≈ 文件大小 × 复制系数。

        // 正常库：1 万个密码条目约 3-5 MB
        val tenThousandEntries = 5L * 1024 * 1024
        assertTrue(
            VaultFile.MAX_VAULT_BYTES >= tenThousandEntries * 2,
            "上限应该至少是 1 万条目的 2 倍，否则正常大户用户会被拒",
        )

        // 保守估计复制系数为 5：
        // JSON String → ByteArray → 解密输出 → JSON 解析树
        val copyFactor = 5
        val peak = VaultFile.MAX_VAULT_BYTES * copyFactor

        // 安卓低端机 heap 常见 128 MiB。峰值必须留出余量给程序本身。
        val lowEndAndroidHeap = 128L * 1024 * 1024
        assertTrue(
            peak <= lowEndAndroidHeap / 2,
            "峰值 $peak 字节超过了低端安卓堆的一半（$lowEndAndroidHeap）——" +
                "上限 ${VaultFile.MAX_VAULT_BYTES} 乘以复制系数 $copyFactor 会把设备打爆",
        )
    }

    @Test
    fun `远端下载前会用 Content-Length 预检查`() {
        // 这条是源码层断言：确认 VaultSync 里不是「先 get 再查」。
        //
        // 真正防的是「下载一个 500 MB 响应导致 OOM」——
        // 那时代码连「文件过大」这句提示都来不及打印。
        val src = java.io.File(
            System.getProperty("user.dir")
        ).let { dir ->
            var d: java.io.File? = dir
            var found: java.io.File? = null
            while (d != null && found == null) {
                val c = java.io.File(d, "core/src/main/kotlin/vault/sync/VaultSync.kt")
                if (c.isFile) found = c
                d = d.parentFile
            }
            found ?: error("找不到 VaultSync.kt")
        }.readText()

        // 去掉注释，避免把说明文字当成代码
        val code = src.lines().map { it.substringBefore("//") }.joinToString("\n")

        val checkIdx = code.indexOf("MAX_VAULT_BYTES")
        val getIdx = code.indexOf("client.get(path)")

        assertTrue(
            checkIdx >= 0,
            "VaultSync 里没有引用 MAX_VAULT_BYTES——远端路径的大小检查可能被删了",
        )
        assertTrue(
            getIdx >= 0,
            "找不到 client.get(path)",
        )
        assertTrue(
            checkIdx < getIdx,
            "MAX_VAULT_BYTES 的检查出现在 client.get(path) **之后**——" +
                "那就是「下载后检查」，内存已经吃掉了。必须在 get 之前用 Content-Length 拦。",
        )
    }

    @Test
    fun `超过上限的文件被拒绝`() {
        assertFailsWith<IllegalArgumentException> {
            VaultFile.checkSize(VaultFile.MAX_VAULT_BYTES + 1)
        }
    }

    @Test
    fun `正好等于上限是允许的`() {
        // 边界不该比实际允许值小一
        VaultFile.checkSize(VaultFile.MAX_VAULT_BYTES)
    }

    @Test
    fun `正常大小的库文件通过检查`() {
        VaultFile.checkSize(5L * 1024 * 1024)   // 5 MB
        VaultFile.checkSize(0L)                  // 空文件交给上层判断
    }

    @Test
    fun `Base32 上限覆盖正常密钥且能拦住恶意输入`() {
        val max = vault.otp.Base32.MAX_SECRET_CHARS

        // RFC 4226 建议至少 128 bit = 26 个 Base32 字符。
        // 上限必须远大于这个，否则正常用户会被拒。
        assertTrue(max >= 26 * 10, "Base32 上限 $max 太小，正常密钥可能被拒")

        // 但也别大到失去防护意义
        assertTrue(max <= 4096, "Base32 上限 $max 太大，起不到拦截作用")

        // 恶意超长输入要被拒
        assertFailsWith<IllegalArgumentException> {
            vault.otp.Base32.decode("A".repeat(max + 1))
        }
    }

    @Test
    fun `OTP URI 上限覆盖正常 URI 且能拦住恶意输入`() {
        val max = vault.otp.OtpAuthUri.MAX_URI_CHARS

        // 正常 otpauth URI 不超过 200 字符
        val normal = "otpauth://totp/GitHub:me@example.com" +
            "?secret=JBSWY3DPEHPK3PXP&issuer=GitHub&algorithm=SHA256&digits=8&period=60"
        assertTrue(normal.length < max, "正常 URI 长度 ${normal.length} 应该远小于上限 $max")
        assertTrue(
            vault.otp.OtpAuthUri.parseOrNull(normal) != null,
            "正常 URI 不该被长度检查拦住",
        )

        // 恶意超长输入要被拒
        val huge = "otpauth://totp/x?secret=" + "A".repeat(max)
        assertFailsWith<IllegalArgumentException> {
            vault.otp.OtpAuthUri.parse(huge)
        }
    }

    @Test
    fun `Base32 的长输入在字符串处理之前就被拒`() {
        // 这条防的是「先 replace 六次再查长度」——
        // 那样内存已经放大了。上限检查必须在最前面。
        //
        // 用一个超大输入验证它是「快速失败」而不是「慢慢处理完再失败」：
        // 如果实现真的先处理，这个测试会跑很久或 OOM。
        val huge = "A".repeat(vault.otp.Base32.MAX_SECRET_CHARS * 100)
        val start = System.currentTimeMillis()
        assertFailsWith<IllegalArgumentException> {
            vault.otp.Base32.decode(huge)
        }
        val elapsed = System.currentTimeMillis() - start
        assertTrue(
            elapsed < 1000,
            "超长输入应该立刻被拒（实际耗时 ${elapsed}ms）——" +
                "如果很慢，说明长度检查放在了字符串处理之后",
        )
    }
}
