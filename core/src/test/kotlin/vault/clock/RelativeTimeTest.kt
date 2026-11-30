package vault.clock

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 相对时间的换算。
 *
 * 这个函数的错法很隐蔽——「差 8 小时」可能被显示成「8 天前」，
 * 用户不会报错，只会觉得同步坏了。所以边界都要测。
 */
class RelativeTimeTest {

    private val now = 1_800_000_000_000L  // 固定基准时刻

    @Test
    fun `0 时间戳显示从未`() {
        assertEquals("从未", RelativeTime.format(0L, now))
    }

    @Test
    fun `不到一分钟显示刚刚`() {
        assertEquals("刚刚", RelativeTime.format(now - 30_000, now))
        assertEquals("刚刚", RelativeTime.format(now - 59_000, now))
    }

    @Test
    fun `分钟级`() {
        assertEquals("1 分钟前", RelativeTime.format(now - 60_000, now))
        assertEquals("5 分钟前", RelativeTime.format(now - 5L * 60_000, now))
        assertEquals("59 分钟前", RelativeTime.format(now - 59L * 60_000, now))
    }

    @Test
    fun `小时级`() {
        assertEquals("1 小时前", RelativeTime.format(now - 3_600_000, now))
        assertEquals("23 小时前", RelativeTime.format(now - 23L * 3_600_000, now))
    }

    @Test
    fun `天级`() {
        assertEquals("1 天前", RelativeTime.format(now - 86_400_000, now))
        assertEquals("29 天前", RelativeTime.format(now - 29L * 86_400_000, now))
    }

    @Test
    fun `超过 30 天显示日期`() {
        val r = RelativeTime.format(now - 40L * 86_400_000, now)
        // 应该是 YYYY-MM-DD 形式
        assertEquals(10, r.length, "日期格式长度应为 10：$r")
        assertEquals('-', r[4])
        assertEquals('-', r[7])
    }

    @Test
    fun `未来时间显示刚刚而不是负数`() {
        // 设备时钟被改过、或时区问题导致 atMillis > now
        assertEquals("刚刚", RelativeTime.format(now + 5_000, now))
        assertEquals("刚刚", RelativeTime.format(now + 86_400_000, now))
    }

    @Test
    fun `日期换算按本地时区`() {
        // ### 为什么不写死期望值
        //
        // `dateOf` 现在按**本地时区**算（修了「UTC 差一天」的 bug）。
        // 写死 "2024-01-01" 这种断言在 UTC 机器上过、在东八区机器上挂，
        // 测试就成了「看你跑在哪」的随机数。
        //
        // 改成用 Calendar 独立算一遍期望值，和实现互相对照。
        fun expectLocal(ms: Long): String {
            val c = java.util.Calendar.getInstance()
            c.timeInMillis = ms
            return String.format(
                "%04d-%02d-%02d",
                c.get(java.util.Calendar.YEAR),
                c.get(java.util.Calendar.MONTH) + 1,
                c.get(java.util.Calendar.DAY_OF_MONTH),
            )
        }

        for (ms in listOf(1_704_067_200_000L, 0L, 1_795_737_600_000L)) {
            assertEquals(
                expectLocal(ms),
                RelativeTime.dateOf(ms),
                "dateOf($ms) 应该和本地时区算出来的一致",
            )
        }
    }

    @Test
    fun `本地时间凌晨不会被算成前一天`() {
        // 这是 bug 的直接回归：
        // 本地 2026-11-27 01:00（东八区）= UTC 2026-11-26 17:00
        // 旧的 UTC 实现会返回 "2026-11-26"，差一天。
        val cal = java.util.Calendar.getInstance()
        cal.set(2026, java.util.Calendar.NOVEMBER, 27, 1, 0, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        val ms = cal.timeInMillis

        assertEquals(
            "2026-11-27",
            RelativeTime.dateOf(ms),
            "本地凌晨 1 点应该算作当天，不能因为 UTC 还停在前一天就返回昨天",
        )
    }

    @Test
    fun `边界处不跳级`() {
        // 59 分钟 = 分钟级；60 分钟 = 小时级
        assertEquals("59 分钟前", RelativeTime.format(now - 59L * 60_000, now))
        assertEquals("1 小时前", RelativeTime.format(now - 60L * 60_000, now))

        // 23 小时 = 小时级；24 小时 = 天级
        assertEquals("23 小时前", RelativeTime.format(now - 23L * 3_600_000, now))
        assertEquals("1 天前", RelativeTime.format(now - 24 * 3_600_000, now))
    }
}
