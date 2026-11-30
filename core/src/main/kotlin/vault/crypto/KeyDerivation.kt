package vault.crypto

/**
 * 主密码 → KEK。
 *
 * 这一层只负责把用户输入的密码转成 32 字节密钥，
 * 不管库的读写，也不碰 DEK——那些在 VaultKeyring 里。
 */
class KeyDerivation(private val params: Argon2Params = Argon2Params()) {

    /**
     * 派生 KEK。
     *
     * @param password 主密码（调用方负责用完擦除）
     * @param salt     库头里的 salt
     */
    fun deriveKek(password: CharArray, salt: ByteArray): ByteArray {
        require(salt.size == params.saltLength) {
            "salt 长度不符：期望 ${params.saltLength}，实际 ${salt.size}"
        }
        return Kdf.argon2id(password, salt, params)
    }

    fun newSalt(): ByteArray = Kdf.randomBytes(params.saltLength)
}
