package vault.ui

import vault.clipboard.ClipboardGuard
import vault.clipboard.ClipboardPort
import vault.edit.PasswordEditor
import vault.model.VaultPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 列表投影、搜索、行内复制。
 */
class RowUiTest {

    private class FakeClipboard : ClipboardPort {
        var content: String? = null
        override fun write(text: String) { content = text }
        override fun read(): String? = content
        override fun clear() { content = null }
    }

    private fun payload(): VaultPayload {
        var p = VaultPayload()
        p = (PasswordEditor.create(
            p, title = "GitHub", username = "me@gh.com", password = "gh-pass",
            url = "https://github.com/login", tags = listOf("工作"),
        ) as vault.edit.EditResult.Success).payload
        p = (PasswordEditor.create(
            p, title = "家里 WiFi", password = "wifi-pass",
        ) as vault.edit.EditResult.Success).payload
        p = (PasswordEditor.create(
            p, title = "Google", username = "me@gmail.com", password = "g-pass",
            url = "https://www.google.com", tags = listOf("个人"),
        ) as vault.edit.EditResult.Success).payload
        return p
    }

    // ---------------------------------------------------------- 投影

    @Test
    fun `投影出的行不含密码字段`() {
        val rows = RowProjector.project(payload())
        assertEquals(3, rows.size)
        // PasswordRow 类型里根本没有 password 字段，这条是类型层面的保证；
        // 这里再确认一下序列化后也不会漏出来
        val text = rows.toString()
        assertTrue("gh-pass" !in text, "投影结果不该含密码：$text")
        assertTrue("wifi-pass" !in text)
    }

    @Test
    fun `投影去掉已删除记录`() {
        var p = payload()
        val id = p.visiblePasswords().first().id
        p = (PasswordEditor.delete(p, id) as vault.edit.EditResult.Success).payload

        val rows = RowProjector.project(p)
        assertEquals(2, rows.size, "墓碑不该出现在列表里")
    }

    @Test
    fun `host 从 URL 提取并去掉 www`() {
        assertEquals("github.com", RowProjector.hostOf("https://github.com/login"))
        assertEquals("google.com", RowProjector.hostOf("https://www.google.com"))
    }

    @Test
    fun `非法 URL 不抛异常`() {
        assertNull(RowProjector.hostOf(null))
        assertNull(RowProjector.hostOf(""))
        assertNull(RowProjector.hostOf("   "))
        // 不合法的 URL 应返回某种可用结果，但不能崩
        runCatching { RowProjector.hostOf("这不是一个URL") }.getOrThrow()
    }

    @Test
    fun `无账号时显示占位文案`() {
        val rows = RowProjector.project(payload())
        val wifi = rows.first { it.title == "家里 WiFi" }
        assertEquals("（无账号）", wifi.displayUsername)
    }

    // ---------------------------------------------------------- 搜索

    @Test
    fun `空关键词返回全部`() {
        val rows = RowProjector.project(payload())
        assertEquals(3, RowSearch.filter(rows, "").size)
        assertEquals(3, RowSearch.filter(rows, "   ").size)
    }

    @Test
    fun `按标题搜索`() {
        val rows = RowProjector.project(payload())
        val r = RowSearch.filter(rows, "GitHub")
        assertEquals(1, r.size)
        assertEquals("GitHub", r[0].title)
    }

    @Test
    fun `搜索不区分大小写`() {
        val rows = RowProjector.project(payload())
        assertEquals(1, RowSearch.filter(rows, "github").size)
        assertEquals(1, RowSearch.filter(rows, "GITHUB").size)
    }

    @Test
    fun `按账号搜索`() {
        val rows = RowProjector.project(payload())
        assertEquals(1, RowSearch.filter(rows, "me@gh.com").size)
        assertEquals(1, RowSearch.filter(rows, "me@gmail.com").size)
        // 只搜 "me@" 能同时命中两条有账号的记录
        assertEquals(2, RowSearch.filter(rows, "me@").size)
    }

    @Test
    fun `按标签搜索`() {
        val rows = RowProjector.project(payload())
        val r = RowSearch.filter(rows, "工作")
        assertEquals(1, r.size)
        assertEquals("GitHub", r[0].title)
    }

    @Test
    fun `按主机名搜索`() {
        val rows = RowProjector.project(payload())
        assertEquals(1, RowSearch.filter(rows, "google").size)
    }

    @Test
    fun `无匹配返回空`() {
        val rows = RowProjector.project(payload())
        assertTrue(RowSearch.filter(rows, "zzzz不存在").isEmpty())
    }

    @Test
    fun `高亮能定位匹配片段`() {
        val h = RowSearch.highlight("GitHub Login", "hub")
        assertNotNull(h)
        assertEquals("Git", h.first)
        assertEquals("Hub", h.second)
        assertEquals(" Login", h.third)
    }

    @Test
    fun `高亮大小写不敏感但保留原文大小写`() {
        val h = RowSearch.highlight("GitHub", "github")
        assertNotNull(h)
        assertEquals("GitHub", h.second, "高亮应保留原文写法")
    }

    @Test
    fun `无匹配时高亮返回 null`() {
        assertNull(RowSearch.highlight("GitHub", "zzz"))
        assertNull(RowSearch.highlight("GitHub", ""))
    }

    // ---------------------------------------------------------- 行内复制

    @Test
    fun `复制密码进剪贴板`() {
        val clip = FakeClipboard()
        val guard = ClipboardGuard(clip, now = { 0L }, scheduler = { _, _ -> })
        val actions = RowActions(guard)

        val p = payload()
        val id = p.visiblePasswords().first { it.title == "GitHub" }.id
        val r = actions.copyPassword(p, id)

        assertTrue(r is RowActionResult.Copied)
        assertEquals("gh-pass", clip.content)
        assertTrue((r as RowActionResult.Copied).message.contains("30 秒"))
    }

    @Test
    fun `复制账号进剪贴板`() {
        val clip = FakeClipboard()
        val guard = ClipboardGuard(clip, now = { 0L }, scheduler = { _, _ -> })
        val actions = RowActions(guard)

        val p = payload()
        val id = p.visiblePasswords().first { it.title == "GitHub" }.id
        val r = actions.copyUsername(p, id)

        assertTrue(r is RowActionResult.Copied)
        assertEquals("me@gh.com", clip.content)
    }

    @Test
    fun `复制空密码给出明确失败`() {
        val clip = FakeClipboard()
        val guard = ClipboardGuard(clip, now = { 0L }, scheduler = { _, _ -> })
        val actions = RowActions(guard)

        var p = VaultPayload()
        p = (PasswordEditor.create(p, title = "只有备注", notes = "x") as vault.edit.EditResult.Success).payload
        val id = p.visiblePasswords().first().id

        val r = actions.copyPassword(p, id)
        assertTrue(r is RowActionResult.Failure)
        assertTrue((r as RowActionResult.Failure).reason.contains("没有密码"))
        assertNull(clip.content, "失败时不该往剪贴板写任何东西")
    }

    @Test
    fun `复制不存在的记录给出失败`() {
        val clip = FakeClipboard()
        val guard = ClipboardGuard(clip, now = { 0L }, scheduler = { _, _ -> })
        val actions = RowActions(guard)

        val r = actions.copyPassword(payload(), "不存在")
        assertTrue(r is RowActionResult.Failure)
        assertNull(clip.content)
    }

    @Test
    fun `复制已删除的记录给出失败`() {
        val clip = FakeClipboard()
        val guard = ClipboardGuard(clip, now = { 0L }, scheduler = { _, _ -> })
        val actions = RowActions(guard)

        var p = payload()
        val id = p.visiblePasswords().first().id
        p = (PasswordEditor.delete(p, id) as vault.edit.EditResult.Success).payload

        val r = actions.copyPassword(p, id)
        assertTrue(r is RowActionResult.Failure)
        assertNull(clip.content, "墓碑记录的密码不该还能复制出来")
    }

    @Test
    fun `长按密码按钮返回编辑意图`() {
        val clip = FakeClipboard()
        val guard = ClipboardGuard(clip, now = { 0L }, scheduler = { _, _ -> })
        val actions = RowActions(guard)

        val p = payload()
        val id = p.visiblePasswords().first().id
        val r = actions.editIntent(p, id)

        assertTrue(r is RowActionResult.NavigateToEdit)
        assertEquals(id, (r as RowActionResult.NavigateToEdit).id)
        assertNull(clip.content, "进编辑不该碰剪贴板")
    }

    @Test
    fun `行内改名生效`() {
        val clip = FakeClipboard()
        val guard = ClipboardGuard(clip, now = { 0L }, scheduler = { _, _ -> })
        val actions = RowActions(guard)

        val p = payload()
        val id = p.visiblePasswords().first { it.title == "GitHub" }.id
        val (editResult, _) = actions.renameInline(p, id, "GitHub 工作号")

        assertTrue(editResult is vault.edit.EditResult.Success)
        val newP = (editResult as vault.edit.EditResult.Success).payload
        assertEquals("GitHub 工作号", newP.passwordById(id)!!.title)
        assertEquals(2, newP.passwordById(id)!!.version, "改名必须递增版本")
    }

    @Test
    fun `行内改名为空被拒绝`() {
        val clip = FakeClipboard()
        val guard = ClipboardGuard(clip, now = { 0L }, scheduler = { _, _ -> })
        val actions = RowActions(guard)

        val p = payload()
        val id = p.visiblePasswords().first().id
        val (editResult, actionResult) = actions.renameInline(p, id, "   ")

        assertTrue(editResult is vault.edit.EditResult.Invalid)
        assertTrue(actionResult is RowActionResult.Failure)
    }
}
