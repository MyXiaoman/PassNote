package vault.store

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UnlockThrottleTest {

    /** 可控时钟，避免测试真的等 30 秒。 */
    private class FakeClock {
        var current = 1_000_000L
        fun now(): Long = current
        fun advance(ms: Long) { current += ms }
    }

    @Test
    fun `前四次失败不冷却`() {
        val clock = FakeClock()
        val t = UnlockThrottle(now = clock::now)

        repeat(4) {
            val wait = t.recordFailure()
            assertEquals(0L, wait, "第 ${it + 1} 次失败不该冷却")
            assertTrue(t.canAttempt(), "第 ${it + 1} 次失败后仍可尝试")
        }
        assertEquals(4, t.failureCount())
    }

    @Test
    fun `第五次失败开始冷却 30 秒`() {
        val clock = FakeClock()
        val t = UnlockThrottle(now = clock::now)

        repeat(4) { t.recordFailure() }
        val wait = t.recordFailure()

        assertEquals(30L, wait)
        assertTrue(t.isCoolingDown())
        assertFalse(t.canAttempt())
        assertEquals(30L, t.remainingSeconds())
    }

    @Test
    fun `冷却时间按阶梯递增`() {
        val clock = FakeClock()
        val t = UnlockThrottle(now = clock::now)

        // 先消耗掉前 4 次
        repeat(4) { t.recordFailure() }

        // 第 5 次：30 秒
        assertEquals(30L, t.recordFailure())
        clock.advance(30_000)
        assertFalse(t.isCoolingDown())

        // 第 6 次：60 秒
        assertEquals(60L, t.recordFailure())
        clock.advance(60_000)

        // 第 7 次：120 秒
        assertEquals(120L, t.recordFailure())
        clock.advance(120_000)

        // 第 8 次：300 秒
        assertEquals(300L, t.recordFailure())
        clock.advance(300_000)

        // 第 9 次：仍然 300 秒（封顶）
        assertEquals(300L, t.recordFailure())
    }

    @Test
    fun `冷却期间 canAttempt 为 false`() {
        val clock = FakeClock()
        val t = UnlockThrottle(now = clock::now)
        repeat(5) { t.recordFailure() }

        assertFalse(t.canAttempt())
        clock.advance(29_999)
        assertFalse(t.canAttempt(), "差 1 毫秒仍在冷却")
        clock.advance(1)
        assertTrue(t.canAttempt(), "满 30 秒后解除")
    }

    @Test
    fun `成功后清零`() {
        val clock = FakeClock()
        val t = UnlockThrottle(now = clock::now)

        repeat(3) { t.recordFailure() }
        assertEquals(3, t.failureCount())

        t.reset()

        assertEquals(0, t.failureCount())
        assertTrue(t.canAttempt())
        assertNull(t.message())
    }

    @Test
    fun `冷却中 reset 也能立即解除`() {
        val clock = FakeClock()
        val t = UnlockThrottle(now = clock::now)
        repeat(5) { t.recordFailure() }
        assertTrue(t.isCoolingDown())

        t.reset()

        assertFalse(t.isCoolingDown())
        assertTrue(t.canAttempt())
    }

    @Test
    fun `提示文案逐次递减剩余次数`() {
        val clock = FakeClock()
        val t = UnlockThrottle(now = clock::now)

        t.recordFailure()
        assertEquals("主密码不正确，还可以试 4 次", t.message())

        t.recordFailure()
        assertEquals("主密码不正确，还可以试 3 次", t.message())

        repeat(3) { t.recordFailure() }
        // 第 5 次后进冷却
        assertTrue(t.message()?.contains("秒后再试") == true)
        assertTrue(t.message()?.contains("30") == true)
    }

    @Test
    fun `remainingSeconds 向上取整`() {
        val clock = FakeClock()
        val t = UnlockThrottle(now = clock::now)
        repeat(5) { t.recordFailure() }

        assertEquals(30L, t.remainingSeconds())
        clock.advance(500)
        assertEquals(30L, t.remainingSeconds(), "29.5 秒应显示 30")
        clock.advance(29_500)
        assertEquals(0L, t.remainingSeconds())
    }

    @Test
    fun `自定义阈值和阶梯`() {
        val clock = FakeClock()
        val t = UnlockThrottle(
            startAfter = 2,
            delaysMs = listOf(5_000L, 10_000L),
            now = clock::now,
        )

        assertEquals(0L, t.recordFailure())   // 第 1 次
        assertEquals(5L, t.recordFailure())    // 第 2 次 -> 5 秒
        clock.advance(5_000)
        assertEquals(10L, t.recordFailure())   // 第 3 次 -> 10 秒
        clock.advance(10_000)
        assertEquals(10L, t.recordFailure())   // 第 4 次 -> 封顶 10 秒
    }

    @Test
    fun `重新构造后计数清零（模拟重启程序）`() {
        val clock = FakeClock()
        val t1 = UnlockThrottle(now = clock::now)
        repeat(5) { t1.recordFailure() }
        assertTrue(t1.isCoolingDown())

        // 模拟重启：新实例
        val t2 = UnlockThrottle(now = clock::now)
        assertEquals(0, t2.failureCount())
        assertTrue(t2.canAttempt(), "重启后应该能重新尝试（防止把自己永久锁死）")
    }
}
