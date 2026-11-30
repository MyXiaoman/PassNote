package vault.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import vault.merge.Mergeable

/**
 * TOTP 条目——**独立的一类数据**，不是密码记录的字段。
 *
 * 理由：很多人存了某个站的 2FA 但没在同一个软件里存它的密码（或反过来）；
 * 混在一起会让「只想看验证码」变成「先找密码再翻详情」，多两步操作，
 * 而这恰恰是每天做几十次的动作。
 */
@Serializable
data class OtpEntry(
    override val id: String,
    @SerialName("v") override val version: Long = 1,
    override val updatedAt: Long = 0L,
    override val deleted: Boolean = false,

    /** 发行方，如 "GitHub"。列表里显示的最大号文字。 */
    val issuer: String,

    /** 账号，如 "me@example.com"。列表里的小字。 */
    val account: String = "",

    /** Base32 密钥。随库加密，绝不写日志、不进剪贴板历史。 */
    val secret: String,

    /** SHA1（默认）/ SHA256 / SHA512。有些老站不用 SHA1。 */
    val algorithm: String = "SHA1",

    /** 6（默认）或 8。 */
    val digits: Int = 6,

    /** 周期秒数，30（默认）或 60。 */
    val period: Int = 30,

    val notes: String? = null,
    val tags: List<String> = emptyList(),

    /** 手动排序用。 */
    val sortOrder: Int = 0,

    /**
     * 置顶。列表里排在最前面。
     *
     * 和 [PasswordEntry.pinned] 一样，加默认值即可兼容旧库。
     */
    val pinned: Boolean = false,
) : Mergeable {
    init {
        require(id.isNotBlank()) { "id 不能为空" }
        require(version >= 1) { "version 至少为 1" }
        require(issuer.isNotBlank()) { "issuer 不能为空" }
        require(secret.isNotBlank()) { "secret 不能为空" }
        require(algorithm in setOf("SHA1", "SHA256", "SHA512")) {
            "不支持的算法：$algorithm，只允许 SHA1/SHA256/SHA512"
        }
        require(digits == 6 || digits == 8) { "位数只能是 6 或 8，当前 $digits" }
        require(period == 30 || period == 60) { "周期只能是 30 或 60 秒，当前 $period" }
    }

    fun modified(now: Long = System.currentTimeMillis()): OtpEntry =
        copy(version = version + 1, updatedAt = now)

    fun tombstone(now: Long = System.currentTimeMillis()): OtpEntry =
        copy(deleted = true, version = version + 1, updatedAt = now)
}
