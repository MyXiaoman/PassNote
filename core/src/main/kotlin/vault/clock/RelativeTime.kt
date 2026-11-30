package vault.clock

/**
 * 把时间戳变成「5 分钟前」这种相对说法。
 *
 * ### 为什么不用 java.time
 *
 * core 是 common 模块，只依赖 Kotlin 标准库，没有 `java.time`
 * （安卓 API 26+ 有，但桌面端打包后反而多一层不确定）。
 * 这个需求又极简单——差值换算而已，手写更可控。
 *
 * ### 为什么只到「天」不到「周/月」
 *
 * 密码库的同步频率是「天」级。说「3 天前」有意义，
 * 说「2 周前」就模糊了——那时用户该直接看具体日期。
 * 所以超过 30 天就显示日期。
 */
object RelativeTime {

    /**
     * @param atMillis 目标时间戳（毫秒）
     * @param nowMillis 当前时间（供测试注入）
     * @return 「刚刚」「5 分钟前」「3 小时前」「2 天前」「2026-11-01」
     */
    fun format(atMillis: Long, nowMillis: Long = nowMillis()): String {
        if (atMillis <= 0L) return "从未"

        val diff = nowMillis - atMillis
        // 未来时间（设备时钟被改过）当成「刚刚」，别显示「-5 分钟前」
        if (diff < 0L) return "刚刚"

        val seconds = diff / 1000
        if (seconds < 60) return "刚刚"

        val minutes = seconds / 60
        if (minutes < 60) return "$minutes 分钟前"

        val hours = minutes / 60
        if (hours < 24) return "$hours 小时前"

        val days = hours / 24
        if (days < 30) return "$days 天前"

        return dateOf(atMillis)
    }

    /**
     * 从时间戳取出**本地时区**的日期串（YYYY-MM-DD）。
     *
     * ### 为什么不能用 UTC
     *
     * 原来这里是 `atMillis / 86_400_000L` 直接取整 —— 那是 **UTC 天数**。
     * 东八区用户在 00:00–08:00 这段看，UTC 那边还停在昨天，
     * 于是「今天删的」「昨天改的」这类相对日期会**整体差一天**。
     *
     * 修法：先加上本地时区偏移，再按天数算。
     *
     * ### 为什么不用 java.time
     *
     * core 是双端共用模块。虽然现在两端都能用 java.time，
     * 但这个文件的初衷是「不依赖任何时间库」（见上面 civil from days 的注释），
     * 保留这个性质更容易测。
     */
    fun dateOf(atMillis: Long): String {
        // 本地时区相对 UTC 的偏移（毫秒）。夏令时切换日会略有不同，
        // 但「相对日期」这个用途下精确到天足够。
        val offset = java.util.TimeZone.getDefault().getOffset(atMillis).toLong()
        val days = (atMillis + offset) / 86_400_000L
        // 用「civil from days」算法换算，不依赖任何时间库。
        // 参考 Howard Hinnant 的 date algorithms（公有领域）。
        val z = days + 719_468
        val era = (if (z >= 0) z else z - 146_096) / 146_097
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        val y = yoe + era * 400
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = doy - (153 * mp + 2) / 5 + 1
        val m = if (mp < 10) mp + 3 else mp - 9
        val year = if (m <= 2) y + 1 else y

        fun pad(v: Long): String = if (v < 10) "0$v" else "$v"
        return "$year-${pad(m)}-${pad(d)}"
    }

    /** 当前时间。抽成函数是为了测试能注入。 */
    fun nowMillis(): Long = System.currentTimeMillis()
}
