package vault.store

import vault.crypto.Argon2Params
import vault.model.OtpEntry
import vault.model.PasswordEntry
import vault.model.VaultPayload
import java.security.GeneralSecurityException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 库文件的完整读写流程。
 *
 * 这组测试覆盖「关掉程序重开数据还在」这个验收点：
 * 写入 → 字节 → 重新解锁 → 读出，内容必须完全一致。
 */
class VaultFileTest {

    // 测试用快速参数，避免每次跑几秒
    private val fast = Argon2Params(memoryKib = 8192, iterations = 1, parallelism = 1)
    private val file = VaultFile()

    private fun samplePayload(): VaultPayload {
        var v = VaultPayload()
        v = v.upsertPassword(
            PasswordEntry(
                id = "p1", title = "GitHub",
                username = "me@example.com", password = "gh-token-123",
                url = "https://github.com", notes = "工作账号",
                tags = listOf("工作", "开发"),
            )
        )
        v = v.upsertPassword(
            PasswordEntry(id = "p2", title = "家里 WiFi", password = "wifi-pass")
        )
        v = v.upsertOtp(
            OtpEntry(
                id = "o1", issuer = "GitHub", account = "me@example.com",
                secret = "JBSWY3DPEHPK3PXP",
            )
        )
        return v
    }

    @Test
    fun `写入再读出内容完全一致`() {
        val (keyring, _) = file.createNew("主密码".toCharArray(), fast)
        try {
            val payload = samplePayload()
            val bytes = file.write(keyring, payload)

            val reopened = VaultFile().read("vault.db", bytes, keyring)
            assertEquals(2, reopened.passwords.size)
            assertEquals(1, reopened.otpEntries.size)
            assertEquals("GitHub", reopened.passwordById("p1")!!.title)
            assertEquals("wifi-pass", reopened.passwordById("p2")!!.password)
            assertEquals("JBSWY3DPEHPK3PXP", reopened.otpById("o1")!!.secret)
            assertEquals(listOf("工作", "开发"), reopened.passwordById("p1")!!.tags)
        } finally {
            keyring.close()
        }
    }

    @Test
    fun `关掉 keyring 重新用密码解锁能读出来`() {
        val password = "正确的密码".toCharArray()
        val (keyring, bytes) = file.createNew(password, fast)

        val payload = samplePayload()
        val written = file.write(keyring, payload)
        val parts = keyring.parts
        keyring.close()

        // 模拟「关掉程序重开」：只用密码 + 文件字节
        val newKeyring = VaultKeyring.unlock(parts, password)
        try {
            val read = VaultFile().read("vault.db", written, newKeyring)
            assertEquals(2, read.passwords.size)
            assertEquals("GitHub", read.passwordById("p1")!!.title)
        } finally {
            newKeyring.close()
        }
    }

    @Test
    fun `错误密码无法解锁`() {
        val (keyring, _) = file.createNew("right".toCharArray(), fast)
        val parts = keyring.parts
        keyring.close()

        assertFailsWith<GeneralSecurityException>("错误密码必须抛异常") {
            VaultKeyring.unlock(parts, "wrong".toCharArray())
        }
    }

    @Test
    fun `文件里没有明文密码`() {
        val (keyring, _) = file.createNew("pw".toCharArray(), fast)
        try {
            val payload = VaultPayload().upsertPassword(
                PasswordEntry(
                    id = "leak-test", title = "LEAKMARKER_TITLE",
                    username = "LEAKMARKER_USER", password = "LEAKMARKER_PASSWORD",
                )
            )
            val bytes = file.write(keyring, payload)
            val asText = bytes.toString(Charsets.ISO_8859_1)

            assertTrue(!asText.contains("LEAKMARKER_TITLE"), "标题不该以明文出现在文件里")
            assertTrue(!asText.contains("LEAKMARKER_USER"), "账号不该以明文出现")
            assertTrue(!asText.contains("LEAKMARKER_PASSWORD"), "密码不该以明文出现")
        } finally {
            keyring.close()
        }
    }

    @Test
    fun `改动文件任意一字节都读不出来`() {
        val (keyring, _) = file.createNew("pw".toCharArray(), fast)
        try {
            val bytes = file.write(keyring, samplePayload())
            val headerLen = VaultHeader.decode(bytes).second

            // 只改加密区（头部有 AAD 保护，单独测）
            var detected = 0
            for (i in headerLen until minOf(bytes.size, headerLen + 20)) {
                val tampered = bytes.copyOf()
                tampered[i] = (tampered[i].toInt() xor 0x01).toByte()
                try {
                    VaultFile().read("vault.db", tampered, keyring)
                } catch (_: Exception) {
                    detected++
                }
            }
            assertTrue(detected >= 20, "改动加密区应全部被检测到，实际检测到 $detected")
        } finally {
            keyring.close()
        }
    }

    @Test
    fun `换掉头部会被 AAD 拦下`() {
        val (k1, _) = file.createNew("pw".toCharArray(), fast)
        val (k2, _) = file.createNew("pw".toCharArray(), fast)
        try {
            val bytesA = file.write(k1, samplePayload())
            val bytesB = file.write(k2, samplePayload())

            val headerLenA = VaultHeader.decode(bytesA).second

            // 把 A 的加密区接到 B 的头部后面
            val frankenstein = bytesB.copyOfRange(0, headerLenA) +
                bytesA.copyOfRange(headerLenA, bytesA.size)

            // SaltMismatchException 是 IllegalStateException 的子类，
            // 不是 IllegalArgumentException——这个改动是为了让上层能
            // 区分「拿错文件」和「远端改了主密码」（见 B4 改主密码）
            assertFailsWith<SaltMismatchException>("salt 不匹配要报错") {
                VaultFile().read("vault.db", frankenstein, k1)
            }
        } finally {
            k1.close(); k2.close()
        }
    }

    @Test
    fun `空库也能正常往返`() {
        val (keyring, bytes) = file.createNew("pw".toCharArray(), fast)
        try {
            val empty = VaultFile().read("vault.db", bytes, keyring)
            assertEquals(0, empty.passwords.size)
            assertEquals(0, empty.otpEntries.size)
        } finally {
            keyring.close()
        }
    }

    @Test
    fun `墓碑条目能持久化`() {
        val (keyring, _) = file.createNew("pw".toCharArray(), fast)
        try {
            var v = samplePayload()
            v = v.deletePassword("p1", now = 999L)
            val bytes = file.write(keyring, v)

            val read = VaultFile().read("vault.db", bytes, keyring)
            val dead = read.passwordById("p1")
            assertNotNull(dead, "墓碑必须还在文件里，否则对端会把记录传回来")
            assertTrue(dead.deleted)
            assertEquals(2, dead.version)
            assertEquals(1, read.visiblePasswords().size, "可见列表只剩一条")
        } finally {
            keyring.close()
        }
    }

    @Test
    fun `keyring 关闭后不能再读写`() {
        val (keyring, _) = file.createNew("pw".toCharArray(), fast)
        keyring.close()
        assertFailsWith<IllegalStateException> {
            file.write(keyring, VaultPayload())
        }
    }
}
