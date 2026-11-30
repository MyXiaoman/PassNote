package vault.store

import vault.crypto.Argon2Params
import vault.model.OtpEntry
import vault.model.PasswordEntry
import vault.model.VaultPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 密码记录的增删改查与序列化往返。
 */
class PasswordEntryTest {

    private fun entry(
        id: String = "id-1",
        title: String = "GitHub",
        version: Long = 1,
    ) = PasswordEntry(
        id = id,
        version = version,
        title = title,
        username = "me@example.com",
        password = "s3cret",
    )

    @Test
    fun `新增后能按 id 找到`() {
        val v = VaultPayload().upsertPassword(entry())
        assertNotNull(v.passwordById("id-1"))
        assertEquals(1, v.passwords.size)
    }

    @Test
    fun `同 id upsert 是替换不是新增`() {
        var v = VaultPayload().upsertPassword(entry(title = "旧名字"))
        v = v.upsertPassword(entry(title = "新名字"))
        assertEquals(1, v.passwords.size, "同 id 不该变成两条")
        assertEquals("新名字", v.passwordById("id-1")!!.title)
    }

    @Test
    fun `改名要递增版本号`() {
        val e = entry()
        val renamed = e.copy(title = "新名字").modified(now = 1000L)
        assertEquals(2, renamed.version, "改过之后 version 必须 +1")
        assertEquals(1000L, renamed.updatedAt)
    }

    @Test
    fun `删除是打墓碑不是移除`() {
        var v = VaultPayload().upsertPassword(entry())
        v = v.deletePassword("id-1", now = 2000L)

        assertEquals(1, v.passwords.size, "墓碑仍应留在集合里")
        val dead = v.passwordById("id-1")!!
        assertTrue(dead.deleted, "deleted 标记要置 true")
        assertEquals(2, dead.version, "删除要递增版本")
        assertEquals(2000L, dead.updatedAt)
    }

    @Test
    fun `删除后不出现在可见列表但仍能按 id 找到`() {
        var v = VaultPayload().upsertPassword(entry())
        v = v.deletePassword("id-1")

        assertEquals(0, v.visiblePasswords().size, "可见列表里不该有")
        assertNotNull(v.passwordById("id-1"), "墓碑仍要能按 id 找到")
    }

    @Test
    fun `重复删除是幂等的 不再递增版本`() {
        var v = VaultPayload().upsertPassword(entry())
        v = v.deletePassword("id-1", now = 2000L)
        val afterFirst = v.passwordById("id-1")!!

        v = v.deletePassword("id-1", now = 3000L)
        val afterSecond = v.passwordById("id-1")!!

        assertEquals(afterFirst.version, afterSecond.version, "重复删除不该继续推高版本")
        assertEquals(afterFirst.updatedAt, afterSecond.updatedAt)
    }

    @Test
    fun `删不存在的 id 是空操作`() {
        var v = VaultPayload().upsertPassword(entry())
        val before = v
        v = v.deletePassword("不存在")
        assertEquals(before, v)
    }

    @Test
    fun `用户名和密码可以为空`() {
        val e = PasswordEntry(id = "wifi", title = "无线网-家里")
        assertEquals("", e.username)
        assertEquals("", e.password)
        val v = VaultPayload().upsertPassword(e)
        assertNotNull(v.passwordById("wifi"))
    }

    @Test
    fun `备注可写可改`() {
        var v = VaultPayload()
        val e = PasswordEntry(id = "a", title = "A", notes = "第一版备注")
        v = v.upsertPassword(e)

        val edited = v.passwordById("a")!!.copy(notes = "改过的备注").modified()
        v = v.upsertPassword(edited)

        assertEquals("改过的备注", v.passwordById("a")!!.notes)
        assertEquals(2, v.passwordById("a")!!.version)
    }

    @Test
    fun `多行备注能正常往返`() {
        val notes = "第一行\n第二行\n\n第四行（有个空行）"
        val e = PasswordEntry(id = "m", title = "多行", notes = notes)
        val encoded = kotlinx.serialization.json.Json.encodeToString(
            PasswordEntry.serializer(), e
        )
        val back = kotlinx.serialization.json.Json.decodeFromString(
            PasswordEntry.serializer(), encoded
        )
        assertEquals(notes, back.notes)
    }

    @Test
    fun `非法记录要被拒绝`() {
        assertFailsWith<IllegalArgumentException>("空 id 应拒绝") {
            PasswordEntry(id = "", title = "x")
        }
        assertFailsWith<IllegalArgumentException>("version 小于 1 应拒绝") {
            PasswordEntry(id = "a", title = "x", version = 0)
        }
    }

    @Test
    fun `序列化往返保留所有字段`() {
        val e = PasswordEntry(
            id = "full",
            version = 7,
            updatedAt = 123456789L,
            deleted = false,
            title = "完整",
            username = "user",
            password = "pass",
            url = "https://example.com",
            notes = "备注",
            tags = listOf("工作", "重要"),
        )
        val json = kotlinx.serialization.json.Json { encodeDefaults = true }
        val back = json.decodeFromString(
            PasswordEntry.serializer(),
            json.encodeToString(PasswordEntry.serializer(), e)
        )
        assertEquals(e, back)
    }
}
