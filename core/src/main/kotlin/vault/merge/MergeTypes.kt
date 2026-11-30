package vault.merge

/**
 * 一条记录的三方合并结果。
 *
 * [merged] 是最终要落地的版本；[conflict] 不为空时表示
 * 「两条版本号相同但内容不同」，需要用户人工处理。
 */
data class MergeOutcome<T>(
    val merged: List<T>,
    val conflicts: List<ConflictPair<T>> = emptyList(),
) {
    val hasConflict: Boolean get() = conflicts.isNotEmpty()
}

/**
 * 一对冲突记录：本地版本 + 远端版本。
 *
 * 两者都会被保留（远端那份会以新 id 落地），绝不静默丢弃任何一方。
 */
data class ConflictPair<T>(
    val local: T,
    val remote: T,
)

/**
 * 记录在合并时需要的元信息。
 *
 * 用接口而不是直接约束具体类型，是为了让密码记录和 OTP 条目
 * 能共用同一套合并逻辑——它们的合并规则完全一样。
 */
interface Mergeable {
    val id: String
    val version: Long
    val deleted: Boolean
    val updatedAt: Long
}

/**
 * 冲突时给远端副本造新 id 的策略。
 */
fun interface ConflictIdGenerator {
    /**
     * @param originalId 原记录 id
     * @param now        当前时间戳（毫秒）
     * @return 新的唯一 id，必须与原 id 不同
     */
    fun newId(originalId: String, now: Long): String

    companion object {
        /** 默认策略：`<原id>-conflict-<时间戳>`。 */
        val DEFAULT = ConflictIdGenerator { originalId, now ->
            "$originalId-conflict-$now"
        }
    }
}
