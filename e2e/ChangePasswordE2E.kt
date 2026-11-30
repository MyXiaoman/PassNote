import vault.crypto.Argon2Params
import vault.model.PasswordEntry
import vault.model.VaultPayload
import vault.store.SaltMismatchException
import vault.store.VaultFile
import vault.store.VaultKeyring
import java.io.File

/**
 * 改主密码的端到端验证（真实文件 + 真实 Argon2 参数）。
 *
 * 和单元测试的区别：这里真的写磁盘文件、真的用 64MiB/3 轮的
 * 生产参数派生密钥，走一遍完整的「改 → 读 → 备份 → 多设备对齐」。
 *
 * 跑法：
 *   ./gradle-8.13/bin/gradle :e2e:changePasswordTest
 * 或手动：
 *   java -cp ... ChangePasswordE2EKt
 */
fun main() {
    println("=".repeat(60))
    println("改主密码 端到端验证")
    println("=".repeat(60))

    val dir = File(System.getProperty("java.io.tmpdir"), "vault-e2e-changepw-${System.currentTimeMillis()}")
    dir.mkdirs()
    val dbFile = File(dir, "vault.db")
    val file = VaultFile()

    // 生产参数：64MiB / 3 轮 / 并行 4
    val prodParams = Argon2Params()

    fun pass(msg: String) = println("  [OK] $msg")
    fun fail(msg: String): Nothing {
        println("  [FAIL] $msg")
        System.exit(1)
        error(msg)   // 让编译器相信这里永不返回
    }

    try {
        // ---------- 1. 建库 ----------
        println("\n[1] 用旧密码建库（生产参数）")
        val t0 = System.currentTimeMillis()
        val (oldRing, _) = file.createNew("oldpassword".toCharArray(), prodParams)
        val payload = VaultPayload(
            passwords = listOf(
                PasswordEntry(id = "p1", title = "GitHub", username = "me@x.com", password = "gh-secret-123"),
                PasswordEntry(id = "p2", title = "NAS", username = "testuser", password = System.getenv("VAULT_TEST_PASS") ?: ""),
                PasswordEntry(id = "p3", title = "银行", username = "", password = "123456", notes = "测试备注"),
            ),
            otpEntries = listOf(
                vault.model.OtpEntry(
                    id = "o1", issuer = "GitHub", account = "me@x.com",
                    secret = "JBSWY3DPEHPK3PXP",
                )
            ),
        )
        val bytes1 = file.write(oldRing, payload)
        dbFile.writeBytes(bytes1)
        pass("建库 ${bytes1.size} 字节，耗时 ${System.currentTimeMillis() - t0}ms")

        val oldDek = oldRing.requireDek()
        val oldSalt = oldRing.parts.salt.copyOf()

        // ---------- 2. 验证旧密码 ----------
        println("\n[2] 验证旧密码")
        fun verify(pw: String): Boolean = runCatching {
            val b = dbFile.readBytes()
            val (parts, _) = vault.store.VaultHeader.decode(b)
            VaultKeyring.unlock(parts, pw.toCharArray()).close()
            true
        }.getOrDefault(false)

        if (!verify("oldpassword")) fail("旧密码应该能验证通过")
        pass("旧密码验证通过")
        if (verify("wrongpassword")) fail("错误密码不该通过")
        pass("错误密码被正确拒绝")

        // ---------- 3. 改密码（模拟 DesktopVaultStore 的备份逻辑） ----------
        println("\n[3] 改主密码（含自动备份）")
        val t1 = System.currentTimeMillis()
        runCatching {
            dbFile.copyTo(File(dir, "vault.db.bak-test"), overwrite = false)
        }
        val (newRing, newBytes) = file.changePassword(oldRing, payload, "newpassword123".toCharArray(), prodParams)
        dbFile.writeBytes(newBytes)
        pass("改密码完成，耗时 ${System.currentTimeMillis() - t1}ms")

        if (!File(dir, "vault.db.bak-test").isFile) fail("没有生成备份文件")
        pass("备份文件已生成（${File(dir, "vault.db.bak-test").length()} 字节）")

        val newDek = newRing.requireDek()
        val newSalt = newRing.parts.salt

        // ---------- 4. 验证关键不变量 ----------
        println("\n[4] 验证关键不变量")

        if (!oldDek.contentEquals(newDek)) {
            fail("DEK 变了！生物识别会失效")
        }
        pass("DEK 保持不变（所以 Windows Hello / 指纹不用重录）")

        if (oldSalt.contentEquals(newSalt)) {
            fail("salt 没换，每次改密码都该换新 salt")
        }
        pass("salt 已更换")

        // ---------- 5. 新旧密码都能/不能开 ----------
        println("\n[5] 验证新旧密码")
        if (verify("oldpassword")) fail("旧密码必须开不了新库")
        pass("旧密码已失效")
        if (!verify("newpassword123")) fail("新密码必须能开")
        pass("新密码可用")

        // ---------- 6. 数据完整性 ----------
        println("\n[6] 验证数据完整性")
        val (reopenRing, _) = runCatching {
            val b = dbFile.readBytes()
            val (parts, _) = vault.store.VaultHeader.decode(b)
            val k = VaultKeyring.unlock(parts, "newpassword123".toCharArray())
            k to file.read("vault.db", b, k)
        }.getOrElse { fail("新密码读库失败：${it.message}") }

        val reloaded = file.read("vault.db", dbFile.readBytes(), reopenRing)
        if (reloaded.passwords.size != 3) fail("密码条数不对：${reloaded.passwords.size}")
        if (reloaded.otpEntries.size != 1) fail("OTP 条数不对：${reloaded.otpEntries.size}")
        val bank = reloaded.passwords.firstOrNull { it.id == "p3" }
        if (bank?.password != "123456") fail("密码内容损坏")
        if (bank?.notes != "测试备注") fail("中文备注损坏")
        pass("3 条密码 + 1 条 OTP 全部完好，中文正常")

        // ---------- 7. 多设备对齐 ----------
        println("\n[7] 多设备对齐（模拟另一台设备）")
        // 「另一台设备」拿着旧密码，读到的远端是新库
        val staleRing = VaultKeyring.unlock(
            vault.store.VaultHeader.decode(bytes1).first,
            "oldpassword".toCharArray(),
        )
        val remoteBytes = dbFile.readBytes()

        // 先确认会抛正确的异常
        val mismatch = runCatching { file.read("vault.db", remoteBytes, staleRing) }
        if (mismatch.exceptionOrNull() !is SaltMismatchException) {
            fail("应该抛 SaltMismatchException，实际 ${mismatch.exceptionOrNull()?.javaClass?.simpleName}")
        }
        pass("旧设备读到新库时抛 SaltMismatchException（界面能据此给正确引导）")

        // 用新密码对齐。
        //
        // 注意：alignWithRemote 只负责「让本地能用新密码读写」，
        // 它用**本地自己的数据**重写文件——数据合并是**下一步同步**的事。
        // 这里模拟旧设备本地有一条自己的记录。
        val localOnly = VaultPayload(
            passwords = listOf(
                PasswordEntry(id = "local-1", title = "旧设备本地记录", password = "localpw"),
            )
        )
        val aligned = file.alignWithRemote(
            remoteBytes = remoteBytes,
            newPassword = "newpassword123".toCharArray(),
            localKeyring = staleRing,
            localPayload = localOnly,
        ) ?: fail("对齐失败")

        val (alignedRing, alignedBytes) = aligned
        val alignedPayload = file.read("vault.db", alignedBytes, alignedRing)
        if (alignedPayload.passwords.size != 1) fail("对齐后本地数据不对：${alignedPayload.passwords.size}")
        if (alignedPayload.passwords[0].password != "localpw") fail("本地数据内容损坏")
        pass("对齐成功，本地数据完好（合并交给下一步同步）")

        val alignedDek = alignedRing.requireDek()
        if (!alignedDek.contentEquals(newDek)) fail("对齐后 DEK 不一致")
        pass("对齐后 DEK 仍是同一个（本机的生物识别继续有效）")

        // ---------- 8. 错误密码对齐必须被拒 ----------
        println("\n[8] 错误密码对齐必须被拒绝")
        val badAlign = file.alignWithRemote(
            remoteBytes, "wrongpass".toCharArray(), staleRing, VaultPayload(),
        )
        if (badAlign != null) fail("错误密码不该对齐成功")
        pass("错误密码被拒绝")

        // ---------- 9. 不同库拒绝对齐 ----------
        println("\n[9] 不同库必须拒绝对齐")
        val (otherRing, otherBytes) = file.createNew("another".toCharArray(), prodParams)
        val crossAlign = file.alignWithRemote(
            otherBytes, "another".toCharArray(), staleRing, VaultPayload(),
        )
        if (crossAlign != null) fail("两个不相干的库不该允许对齐——会把数据混在一起")
        pass("不同库被拒绝")

        println("\n" + "=".repeat(60))
        println("全部通过")
        println("=".repeat(60))

    } finally {
        // 清理测试目录
        runCatching { dir.deleteRecursively() }
    }
}
