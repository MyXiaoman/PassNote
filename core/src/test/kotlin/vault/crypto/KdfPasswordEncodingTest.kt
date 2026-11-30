package vault.crypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

/**
 * 主密码编码路径（P9）。
 *
 * ### 为什么要单独测
 *
 * P9 把 `CharArray → ByteArray` 从
 *
 * ```kotlin
 * StringBuilder → String → toByteArray(UTF_8)
 * ```
 *
 * 换成
 *
 * ```kotlin
 * CharsetEncoder.encode(CharBuffer.wrap(chars))
 * ```
 *
 * 目的只是「不产生不可擦除的 String」，
 * **编码结果必须和旧实现完全一致**——
 * 否则同一个密码派生出不同的密钥，所有存量库都打不开。
 */
class KdfPasswordEncodingTest {

    /**
     * 旧实现的等价写法（经 String），只用于对照。
     *
     * 注意：这里**故意**用 String——它是「旧代码的行为」，
     * 测试要证明新实现和它一致。
     */
    /**
     * 调用 `Kdf` 内的 member extension。
     *
     * `toUtf8Bytes` 是 `object Kdf` 里的**成员扩展函数**，
     * 不能在外部直接 `chars.toUtf8Bytes()` —— 必须用 `with(Kdf) { }`
     * 让接收者就位。
     */
    private fun encode(pw: CharArray): ByteArray = with(Kdf) { pw.toUtf8Bytes() }

    private fun legacyEncode(pw: CharArray): ByteArray {
        val sb = StringBuilder(pw.size)
        for (c in pw) sb.append(c)
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    @Test
    fun `ASCII 编码与旧实现完全一致`() {
        for (s in listOf("abc123", "P@ssw0rd!", "a", "", "with space")) {
            assertContentEquals(
                legacyEncode(s.toCharArray()),
                encode(s.toCharArray()),
                "「$s」的编码结果和旧实现不一致——存量库会打不开",
            )
        }
    }

    @Test
    fun `中文编码与旧实现完全一致`() {
        for (s in listOf("我的主密码", "密码", "中文English混排")) {
            assertContentEquals(
                legacyEncode(s.toCharArray()),
                encode(s.toCharArray()),
                "「$s」的编码结果和旧实现不一致",
            )
        }
    }

    @Test
    fun `emoji 多字节序列不被拆坏`() {
        // emoji 在 UTF-8 里是 4 字节（可能由代理对组成）
        val s = "密码🔐test"
        assertContentEquals(
            legacyEncode(s.toCharArray()),
            encode(s.toCharArray()),
            "emoji 编码和旧实现不一致",
        )
        // 长度应该是 3+3+4+4 = 14 字节
        assertTrue(
            encode(s.toCharArray()).size == 14,
            "「$s」应该 14 字节，实际 ${encode(s.toCharArray()).size}",
        )
    }

    @Test
    fun `emoji 不会被静默替换`() {
        // 如果 CodingErrorAction 退化成 REPLACE，
        // 「密码🔐」和「密码?」会编出一样的字节
        val withEmoji = encode("密码🔐".toCharArray())
        val withQuestion = encode("密码?".toCharArray())
        assertTrue(
            !withEmoji.contentEquals(withQuestion),
            "emoji 被替换成了 '?' ——那样两个不同密码会派生同一把密钥",
        )
    }

    @Test
    fun `空密码编码为空`() {
        assertTrue(encode(CharArray(0)).isEmpty())
    }

    @Test
    fun `派生结果稳定`() {
        // 同一密码 + 同一 salt → 必须得到同一把密钥
        val salt = ByteArray(16) { it.toByte() }
        val params = Argon2Params(memoryKib = 8192, iterations = 1, parallelism = 1)
        val pw = "我的主密码🔐".toCharArray()

        val a = Kdf.argon2id(pw, salt, params)
        val b = Kdf.argon2id(pw, salt, params)
        assertContentEquals(a, b, "同一密码两次派生必须一致")
    }
}
