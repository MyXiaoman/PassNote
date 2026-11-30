package vault.store

import vault.crypto.Argon2Params
import vault.model.PasswordEntry
import vault.model.VaultPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 改主密码。
 *
 * 重点验证三件事：
 * 1. 改完之后**新密码能开、旧密码开不了**
 * 2. **DEK 不变** —— 所以生物识别（绑 DEK）不用重新录
 * 3. **salt 变了** —— 所以数据必须重加密，且能正确解开
 */
class ChangePasswordTest {

    private val file = VaultFile()

    // 测试用低参数，跑得快。真实环境仍是默认的 64MiB/3 轮
    private val fast = Argon2Params(memoryKib = 8192, iterations = 1, parallelism = 1)

    private fun samplePayload() = VaultPayload(
        passwords = listOf(
            PasswordEntry(id = "p1", title = "GitHub", username = "me@x.com", password = "secret"),
            PasswordEntry(id = "p2", title = "NAS", username = "testuser", password = "test-password-1"),
        )
    )

    private fun newKeyring(password: String = "oldpass"): VaultKeyring =
        VaultKeyring.create(password.toCharArray(), fast)

    // ------------------------------------------------------ 基本功能

    @Test
    fun `改完密码后新密码能解开`() {
        val old = newKeyring()
        val payload = samplePayload()
        val bytes = file.write(old, payload)

        val (newRing, newBytes) = file.changePassword(old, payload, "newpass".toCharArray(), fast)

        // 用新 keyring 解新文件
        val loaded = file.read("vault.db", newBytes, newRing)
        assertEquals(2, loaded.passwords.size)
        assertEquals("test-password-1", loaded.passwords[1].password)
    }

    @Test
    fun `改完密码后旧密码开不了`() {
        val old = newKeyring("oldpass")
        val payload = samplePayload()
        file.write(old, payload)

        val (_, newBytes) = file.changePassword(old, payload, "newpass".toCharArray(), fast)

        // 从新文件里把头部剥出来，用旧密码试
        val (parts, _, _) = VaultHeader.split(newBytes)
        val r = runCatching { VaultKeyring.unlock(parts, "oldpass".toCharArray()) }
        assertTrue(r.isFailure, "旧密码必须解不开，否则改密码等于没改")
    }

    @Test
    fun `DEK 保持不变所以生物识别不用重录`() {
        val old = newKeyring()
        val payload = samplePayload()

        val oldDek = old.requireDek()
        val (newRing, _) = file.changePassword(old, payload, "newpass".toCharArray(), fast)
        val newDek = newRing.requireDek()

        assertTrue(
            oldDek.contentEquals(newDek),
            "DEK 必须保持不变——它就是 Windows Hello / 指纹绑的那个钥匙",
        )
    }

    @Test
    fun `salt 会换新的`() {
        val old = newKeyring()
        val payload = samplePayload()

        val oldSalt = old.parts.salt.copyOf()
        val (newRing, _) = file.changePassword(old, payload, "newpass".toCharArray(), fast)

        assertTrue(
            !oldSalt.contentEquals(newRing.parts.salt),
            "每次改密码都该换 salt，避免旧 salt 泄漏的风险累积",
        )
    }

    @Test
    fun `数据内容完全不变`() {
        val old = newKeyring()
        val payload = samplePayload()

        val (newRing, newBytes) = file.changePassword(old, payload, "newpass".toCharArray(), fast)
        val loaded = file.read("vault.db", newBytes, newRing)

        assertEquals(payload.passwords.map { it.id }, loaded.passwords.map { it.id })
        assertEquals(payload.passwords.map { it.title }, loaded.passwords.map { it.title })
        assertEquals(payload.passwords.map { it.password }, loaded.passwords.map { it.password })
    }

    @Test
    fun `空密码被拒绝`() {
        val old = newKeyring()
        val r = runCatching {
            file.changePassword(old, VaultPayload(), CharArray(0), fast)
        }
        assertTrue(r.isFailure, "空主密码不该被接受")
    }

    // ------------------------------------------------------ salt 不匹配

    @Test
    fun `salt 不匹配抛专门的异常类型`() {
        val a = newKeyring("passA")
        val b = newKeyring("passB")   // 完全不同的库
        val bytesOfA = file.write(a, VaultPayload())

        val r = runCatching { file.read("vault.db", bytesOfA, b) }
        assertTrue(r.isFailure)
        assertTrue(
            r.exceptionOrNull() is SaltMismatchException,
            "必须是 SaltMismatchException——上层要靠类型区分「拿错文件」和「远端改了密码」，" +
                "实际是 ${r.exceptionOrNull()?.javaClass?.simpleName}",
        )
    }

    @Test
    fun `改完密码后拿旧 keyring 读新文件会抛 salt 不匹配`() {
        val old = newKeyring()
        val (newRing, newBytes) = file.changePassword(old, samplePayload(), "newpass".toCharArray(), fast)

        // 模拟「另一台设备拿着旧密码来读新库」
        val r = runCatching { file.read("vault.db", newBytes, old) }
        assertTrue(r.isFailure)
        assertTrue(
            r.exceptionOrNull() is SaltMismatchException,
            "这正是多设备场景下要给的提示：远端主密码变了，请输入新密码",
        )
    }

    // ------------------------------------------------------ 连续改两次

    @Test
    fun `连续改两次密码都能正常工作`() {
        val r1 = newKeyring("p1")
        val payload = samplePayload()

        val (r2, b2) = file.changePassword(r1, payload, "p2".toCharArray(), fast)
        val (r3, b3) = file.changePassword(r2, payload, "p3".toCharArray(), fast)

        // 最终只有 p3 能开
        val loaded = file.read("vault.db", b3, r3)
        assertEquals(2, loaded.passwords.size)

        // DEK 全程不变
        val dek1 = r1.requireDek()
        val dek3 = r3.requireDek()
        assertTrue(dek1.contentEquals(dek3), "连续改密码 DEK 也不该变")
    }

    @Test
    fun `新 keyring 的密码参数是传入的那套`() {
        val old = newKeyring()
        val custom = Argon2Params(memoryKib = 16384, iterations = 2, parallelism = 2)

        val (newRing, _) = file.changePassword(old, VaultPayload(), "np".toCharArray(), custom)

        assertEquals(16384, newRing.parts.params.memoryKib)
        assertEquals(2, newRing.parts.params.iterations)
    }

    // ------------------------------------------------------ 多设备对齐

    @Test
    fun `远端改过密码后能用新密码对齐本地`() {
        // 场景：本机用 oldpass，远端被另一台设备改成了 newpass
        val localRing = newKeyring("oldpass")
        val payload = samplePayload()

        // 模拟「远端」：同一个库改密码后的字节
        val (_, remoteBytes) = file.changePassword(localRing, payload, "newpass".toCharArray(), fast)

        // 本机拿着 oldpass 的 keyring 去对齐
        val aligned = file.alignWithRemote(remoteBytes, "newpass".toCharArray(), localRing, payload)
        assertNotNull(aligned, "用新密码应该能对齐")
        val (newRing, newBytes) = aligned!!

        // 对齐后本地文件用新 keyring 能读
        val loaded = file.read("vault.db", newBytes, newRing)
        assertEquals(2, loaded.passwords.size)
    }

    @Test
    fun `对齐时密码错就返回 null`() {
        val localRing = newKeyring("oldpass")
        val payload = samplePayload()
        val (_, remoteBytes) = file.changePassword(localRing, payload, "newpass".toCharArray(), fast)

        val aligned = file.alignWithRemote(remoteBytes, "wrongpass".toCharArray(), localRing, payload)
        assertNull(aligned, "密码不对必须返回 null，不能碰本地数据")
    }

    @Test
    fun `对齐时 DEK 不同就拒绝`() {
        // 两个完全不相干的库
        val localRing = newKeyring("passA")
        val otherRing = newKeyring("passB")
        val otherBytes = file.write(otherRing, samplePayload())

        val aligned = file.alignWithRemote(otherBytes, "passB".toCharArray(), localRing, VaultPayload())
        assertNull(
            aligned,
            "DEK 不同说明是两个不同的库，绝不能对齐——那会把两个库混在一起",
        )
    }

    @Test
    fun `对齐后 DEK 不变所以生物识别继续可用`() {
        val localRing = newKeyring("oldpass")
        val payload = samplePayload()
        val localDek = localRing.requireDek()

        val (_, remoteBytes) = file.changePassword(localRing, payload, "newpass".toCharArray(), fast)
        val (newRing, _) = file.alignWithRemote(
            remoteBytes, "newpass".toCharArray(), localRing, payload,
        )!!

        val newDek = newRing.requireDek()
        assertTrue(localDek.contentEquals(newDek), "对齐后 DEK 必须还是原来那个")
    }

    @Test
    fun `对齐后本地数据完好`() {
        val localRing = newKeyring("oldpass")
        val payload = samplePayload()

        val (_, remoteBytes) = file.changePassword(localRing, payload, "newpass".toCharArray(), fast)
        val (newRing, newBytes) = file.alignWithRemote(
            remoteBytes, "newpass".toCharArray(), localRing, payload,
        )!!

        val loaded = file.read("vault.db", newBytes, newRing)
        assertEquals(payload.passwords.map { it.id }, loaded.passwords.map { it.id })
        assertEquals(payload.passwords.map { it.password }, loaded.passwords.map { it.password })
    }

    @Test
    fun `对齐后远端和本地 salt 一致（这是接上 UI 的前提）`() {
        // ---- 守 b73 接上的那个功能 ----
        //
        // `alignRemote`（两端 store 里那个封装）第一步会比对 salt：
        // 相同就直接返回 true，不同才真去对齐。
        //
        // 这条验证「对齐之后两端 salt 真的一致了」——
        // 如果不一致，下次同步仍然会报 SaltMismatchException，
        // 那这个功能就白接了。
        val file = VaultFile()
        val localRing = newKeyring("oldpass")
        val payload = samplePayload()

        val (_, remoteBytes) = file.changePassword(localRing, payload, "newpass".toCharArray(), fast)

        val aligned = file.alignWithRemote(remoteBytes, "newpass".toCharArray(), localRing, payload)
        assertNotNull(aligned, "应该能对齐")
        val (newRing, newBytes) = aligned

        // 对齐后，本地新写出的字节和远端字节的 salt 必须相同
        val localParts = VaultHeader.decode(newBytes).first
        val remoteParts = VaultHeader.decode(remoteBytes).first

        assertTrue(
            localParts.salt.contentEquals(remoteParts.salt),
            "对齐后本地 salt 应该等于远端 salt——否则下次同步还会报不一致",
        )
    }}
