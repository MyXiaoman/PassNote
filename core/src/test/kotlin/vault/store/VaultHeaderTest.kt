package vault.store

import vault.crypto.Argon2Params
import java.security.GeneralSecurityException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 库头结构。
 */
class VaultHeaderTest {

    private val fastParams = Argon2Params(memoryKib = 8192, iterations = 1, parallelism = 1)

    @Test
    fun `头部序列化与解析往返`() {
        val keyring = VaultKeyring.create("pw".toCharArray(), fastParams)
        val parts = keyring.parts

        val encoded = VaultHeader.encode(parts)
        val (decoded, offset) = VaultHeader.decode(encoded)

        assertEquals(parts, decoded, "解析结果应与原头部一致")
        assertEquals(encoded.size, offset, "没有加密区时 offset 应等于总长")
        keyring.close()
    }

    @Test
    fun `magic 不符要拒绝`() {
        val keyring = VaultKeyring.create("pw".toCharArray(), fastParams)
        val encoded = VaultHeader.encode(keyring.parts)

        val corrupted = encoded.copyOf()
        corrupted[0] = 'X'.code.toByte()

        assertFailsWith<IllegalArgumentException>("magic 不对必须拒绝") {
            VaultHeader.decode(corrupted)
        }
        keyring.close()
    }

    @Test
    fun `文件太短要拒绝`() {
        assertFailsWith<IllegalArgumentException> {
            VaultHeader.decode(ByteArray(10))
        }
    }

    @Test
    fun `截断的 wrappedDek 要拒绝`() {
        val keyring = VaultKeyring.create("pw".toCharArray(), fastParams)
        val encoded = VaultHeader.encode(keyring.parts)
        val truncated = encoded.copyOfRange(0, encoded.size - 5)

        assertFailsWith<IllegalArgumentException>("wrappedDek 被截断必须拒绝") {
            VaultHeader.decode(truncated)
        }
        keyring.close()
    }

    @Test
    fun `不支持的格式版本要拒绝`() {
        val keyring = VaultKeyring.create("pw".toCharArray(), fastParams)
        val encoded = VaultHeader.encode(keyring.parts)
        // 版本号在 magic 之后（偏移 8-9），写成 99
        encoded[8] = 0
        encoded[9] = 99

        assertFailsWith<IllegalArgumentException> {
            VaultHeader.decode(encoded)
        }
        keyring.close()
    }

    @Test
    fun `每次创建 salt 都不同`() {
        val k1 = VaultKeyring.create("same".toCharArray(), fastParams)
        val k2 = VaultKeyring.create("same".toCharArray(), fastParams)
        assertTrue(
            !k1.parts.salt.contentEquals(k2.parts.salt),
            "同一密码创建的库盐必须不同"
        )
        k1.close(); k2.close()
    }

    @Test
    fun `头部固定长度正确`() {
        assertEquals(8 + 2 + 16 + 12 + 2, VaultHeader.FIXED_LEN)
    }
}
