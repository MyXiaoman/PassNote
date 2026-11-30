package vault.biometric

/**
 * 哪些操作需要二次验证。
 *
 * ### 设计原则：只对「不可逆」的操作要求验证
 *
 * 用户的原话是「不能太频繁，否则用户会烦」。这条很重要——
 * 一个每次复制密码都要验指纹的密码库，用户会直接关掉二级验证，
 * 等于白做。
 *
 * 所以判据是**可逆性**，不是「重不重要」：
 *
 * - **彻底删除** → 不可逆（墓碑都没了）→ 要验
 * - **导出明文** → 不可逆（文件出去了就收不回来）→ 要验
 * - **改主密码** → 不可逆（忘了新密码就打不开）→ 要验
 * - **关闭生物识别** → 半可逆（还能用主密码）→ 要验（防别人临时关掉）
 * - 普通删除 → **可逆**（墓碑期 90 天，能恢复）→ 不验
 * - 复制密码 → **可逆**（只是进剪贴板，而且有自动清理）→ 不验
 * - 编辑记录 → **可逆**（改错了能改回来）→ 不验
 *
 * 这个划分让「日常操作零打扰」，只有真正危险的动作才拦一下。
 */
enum class SensitiveAction(
    /** 给用户看的说明。 */
    val label: String,
    /** 为什么要验证（提示用户这一步在防什么）。 */
    val reason: String,
    /**
     * 没配生物识别时，是否**拒绝执行**。
     *
     * `true` = 必须配了指纹/Hello 才能做。没配就拦住并引导去配置。
     * `false` = 没配也放行（有别的确认框兜底的操作）。
     *
     * ### 为什么需要这个区分
     *
     * `StepUpVerifier` 在没配生物识别时返回 `NoVerifierAvailable`，
     * 而两端 UI 原来统一 `-> onVerified()` 直接放行。
     *
     * 对「清空回收站」这种有二次确认框的操作，放行可以接受；
     * 但对「清除所有数据」「改主密码」「导出明文」不行 ——
     * 那是「做错没法挽回」的，不该因为用户没配指纹就失去保护。
     */
    val requiresVerifier: Boolean = true,
) {
    /**
     * 彻底删除（清空墓碑，不可撤销）。
     *
     * 这是唯一一个 `requiresVerifier = false` 的：
     * 清空回收站**前面有专门的二次确认框**，用户已经明确表态了。
     * 而且它只删「已经删过的记录」，不是主库内容。
     */
    PURGE(
        label = "彻底删除记录",
        reason = "删除后无法恢复，也不能从其他设备找回",
        requiresVerifier = false,
    ),

    /** 导出明文。 */
    EXPORT(
        label = "导出明文数据",
        reason = "导出的文件任何人都能直接打开看全部密码",
    ),

    /** 修改主密码。 */
    CHANGE_PASSWORD(
        label = "修改主密码",
        reason = "改完后如果忘了新密码，库就再也打不开了",
    ),

    /** 关闭生物识别解锁。 */
    DISABLE_BIOMETRIC(
        label = "关闭生物识别解锁",
        reason = "关闭后只能靠主密码，可能是别人想降低你的解锁门槛",
    ),

    /**
     * 清除所有数据。
     *
     * 这是**唯一一个删完什么都不剩**的操作——比 [PURGE] 更重。
     * 界面上还额外要求输一次主密码，不只靠生物识别。
     */
    DELETE_ALL(
        label = "清除所有数据",
        reason = "密码库、同步配置、设置会全部删除，无法恢复",
    ),
    ;
}

/**
 * 二级验证的结果。
 */
sealed class StepUpResult {
    /** 验证通过。 */
    data object Verified : StepUpResult()

    /**
     * 用户取消，或验证失败。
     *
     * [canRetry] 为 false 表示不该再试了（比如连续失败太多次）。
     */
    data class Failed(val message: String, val canRetry: Boolean = true) : StepUpResult()

    /**
     * 没配生物识别，无法做二级验证。
     *
     * 带 [action]：调用方要知道「是哪个操作被拦了」，
     * 才能按 `SensitiveAction.requiresVerifier` 决定拒绝还是放行。
     *
     * ### 曾经的错误设计（b48，已在 b57 废弃）
     *
     * 那时这里写着「直接放行——二级验证是锦上添花，不是必需品」，
     * 于是「清除所有数据」「导出明文」这类不可逆操作对
     * 没配指纹的用户**零验证**。
     *
     * 现在的语义是：**高危操作拒绝执行并引导去配置**，
     * 只有本来就带二次确认框的操作（如清空回收站）才放行。
     */
    data class NoVerifierAvailable(val action: SensitiveAction) : StepUpResult()
}

/**
 * 二级验证的执行器。
 *
 * ### 为什么用「包裹的 DEK」来验证身份
 *
 * 物理上取不到指纹数据（见 [BiometricPort] 的说明），所以生物识别
 * 只能表现为「系统放行使用某个受保护密钥」。
 *
 * 我们已经有这样一个密钥：生物解锁用的那个（包裹 DEK 的）。
 * 那就不必再生成一个新的——让系统解一次包，成功就说明是本人。
 * 解出来的 DEK 立刻擦掉，不用于任何实际解密。
 *
 * Windows Hello 和安卓指纹都是这个机制，所以一套代码两端通用。
 *
 * ### 失败次数
 *
 * 不做限速。原因：系统自己的生物识别已经有防暴力机制
 * （多次失败会要求 PIN / 密码），我们在上层再卡一次没有额外收益，
 * 反而会让「手指有点湿」的用户莫名其妙被锁。
 */
object StepUpVerifier {

    /**
     * 验证 [action] 是否允许执行。
     *
     * @param action 要做的敏感操作（决定提示文案）
     * @param biometric 平台的生物识别能力
     * @param wrappedDek 生物解锁用的包裹密钥；null 表示没配生物识别
     * @return 验证结果
     */
    fun verify(
        action: SensitiveAction,
        biometric: BiometricPort,
        wrappedDek: ByteArray?,
    ): StepUpResult {
        // 没配生物识别 → 没有可用的验证器。
        //
        // 带上 action：调用方需要知道「是哪个操作被拦了」，
        // 才能给用户准确引导（「清除所有数据」和「清空回收站」
        // 需要的提示不一样）。
        if (wrappedDek == null) {
            return StepUpResult.NoVerifierAvailable(action)
        }

        return try {
            val dek = biometric.unwrapDek(wrappedDek)
            // 验证成功。解出来的 DEK 只用来证明身份，
            // 立刻擦掉——不留在内存里给任何地方用。
            dek.fill(0)
            StepUpResult.Verified
        } catch (e: BiometricKeyInvalidatedException) {
            StepUpResult.Failed(
                vault.i18n.AppStrings.of(vault.i18n.StringKey.STEPUP_KEY_INVALIDATED),
                canRetry = false,
            )
        } catch (e: BiometricAuthException) {
            // ---- 带上 action.label ----
            //
            // 原来只写「验证未通过：xxx」，用户不知道**这次拦的是什么操作**。
            // `SensitiveAction` 里精心写的 `label` / `reason` 一次都没被读过。
            //
            // 现在提示变成「「清除所有数据」需要验证身份」这种，
            // 用户能立刻理解为什么突然弹指纹。
            StepUpResult.Failed(
                String.format(
                    vault.i18n.AppStrings.of(vault.i18n.StringKey.STEPUP_FOR_ACTION),
                    action.label,
                    e.message?.take(80) ?: vault.i18n.AppStrings.of(vault.i18n.StringKey.STEPUP_CANCELLED),
                )
            )
        } catch (e: Throwable) {
            StepUpResult.Failed(
                String.format(
                    vault.i18n.AppStrings.of(vault.i18n.StringKey.STEPUP_FAILED_FOR),
                    action.label,
                )
            )
        }
    }
}
