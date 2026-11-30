package vault.crypto

import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-256-GCM。
 *
 * 最关键的一条：**每次加密都生成全新的随机 nonce，绝不复用。**
 * GCM 复用 nonce 会让攻击者恢复出明文异或值，甚至伪造通过校验的密文。
 * 这种错误不会抛异常、不会崩溃、普通测试也发现不了——只会在某天彻底崩塌。
 * 所以这里把 nonce 生成写死在 [encrypt] 内部，外部无法传入。
 */
object AesGcm {

    const val KEY_BYTES = 32      // AES-256
    const val NONCE_BYTES = 12    // GCM 标准推荐 96 bit
    const val TAG_BITS = 128

    /**
     * 加密。返回 nonce || ciphertext||tag。
     *
     * nonce 在这里内部生成，调用方没有机会复用——
     * 这是刻意的 API 设计，不是疏忽。
     */
    fun encrypt(key: ByteArray, plaintext: ByteArray, aad: ByteArray? = null): ByteArray {
        require(key.size == KEY_BYTES) { "密钥必须 $KEY_BYTES 字节，实际 ${key.size}" }

        val nonce = Kdf.randomBytes(NONCE_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(TAG_BITS, nonce),
        )
        aad?.let { cipher.updateAAD(it) }
        val ct = cipher.doFinal(plaintext)

        return nonce + ct
    }

    /**
     * 解密 [encrypt] 的输出。
     *
     * 密文被改动任何一字节，这里会抛 AEADBadTagException——
     * 这正是我们要的"篡改必须被发现"，绝不能返回乱码。
     */
    fun decrypt(key: ByteArray, packed: ByteArray, aad: ByteArray? = null): ByteArray {
        require(key.size == KEY_BYTES) { "密钥必须 $KEY_BYTES 字节，实际 ${key.size}" }
        require(packed.size > NONCE_BYTES) { "密文长度不足，至少 ${NONCE_BYTES + 1}" }

        val nonce = packed.copyOfRange(0, NONCE_BYTES)
        val ct = packed.copyOfRange(NONCE_BYTES, packed.size)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(TAG_BITS, nonce),
        )
        aad?.let { cipher.updateAAD(it) }
        return cipher.doFinal(ct)
    }

    /** 从打包数据里取出 nonce（调试/测试用，正常流程不需要）。 */
    fun nonceOf(packed: ByteArray): ByteArray {
        require(packed.size > NONCE_BYTES)
        return packed.copyOfRange(0, NONCE_BYTES)
    }
}
