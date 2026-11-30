package vault.otp

import vault.model.OtpEntry
import vault.model.VaultPayload

/**
 * OTP 列表的一行。
 *
 * 注意：**验证码不在这里算好存着**——它是时间的函数，缓存起来一秒就过期了。
 * 这里给的是生成它所需要的一切，UI 每帧/每秒调 [OtpRow.code] 现算。
 */
data class OtpRow(
    val id: String,
    val issuer: String,
    val account: String,
    /** Base32 密钥。仅内部使用，不得显示在列表上。 */
    val secret: String,
    val algorithm: String,
    val digits: Int,
    val period: Int,
    val sortOrder: Int,
    /** 是否置顶。 */
    val pinned: Boolean = false,
) {
    val displayAccount: String get() = account.ifEmpty { "（无账号）" }

    /** 算当前验证码。 */
    fun code(timestampSeconds: Long): String =
        Totp.generate(secret, timestampSeconds, algorithm, digits, period)

    /** 当前周期剩余秒数。 */
    fun secondsRemaining(timestampSeconds: Long): Int =
        Totp.secondsRemaining(timestampSeconds, period)

    /**
     * 进度 0..1，UI 画环形倒计时用。
     *
     * 1 = 刚换新码（整圈），0 = 即将过期。
     */
    fun progress(timestampSeconds: Long): Float {
        val remaining = secondsRemaining(timestampSeconds)
        return remaining.toFloat() / period
    }

    /**
     * 剩余时间是否已经太短，不该再让用户复制。
     *
     * 规格要求：剩余 < 5 秒时验证码变灰并禁止复制。
     * 理由：用户复制到一个下一秒就过期的码，粘贴进去登录失败，
     * 还以为是自己密码错了，白白折腾一轮。
     */
    fun isTooLateToCopy(timestampSeconds: Long): Boolean =
        secondsRemaining(timestampSeconds) < COPY_CUTOFF_SECONDS

    companion object {
        /** 剩余多少秒以下禁止复制。 */
        const val COPY_CUTOFF_SECONDS = 5
    }
}

/**
 * OTP 列表的投影与操作。
 */
object OtpList {

    /** 把 payload 投影成列表行，已过滤墓碑、按 sortOrder 排序。 */
    fun rows(payload: VaultPayload): List<OtpRow> =
        payload.visibleOtpEntries().map { it.toRow() }

    fun OtpEntry.toRow(): OtpRow = OtpRow(
        id = id,
        issuer = issuer,
        account = account,
        secret = secret,
        algorithm = algorithm,
        digits = digits,
        period = period,
        sortOrder = sortOrder,
        pinned = pinned,
    )

    /**
     * 按 issuer / account 过滤。
     *
     * 大小写不敏感；空关键词返回全部。
     */
    fun filter(rows: List<OtpRow>, query: String): List<OtpRow> {
        val q = query.trim()
        if (q.isEmpty()) return rows
        return rows.filter {
            it.issuer.contains(q, ignoreCase = true) ||
                it.account.contains(q, ignoreCase = true)
        }
    }

    /**
     * 取一行当前该显示的状态。
     *
     * 这个函数的存在意义：把「能不能复制」的判断集中在一处。
     * 如果让 UI 各自算「剩余 < 5 秒」，迟早有人漏判。
     */
    fun stateOf(row: OtpRow, timestampSeconds: Long): OtpDisplayState {
        val remaining = row.secondsRemaining(timestampSeconds)
        val tooLate = row.isTooLateToCopy(timestampSeconds)
        return OtpDisplayState(
            code = row.code(timestampSeconds),
            secondsRemaining = remaining,
            progress = row.progress(timestampSeconds),
            copyEnabled = !tooLate,
        )
    }
}

/**
 * 一行 OTP 的完整展示状态。
 */
data class OtpDisplayState(
    val code: String,
    val secondsRemaining: Int,
    /** 0..1，环形进度。 */
    val progress: Float,
    /** false 时 UI 要把验证码画成灰色，且不响应点击。 */
    val copyEnabled: Boolean,
)

/**
 * 按关键词过滤 OTP 条目。
 *
 * 匹配 issuer / account，**大小写不敏感**。
 * 空关键词返回全部。
 *
 * 为什么不匹配 secret：密钥不该出现在界面上的任何交互里，
 * 连「搜到它」这件事都会让用户意识到它能被搜到。
 */
fun search(rows: List<OtpRow>, query: String): List<OtpRow> {
    val q = query.trim()
    if (q.isEmpty()) return rows
    return rows.filter { row ->
        row.issuer.contains(q, ignoreCase = true) ||
            row.account.contains(q, ignoreCase = true)
    }
}
