package vault.clipboard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 剪贴板守卫：定时清除 + 清除前校验。
 */
class ClipboardGuardTest {

    /** 假剪贴板。 */
    private class FakeClipboard : ClipboardPort {
        var content: String? = null
        var writeCount = 0
        var clearCount = 0

        /**
         * 模拟「读剪贴板失败」——和「剪贴板是空的」是两回事。
         *
         * `read()` 的契约里两者都返回 null，但语义不同：
         *   - 空：用户或系统清掉了，我们不必再清
         *   - 失败：读不到，内容可能还在（密码可能还在！）
         *
         * 真实实现没法区分（Android/Windows 的 API 都给 null），
         * 所以 `ClipboardGuard` 的策略是「统一当失败处理」。
         * 这个 flag 只是让测试能表达两种场景。
         */
        var readFails = false

        override fun write(text: String) {
            content = text
            writeCount++
        }

        override fun read(): String? = if (readFails) null else content

        override fun clear() {
            content = null
            clearCount++
        }
    }

    /** 假时钟 + 手动触发的调度器。 */
    private class FakeTime {
        var current = 0L
        val pending = mutableListOf<Pair<Long, () -> Unit>>()

        fun advance(ms: Long) {
            current += ms
        }

        /** 触发所有到期的任务。 */
        fun fireAll() {
            val tasks = pending.toList()
            pending.clear()
            tasks.forEach { (_, action) -> action() }
        }
    }

    private fun rig(clearAfterMs: Long = 30_000): Triple<ClipboardGuard, FakeClipboard, FakeTime> {
        val clip = FakeClipboard()
        val time = FakeTime()
        val guard = ClipboardGuard(
            port = clip,
            clearAfterMs = clearAfterMs,
            now = { time.current },
            scheduler = { delay, action -> time.pending += delay to action },
        )
        return Triple(guard, clip, time)
    }

    @Test
    fun `复制后内容进入剪贴板`() {
        val (guard, clip, _) = rig()
        guard.copySensitive("my-secret")
        assertEquals("my-secret", clip.content)
    }

    @Test
    fun `到点后自动清除`() {
        val (guard, clip, time) = rig()
        guard.copySensitive("my-secret")
        assertNotNull(clip.content)

        time.advance(30_000)
        time.fireAll()

        assertNull(clip.content, "30 秒后应自动清空")
        assertEquals(1, clip.clearCount)
    }

    @Test
    fun `用户中途复制别的内容时 不清除`() {
        val (guard, clip, time) = rig()
        guard.copySensitive("my-secret")

        // 用户在 10 秒后复制了别的东西
        clip.content = "用户自己复制的重要内容"

        time.advance(30_000)
        time.fireAll()

        assertEquals(
            "用户自己复制的重要内容", clip.content,
            "不能因为我们的定时器到期就把用户的新内容删了"
        )
        assertEquals(0, clip.clearCount, "不该调用 clear")
    }

    @Test
    fun `剪贴板已被清空时 再清一次也无害`() {
        // 这原来是「用户清空后我们不重复清」，断言 clearCount == 0。
        //
        // 但那是**基于「读不到就不清」的旧策略**。现在读不到（含「已空」）
        // 一律调 clear()，因为真实场景下**无法区分**「用户清空了」
        // 和「剪贴板被占用读不到」——而后者意味着密码可能还在。
        //
        // 重复 clear 一个已经空的剪贴板没有副作用（只是多一次系统调用），
        // 所以这个代价可以接受。
        val (guard, clip, time) = rig()
        guard.copySensitive("secret")
        clip.content = null      // 用户或系统清掉了

        time.advance(30_000)
        time.fireAll()

        assertTrue(
            clip.clearCount >= 1,
            "读不到内容时一律尝试清除——无法区分「已空」和「被占用」，" +
                "而后者意味着密码可能还在。多清一次空的没有副作用。",
        )
        assertNull(guard.remainingMs())
    }

    @Test
    fun `剩余时间正确`() {
        val (guard, _, time) = rig()
        assertNull(guard.remainingMs(), "没复制过时应为 null")

        guard.copySensitive("x")
        assertEquals(30_000, guard.remainingMs())

        time.advance(10_000)
        assertEquals(20_000, guard.remainingMs())

        time.advance(50_000)
        assertEquals(0, guard.remainingMs(), "过期后归零，不能出现负数")
    }

    @Test
    fun `isStillOurs 正确判断`() {
        val (guard, clip, _) = rig()
        guard.copySensitive("secret")
        assertTrue(guard.isStillOurs())

        clip.content = "别的东西"
        assertFalse(guard.isStillOurs())

        clip.content = null
        assertFalse(guard.isStillOurs())
    }

    @Test
    fun `连续复制两次只安排一个清除任务`() {
        val (guard, clip, time) = rig()
        guard.copySensitive("first")
        guard.copySensitive("second")

        assertEquals("second", clip.content)
        assertEquals(1, time.pending.size, "不该堆积多个定时任务")

        time.advance(30_000)
        time.fireAll()
        assertNull(clip.content)
    }

    @Test
    fun `手动清除立刻生效`() {
        val (guard, clip, _) = rig()
        guard.copySensitive("secret")
        guard.clearNow()
        assertNull(clip.content)
    }

    @Test
    fun `没复制过时调用清除是空操作`() {
        val (guard, clip, _) = rig()
        guard.clearIfStillOurs()
        assertEquals(0, clip.clearCount)
    }

    @Test
    fun `读剪贴板失败时仍然清除`() {
        // 这条防的是「读不到就不清了」——
        // 密码会一直留在剪贴板里，任何程序都能读。
        val (guard, clip, time) = rig()

        guard.copySensitive("hunter2")
        assertEquals("hunter2", clip.content)

        // 模拟剪贴板被占用：写进去了，但读不出来
        clip.readFails = true

        time.advance(30_001)
        time.fireAll()

        assertTrue(
            clip.clearCount > 0,
            "读失败时也必须调用 clear()——否则密码会一直留在剪贴板。实际 clearCount=${clip.clearCount}",
        )
        assertNull(guard.remainingMs(), "清除后不该还有待清除内容")
    }

    @Test
    fun `读失败清除后 后续复制仍能正常工作`() {
        val (guard, clip, time) = rig()

        guard.copySensitive("first")
        clip.readFails = true
        time.advance(30_001)
        time.fireAll()

        // 恢复正常后，再复制一次应该照常工作
        clip.readFails = false
        guard.copySensitive("second")
        assertEquals("second", clip.content)
        assertNotNull(guard.remainingMs())
    }

    @Test
    fun `清除后剩余时间为 null`() {
        val (guard, _, time) = rig()
        guard.copySensitive("secret")
        time.advance(30_000)
        time.fireAll()
        assertNull(guard.remainingMs(), "清完之后不该还显示倒计时")
    }

    @Test
    fun `默认 30 秒`() {
        val clip = FakeClipboard()
        var scheduled: Long = -1
        val guard = ClipboardGuard(
            port = clip,
            now = { 0L },
            scheduler = { delay, _ -> scheduled = delay },
        )
        guard.copySensitive("x")
        assertEquals(30_000L, scheduled, "规格要求 30 秒")
    }
}
