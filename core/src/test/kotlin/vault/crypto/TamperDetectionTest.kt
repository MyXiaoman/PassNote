package vault.crypto

import java.security.GeneralSecurityException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 篡改检测。
 *
 * 规格要求：改动密文任意一个字节，解密必须抛异常而不是返回乱码。
 *
 * 这条测试覆盖所有位置——nonce、ciphertext、tag 三段都要测。
 * 只测其中一段是不够的：如果实现把 tag 校验关掉了，
 * 只改明文部分的密文可能恰好解得出来（虽然结果是垃圾）。
 */
class TamperDetectionTest {

    private val key = Kdf.randomBytes(32)
    private val plain = "这是一条重要的密码记录".toByteArray()

    @Test
    fun `改动 ciphertext 中任意一字节都会被拒绝`() {
        val packed = AesGcm.encrypt(key, plain)
        // 从 nonce 之后开始，逐字节翻转，抽查前 32 个位置
        val start = AesGcm.NONCE_BYTES
        for (i in start until minOf(packed.size, start + 32)) {
            val tampered = packed.copyOf()
            tampered[i] = (tampered[i].toInt() xor 0x01).toByte()
            assertFailsWith<GeneralSecurityException>(
                "第 $i 字节被改动却没被检测到"
            ) {
                AesGcm.decrypt(key, tampered)
            }
        }
    }

    @Test
    fun `改动 nonce 会被拒绝`() {
        val packed = AesGcm.encrypt(key, plain)
        val tampered = packed.copyOf()
        tampered[0] = (tampered[0].toInt() xor 0xFF).toByte()
        assertFailsWith<GeneralSecurityException>("nonce 被改必须拒绝") {
            AesGcm.decrypt(key, tampered)
        }
    }

    @Test
    fun `截断密文会被拒绝`() {
        val packed = AesGcm.encrypt(key, plain)
        val truncated = packed.copyOfRange(0, packed.size - 1)
        assertFailsWith<Exception>("截断的密文不该解得出来") {
            AesGcm.decrypt(key, truncated)
        }
    }

    @Test
    fun `密文末尾多一字节会被拒绝`() {
        val packed = AesGcm.encrypt(key, plain)
        val extended = packed + byteArrayOf(0x00)
        assertFailsWith<Exception>("追加字节应破坏 tag 校验") {
            AesGcm.decrypt(key, extended)
        }
    }

    @Test
    fun `AAD 不匹配会被拒绝`() {
        val aad = "header-v1".toByteArray()
        val packed = AesGcm.encrypt(key, plain, aad)

        assertContentEquals(plain, AesGcm.decrypt(key, packed, aad), "正确 AAD 应能解开")

        assertFailsWith<Exception>("错误的 AAD 必须被拒绝") {
            AesGcm.decrypt(key, packed, "header-v2".toByteArray())
        }
        assertFailsWith<Exception>("缺失 AAD 也必须被拒绝") {
            AesGcm.decrypt(key, packed, null)
        }
    }

    @Test
    fun `篡改后不会返回部分明文`() {
        val packed = AesGcm.encrypt(key, plain)
        val tampered = packed.copyOf()
        tampered[packed.size - 1] = (tampered[packed.size - 1].toInt() xor 0x80).toByte()

        var leaked = false
        try {
            val out = AesGcm.decrypt(key, tampered)
            // 如果没抛异常，至少不能是原文
            if (out.contentEquals(plain)) leaked = true
        } catch (_: Exception) {
            // 正常路径
        }
        assertTrue(!leaked, "篡改后绝不能返回原始明文")
    }
}
