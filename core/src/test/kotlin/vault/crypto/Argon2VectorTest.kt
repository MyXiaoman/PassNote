package vault.crypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Argon2id 标准测试向量。
 *
 * 向量来自 RFC 9106 §5.3（Argon2id 官方测试向量）。
 * 用它来证明：我们的参数传到 BouncyCastle 的方式是对的。
 *
 * RFC 9106 §5.3 的参数：
 *   password = 32 个 0x01
 *   salt     = 16 个 0x02
 *   secret   = 8 个 0x03
 *   ad       = 12 个 0x04
 *   t=3, m=32 (KiB), p=4, tagLen=32
 *
 * 注意：BouncyCastle 的低层 API 支持 secret 和 ad，但我们的 [Kdf.argon2id]
 * 包装不支持（密码库场景不需要它们）。所以这里直接调 BouncyCastle 验证
 * 底层可用性，再用我们的封装做「参数确实生效」的间接验证。
 */
class Argon2VectorTest {

    @Test
    fun `RFC 9106 Argon2id 测试向量（含 secret 与 ad）`() {
        val password = ByteArray(32) { 0x01 }
        val salt = ByteArray(16) { 0x02 }
        val secret = ByteArray(8) { 0x03 }
        val ad = ByteArray(12) { 0x04 }

        val params = org.bouncycastle.crypto.params.Argon2Parameters.Builder(
            org.bouncycastle.crypto.params.Argon2Parameters.ARGON2_id
        )
            .withVersion(org.bouncycastle.crypto.params.Argon2Parameters.ARGON2_VERSION_13)
            .withIterations(3)
            .withMemoryAsKB(32)
            .withParallelism(4)
            .withSalt(salt)
            .withSecret(secret)
            .withAdditional(ad)
            .build()

        val gen = org.bouncycastle.crypto.generators.Argon2BytesGenerator().apply {
            init(params)
        }
        val out = ByteArray(32)
        gen.generateBytes(password, out)

        // RFC 9106 §5.3 给出的期望值
        val expected = byteArrayOf(
            0x0d, 0x64.toByte(), 0x0d, 0xf5.toByte(), 0x8d.toByte(), 0x78,
            0x76, 0x6c, 0x08, 0xc0.toByte(), 0x37, 0xa3.toByte(), 0x4a,
            0x8b.toByte(), 0x53, 0xc9.toByte(), 0xd0.toByte(), 0x1e,
            0xf0.toByte(), 0x45, 0x2d, 0x75, 0xb6.toByte(), 0x5e,
            0xb5.toByte(), 0x25, 0x20, 0xe9.toByte(), 0x6b, 0x01,
            0xe6.toByte(), 0x59
        )

        assertContentEquals(expected, out, "Argon2id 输出与 RFC 9106 §5.3 不符")
    }

    @Test
    fun `同一密码同一 salt 派生结果稳定`() {
        val kdf = KeyDerivation()
        val salt = kdf.newSalt()
        val pw = "correct horse battery staple".toCharArray()

        val a = kdf.deriveKek(pw, salt)
        val b = kdf.deriveKek(pw, salt)

        assertContentEquals(a, b, "同样输入必须每次派生相同结果")
        assertEquals(32, a.size, "KEK 应为 32 字节")
    }

    @Test
    fun `不同 salt 派生结果不同`() {
        val kdf = KeyDerivation()
        val pw = "same-password".toCharArray()
        val s1 = kdf.newSalt()
        val s2 = kdf.newSalt()

        val k1 = kdf.deriveKek(pw, s1)
        val k2 = kdf.deriveKek(pw, s2)

        assertTrue(!k1.contentEquals(k2), "不同 salt 必须派生出不同密钥")
    }

    @Test
    fun `不同密码派生结果不同`() {
        val kdf = KeyDerivation()
        val salt = kdf.newSalt()
        val k1 = kdf.deriveKek("password-a".toCharArray(), salt)
        val k2 = kdf.deriveKek("password-b".toCharArray(), salt)
        assertTrue(!k1.contentEquals(k2))
    }

    @Test
    fun `改动密码一个字符密钥完全不同`() {
        val kdf = KeyDerivation()
        val salt = kdf.newSalt()
        val k1 = kdf.deriveKek("password".toCharArray(), salt)
        val k2 = kdf.deriveKek("passwore".toCharArray(), salt)

        val diff = k1.zip(k2.toList()).count { (a, b) -> a != b }
        // Argon2 是雪崩效应很强的函数，理论上几乎每个字节都不同
        assertTrue(diff > 20, "只改一个字符应该导致绝大多数字节不同，实际 $diff/32")
    }

    @Test
    fun `salt 长度不符要拒绝`() {
        val kdf = KeyDerivation()
        assertFailsWith<IllegalArgumentException> {
            kdf.deriveKek("pw".toCharArray(), ByteArray(8))
        }
    }

    @Test
    fun `空密码要拒绝`() {
        val kdf = KeyDerivation()
        assertFailsWith<IllegalArgumentException> {
            kdf.deriveKek(CharArray(0), kdf.newSalt())
        }
    }

    @Test
    fun `参数头部往返`() {
        val p = Argon2Params()
        val bytes = p.toHeaderBytes()
        assertEquals(12, bytes.size)
        val back = Argon2Params.fromHeaderBytes(bytes, 16, 32)
        assertEquals(p.memoryKib, back.memoryKib)
        assertEquals(p.iterations, back.iterations)
        assertEquals(p.parallelism, back.parallelism)
    }

    @Test
    fun `拒绝危险的低参数`() {
        assertFailsWith<IllegalArgumentException>("内存低于 8MiB 应拒绝") {
            Argon2Params(memoryKib = 1024)
        }
        assertFailsWith<IllegalArgumentException>("迭代为 0 应拒绝") {
            Argon2Params(iterations = 0)
        }
        assertFailsWith<IllegalArgumentException>("非标密钥长度应拒绝") {
            Argon2Params(hashLength = 20)
        }
    }
}
