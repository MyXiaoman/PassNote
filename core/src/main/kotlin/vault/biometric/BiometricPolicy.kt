package vault.biometric

/**
 * 生物识别解锁的策略层。
 *
 * 这一层**不碰任何平台 API**，只负责判断「现在该怎么做」。
 * 之所以把它单独抽出来，是因为这里面全是容易出人命的规则，
 * 而平台 API 在开发机上根本跑不起来（没有真机、Windows Hello 需要真人操作）。
 *
 * 抽出来之后，这些规则就能用测试钉死：
 * - 硬件缺失时不显示选项
 * - 连续失败要回落主密码并冷却
 * - 关闭时必须真的删掉系统里的密钥
 * - 改主密码后必须重新包裹
 *
 * 平台实现（Android Keystore / Windows KeyCredentialManager）只要老实
 * 实现 [BiometricPort]，策略错不了。
 */
class BiometricPolicy(
    private val port: BiometricPort,
    private val config: Config = Config(),
    private val now: () -> Long = { System.currentTimeMillis() },
) {

    data class Config(
        /** 连续失败几次后强制回落主密码。 */
        val maxFailures: Int = 5,
        /** 触发冷却后要等多久才能再试（毫秒）。 */
        val cooldownMs: Long = 30_000,
    )

    private var failureCount = 0
    private var lockedUntil = 0L

    /** 设置页里「生物识别解锁」这一项该怎么显示。 */
    fun settingVisibility(): SettingVisibility = when (port.availability()) {
        is BiometricAvailability.NoHardware -> SettingVisibility.Hidden
        is BiometricAvailability.NotEnrolled -> SettingVisibility.VisibleWithHint("请先在系统设置里录入指纹或人脸")
        is BiometricAvailability.Available -> SettingVisibility.Visible
    }

    /** 解锁页上是否该显示「用指纹解锁」按钮。 */
    fun unlockButtonVisibility(enabled: Boolean): SettingVisibility {
        if (!enabled) return SettingVisibility.Hidden
        return when (port.availability()) {
            is BiometricAvailability.NoHardware -> SettingVisibility.Hidden
            is BiometricAvailability.NotEnrolled -> SettingVisibility.Hidden
            is BiometricAvailability.Available -> SettingVisibility.Visible
        }
    }

    /** 当前是否处于冷却中。 */
    fun isInCooldown(): Boolean = now() < lockedUntil

    /** 冷却剩余毫秒。 */
    fun cooldownRemainingMs(): Long = (lockedUntil - now()).coerceAtLeast(0)

    /** 还要失败几次才触发冷却。 */
    fun remainingAttempts(): Int = (config.maxFailures - failureCount).coerceAtLeast(0)

    /**
     * 尝试用生物识别解锁，返回结果。
     *
     * 这个函数把「所有失败路径」都收在一处，保证任何情况都能回到主密码输入：
     * 用户取消、指纹不匹配、密钥失效、冷却中——一个都不能把人锁在门外。
     */
    fun unlock(wrappedDek: ByteArray): UnlockResult {
        if (isInCooldown()) {
            return UnlockResult.Cooldown(cooldownRemainingMs())
        }

        if (!port.isKeyValid()) {
            // 密钥失效（最常见：用户新增了指纹）。
            // 这不是「失败」，不该计入失败次数——用户没做错什么。
            return UnlockResult.NeedPassword(
                reason = "生物密钥已失效（可能是系统里新增了指纹或人脸）。请用主密码解锁，然后重新启用生物识别。",
                remaining = remainingAttempts(),
            )
        }

        return try {
            val dek = port.unwrapDek(wrappedDek)
            failureCount = 0
            UnlockResult.Success(dek)
        } catch (e: BiometricKeyInvalidatedException) {
            UnlockResult.NeedPassword(
                reason = "生物密钥已失效（${e.message}）。请用主密码解锁。",
                remaining = remainingAttempts(),
            )
        } catch (e: BiometricAuthException) {
            failureCount++
            if (failureCount >= config.maxFailures) {
                lockedUntil = now() + config.cooldownMs
                UnlockResult.Cooldown(config.cooldownMs)
            } else {
                UnlockResult.NeedPassword(
                    reason = e.message ?: "生物识别失败",
                    remaining = remainingAttempts(),
                )
            }
        }
    }

    /** 主密码解锁成功后调用，重置失败计数。 */
    fun onPasswordUnlocked() {
        failureCount = 0
        lockedUntil = 0L
    }

    /**
     * 启用生物识别：生成受保护密钥并包裹 DEK。
     *
     * 硬件不可用时直接拒绝，不留半吊子状态。
     */
    fun enable(dek: ByteArray): EnableResult {
        return when (val a = port.availability()) {
            is BiometricAvailability.NoHardware ->
                EnableResult.Failure("这台设备不支持生物识别")

            is BiometricAvailability.NotEnrolled ->
                EnableResult.Failure("请先在系统设置里录入${a.let { "指纹或人脸" }}")

            is BiometricAvailability.Available -> {
                try {
                    val wrapped = port.wrapDek(dek)
                    EnableResult.Success(wrapped, a.label)
                } catch (e: Exception) {
                    EnableResult.Failure("启用失败：${e.message}")
                }
            }
        }
    }

    /**
     * 关闭生物识别：**必须真的删掉系统里的密钥**。
     *
     * 只清本地标志位是不够的——密钥留在 Keystore / KeyCredentialManager 里，
     * 早晚会被别的代码路径用上。用户以为关了，其实没关。
     */
    fun disable(): DisableResult {
        return try {
            port.removeKey()
            failureCount = 0
            lockedUntil = 0L
            DisableResult.Success
        } catch (e: Exception) {
            DisableResult.Failure("关闭失败，密钥可能仍在系统里：${e.message}")
        }
    }

    /**
     * 主密码变更后重新包裹 DEK。
     *
     * **这一步漏了，用户的生物识别就永久失效**——旧的包裹密钥
     * 解不开新的 DEK，而且用户完全不知道发生了什么，
     * 只会觉得「改完密码指纹就不管用了」。
     */
    fun rewrapAfterPasswordChange(newDek: ByteArray): ReWrapResult {
        return try {
            port.removeKey()          // 先删旧密钥
            val wrapped = port.wrapDek(newDek)   // 用新 DEK 重建
            ReWrapResult.Success(wrapped)
        } catch (e: Exception) {
            ReWrapResult.Failure("重新包裹失败，生物识别已失效：${e.message}")
        }
    }
}

/** 设置项该不该显示、显示成什么样。 */
sealed class SettingVisibility {
    data object Hidden : SettingVisibility()
    data object Visible : SettingVisibility()
    data class VisibleWithHint(val hint: String) : SettingVisibility()
}

/** 生物解锁的结果。 */
sealed class UnlockResult {
    /** 成功，[dek] 是解出来的数据密钥，调用方负责用完擦除。 */
    data class Success(val dek: ByteArray) : UnlockResult()

    /** 需要回落主密码。[reason] 给用户看，[remaining] 是剩余可试次数。 */
    data class NeedPassword(val reason: String, val remaining: Int) : UnlockResult()

    /** 连续失败太多，冷却中。 */
    data class Cooldown(val waitMs: Long) : UnlockResult()
}

/** 启用结果。 */
sealed class EnableResult {
    data class Success(val wrappedDek: ByteArray, val label: String) : EnableResult()
    data class Failure(val reason: String) : EnableResult()
}

/** 关闭结果。 */
sealed class DisableResult {
    data object Success : DisableResult()
    data class Failure(val reason: String) : DisableResult()
}

/** 重新包裹结果。 */
sealed class ReWrapResult {
    data class Success(val wrappedDek: ByteArray) : ReWrapResult()
    data class Failure(val reason: String) : ReWrapResult()
}
