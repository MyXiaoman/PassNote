package vault.biometric

/**
 * 生物识别的硬件可用性。
 *
 * 三态而不是布尔值，因为 UI 需要区别对待：
 * - 没硬件 → 选项**不显示**（不是灰掉）
 * - 有硬件但没录入 → 显示选项，点了提示去系统设置录入
 * - 可用 → 正常显示
 */
sealed class BiometricAvailability {
    /** 设备没有生物识别硬件。选项不该出现在设置里。 */
    data object NoHardware : BiometricAvailability()

    /** 有硬件，但用户没录指纹/人脸。 */
    data object NotEnrolled : BiometricAvailability()

    /** 可用。[label] 是给用户看的名字，如「指纹」「Windows Hello」。 */
    data class Available(val label: String) : BiometricAvailability()
}

/**
 * 生物密钥的当前状态。
 */
sealed class BiometricKeyState {
    /** 这个设备上没配过生物解锁。 */
    data object NotConfigured : BiometricKeyState()

    /** 正常可用。 */
    data object Valid : BiometricKeyState()

    /**
     * 密钥已失效。
     *
     * 最常见的原因：用户在系统里新增了一枚指纹（Android 上
     * `setInvalidatedByBiometricEnrollment(true)` 会让旧密钥作废）。
     * 这时候必须回落主密码，并提示用户重新启用生物识别。
     */
    data class Invalidated(val reason: String) : BiometricKeyState()
}

/**
 * 平台生物识别能力的抽象。
 *
 * Android 用 Keystore + BiometricPrompt 实现，Windows 用
 * KeyCredentialManager + DPAPI 实现。这一层只声明「要什么」，
 * 不关心「怎么调」。
 *
 * ### 为什么不做成「用生物数据派生密钥」
 *
 * 物理事实：指纹和人脸不是字符串。传感器给的是匹配结果（是/否），
 * 不是能当密钥用的字节串——取不到、也不可再生。
 *
 * 所以生物识别只能是**便捷开关**：先用系统能力拿到一个受保护的密钥，
 * 用它包裹我们随机生成的 DEK。生物识别负责「放行使用这个包裹密钥」，
 * 而 DEK 本身仍然是由主密码那套体系管理的。
 */
interface BiometricPort {

    /** 探测硬件能力。 */
    fun availability(): BiometricAvailability

    /**
     * 生成（或重建）受生物识别保护的密钥，并用它包裹 [dek]。
     *
     * 实现要求（Android）：
     * - `setUserAuthenticationRequired(true)`
     * - `setUserAuthenticationValidityDurationSeconds(0)`（每次都验）
     * - **`setInvalidatedByBiometricEnrollment(true)`**
     *
     * 第三个参数是关键：没有它，别人拿你解锁着的手机新增一枚指纹，
     * 就能永久用他的手指打开你的库。
     *
     * @return 被包裹的 DEK
     */
    fun wrapDek(dek: ByteArray): ByteArray

    /**
     * 解包 DEK。
     *
     * 实现内部应触发一次生物识别验证（系统弹窗）。
     * 验证失败抛 [BiometricAuthException]；密钥已失效抛
     * [BiometricKeyInvalidatedException]。
     */
    fun unwrapDek(wrapped: ByteArray): ByteArray

    /**
     * 当前密钥是否仍然有效。
     *
     * Android 上对应 `KeyPermanentlyInvalidatedException` 的探测，
     * 或直接在 unwrap 时捕获并上报。
     */
    fun isKeyValid(): Boolean

    /**
     * 移除受保护密钥（用户关闭生物识别时调用）。
     *
     * 必须真的从 Keystore / KeyCredentialManager 里删掉，
     * 不能只清本地标志位——密钥留在系统里早晚会被别的路径用上。
     */
    fun removeKey()
}

/** 生物识别验证失败（用户取消、指纹不匹配等）。 */
class BiometricAuthException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

/** 密钥已失效（新增指纹、系统重置等）。 */
class BiometricKeyInvalidatedException(message: String, cause: Throwable? = null) :
    Exception(message, cause)
