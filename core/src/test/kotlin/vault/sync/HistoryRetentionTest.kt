package vault.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * history 目录清理的排序逻辑。
 *
 * `pruneHistory()` 本身依赖 WebDAV 客户端，没法单测。
 * 但它真正容易出错的只有「怎么判断哪份最旧」——
 * 这里把那段逻辑抽出来单独验证。
 */
class HistoryRetentionTest {

    /**
     * 按文件名降序排（= 从新到旧），保留前 keep 份。
     *
     * 这就是 `pruneHistory()` 里的核心逻辑。
     * 文件名里的时间戳是**定宽**的（yyyyMMdd-HHmmss），
     * 所以字符串排序等于时间排序，不用解析时间、
     * 也不用信服务器的 Last-Modified。
     */
    private fun pickToDelete(names: List<String>, keep: Int): List<String> {
        if (keep <= 0) return emptyList()
        val vaults = names
            .filter { it.endsWith(".db", ignoreCase = true) }
            .sortedDescending()
        return vaults.drop(keep)
    }

    @Test
    fun `保留最新的 N 份其余删掉`() {
        val names = listOf(
            "vault-20260101-000000.db",
            "vault-20260102-000000.db",
            "vault-20260103-000000.db",
            "vault-20260104-000000.db",
        )
        val del = pickToDelete(names, keep = 2)
        assertEquals(
            listOf("vault-20260102-000000.db", "vault-20260101-000000.db"),
            del.sortedDescending(),
            "应该删掉最旧的两份",
        )
    }

    @Test
    fun `数量不足时一份都不删`() {
        val names = listOf("vault-20260101-000000.db", "vault-20260102-000000.db")
        assertTrue(pickToDelete(names, keep = 5).isEmpty())
    }

    @Test
    fun `keep 为 0 时不清（关闭自动清理）`() {
        val names = listOf("a.db", "b.db", "c.db")
        assertTrue(
            pickToDelete(names, keep = 0).isEmpty(),
            "0 表示关闭，不能变成全删",
        )
    }

    @Test
    fun `只删 db 文件不碰其他东西`() {
        val names = listOf(
            "vault-20260101-000000.db",
            "vault-20260102-000000.db",
            "vault-20260103-000000.db",
            "readme.txt",
            "notes.md",
        )
        val del = pickToDelete(names, keep = 1)
        assertEquals(2, del.size)
        assertTrue(del.all { it.endsWith(".db") }, "不该删非 .db 文件")
        assertTrue("readme.txt" !in del)
    }

    @Test
    fun `跨年跨月也按时间排对`() {
        val names = listOf(
            "vault-20251231-235959.db",
            "vault-20260101-000001.db",
            "vault-20260228-120000.db",
        )
        val del = pickToDelete(names, keep = 1)
        assertEquals(2, del.size)
        // 保留的是 2026-02-28 那份
        assertTrue("vault-20260228-120000.db" !in del)
        assertTrue("vault-20251231-235959.db" in del)
    }

    @Test
    fun `同一天不同时刻也排对`() {
        val names = listOf(
            "vault-20260101-090000.db",
            "vault-20260101-120000.db",
            "vault-20260101-180000.db",
        )
        val del = pickToDelete(names, keep = 1)
        assertEquals(listOf("vault-20260101-120000.db", "vault-20260101-090000.db"), del.sortedDescending())
    }

    @Test
    fun `空目录不报错`() {
        assertTrue(pickToDelete(emptyList(), keep = 3).isEmpty())
    }
}
