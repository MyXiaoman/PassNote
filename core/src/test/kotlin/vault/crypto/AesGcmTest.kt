package vault.crypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

/**
 * AES-GCM 基础正确性。
 */
class AesGcmTest {

    private val key = ByteArray(32) { it.toByte() }

    @Test
    fun `加解密往返还原原文`() {
        val plain = "这是要加密的内容 🔐 with ASCII too".toByteArray()
        val packed = AesGcm.encrypt(key, plain)
        val back = AesGcm.decrypt(key, packed)
        assertContentEquals(plain, back, "解密结果必须与原文完全一致")
    }

    @Test
    fun `空明文也能往返`() {
        val packed = AesGcm.encrypt(key, ByteArray(0))
        assertContentEquals(ByteArray(0), AesGcm.decrypt(key, packed))
    }

    @Test
    fun `密文比明文长 nonce 加 tag`() {
        val plain = ByteArray(100)
        val packed = AesGcm.encrypt(key, plain)
        val overhead = AesGcm.NONCE_BYTES + AesGcm.TAG_BITS / 8
        assertEquals(plain.size + overhead, packed.size, "密文应等于明文 + nonce + tag")
    }

    @Test
    fun `同明文两次加密结果不同`() {
        val plain = "same".toByteArray()
        val a = AesGcm.encrypt(key, plain)
        val b = AesGcm.encrypt(key, plain)
        assertTrue(!a.contentEquals(b), "随机 nonce 保证每次密文都不同")
        // 但都能解回来
        assertContentEquals(plain, AesGcm.decrypt(key, a))
        assertContentEquals(plain, AesGcm.decrypt(key, b))
    }

    @Test
    fun `错误密钥无法解密`() {
        val plain = "secret".toByteArray()
        val packed = AesGcm.encrypt(key, plain)
        val wrongKey = ByteArray(32) { (it + 1).toByte() }
        assertFailsWith<Exception>("错误密钥必须抛异常，不能返回乱码") {
            AesGcm.decrypt(wrongKey, packed)
        }
    }

    @Test
    fun `密钥长度不对要拒绝`() {
        assertFailsWith<IllegalArgumentException> {
            AesGcm.encrypt(ByteArray(16), "x".toByteArray())
        }
    }

    @Test
    fun `密文太短要拒绝`() {
        assertFailsWith<IllegalArgumentException> {
            AesGcm.decrypt(key, ByteArray(5))
        }
    }
}
