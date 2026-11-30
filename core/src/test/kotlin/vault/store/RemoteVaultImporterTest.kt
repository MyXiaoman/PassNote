package vault.store

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import vault.crypto.Argon2Params
import vault.model.PasswordEntry
import vault.model.VaultPayload
import vault.sync.InMemoryWebDav

/**
 * 「从远端接管」的回归测试。
 *
 * ### 覆盖
 *
 * 1. 正常接管：用远端密码解锁、本地被替换、旧库有备份
 * 2. 密码错：返回 `WrongPassword`，**本地库不动**
 * 3. 远端没库：返回 `NotFound`
 * 4. 备份失败不该阻断接管
 * 5. 替换失败要返回 Failure（不崩溃、不泄漏路径）
 * 6. Content-Length 超限：**根本不下载**（守 P4）
 * 7. stat 失败不阻断（反向保护）
 * 8. shouldAbort：中止时**不写盘**（守 N1）
 * 9. 冷却中直接拒绝（守 P6）
 */
class RemoteVaultImporterTest {

    private val fast = Argon2Params(memoryKib = 8192, iterations = 1, parallelism = 1)

    /** 内存版的 [RemoteVaultImporter.LocalVault]，记录所有调用。 */
    private class FakeLocalVault(
        private val hasLocal: Boolean = true,
        private val backupFails: Boolean = false,
        private val replaceFails: Boolean = false,
    ) : RemoteVaultImporter.LocalVault {
        var replacedWith: ByteArray? = null
        var backupCalled = 0
        var replaceCalled = 0

        override fun exists(): Boolean = hasLocal

        override fun backup(): String? {
            backupCalled++
            return if (backupFails) null else "/fake/vault.db.bak-20261201-000000"
        }

        override fun replaceWith(bytes: ByteArray) {
            replaceCalled++
            if (replaceFails) throw java.io.IOException("模拟磁盘满")
            replacedWith = bytes
        }
    }

    /** 造一个远端库（返回 keyring 和密文字节）。 */
    private fun makeRemoteVault(payload: VaultPayload): Pair<VaultKeyring, ByteArray> {
        val file = VaultFile()
        val (kr, _) = file.createNew("remote-master-pw".toCharArray(), fast)
        val bytes = file.write(kr, payload)
        return kr to bytes
    }

    private fun onePayload() = VaultPayload(
        passwords = listOf(PasswordEntry(id = "p1", version = 1, title = "T", password = "p")),
    )

    // ------------------------------------------------------------ 正常路径

    @Test
    fun `正常接管_用远端密码解锁并替换本地`() {
        val payload = VaultPayload(
            passwords = listOf(
                PasswordEntry(id = "p1", version = 1, title = "GitHub", password = "pw1"),
                PasswordEntry(id = "p2", version = 1, title = "NAS", password = "pw2"),
            ),
            otpEntries = emptyList(),
        )
        val (remoteKeyring, remoteBytes) = makeRemoteVault(payload)
        try {
            val server = InMemoryWebDav()
            server.makeDirectory("/Passwords")
            server.put("/Passwords/vault.db", remoteBytes)

            val local = FakeLocalVault()
            val r = RemoteVaultImporter.import(
                client = server,
                vaultPath = "/Passwords/vault.db",
                local = local,
                remotePassword = "remote-master-pw".toCharArray(),
            )

            assertTrue(r is RemoteVaultImporter.Result.Success, "实际 ${r::class.simpleName}")
            r as RemoteVaultImporter.Result.Success

            assertEquals(2, r.entryCount)
            assertEquals("GitHub", r.payload.passwordById("p1")?.title)

            assertNotNull(local.replacedWith, "本地库应该被替换")
            assertTrue(
                local.replacedWith!!.contentEquals(remoteBytes),
                "替换的内容应该和远端字节完全一致——接管是搬整个库（含 salt 和 wrapped_dek）",
            )
            assertEquals(1, local.backupCalled)
            assertNotNull(r.backupPath)

            val readBack = VaultFile().read("vault.db", remoteBytes, r.keyring)
            assertEquals(2, readBack.passwords.size)

            r.keyring.close()
        } finally {
            remoteKeyring.close()
        }
    }

    // ------------------------------------------------------------ 失败路径

    @Test
    fun `密码错必须返回 WrongPassword 且不动本地库`() {
        val (remoteKeyring, remoteBytes) = makeRemoteVault(onePayload())
        try {
            val server = InMemoryWebDav()
            server.makeDirectory("/Passwords")
            server.put("/Passwords/vault.db", remoteBytes)

            val local = FakeLocalVault()
            val r = RemoteVaultImporter.import(
                client = server,
                vaultPath = "/Passwords/vault.db",
                local = local,
                remotePassword = "wrong-password".toCharArray(),
            )

            assertTrue(r is RemoteVaultImporter.Result.WrongPassword, "实际 ${r::class.simpleName}")

            // 关键：本地库不能被碰
            assertEquals(0, local.replaceCalled, "密码错时**不该**替换本地库")
            assertEquals(0, local.backupCalled, "密码错时不用备份（什么都没动）")
        } finally {
            remoteKeyring.close()
        }
    }

    @Test
    fun `远端没有库时返回 NotFound`() {
        val server = InMemoryWebDav()
        server.makeDirectory("/Passwords")

        val local = FakeLocalVault()
        val r = RemoteVaultImporter.import(
            client = server,
            vaultPath = "/Passwords/vault.db",
            local = local,
            remotePassword = "any".toCharArray(),
        )

        assertTrue(r is RemoteVaultImporter.Result.NotFound, "实际 ${r::class.simpleName}")
        assertEquals(0, local.replaceCalled)
    }

    @Test
    fun `本地没有库时不需要备份`() {
        val (remoteKeyring, remoteBytes) = makeRemoteVault(onePayload())
        try {
            val server = InMemoryWebDav()
            server.makeDirectory("/Passwords")
            server.put("/Passwords/vault.db", remoteBytes)

            val local = FakeLocalVault(hasLocal = false)
            val r = RemoteVaultImporter.import(
                client = server,
                vaultPath = "/Passwords/vault.db",
                local = local,
                remotePassword = "remote-master-pw".toCharArray(),
            )

            assertTrue(r is RemoteVaultImporter.Result.Success)
            assertEquals(0, local.backupCalled, "本地没库时不用备份")
            assertEquals(1, local.replaceCalled, "但还是要替换（等于首次写入）")
            (r as RemoteVaultImporter.Result.Success).keyring.close()
        } finally {
            remoteKeyring.close()
        }
    }

    @Test
    fun `备份失败不阻断接管`() {
        val (remoteKeyring, remoteBytes) = makeRemoteVault(onePayload())
        try {
            val server = InMemoryWebDav()
            server.makeDirectory("/Passwords")
            server.put("/Passwords/vault.db", remoteBytes)

            val local = FakeLocalVault(backupFails = true)
            val r = RemoteVaultImporter.import(
                client = server,
                vaultPath = "/Passwords/vault.db",
                local = local,
                remotePassword = "remote-master-pw".toCharArray(),
            )

            assertTrue(
                r is RemoteVaultImporter.Result.Success,
                "备份失败不该阻断接管——库能接过来比留备份更重要",
            )
            r as RemoteVaultImporter.Result.Success
            assertEquals(null, r.backupPath, "备份失败时 backupPath 应为 null")
            assertEquals(1, local.replaceCalled)
            r.keyring.close()
        } finally {
            remoteKeyring.close()
        }
    }

    @Test
    fun `替换失败返回 Failure 而不是崩溃`() {
        val (remoteKeyring, remoteBytes) = makeRemoteVault(onePayload())
        try {
            val server = InMemoryWebDav()
            server.makeDirectory("/Passwords")
            server.put("/Passwords/vault.db", remoteBytes)

            val local = FakeLocalVault(replaceFails = true)
            val r = RemoteVaultImporter.import(
                client = server,
                vaultPath = "/Passwords/vault.db",
                local = local,
                remotePassword = "remote-master-pw".toCharArray(),
            )

            assertTrue(r is RemoteVaultImporter.Result.Failure, "实际 ${r::class.simpleName}")
            val msg = (r as RemoteVaultImporter.Result.Failure).message
            assertFalse(
                msg.contains("/fake/"),
                "失败提示里不该带备份路径（会暴露包名和内部目录结构）：$msg",
            )
        } finally {
            remoteKeyring.close()
        }
    }

    // ------------------------------------------------------------ 大小预检（P4）

    @Test
    fun `Content-Length 超限时根本不下载`() {
        // b69 第一版把预检塞进 runCatching，throw 被吞 → 照样 get() → OOM。
        // 那正是 b66 终验 A2 修过的问题原样复发。
        val (remoteKeyring, remoteBytes) = makeRemoteVault(onePayload())
        try {
            val server = InMemoryWebDav()
            server.makeDirectory("/Passwords")
            server.put("/Passwords/vault.db", remoteBytes)
            server.fakeContentLength = VaultFile.MAX_VAULT_BYTES + 1
            server.callLog.clear()

            val local = FakeLocalVault()
            val r = RemoteVaultImporter.import(
                client = server,
                vaultPath = "/Passwords/vault.db",
                local = local,
                remotePassword = "remote-master-pw".toCharArray(),
            )

            assertTrue(r is RemoteVaultImporter.Result.Failure, "实际 ${r::class.simpleName}")
            assertFalse(
                server.callLog.any { it.startsWith("GET ") },
                "超限时**不该**下载。调用记录：${server.callLog}",
            )
            assertEquals(0, local.replaceCalled)
        } finally {
            remoteKeyring.close()
        }
    }

    @Test
    fun `stat 失败不阻断接管`() {
        // 反向保护：拿不到 Content-Length 就用 checkSize 兜底。
        val (remoteKeyring, remoteBytes) = makeRemoteVault(onePayload())
        try {
            val server = InMemoryWebDav()
            server.makeDirectory("/Passwords")
            server.put("/Passwords/vault.db", remoteBytes)
            server.failStat = true

            val r = RemoteVaultImporter.import(
                client = server,
                vaultPath = "/Passwords/vault.db",
                local = FakeLocalVault(),
                remotePassword = "remote-master-pw".toCharArray(),
            )

            assertTrue(
                r is RemoteVaultImporter.Result.Success,
                "stat 失败不该阻断接管，实际 ${r::class.simpleName}",
            )
            (r as RemoteVaultImporter.Result.Success).keyring.close()
        } finally {
            remoteKeyring.close()
        }
    }

    // ------------------------------------------------------------ 中止（N1）

    @Test
    fun `shouldAbort 为真时不写盘且返回 Aborted`() {
        // 用户点「继续接管」后关掉对话框：应该**什么都不写**。
        //
        // b70 第一版只在 UI 层守卫，那时 replaceWith() 已经执行完了——
        // 守卫只能挡界面状态更新，挡不住磁盘上已经发生的覆盖。
        val (remoteKeyring, remoteBytes) = makeRemoteVault(onePayload())
        try {
            val server = InMemoryWebDav()
            server.makeDirectory("/Passwords")
            server.put("/Passwords/vault.db", remoteBytes)

            val local = FakeLocalVault()
            val r = RemoteVaultImporter.import(
                client = server,
                vaultPath = "/Passwords/vault.db",
                local = local,
                remotePassword = "remote-master-pw".toCharArray(),
                shouldAbort = { true },
            )

            assertTrue(r is RemoteVaultImporter.Result.Aborted, "实际 ${r::class.simpleName}")
            assertEquals(0, local.replaceCalled, "中止时**不该**替换本地库")
            assertEquals(0, local.backupCalled, "中止时不用备份")
        } finally {
            remoteKeyring.close()
        }
    }

    @Test
    fun `中止时不返回 Success 免得 keyring 流到调用方`() {
        val (remoteKeyring, remoteBytes) = makeRemoteVault(onePayload())
        try {
            val server = InMemoryWebDav()
            server.makeDirectory("/Passwords")
            server.put("/Passwords/vault.db", remoteBytes)

            val r = RemoteVaultImporter.import(
                client = server,
                vaultPath = "/Passwords/vault.db",
                local = FakeLocalVault(),
                remotePassword = "remote-master-pw".toCharArray(),
                shouldAbort = { true },
            )

            assertFalse(
                r is RemoteVaultImporter.Result.Success,
                "中止时不该返回 Success——那样 keyring 会流到调用方，而守卫里可能不关它",
            )
        } finally {
            remoteKeyring.close()
        }
    }

    // ------------------------------------------------------------ 限速（P6）

    @Test
    fun `冷却中直接拒绝不派生`() {
        val (remoteKeyring, remoteBytes) = makeRemoteVault(onePayload())
        try {
            val server = InMemoryWebDav()
            server.makeDirectory("/Passwords")
            server.put("/Passwords/vault.db", remoteBytes)

            val throttle = UnlockThrottle()
            repeat(6) { throttle.recordFailure() }
            assertTrue(throttle.isCoolingDown(), "前提：应该已进入冷却")

            val local = FakeLocalVault()
            val r = RemoteVaultImporter.import(
                client = server,
                vaultPath = "/Passwords/vault.db",
                local = local,
                remotePassword = "remote-master-pw".toCharArray(),
                throttle = throttle,
            )

            // 必须先判「不是 WrongPassword」再判类型——
            // 反过来写的话，`assertTrue(r is Failure)` 之后编译器
            // 已经窄化类型，再 `assertFalse(r is WrongPassword)`
            // 就是恒假的判断（Kotlin 会给 "Check for instance is always 'false'" 警告），
            // 等于没测到。
            assertFalse(
                r is RemoteVaultImporter.Result.WrongPassword,
                "冷却不该被当成密码错——那样用户会以为密码不对。实际 ${r::class.simpleName}",
            )
            assertTrue(r is RemoteVaultImporter.Result.Failure, "实际 ${r::class.simpleName}")
            assertEquals(0, local.replaceCalled, "冷却中不该写盘")
        } finally {
            remoteKeyring.close()
        }
    }

    // ------------------------------------------------------------ 其他

    @Test
    fun `备份文件名带 UTC 时间戳且格式固定`() {
        // 两端共用——格式不一致的话，桌面生成的 .bak 在安卓上看不懂。
        val name = RemoteVaultImporter.backupFileName(1_700_000_000_000L)
        assertTrue(
            Regex("""vault\.db\.bak-\d{8}-\d{6}""").matches(name),
            "格式应该是 vault.db.bak-yyyyMMdd-HHmmss，实际：$name",
        )
    }
}
