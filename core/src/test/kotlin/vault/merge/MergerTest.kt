package vault.merge

import vault.model.PasswordEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 记录级合并的基础规则。
 */
class MergerTest {

    private fun e(
        id: String,
        version: Long,
        title: String = "T",
        deleted: Boolean = false,
        notes: String? = null,
    ) = PasswordEntry(
        id = id,
        version = version,
        title = title,
        deleted = deleted,
        notes = notes,
    )

    private val merger = Merger<PasswordEntry>()

    private fun merge(
        local: List<PasswordEntry>,
        remote: List<PasswordEntry>,
        now: Long = 1000L,
    ) = merger.merge(
        local = local,
        remote = remote,
        now = now,
        recreate = { x, newId -> x.copy(id = newId) },
        contentEquals = { a, b -> a.title == b.title && a.deleted == b.deleted && a.notes == b.notes },
    )

    @Test
    fun `两边都空结果为空`() {
        val r = merge(emptyList(), emptyList())
        assertEquals(0, r.merged.size)
        assertFalse(r.hasConflict)
    }

    @Test
    fun `只在本地有我保留`() {
        val r = merge(listOf(e("a", 1)), emptyList())
        assertEquals(1, r.merged.size)
        assertEquals("a", r.merged[0].id)
    }

    @Test
    fun `只在远端有也保留`() {
        val r = merge(emptyList(), listOf(e("b", 1)))
        assertEquals(1, r.merged.size)
        assertEquals("b", r.merged[0].id)
    }

    @Test
    fun `两边不同记录都保留`() {
        val r = merge(listOf(e("a", 1)), listOf(e("b", 1)))
        assertEquals(2, r.merged.size)
        assertEquals(setOf("a", "b"), r.merged.map { it.id }.toSet())
    }

    @Test
    fun `版本大的胜出`() {
        val r = merge(
            local = listOf(e("a", 5, title = "本地版")),
            remote = listOf(e("a", 3, title = "远端旧版")),
        )
        assertEquals(1, r.merged.size)
        assertEquals("本地版", r.merged[0].title)
        assertFalse(r.hasConflict)
    }

    @Test
    fun `远端版本更大时远端胜出`() {
        val r = merge(
            local = listOf(e("a", 2, title = "本地旧版")),
            remote = listOf(e("a", 6, title = "远端新版")),
        )
        assertEquals("远端新版", r.merged[0].title)
    }

    @Test
    fun `版本相同且内容相同无冲突`() {
        val r = merge(
            local = listOf(e("a", 3, title = "一样")),
            remote = listOf(e("a", 3, title = "一样")),
        )
        assertEquals(1, r.merged.size)
        assertFalse(r.hasConflict)
    }

    @Test
    fun `版本相同但内容不同判为冲突`() {
        val r = merge(
            local = listOf(e("a", 3, title = "本地写法")),
            remote = listOf(e("a", 3, title = "远端写法")),
        )
        assertTrue(r.hasConflict, "同版本不同内容必须判冲突")
        assertEquals(1, r.conflicts.size)
    }

    @Test
    fun `冲突时两条都保留 不丢任何一方`() {
        val r = merge(
            local = listOf(e("a", 3, title = "本地写法")),
            remote = listOf(e("a", 3, title = "远端写法")),
        )
        assertEquals(2, r.merged.size, "冲突时合并结果应包含两条")
        val titles = r.merged.map { it.title }.toSet()
        assertEquals(setOf("本地写法", "远端写法"), titles, "两边的正文都要在")
    }

    @Test
    fun `冲突时本地保留原 id 远端换新 id`() {
        val r = merge(
            local = listOf(e("a", 3, title = "本地")),
            remote = listOf(e("a", 3, title = "远端")),
            now = 9999L,
        )
        val ids = r.merged.map { it.id }
        assertTrue("a" in ids, "本地应保留原 id")
        assertTrue(ids.any { it.startsWith("a-conflict-") }, "远端应换到冲突 id，实际：$ids")
        assertTrue("a-conflict-9999" in ids, "冲突 id 应含时间戳")
    }

    @Test
    fun `冲突 id 不会与已有记录撞车`() {
        val r = merge(
            local = listOf(
                e("a", 3, title = "本地"),
                e("a-conflict-1000", 1, title = "已存在的同名记录"),
            ),
            remote = listOf(e("a", 3, title = "远端")),
            now = 1000L,
        )
        val ids = r.merged.map { it.id }
        assertEquals(ids.size, ids.toSet().size, "合并结果里 id 必须唯一，实际：$ids")
    }

    @Test
    fun `墓碑在版本更高时胜出 删除生效`() {
        val r = merge(
            local = listOf(e("a", 5, title = "T", deleted = true)),
            remote = listOf(e("a", 2, title = "T", deleted = false)),
        )
        assertTrue(r.merged[0].deleted, "版本更高的墓碑应生效")
    }

    @Test
    fun `墓碑版本低时被覆盖 记录复活`() {
        val r = merge(
            local = listOf(e("a", 2, title = "T", deleted = true)),
            remote = listOf(e("a", 5, title = "T", deleted = false)),
        )
        assertFalse(r.merged[0].deleted, "版本更高的非墓碑应覆盖旧墓碑")
    }

    @Test
    fun `同版本一个墓碑一个正常 判为冲突`() {
        val r = merge(
            local = listOf(e("a", 4, title = "T", deleted = true)),
            remote = listOf(e("a", 4, title = "T", deleted = false)),
        )
        assertTrue(r.hasConflict, "同版本下删除与否不同，应判冲突而不是猜")
        assertEquals(2, r.merged.size)
    }

    @Test
    fun `只看版本号 不看更新时间`() {
        // 本地 updatedAt 更晚，但 version 更小 —— 应该远端胜
        val local = PasswordEntry(id = "a", version = 1, updatedAt = 9_999_999L, title = "本地")
        val remote = PasswordEntry(id = "a", version = 2, updatedAt = 1L, title = "远端")

        val r = merge(listOf(local), listOf(remote))
        assertEquals("远端", r.merged[0].title, "冲突判定只能看 version，不能看 updatedAt")
    }

    @Test
    fun `多条混合场景`() {
        val r = merge(
            local = listOf(
                e("only-local", 1),
                e("both", 5, title = "本地更新"),
                e("tie", 2, title = "本地平手"),
                e("deleted-local", 3, title = "X", deleted = true),
            ),
            remote = listOf(
                e("only-remote", 1),
                e("both", 3, title = "远端旧"),
                e("tie", 2, title = "远端平手"),
                e("deleted-remote", 7, title = "Y", deleted = true),
            ),
        )
        val ids = r.merged.map { it.id }
        assertTrue("only-local" in ids)
        assertTrue("only-remote" in ids)
        assertEquals("本地更新", r.merged.first { it.id == "both" }.title)
        assertTrue("deleted-remote" in ids, "远端独有的墓碑也要保留")
        assertEquals(1, r.conflicts.size, "只有 tie 这一条该判冲突")
        // 本地 4 条 + 远端独有 2 条（only-remote / deleted-remote）+ 1 条冲突副本（both 与 tie 各一条，tie 算副本）
        assertEquals(7, r.merged.size, "6 条基础记录 + 1 条冲突副本")
    }
}
