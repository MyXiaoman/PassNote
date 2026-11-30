package vault.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import vault.merge.Mergeable

/**
 * 密码记录。
 *
 * 注意这里**没有** OTP 字段——OTP 是独立的一类数据（见 [OtpEntry]），
 * 两者互不引用。想表达「这个 OTP 属于那个密码」用 tags 或 issuer 文字匹配，
 * 不做外键：一旦删除密码，OTP 会变成孤儿记录，而同步时「删引用」和
 * 「删记录」是两件事，很容易出 bug。
 */
@Serializable
data class PasswordEntry(
    /** 稳定 UUID，永不复用。同步靠它对上号。 */
    override val id: String,

    /** 单调递增。冲突判定只看它，不看 updatedAt。 */
    @SerialName("v") override val version: Long = 1,

    /** 仅用于展示与排序，**不参与冲突判定**（设备时钟会偏）。 */
    override val updatedAt: Long = 0L,

    /** 墓碑标记。删除 = 置 true + version+1，绝不物理删除。 */
    override val deleted: Boolean = false,

    /** 名称。可随时修改，不唯一，允许重名。 */
    val title: String,

    /** 账号。允许空字符串（Wi-Fi 密码没有账号）。 */
    val username: String = "",

    /** 密码。允许空字符串（有些记录只存备注，比如银行卡信息）。 */
    val password: String = "",

    val url: String? = null,

    /** 备注。每条都能写、随时能改，支持多行。 */
    val notes: String? = null,

    val tags: List<String> = emptyList(),

    /**
     * 置顶。列表里排在最前面。
     *
     * 默认 false，所以旧库读进来会自动补上（kotlinx-serialization
     * 对缺失字段用默认值），**不需要 schemaVersion 迁移**。
     */
    val pinned: Boolean = false,
) : Mergeable {
    init {
        require(id.isNotBlank()) { "id 不能为空" }
        require(version >= 1) { "version 至少为 1，当前 $version" }
    }

    /** 返回一个「修改过」的副本：version 递增 + 更新时间戳。 */
    fun modified(now: Long = System.currentTimeMillis()): PasswordEntry =
        copy(version = version + 1, updatedAt = now)

    /** 返回墓碑副本。 */
    fun tombstone(now: Long = System.currentTimeMillis()): PasswordEntry =
        copy(deleted = true, version = version + 1, updatedAt = now)
}
