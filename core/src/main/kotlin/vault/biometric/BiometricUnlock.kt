package vault.biometric

import vault.crypto.AesGcm
import vault.crypto.Kdf
import vault.store.VaultKeyring

/**
 * 生物识别解锁的完整流程。
 *
 * 把 [BiometricPolicy]（决策）和 [VaultKeyring]（密码学）接起来。
 *
 * ### 密钥层次（务必理解这一层）
 *
 * ```
 * 主密码 ──Argon2id──> KEK ──解开──> DEK ──解开──> 全部密码数据
 *                          │
 *                          └─ 被包裹存在库头里
 *
 * 生物识别只在这条链的**末端**追加一条旁路：
 *
 *     DEK ──用平台受保护密钥加密──> wrapped_dek_biometric（存在本地配置）
 *
 * 生物识别放行的是「使用那把平台密钥」，而不是「派生出 DEK」。
 * 所以生物识别失效时，DEK 本身没坏，主密码照样能开。
 * 这就是为什么「指纹坏了不能把保险箱一起废掉」。
 * ```
 */
class BiometricUnlock(
    private val policy: BiometricPolicy,
    private val port: BiometricPort,
) {

    /**
     * 启用生物识别。
     *
     * @param keyring 当前已解锁的库
     * @return 要持久化到本地配置的包裹 DEK；失败时返回原因
     */
    fun enable(keyring: VaultKeyring): EnableResult {
        if (!keyring.isOpen) {
            return EnableResult.Failure("库未解锁，无法启用生物识别")
        }
        val dek = keyring.requireDek()
        try {
            return policy.enable(dek)
        } finally {
            // 我们只是把它传给平台去包裹，用完立刻擦掉这份副本
            Kdf.wipe(dek)
        }
    }

    /**
     * 用生物识别解锁，返回**已解开的 keyring**。
     *
     * 失败时返回 null 并把原因带出去——调用方必须能用主密码继续，
     * 绝不能因为生物识别失败就停止解锁流程。
     *
     * @param wrappedDek 本地配置里存的包裹 DEK
     * @param parts      库头信息（用于构造 keyring）
     * @param onFallback 需要回落主密码时的回调（reason, remaining）
     */
    fun unlock(
        wrappedDek: ByteArray,
        parts: vault.store.VaultHeader.Parts,
        onFallback: (reason: String, remaining: Int) -> Unit = { _, _ -> },
    ): VaultKeyring? {
        return when (val r = policy.unlock(wrappedDek)) {
            is UnlockResult.Success -> {
                try {
                    VaultKeyring.fromDek(parts, r.dek)
                } finally {
                    Kdf.wipe(r.dek)
                }
            }

            is UnlockResult.NeedPassword -> {
                onFallback(r.reason, r.remaining)
                null
            }

            is UnlockResult.Cooldown -> {
                onFallback("尝试次数过多，请等待 ${r.waitMs / 1000} 秒，或用主密码解锁", 0)
                null
            }
        }
    }

    /**
     * 关闭生物识别。**同时要删掉本地存的 wrappedDek。**
     *
     * 这个方法只负责删系统密钥；调用方还必须在本地配置里
     * 清掉 wrapped_dek_biometric，否则会留一个解不开的死数据。
     */
    fun disable(): DisableResult = policy.disable()

    /**
     * 改主密码后，用新 DEK 重新包裹。
     *
     * **必须调用**。漏了的话用户的指纹会在改完密码后永久失效，
     * 而且他不会知道为什么。
     */
    fun onPasswordChanged(newKeyring: VaultKeyring): ReWrapResult {
        val dek = newKeyring.requireDek()
        try {
            return policy.rewrapAfterPasswordChange(dek)
        } finally {
            Kdf.wipe(dek)
        }
    }

    /** 主密码解锁成功后调一下，重置失败计数。 */
    fun onPasswordUnlocked() = policy.onPasswordUnlocked()

    fun settingVisibility() = policy.settingVisibility()
    fun unlockButtonVisibility(enabled: Boolean) = policy.unlockButtonVisibility(enabled)
    fun remainingAttempts() = policy.remainingAttempts()
    fun isInCooldown() = policy.isInCooldown()
}
