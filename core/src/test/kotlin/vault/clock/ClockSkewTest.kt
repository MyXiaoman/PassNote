package vault.clock

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 时间偏差检测。
 *
 * 这个功能不正会「什么都不显示」，正错了会「每次进来都报错」——
 * 后者更烦人，所以边界要测严。
 */
class ClockSkewTest {

    private val server = 1_800_000_000L

    @Test
    fun `完全同步时不报警`() {
        val st = ClockSkew.fromServerTime(server, server)
        assertTrue(st is ClockSkew.Status.Ok)
        assertEquals(0L, (st as ClockSkew.Status.Ok).skewSeconds)
    }

    @Test
    fun `30 秒以内不报警`() {
        // 边界：正好 30 秒 —— 不算超（> 才报）
        assertTrue(ClockSkew.fromServerTime(server, server + 30) is ClockSkew.Status.Ok)
        assertTrue(ClockSkew.fromServerTime(server, server - 30) is ClockSkew.Status.Ok)
        assertTrue(ClockSkew.fromServerTime(server, server + 29) is ClockSkew.Status.Ok)
    }

    @Test
    fun `超过 30 秒报警`() {
        val fast = ClockSkew.fromServerTime(server, server + 31)
        assertTrue(fast is ClockSkew.Status.Warn)
        assertEquals(31L, (fast as ClockSkew.Status.Warn).skewSeconds)

        val slow = ClockSkew.fromServerTime(server, server - 31)
        assertTrue(slow is ClockSkew.Status.Warn)
        assertEquals(-31L, (slow as ClockSkew.Status.Warn).skewSeconds)
    }

    @Test
    fun `服务器时间无效时返回 Unknown`() {
        assertTrue(ClockSkew.fromServerTime(0, server) is ClockSkew.Status.Unknown)
        assertTrue(ClockSkew.fromServerTime(-1, server) is ClockSkew.Status.Unknown)
    }

    @Test
    fun `Unknown 和 Ok 不产生提示文字`() {
        assertNull(ClockSkew.message(ClockSkew.Status.Unknown))
        assertNull(ClockSkew.message(ClockSkew.Status.Ok(5)))
    }

    @Test
    fun `提示文字说清方向和动作`() {
        // 本地快
        val fast = ClockSkew.message(ClockSkew.Status.Warn(125))
        assertTrue(fast != null)
        assertTrue(fast.contains("快"), "应说明本地更快：$fast")
        assertTrue(fast.contains("2 分 5 秒"), "应给出人话的时长：$fast")
        assertTrue(fast.contains("校准"), "应告诉用户怎么做：$fast")

        // 本地慢
        val slow = ClockSkew.message(ClockSkew.Status.Warn(-45))
        assertTrue(slow != null)
        assertTrue(slow.contains("慢"), "应说明本地更慢：$slow")
        assertTrue(slow.contains("45 秒"), "应给出时长：$slow")
    }

    @Test
    fun `不到一分钟时不显示分钟部分`() {
        val msg = ClockSkew.message(ClockSkew.Status.Warn(45))
        assertTrue(msg != null)
        assertTrue(!msg.contains("0 分"), "45 秒不该显示成「0 分 45 秒」：$msg")
    }
}
