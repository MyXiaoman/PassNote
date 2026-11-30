package vault.edit

import vault.model.VaultPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 密码记录的编辑操作。
 *
 * 重点验证「每次修改都必须递增版本号」——漏了会导致修改在同步时被静默覆盖。
 */
class PasswordEditorTest {

    private fun withOne(now: Long = 1000L): Pair<VaultPayload, String> {
        val r = PasswordEditor.create(
            VaultPayload(), title = "GitHub", username = "me", password = "pw", now = now,
        )
        val s = r as EditResult.Success
        return s.payload to s.entry.id
    }

    @Test
    fun `新建记录`() {
        val r = PasswordEditor.create(VaultPayload(), title = "GitHub")
        assertTrue(r is EditResult.Success)
        val e = (r as EditResult.Success).entry
        assertEquals("GitHub", e.title)
        assertEquals(1, e.version)
        assertEquals("", e.username)
        assertEquals("", e.password)
    }

    @Test
    fun `新建时名称前后空格会被去掉`() {
        val r = PasswordEditor.create(VaultPayload(), title = "  GitHub  ") as EditResult.Success
        assertEquals("GitHub", r.entry.title)
    }

    @Test
    fun `空名称被拒绝`() {
        assertTrue(PasswordEditor.create(VaultPayload(), title = "") is EditResult.Invalid)
        assertTrue(PasswordEditor.create(VaultPayload(), title = "   ") is EditResult.Invalid)
    }

    @Test
    fun `名称包含换行被拒绝`() {
        assertTrue(
            PasswordEditor.create(VaultPayload(), title = "第一行\n第二行") is EditResult.Invalid
        )
    }

    @Test
    fun `超长名称被拒绝`() {
        val long = "a".repeat(PasswordEditor.MAX_TITLE_LEN + 1)
        assertTrue(PasswordEditor.create(VaultPayload(), title = long) is EditResult.Invalid)
    }

    @Test
    fun `改名成功且版本递增`() {
        val (payload, id) = withOne(now = 1000L)
        val r = PasswordEditor.rename(payload, id, "新的名字", now = 2000L)
        assertTrue(r is EditResult.Success)
        val e = (r as EditResult.Success).entry
        assertEquals("新的名字", e.title)
        assertEquals(2, e.version, "改名必须递增版本号，否则同步会覆盖掉")
        assertEquals(2000L, e.updatedAt)
    }

    @Test
    fun `改名不会丢掉其他字段`() {
        val (payload, id) = withOne()
        val r = PasswordEditor.rename(payload, id, "新名") as EditResult.Success
        assertEquals("me", r.entry.username, "改名不该动账号")
        assertEquals("pw", r.entry.password, "改名不该动密码")
    }

    @Test
    fun `改不存在的记录返回 NotFound`() {
        val (payload, _) = withOne()
        val r = PasswordEditor.rename(payload, "不存在", "x")
        assertTrue(r is EditResult.NotFound)
    }

    @Test
    fun `改已删除的记录返回 NotFound`() {
        val (payload, id) = withOne()
        val deleted = PasswordEditor.delete(payload, id) as EditResult.Success
        val r = PasswordEditor.rename(deleted.payload, id, "x")
        assertTrue(r is EditResult.NotFound, "墓碑记录不该还能改")
    }

    @Test
    fun `备注可写可改可清空`() {
        val (p0, id) = withOne()

        val r1 = PasswordEditor.updateNotes(p0, id, "第一版备注", now = 2000L) as EditResult.Success
        assertEquals("第一版备注", r1.entry.notes)
        assertEquals(2, r1.entry.version)

        val r2 = PasswordEditor.updateNotes(r1.payload, id, "第二版", now = 3000L) as EditResult.Success
        assertEquals("第二版", r2.entry.notes)
        assertEquals(3, r2.entry.version)

        val r3 = PasswordEditor.updateNotes(r2.payload, id, null, now = 4000L) as EditResult.Success
        assertNull(r3.entry.notes, "传 null 应清空备注")
        assertEquals(4, r3.entry.version)
    }

    @Test
    fun `空字符串备注会被存成 null`() {
        val (p0, id) = withOne()
        val r = PasswordEditor.updateNotes(p0, id, "") as EditResult.Success
        assertNull(r.entry.notes, "空字符串应规范化为 null，避免库里出现两种\"空\"")
    }

    @Test
    fun `多行备注能保存`() {
        val (p0, id) = withOne()
        val notes = "第一行\n第二行\n\n第四行"
        val r = PasswordEditor.updateNotes(p0, id, notes) as EditResult.Success
        assertEquals(notes, r.entry.notes)
    }

    @Test
    fun `超长备注被拒绝`() {
        val (p0, id) = withOne()
        val long = "a".repeat(PasswordEditor.MAX_NOTES_LEN + 1)
        assertTrue(PasswordEditor.updateNotes(p0, id, long) is EditResult.Invalid)
    }

    @Test
    fun `改账号和密码都递增版本`() {
        val (p0, id) = withOne(now = 1000L)
        val r1 = PasswordEditor.updateUsername(p0, id, "newuser", now = 2000L) as EditResult.Success
        assertEquals("newuser", r1.entry.username)
        assertEquals(2, r1.entry.version)

        val r2 = PasswordEditor.updatePassword(r1.payload, id, "newpw", now = 3000L) as EditResult.Success
        assertEquals("newpw", r2.entry.password)
        assertEquals(3, r2.entry.version)
    }

    @Test
    fun `账号和密码允许为空`() {
        val (p0, id) = withOne()
        val r = PasswordEditor.updateUsername(p0, id, "") as EditResult.Success
        assertEquals("", r.entry.username)
        val r2 = PasswordEditor.updatePassword(r.payload, id, "") as EditResult.Success
        assertEquals("", r2.entry.password)
    }

    @Test
    fun `删除是打墓碑`() {
        val (p0, id) = withOne(now = 1000L)
        val r = PasswordEditor.delete(p0, id, now = 5000L) as EditResult.Success
        assertTrue(r.entry.deleted)
        assertEquals(2, r.entry.version)
        assertEquals(0, r.payload.visiblePasswords().size)
        assertNotNull(r.payload.passwordById(id), "墓碑仍在集合里")
    }

    @Test
    fun `重复删除返回 NotFound`() {
        val (p0, id) = withOne()
        val r1 = PasswordEditor.delete(p0, id) as EditResult.Success
        assertTrue(PasswordEditor.delete(r1.payload, id) is EditResult.NotFound)
    }

    @Test
    fun `id 重复时拒绝创建`() {
        val (payload, id) = withOne()
        val r = PasswordEditor.create(payload, title = "另一个", id = id)
        assertTrue(r is EditResult.Invalid, "同 id 不该能建第二条")
    }

    @Test
    fun `标签会被去空格并过滤空值`() {
        val r = PasswordEditor.create(
            VaultPayload(), title = "x",
            tags = listOf("  工作  ", "", "  ", "重要"),
        ) as EditResult.Success
        assertEquals(listOf("工作", "重要"), r.entry.tags)
    }

    @Test
    fun `空 url 会被存成 null`() {
        val r1 = PasswordEditor.create(VaultPayload(), title = "a", url = "   ") as EditResult.Success
        assertNull(r1.entry.url)

        val r2 = PasswordEditor.create(VaultPayload(), title = "b", url = " https://x.com ") as EditResult.Success
        assertEquals("https://x.com", r2.entry.url)
    }
}
