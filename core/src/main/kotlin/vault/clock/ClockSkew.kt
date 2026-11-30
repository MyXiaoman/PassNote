package vault.clock

/**
 * 服务器时间与本地时间的偏差检测。
 *
 * ### 为什么需要这个
 *
 * TOTP 验证码是「当前时间 + 密钥」算出来的。**系统时间不准 → 验证码必然错**
 * ——这是 OTP 类应用最常见的故障，而且用户会以为是软件坏了，
 * 不会想到去看系统时间。
 *
 * ### 只提示，不自动修正
 *
 * 这个类**只负责测出来偏差多少**，绝不自动改本地时间。
 * 自动改时间是越权操作：可能影响用户的其他程序、
 * 甚至破坏系统里别的东西的证书校验。
 *
 * ### 怎么拿到服务器时间
 *
 * WebDAV 的响应头里有 `Date`（RFC 7231 规定每个响应都该带）。
 * 拿它和本地时间比，就够了——精度到秒，对 30 秒的 TOTP 周期足够。
 */
object ClockSkew {

    /**
     * 超过这个秒数就认为「可能影响 TOTP」。
     *
     * 30 秒是一个 TOTP 周期。偏差接近一个周期时，用户输入验证码的
     * 那几秒里它可能刚好跳变，导致「明明是对的却总失败」。
     */
    const val WARN_THRESHOLD_SECONDS: Long = 30

    /**
     * 偏差的判定结果。
     */
    sealed class Status {
        /** 偏差在容忍范围内，或者根本没法测（没配同步）。 */
        data object Unknown : Status()

        /** 偏差在 30 秒以内。 */
        data class Ok(val skewSeconds: Long) : Status()

        /**
         * 偏差超过 30 秒。
         *
         * @param skewSeconds 正数 = 本地比服务器**快**；负数 = 本地比服务器**慢**
         */
        data class Warn(val skewSeconds: Long) : Status()
    }

    /**
     * 从服务器返回的 Date 值算偏差。
     *
     * @param serverEpochSeconds 服务器 Date 头解析出的 Unix 秒
     * @param localEpochSeconds 本地当前的 Unix 秒
     */
    fun fromServerTime(serverEpochSeconds: Long, localEpochSeconds: Long): Status {
        if (serverEpochSeconds <= 0L) return Status.Unknown
        val skew = localEpochSeconds - serverEpochSeconds
        return if (kotlin.math.abs(skew) > WARN_THRESHOLD_SECONDS) {
            Status.Warn(skew)
        } else {
            Status.Ok(skew)
        }
    }

    /**
     * 把偏差变成一句给用户看的话。
     *
     * 重点不是「差了多少」，是**该怎么做**。所以两种情况都说了
     * 方向（快了还是慢了）和动作（调系统时间）。
     */
    fun message(status: Status): String? = when (status) {
        is Status.Unknown, is Status.Ok -> null
        is Status.Warn -> {
            val abs = kotlin.math.abs(status.skewSeconds)
            val direction = if (status.skewSeconds > 0) "快" else "慢"
            val minutes = abs / 60
            val rest = abs % 60
            val human = if (minutes > 0) "${minutes} 分 ${rest} 秒" else "${rest} 秒"
            "本机时间比服务器${direction} ${human}，验证码可能不对。请校准系统时间。"
        }
    }
}
