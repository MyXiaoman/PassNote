package vault.merge

import vault.model.OtpEntry
import vault.model.PasswordEntry
import vault.model.VaultPayload

/**
 * 墓碑清理。
 *
 * ### 为什么必须清理
 *
 * 删除不是真删，是打墓碑（`deleted = true`）。墓碑会永远留在库里，
 * 每次同步都要传。用几年后库会变成几 MB 全是删掉的东西。
 *
 * ### 为什么不能马上删
 *
 * 墓碑存在的唯一目的是**告诉别的设备「这条已经删了」**。
 *
 * 现在的同步是「三方合并」：
 * - A 删除 → 墓碑 version = 2
 * - B 还拿着 version = 1 的旧副本
 * - 两边同步 → 墓碑版本更高，B 的副本被删掉
 *
 * 如果 A 立刻把墓碑清掉，B 来同步时看到的是「A 那边根本没有这条记录」，
 * 合并逻辑会认为「B 有、A 没有 → B 是新增」，于是**已删除的记录复活了**。
 *
 * ### 所以保留期必须足够长
 *
 * 默认 90 天。这个数字的取舍：
 * - 太短 → 长期不联网的设备一上线就把删掉的东西同步回来
 * - 太长 → 墓碑堆积
 *
 * 90 天意味着「一台设备连续 3 个月没同步过」，那它上线时本来就有
 * 大量冲突要处理，复活一条记录不算最坏的结果。
 *
 * ### 一个诚实的说明
 *
 * 这个机制**不能彻底避免复活**。分布式删除的固有难题：
 * 只要有一台设备脱离了保留期，它带回来的旧记录就会「看起来像新增」。
 * 真正的解法需要向量时钟或者服务端的删除日志，对一个本地优先的
 * 密码管理器来说不值得。
 */
object TombstonePruner {

    /** 默认保留天数。 */
    const val DEFAULT_RETAIN_DAYS = 90

    /**
     * 清理超过保留期的墓碑。
     *
     * @param now 当前时间（可注入，便于测试）
     * @param retainDays 保留天数
     * @return 清理结果
     */
    fun prune(
        payload: VaultPayload,
        now: Long = System.currentTimeMillis(),
        retainDays: Int = DEFAULT_RETAIN_DAYS,
    ): Result {
        require(retainDays > 0) { "保留天数必须大于 0，当前 $retainDays" }

        val cutoff = now - retainDays.toLong() * 24 * 60 * 60 * 1000

        // 只清「已经删了超过 retainDays 天」的
        //
        // 用 updatedAt 判断：墓碑的 updatedAt 就是删除时刻
        // （见 PasswordEntry.tombstone() / OtpEntry.tombstone()）
        val (oldPasswords, keepPasswords) = payload.passwords.partition {
            it.deleted && it.updatedAt > 0 && it.updatedAt < cutoff
        }
        val (oldOtps, keepOtps) = payload.otpEntries.partition {
            it.deleted && it.updatedAt > 0 && it.updatedAt < cutoff
        }

        return Result(
            payload = payload.copy(
                passwords = keepPasswords,
                otpEntries = keepOtps,
            ),
            removedPasswords = oldPasswords.size,
            removedOtps = oldOtps.size,
            totalRemoved = oldPasswords.size + oldOtps.size,
        )
    }

    /**
     * 只统计能清多少，不真的清。
     *
     * 界面可以先调这个看「能清理 N 条」，再让用户确认。
     * 删数据这件事不该静默发生。
     */
    fun countPrunable(
        payload: VaultPayload,
        now: Long = System.currentTimeMillis(),
        retainDays: Int = DEFAULT_RETAIN_DAYS,
    ): Int = prune(payload, now, retainDays).totalRemoved

    data class Result(
        val payload: VaultPayload,
        val removedPasswords: Int,
        val removedOtps: Int,
        val totalRemoved: Int,
    ) {
        val changed: Boolean get() = totalRemoved > 0
    }
}
