package vault.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * WebDAV 地址协议检查。
 *
 * 这个检查防的是「http:// 明文传凭据」——
 * Basic Auth 的 base64 只是编码不是加密，抓包就能拿到账号密码。
 */
class SyncUrlCheckTest {

    @Test
    fun `https 没有问题`() {
        assertEquals(
            SyncUrlCheck.Level.OK,
            SyncUrlCheck.check("https://nas.local:5006/Passwords"),
        )
        assertNull(SyncUrlCheck.warning("https://nas.local:5006/Passwords"))
    }

    @Test
    fun `http 给出明文警告`() {
        assertEquals(
            SyncUrlCheck.Level.PLAINTEXT_HTTP,
            SyncUrlCheck.check("http://203.0.113.10:5005/Passwords"),
        )
        assertNotNull(
            SyncUrlCheck.warning("http://203.0.113.10:5005/Passwords"),
            "http:// 必须给警告——凭据会明文过网",
        )
    }

    @Test
    fun `大小写不敏感`() {
        assertEquals(SyncUrlCheck.Level.OK, SyncUrlCheck.check("HTTPS://nas.local/x"))
        assertEquals(SyncUrlCheck.Level.PLAINTEXT_HTTP, SyncUrlCheck.check("Http://nas.local/x"))
    }

    @Test
    fun `非 http 协议被识别`() {
        assertEquals(SyncUrlCheck.Level.NOT_HTTP, SyncUrlCheck.check("smb://nas.local/share"))
        assertEquals(SyncUrlCheck.Level.NOT_HTTP, SyncUrlCheck.check("ftp://nas.local/x"))
        assertNotNull(SyncUrlCheck.warning("smb://nas.local/share"))
    }

    @Test
    fun `空地址不报错`() {
        // 空地址由调用方单独处理（显示「地址为空」），
        // 这里不该再叠一个警告
        assertEquals(SyncUrlCheck.Level.OK, SyncUrlCheck.check(""))
        assertEquals(SyncUrlCheck.Level.OK, SyncUrlCheck.check("   "))
    }

    @Test
    fun `前后空格被忽略`() {
        assertEquals(
            SyncUrlCheck.Level.PLAINTEXT_HTTP,
            SyncUrlCheck.check("  http://nas.local/x  "),
        )
    }

    @Test
    fun `畸形地址不会崩`() {
        // URI 解析失败时应该返回 NOT_HTTP，而不是抛异常
        assertEquals(SyncUrlCheck.Level.NOT_HTTP, SyncUrlCheck.check("::not a url::"))
    }

    @Test
    fun `警告文案不为空`() {
        // 万一把 key 写成空串，界面会显示一个空白警告框
        assertNotNull(SyncUrlCheck.warning("http://x/y"))!!.let {
            assertEquals(true, it.isNotBlank(), "http 警告文案不能是空串")
        }
        assertNotNull(SyncUrlCheck.warning("smb://x/y"))!!.let {
            assertEquals(true, it.isNotBlank(), "非 http 警告文案不能是空串")
        }
    }
}
