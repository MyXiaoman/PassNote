package vault.merge

import vault.model.PasswordEntry
import vault.model.VaultPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConflictResolverTest {

    private fun pw(
        id: String,
        title: String = "GitHub",
        password: String = "old",
        version: Long = 1,
        deleted: Boolean = false,
    ) = PasswordEntry(
        id = id, title = title, password = password,
        version = version, deleted = deleted,
    )

    // ------------------------------------------------------ 识别

    @Test
    fun `识别冲突副本 id`() {
        assertTrue(ConflictResolver.isConflictCopy("p1-conflict-1700000000000"))
        assertFalse(ConflictResolver.isConflictCopy("p1"))
        // 含标记就算冲突副本——判据只看 id 里有没有分隔符，
        // 不做语义判断（用户自己起名可能带「冲突」二字，那不可靠）
        assertTrue(ConflictResolver.isConflictCopy("my-conflict-record"))
    }

    @Test
    fun `从副本身份还原原 id`() {
        assertEquals(
            "p1",
            ConflictResolver.originalIdOf("p1-conflict-1700000000000"),
        )
        assertNull(ConflictResolver.originalIdOf("p1"), "不是副本应返回 null")
    }

    @Test
    fun `原 id 本身带连字符也能还原`() {
        assertEquals(
            "my-entry-123",
            ConflictResolver.originalIdOf("my-entry-123-conflict-1700000000000"),
        )
    }

    // ------------------------------------------------------ 查找

    @Test
    fun `找到冲突副本对应的原记录`() {
        val p = VaultPayload(
            passwords = listOf(pw("p1"), pw("p1-conflict-1700000000000", password = "remote"))
        )
        val original = ConflictResolver.findOriginal(p, "p1-conflict-1700000000000")
        assertEquals("p1", original?.id)
    }

    @Test
    fun `原记录被删了返回 null`() {
        val p = VaultPayload(passwords = listOf(pw("p1-conflict-1700000000000")))
        assertNull(ConflictResolver.findOriginal(p, "p1-conflict-1700000000000"))
    }

    @Test
    fun `保留原件删掉副本`() {
        val p = VaultPayload(
            passwords = listOf(pw("p1", password = "local"), pw("p1-conflict-1", password = "remote"))
        )
        val r = ConflictResolver.resolve(p, keepId = "p1", dropId = "p1-conflict-1")
        assertEquals(1, r.visiblePasswords().size)
        assertEquals("local", r.visiblePasswords()[0].password)
        assertTrue(r.passwordById("p1-conflict-1")!!.deleted)
    }

    @Test
    fun `保留副本删掉原件`() {
        val p = VaultPayload(
            passwords = listOf(pw("p1", password = "local"), pw("p1-conflict-1", password = "remote"))
        )
        val r = ConflictResolver.resolve(p, keepId = "p1-conflict-1", dropId = "p1")
        assertEquals(1, r.visiblePasswords().size)
        assertEquals("remote", r.visiblePasswords()[0].password)
    }

    @Test
    fun `不是同组的两条不允许解决`() {
        val p = VaultPayload(passwords = listOf(pw("a"), pw("b")))
        val r = ConflictResolver.resolve(p, keepId = "a", dropId = "b")
        // 原样返回，一条都没删
        assertEquals(2, r.visiblePasswords().size)
        assertEquals(p, r, "不相干的记录不该被动")
    }

    @Test
    fun `同一个 id 传两次不做任何事`() {
        val p = VaultPayload(passwords = listOf(pw("p1")))
        assertEquals(p, ConflictResolver.resolve(p, "p1", "p1"))
    }

    @Test
    fun `id 不存在时原样返回`() {
        val p = VaultPayload(passwords = listOf(pw("p1")))
        assertEquals(p, ConflictResolver.resolve(p, "p1", "nonexistent"))
    }

    // ------------------------------------------------------ 升正

    @Test
    fun `把副本内容升正并删掉副本`() {
        val p = VaultPayload(
            passwords = listOf(
                pw("p1", password = "local", version = 3),
                pw("p1-conflict-1", password = "remote", version = 5),
            )
        )
        val r = ConflictResolver.promoteCopy(p, "p1-conflict-1")
        val visible = r.visiblePasswords()
        assertEquals(1, visible.size)
        assertEquals("p1", visible[0].id, "升正后应沿用原 id")
        assertEquals("remote", visible[0].password, "内容应来自副本")
        assertEquals(6L, visible[0].version, "版本号应取较大值 +1")
    }

    @Test
    fun `升正后其他设备看到的是修改而非新增`() {
        val p = VaultPayload(
            passwords = listOf(pw("p1", version = 1), pw("p1-conflict-1", version = 2))
        )
        val r = ConflictResolver.promoteCopy(p, "p1-conflict-1")
        // 原 id 还在（只是版本变了），不是「删一条 + 加一条新 id」
        assertTrue(r.passwordById("p1") != null)
        assertFalse(r.passwordById("p1")!!.deleted)
    }

    @Test
    fun `原记录不存在时升正无效`() {
        val p = VaultPayload(passwords = listOf(pw("p1-conflict-1")))
        assertEquals(p, ConflictResolver.promoteCopy(p, "p1-conflict-1"))
    }

    @Test
    fun `对非副本调用升正无效`() {
        val p = VaultPayload(passwords = listOf(pw("p1"), pw("p2")))
        assertEquals(p, ConflictResolver.promoteCopy(p, "p1"))
    }
}
