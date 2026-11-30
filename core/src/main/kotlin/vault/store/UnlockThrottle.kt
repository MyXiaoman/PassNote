package vault.store

/**
 * 主密码失败限速。
 *
 * ### 为什么需要
 *
 * 解锁界面原本可以无限次试密码。Argon2id 每次要 100ms+，
 * 但配合自动化脚本一天能试几十万次。虽然有 64MiB 内存成本，
 * 仍不足以对抗离线暴力。
 *
 * ### 策略
 *
 * 阶梯式冷却，不是简单锁定：
 *
 * ```
 * 第 1–4 次失败   无延迟（用户可能就是手抖）
 * 第 5 次失败     冷却  30 秒
 * 第 6 次         冷却  60 秒
 * 第 7 次         冷却 120 秒
 * 第 8 次起       冷却 300 秒（封顶）
 * ```
 *
 * 递增而不是固定值：固定 30 秒对脚本来说还是太快，
 * 递增能显著拉长暴力破解的总时间，同时不惩罚偶尔打错的正常用户。
 *
 * ### 关键设计：必须能「重启程序」重置
 *
 * 状态**只存内存，不落盘**。
 *
 * 理由：这是本地防暴力，防的是「有人拿到这台机器后暴力试」，
 * 而不是「防你自己」。如果落盘，用户忘了密码多试几次就把自己永久锁死，
 * 反而变成数据丢失的原因——一个密码管理器最不该干的事。
 *
 * 攻击者能重启程序重置计数，但他每次重启只能试 5 次，
 * 加上 Argon2id 的 100ms，一天最多几千次——这个速率下
 * 强密码是安全的。
 *
 * ### 不合并到 AppViewModel 的原因
 *
 * `viewmodel/AppViewModel` 里有类似的 `failureCount` 逻辑，
 * 但那个类整个没被界面使用。两端界面直接用它太绕，
 * 所以抽成这个独立小类，`remember` 一下就能用。
 */
class UnlockThrottle(
    /** 第几次失败后开始冷却。 */
    private val startAfter: Int = 5,
    /** 冷却阶梯（毫秒）。超出部分用最后一个值。 */
    private val delaysMs: List<Long> = listOf(
        30_000L,   // 第 5 次
        60_000L,   // 第 6 次
        120_000L,  // 第 7 次
        300_000L,  // 第 8 次起封顶
    ),
    /** 取当前时间，测试可注入。 */
    private val now: () -> Long = { System.currentTimeMillis() },
) {

    private var failures = 0
    private var cooldownUntilMs = 0L

    /** 当前连续失败次数。 */
    fun failureCount(): Int = failures

    /** 是否在冷却中。 */
    fun isCoolingDown(): Boolean = now() < cooldownUntilMs

    /** 剩余冷却秒数（向上取整）。不在冷却时返回 0。 */
    fun remainingSeconds(): Long {
        val left = cooldownUntilMs - now()
        return if (left <= 0) 0 else (left + 999) / 1000
    }

    /**
     * 现在能不能尝试解锁。
     *
     * 冷却中返回 false，界面上应禁用按钮并显示倒计时。
     */
    fun canAttempt(): Boolean = !isCoolingDown()

    /**
     * 记一次失败，返回**本次失败后**需要等待的秒数。
     *
     * 返回 0 表示不需要冷却（还没到阈值）。
     */
    fun recordFailure(): Long {
        failures++
        if (failures < startAfter) return 0

        // 索引：第 5 次用 delaysMs[0]，第 6 次用 [1]，超出取最后一个
        val idx = (failures - startAfter).coerceIn(0, delaysMs.size - 1)
        val delay = delaysMs[idx]
        cooldownUntilMs = now() + delay
        return (delay + 999) / 1000
    }

    /** 成功后清零。 */
    fun reset() {
        failures = 0
        cooldownUntilMs = 0L
    }

    /**
     * 给界面用的提示文案。
     *
     * 返回 null 表示不需要提示。
     */
    fun message(): String? = when {
        isCoolingDown() -> "尝试次数过多，请 ${remainingSeconds()} 秒后再试"
        failures > 0 && failures < startAfter -> {
            val left = startAfter - failures
            "主密码不正确，还可以试 $left 次"
        }
        else -> null
    }
}

/**
 * 验密被限速拦住时抛出。
 *
 * 为什么不返回 `false`：`false` 的意思是「密码不对」，
 * 而这里是「先别试了，等 N 秒」——两者对用户的指引完全不同。
 * 混在一起会让人以为密码错了，然后继续试，越试锁越久。
 */
class PasswordThrottledException(val remainingMs: Long) : Exception(
    "尝试次数过多，请等待 ${remainingMs / 1000} 秒"
)
