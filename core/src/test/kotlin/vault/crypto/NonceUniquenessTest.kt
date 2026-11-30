package vault.crypto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Nonce 唯一性——这是 GCM 最致命也最难发现的坑。
 *
 * 规格里要求"连续加密 10000 次同一数据，断言 nonce 全不同"。
 * 这里就跑这个测试。如果哪天有人为了"优化"把 nonce 改成计数器或者缓存，
 * 这个测试会立刻红。
 */
class NonceUniquenessTest {

    @Test
    fun `连续加密一万次 nonce 无一重复`() {
        val key = Kdf.randomBytes(32)
        val plain = "完全相同的明文".toByteArray()

        val seen = HashSet<String>(16384)
        val times = 10_000

        repeat(times) {
            val packed = AesGcm.encrypt(key, plain)
            val nonce = AesGcm.nonceOf(packed)
            val hex = nonce.joinToString("") { "%02x".format(it) }

            if (!seen.add(hex)) {
                throw AssertionError("在第 ${it + 1} 次加密时出现 nonce 重复：$hex")
            }
        }

        assertEquals(times, seen.size, "应该有 $times 个不同的 nonce")
    }

    @Test
    fun `同一密钥下密文各不相同`() {
        val key = Kdf.randomBytes(32)
        val plain = "identical".toByteArray()

        val seen = HashSet<String>(2048)
        repeat(1_000) {
            val ct = AesGcm.encrypt(key, plain).joinToString("") { "%02x".format(it) }
            if (!seen.add(ct)) throw AssertionError("密文重复，说明 nonce 被复用了")
        }
        assertEquals(1_000, seen.size)
    }

    @Test
    fun `nonce 长度固定为 12 字节`() {
        val packed = AesGcm.encrypt(Kdf.randomBytes(32), "x".toByteArray())
        assertEquals(AesGcm.NONCE_BYTES, AesGcm.nonceOf(packed).size)
    }

    @Test
    fun `randomBytes 拒绝非法长度`() {
        assertFailsWith<IllegalArgumentException> { Kdf.randomBytes(0) }
        assertFailsWith<IllegalArgumentException> { Kdf.randomBytes(-1) }
    }
}
