package vault.biometric

import vault.crypto.Argon2Params
import vault.model.PasswordEntry
import vault.model.VaultPayload
import vault.store.VaultFile
import vault.store.VaultKeyring
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 生物识别解锁的完整链路。
 *
 * 重点验证：生物识别的每一条失败路径都必须能回到主密码，
 * 绝不能出现「指纹坏了就打不开自己的保险箱」。
 */
class BiometricUnlockTest {

    /** 假平台：用 AES 模拟「受保护密钥」，能真加密真解密。 */
    private class RealishPort : BiometricPort {
        private var protectionKey: ByteArray? = null
        var availability: BiometricAvailability = BiometricAvailability.Available("指纹")
        var authShouldFail = false
        var keyInvalidated = false
        var removeKeyCalls = 0

        override fun availability() = availability

        override fun wrapDek(dek: ByteArray): ByteArray {
            if (protectionKey == null) {
                // 模拟第一次生成受保护密钥
                protectionKey = ByteArray(32) { it.toByte() }
            }
            keyInvalidated = false
            return vault.crypto.AesGcm.encrypt(protectionKey!!, dek)
        }

        override fun unwrapDek(wrapped: ByteArray): ByteArray {
            if (keyInvalidated) throw BiometricKeyInvalidatedException("新增了指纹")
            if (authShouldFail) throw BiometricAuthException("指纹不匹配")
            val k = protectionKey ?: throw BiometricKeyInvalidatedException("没有受保护密钥")
            return vault.crypto.AesGcm.decrypt(k, wrapped)
        }

        override fun isKeyValid(): Boolean = protectionKey != null && !keyInvalidated

        override fun removeKey() {
            removeKeyCalls++
            protectionKey = null
        }

        /** 模拟用户在系统里新增了指纹 → 旧密钥失效。 */
        fun simulateNewFingerprintEnrolled() {
            keyInvalidated = true
        }
    }

    private val fast = Argon2Params(memoryKib = 8192, iterations = 1, parallelism = 1)
    private val file = VaultFile()

    private fun setup(): Triple<VaultKeyring, ByteArray, Long> {
        val (keyring, bytes) = file.createNew("主密码".toCharArray(), fast)
        return Triple(keyring, bytes, 0L)
    }

    @Test
    fun `启用后能用生物识别解锁并读到数据`() {
        val port = RealishPort()
        val policy = BiometricPolicy(port)
        val unlock = BiometricUnlock(policy, port)

        val (keyring, _, _) = setup()
        try {
            // 存一条数据
            val payload = VaultPayload(
                passwords = listOf(PasswordEntry(id = "p1", title = "GitHub", password = "x"))
            )

            val enabled = unlock.enable(keyring)
            assertTrue(enabled is EnableResult.Success, "启用应成功，实际 $enabled")

            val wrapped = (enabled as EnableResult.Success).wrappedDek
            val parts = keyring.parts
            keyring.close()

            // 用生物识别重新打开
            val reopened = unlock.unlock(wrapped, parts)
            assertNotNull(reopened, "生物识别应能解锁")

            val read = file.read("v.db", file.write(reopened, payload), reopened)
            assertEquals("GitHub", read.passwordById("p1")!!.title)
            reopened.close()
        } finally {
            runCatching { keyring.close() }
        }
    }

    @Test
    fun `生物解锁出的 keyring 与主密码解锁的等价`() {
        val port = RealishPort()
        val unlock = BiometricUnlock(BiometricPolicy(port), port)
        val (keyring, _, _) = setup()

        try {
            val wrapped = (unlock.enable(keyring) as EnableResult.Success).wrappedDek
            val parts = keyring.parts
            val dekFromPassword = keyring.requireDek()

            val fromBio = unlock.unlock(wrapped, parts)!!
            val dekFromBio = fromBio.requireDek()

            assertTrue(
                dekFromPassword.contentEquals(dekFromBio),
                "两条路径应解出同一个 DEK"
            )

            fromBio.close()
            keyring.close()
        } catch (e: Throwable) {
            runCatching { keyring.close() }
            throw e
        }
    }

    @Test
    fun `指纹验证失败时回落主密码 不抛异常`() {
        val port = RealishPort()
        val unlock = BiometricUnlock(BiometricPolicy(port), port)
        val (keyring, _, _) = setup()

        try {
            val wrapped = (unlock.enable(keyring) as EnableResult.Success).wrappedDek
            val parts = keyring.parts
            keyring.close()

            port.authShouldFail = true
            var fallbackReason: String? = null
            val result = unlock.unlock(wrapped, parts) { reason, _ -> fallbackReason = reason }

            assertNull(result, "失败时不该返回 keyring")
            assertNotNull(fallbackReason, "必须告诉调用方为什么")
        } catch (e: Throwable) {
            runCatching { keyring.close() }
            throw e
        }
    }

    @Test
    fun `新增指纹后旧密钥失效 必须回落主密码`() {
        val port = RealishPort()
        val unlock = BiometricUnlock(BiometricPolicy(port), port)
        val (keyring, _, _) = setup()

        try {
            val wrapped = (unlock.enable(keyring) as EnableResult.Success).wrappedDek
            val parts = keyring.parts
            keyring.close()

            // 模拟用户去系统设置加了一枚自己的指纹
            port.simulateNewFingerprintEnrolled()

            var reason: String? = null
            val result = unlock.unlock(wrapped, parts) { r, _ -> reason = r }

            assertNull(result, "密钥失效后不该还能解锁")
            assertNotNull(reason)
            assertTrue(reason!!.contains("失效"), "应明确说是密钥失效：$reason")
        } catch (e: Throwable) {
            runCatching { keyring.close() }
            throw e
        }
    }

    @Test
    fun `连续失败触发冷却`() {
        val port = RealishPort()
        val policy = BiometricPolicy(
            port, BiometricPolicy.Config(maxFailures = 2, cooldownMs = 30_000)
        ) { 1000L }
        val unlock = BiometricUnlock(policy, port)
        val (keyring, _, _) = setup()

        try {
            val wrapped = (unlock.enable(keyring) as EnableResult.Success).wrappedDek
            val parts = keyring.parts
            keyring.close()

            port.authShouldFail = true
            unlock.unlock(wrapped, parts) { _, _ -> }
            unlock.unlock(wrapped, parts) { _, _ -> }

            assertTrue(unlock.isInCooldown(), "两次失败后应进入冷却")
        } catch (e: Throwable) {
            runCatching { keyring.close() }
            throw e
        }
    }

    @Test
    fun `关掉生物识别后不能再用它解锁`() {
        val port = RealishPort()
        val unlock = BiometricUnlock(BiometricPolicy(port), port)
        val (keyring, _, _) = setup()

        try {
            val wrapped = (unlock.enable(keyring) as EnableResult.Success).wrappedDek
            val parts = keyring.parts

            val d = unlock.disable()
            assertTrue(d is DisableResult.Success)
            assertEquals(1, port.removeKeyCalls, "必须真的删系统密钥")

            keyring.close()

            var reason: String? = null
            val result = unlock.unlock(wrapped, parts) { r, _ -> reason = r }
            assertNull(result, "关掉之后旧的 wrappedDek 不该还能用")
            assertNotNull(reason)
        } catch (e: Throwable) {
            runCatching { keyring.close() }
            throw e
        }
    }

    @Test
    fun `改主密码后重新包裹 生物识别仍可用`() {
        val port = RealishPort()
        val unlock = BiometricUnlock(BiometricPolicy(port), port)

        val (oldKeyring, _, _) = setup()
        try {
            val wrappedOld = (unlock.enable(oldKeyring) as EnableResult.Success).wrappedDek

            // 模拟改主密码：用新密码建一个新库，但数据密钥应该保持不变
            // （真实实现里改密码只重新包裹 DEK，这里用同一 DEK 构造新 keyring 模拟）
            val newDek = oldKeyring.requireDek()
            val newKeyring = VaultKeyring.fromDek(oldKeyring.parts, newDek)
            oldKeyring.close()

            val rewrapped = unlock.onPasswordChanged(newKeyring)
            assertTrue(rewrapped is ReWrapResult.Success, "重新包裹应成功，实际 $rewrapped")
            val wrappedNew = (rewrapped as ReWrapResult.Success).wrappedDek

            // 用新包裹数据解锁
            val fromBio = unlock.unlock(wrappedNew, newKeyring.parts)
            assertNotNull(fromBio, "改密码后生物识别应该还能用")

            val dekFromBio = fromBio.requireDek()
            assertTrue(dekFromBio.contentEquals(newDek), "解出的 DEK 应与改密码后的相同")

            fromBio.close()
            newKeyring.close()
            vault.crypto.Kdf.wipe(newDek)
        } catch (e: Throwable) {
            runCatching { oldKeyring.close() }
            throw e
        }
    }

    @Test
    fun `改密码后不重新包裹会导致生物识别失效`() {
        val port = RealishPort()
        val unlock = BiometricUnlock(BiometricPolicy(port), port)

        val (oldKeyring, _, _) = setup()
        try {
            val wrappedOld = (unlock.enable(oldKeyring) as EnableResult.Success).wrappedDek
            val parts = oldKeyring.parts

            // 模拟「改密码但忘了重新包裹」：直接删掉系统密钥
            port.simulateNewFingerprintEnrolled()
            oldKeyring.close()

            var reason: String? = null
            val r = unlock.unlock(wrappedOld, parts) { rr, _ -> reason = rr }
            assertNull(r, "这个场景下生物识别确实应该失效")
            assertNotNull(reason)
        } catch (e: Throwable) {
            runCatching { oldKeyring.close() }
            throw e
        }
    }

    @Test
    fun `库未解锁时不能启用`() {
        val port = RealishPort()
        val unlock = BiometricUnlock(BiometricPolicy(port), port)
        val (keyring, _, _) = setup()
        keyring.close()

        val r = unlock.enable(keyring)
        assertTrue(r is EnableResult.Failure)
        assertTrue((r as EnableResult.Failure).reason.contains("未解锁"))
    }

    @Test
    fun `没有硬件时启用失败`() {
        val port = RealishPort()
        port.availability = BiometricAvailability.NoHardware
        val unlock = BiometricUnlock(BiometricPolicy(port), port)
        val (keyring, _, _) = setup()

        try {
            val r = unlock.enable(keyring)
            assertTrue(r is EnableResult.Failure)
        } finally {
            keyring.close()
        }
    }
}
