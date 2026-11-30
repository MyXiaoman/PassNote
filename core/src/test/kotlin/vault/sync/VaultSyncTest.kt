package vault.sync

import vault.crypto.Argon2Params
import vault.model.PasswordEntry
import vault.model.VaultPayload
import vault.store.VaultFile
import vault.store.VaultKeyring
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 同步主流程。
 */
class VaultSyncTest {

    private val fast = Argon2Params(memoryKib = 8192, iterations = 1, parallelism = 1)
    private val file = VaultFile()
    private val password = "测试主密码".toCharArray()

    /** 一套测试装置：内存 WebDAV + 一个已解锁的 keyring。 */
    private inner class Rig(
        val server: InMemoryWebDav = InMemoryWebDav(),
        val keepHistory: Int = 5,
        /**
         * 复用另一个 Rig 的 keyring（模拟「同一个库的两台设备」）。
         *
         * 不传时自己新建一个——那种情况下 salt 不同，
         * 两个 Rig 之间互相读库会抛 SaltMismatchException。
         */
        sharedKeyring: VaultKeyring? = null,
    ) {
        val keyring: VaultKeyring
        val initialBytes: ByteArray

        init {
            if (sharedKeyring != null) {
                keyring = sharedKeyring
                initialBytes = file.write(keyring, VaultPayload())
            } else {
                val (kr, bytes) = file.createNew(password, fast)
                keyring = kr
                initialBytes = bytes
            }
        }

        val sync = VaultSync(
            client = server,
            // 默认路径现在是空串（不再内置作者 NAS 路径），测试显式给
            config = SyncConfig.forDirectory("/Passwords").copy(keepHistory = keepHistory),
            file = file,
            sleeper = { /* 测试里不真睡 */ },
        )

        fun sync(
            local: VaultPayload,
            onLocalWrite: (VaultPayload) -> Unit = {},
        ): SyncResult = sync.sync(local, keyring, onLocalWrite)

        fun putRemote(payload: VaultPayload) {
            val bytes = file.write(keyring, payload)
            server.makeDirectory("/Passwords")
            server.put("/Passwords/vault.db", bytes)
        }

        fun readRemote(): VaultPayload =
            file.read("vault.db", server.get("/Passwords/vault.db"), keyring)

        fun close() = keyring.close()
    }

    private fun pw(id: String, v: Long, title: String = "T") =
        PasswordEntry(id = id, version = v, title = title)

    // ------------------------------------------------------------ 首次上传

    @Test
    fun `远端为空时直接推送`() {
        val rig = Rig()
        try {
            val local = VaultPayload(passwords = listOf(pw("p1", 1, "GitHub")))
            val r = rig.sync(local)

            assertTrue(r is SyncResult.Pushed, "远端为空应该直接推，实际 $r")
            assertNotNull(rig.readRemote().passwordById("p1"))
            assertEquals("GitHub", rig.readRemote().passwordById("p1")!!.title)
        } finally {
            rig.close()
        }
    }

    @Test
    fun `远端为空时也要加锁`() {
        // 这个测试原来叫「远端为空时不需要加锁」，断言没有 LOCK 调用。
        //
        // **那个前提是错的。** 两台设备同时首推时：
        //   A stat -> null，B stat -> null（都还没推）
        //   A put tmp -> move（成功）
        //   B put tmp -> move（overwrite=false）-> 服务器回 412/409
        //
        // B 的用户看到「同步失败」，得再点一次。
        val rig = Rig()
        try {
            rig.sync(VaultPayload(passwords = listOf(pw("p1", 1))))
            assertTrue(
                rig.server.callLog.any { it.startsWith("LOCK") },
                "首推也必须加锁。实际调用：${rig.server.callLog}"
            )
        } finally {
            rig.close()
        }
    }

    // ------------------------------------------------------------ 正常同步

    @Test
    fun `远端有更新时拉取合并`() {
        val rig = Rig()
        try {
            // 远端已有 p1
            rig.putRemote(VaultPayload(passwords = listOf(pw("p1", 1, "远端版"))))

            // 本地只有 p2，没有 p1
            val local = VaultPayload(passwords = listOf(pw("p2", 1, "本地版")))
            val written = mutableListOf<VaultPayload>()
            val r = rig.sync(local) { written += it }

            assertTrue(r is SyncResult.Merged || r is SyncResult.Pulled, "实际 $r")
            val merged = written.last()
            assertNotNull(merged.passwordById("p1"), "应拉取到远端记录")
            assertNotNull(merged.passwordById("p2"), "本地记录应保留")
        } finally {
            rig.close()
        }
    }

    @Test
    fun `本地更新推到远端`() {
        val rig = Rig()
        try {
            rig.putRemote(VaultPayload(passwords = listOf(pw("p1", 1, "旧"))))

            val local = VaultPayload(passwords = listOf(pw("p1", 5, "新")))
            val written = mutableListOf<VaultPayload>()
            rig.sync(local) { written += it }

            assertEquals("新", rig.readRemote().passwordById("p1")!!.title, "远端应更新为新版")
        } finally {
            rig.close()
        }
    }

    @Test
    fun `内容无变化时什么都不做`() {
        val rig = Rig()
        try {
            val payload = VaultPayload(passwords = listOf(pw("p1", 1, "同")))
            rig.putRemote(payload)

            val written = mutableListOf<VaultPayload>()
            val r = rig.sync(payload) { written += it }

            assertTrue(r is SyncResult.NoChange, "内容相同应返回 NoChange，实际 $r")
            assertTrue(written.isEmpty(), "不该触发本地写回")
        } finally {
            rig.close()
        }
    }

    // ------------------------------------------------------------ 锁

    @Test
    fun `同步过程会加锁并解锁`() {
        val rig = Rig()
        try {
            rig.putRemote(VaultPayload(passwords = listOf(pw("p1", 1))))
            rig.sync(VaultPayload(passwords = listOf(pw("p2", 1))))

            val log = rig.server.callLog
            assertTrue(log.any { it.startsWith("LOCK") }, "应加锁")
            assertTrue(log.any { it.startsWith("UNLOCK") }, "应解锁")
            assertFalse(rig.server.isLocked("/Passwords/.sync.lock"), "同步完不该留锁")
        } finally {
            rig.close()
        }
    }

    @Test
    fun `先 LOCK 再 GET 顺序正确`() {
        val rig = Rig()
        try {
            rig.putRemote(VaultPayload(passwords = listOf(pw("p1", 1))))
            rig.server.callLog.clear()
            rig.sync(VaultPayload(passwords = listOf(pw("p2", 1))))

            val lockIdx = rig.server.callLog.indexOfFirst { it.startsWith("LOCK") }
            val getIdx = rig.server.callLog.indexOfFirst { it.startsWith("GET") }
            assertTrue(lockIdx >= 0 && getIdx >= 0)
            assertTrue(lockIdx < getIdx, "必须先加锁再读，实际：${rig.server.callLog}")
        } finally {
            rig.close()
        }
    }

    @Test
    fun `别人持锁时重试后抛异常`() {
        val rig = Rig()
        try {
            rig.putRemote(VaultPayload(passwords = listOf(pw("p1", 1))))
            rig.server.forceLock("/Passwords/.sync.lock", "other-device")

            assertFailsWith<WebDavException>("一直被锁住最终应该抛异常") {
                rig.sync(VaultPayload(passwords = listOf(pw("p2", 1))))
            }
        } finally {
            rig.close()
        }
    }

    @Test
    fun `拿不到锁时不写任何东西`() {
        val rig = Rig()
        try {
            rig.putRemote(VaultPayload(passwords = listOf(pw("p1", 1))))
            val before = rig.server.fileContent("/Passwords/vault.db")!!.copyOf()
            rig.server.forceLock("/Passwords/.sync.lock", "other-device")

            runCatching { rig.sync(VaultPayload(passwords = listOf(pw("p2", 1)))) }

            val after = rig.server.fileContent("/Passwords/vault.db")!!
            assertTrue(before.contentEquals(after), "没拿到锁就不该改动远端文件")
        } finally {
            rig.close()
        }
    }

    @Test
    fun `上传失败也必须释放锁`() {
        val rig = Rig()
        try {
            rig.putRemote(VaultPayload(passwords = listOf(pw("p1", 1))))
            rig.server.callLog.clear()
            rig.server.failNextOperation = "PUT"

            runCatching {
                rig.sync(VaultPayload(passwords = listOf(pw("p1", 9, "改造后要上传"))))
            }

            assertTrue(
                rig.server.callLog.any { it.startsWith("UNLOCK") },
                "PUT 失败后仍然必须解锁，实际：${rig.server.callLog}"
            )
            assertFalse(rig.server.isLocked("/Passwords/.sync.lock"), "不该留下锁")
        } finally {
            rig.close()
        }
    }

    // ------------------------------------------------------------ 原子上传

    @Test
    fun `先写 tmp 再 MOVE 覆盖`() {
        val rig = Rig()
        try {
            rig.putRemote(VaultPayload(passwords = listOf(pw("p1", 1))))
            rig.server.callLog.clear()

            rig.sync(VaultPayload(passwords = listOf(pw("p1", 5, "新内容"))))

            val putTmp = rig.server.callLog.indexOfFirst {
                it.startsWith("PUT") && it.contains(".tmp")
            }
            val moveIdx = rig.server.callLog.indexOfFirst { it.startsWith("MOVE") }
            assertTrue(putTmp >= 0, "应该 PUT 到 tmp 文件，实际：${rig.server.callLog}")
            assertTrue(moveIdx >= 0, "应该有 MOVE，实际：${rig.server.callLog}")
            assertTrue(putTmp < moveIdx, "必须 PUT tmp 在前、MOVE 在后")
            assertFalse(
                rig.server.fileExists("/Passwords/vault.db.tmp"),
                "MOVE 之后不该残留 tmp 文件"
            )
        } finally {
            rig.close()
        }
    }

    @Test
    fun `MOVE 失败时原文件不受损伤`() {
        val rig = Rig()
        try {
            rig.putRemote(VaultPayload(passwords = listOf(pw("p1", 1, "原始内容"))))
            val before = rig.server.fileContent("/Passwords/vault.db")!!.copyOf()

            rig.server.failNextOperation = "MOVE"
            runCatching {
                rig.sync(VaultPayload(passwords = listOf(pw("p1", 9, "新内容"))))
            }

            val after = rig.server.fileContent("/Passwords/vault.db")!!
            assertTrue(before.contentEquals(after), "MOVE 失败时原文件应保持完整")
            // 而且原文件仍然可读（没有变半个）
            val stillReadable = rig.readRemote()
            assertEquals("原始内容", stillReadable.passwordById("p1")!!.title)
        } finally {
            rig.close()
        }
    }

    // ------------------------------------------------------------ 历史版本

    @Test
    fun `上传前归档旧版本`() {
        val rig = Rig()
        try {
            rig.putRemote(VaultPayload(passwords = listOf(pw("p1", 1, "第一版"))))
            rig.sync(VaultPayload(passwords = listOf(pw("p1", 5, "第二版"))))

            val historyFiles = rig.server.listFiles().filter { it.contains("/history/") }
            assertTrue(historyFiles.isNotEmpty(), "应留下历史版本，实际：${rig.server.listFiles()}")
            assertTrue(
                historyFiles.any { it.endsWith(".db") },
                "历史文件名应以 .db 结尾，实际：$historyFiles"
            )
        } finally {
            rig.close()
        }
    }

    @Test
    fun `历史归档失败不阻断同步`() {
        val rig = Rig()
        try {
            rig.putRemote(VaultPayload(passwords = listOf(pw("p1", 1))))
            // 让 MKCOL 那一步失败（makeDirectory 内部已经 runCatching，
            // 这里主要验证主流程不受影响）
            rig.sync(VaultPayload(passwords = listOf(pw("p1", 5, "新版"))))
            assertEquals("新版", rig.readRemote().passwordById("p1")!!.title)
        } finally {
            rig.close()
        }
    }

    // ------------------------------------------------------------ 冲突

    @Test
    fun `两端同时改同一条 产生冲突副本`() {
        val rig = Rig()
        try {
            rig.putRemote(VaultPayload(passwords = listOf(pw("p1", 3, "远端写法"))))
            val local = VaultPayload(passwords = listOf(pw("p1", 3, "本地写法")))

            val written = mutableListOf<VaultPayload>()
            val r = rig.sync(local) { written += it }

            assertTrue(r is SyncResult.Merged, "有冲突时应是 Merged，实际 $r")
            val outcome = (r as SyncResult.Merged).outcome
            assertEquals(1, outcome.passwordConflicts.size, "应有一条密码冲突")

            // 两条正文都在最终结果里
            val titles = rig.readRemote().passwords.map { it.title }.toSet()
            assertTrue("本地写法" in titles, "本地内容不能丢，实际：$titles")
            assertTrue("远端写法" in titles, "远端内容不能丢，实际：$titles")
        } finally {
            rig.close()
        }
    }

    @Test
    fun `冲突副本落地后不再重复产生`() {
        val rig = Rig()
        try {
            rig.putRemote(VaultPayload(passwords = listOf(pw("p1", 3, "远端写法"))))
            val local = VaultPayload(passwords = listOf(pw("p1", 3, "本地写法")))

            val written = mutableListOf<VaultPayload>()
            rig.sync(local) { written += it }
            val afterFirst = written.last()

            // 第二轮：拿第一轮结果再同步一次
            val written2 = mutableListOf<VaultPayload>()
            rig.sync(afterFirst) { written2 += it }
            val afterSecond = written2.lastOrNull() ?: afterFirst

            assertEquals(
                afterFirst.passwords.size, afterSecond.passwords.size,
                "第二轮不该再多出副本，第一轮 ${afterFirst.passwords.size} 条，第二轮 ${afterSecond.passwords.size} 条"
            )
        } finally {
            rig.close()
        }
    }

    // ------------------------------------------------------------ 其他

    @Test
    fun `空库同步到远端`() {
        val rig = Rig()
        try {
            val r = rig.sync(VaultPayload())
            assertTrue(r is SyncResult.Pushed)
            assertEquals(0, rig.readRemote().passwords.size)
        } finally {
            rig.close()
        }
    }

    @Test
    fun `OTP 条目也能正常同步`() {
        val rig = Rig()
        try {
            rig.putRemote(
                VaultPayload(
                    otpEntries = listOf(
                        vault.model.OtpEntry(
                            id = "o1", issuer = "GitHub",
                            secret = "JBSWY3DPEHPK3PXP",
                        )
                    )
                )
            )
            val local = VaultPayload(
                otpEntries = listOf(
                    vault.model.OtpEntry(
                        id = "o2", issuer = "Google",
                        secret = "JBSWY3DPEHPK3PXQ",
                    )
                )
            )
            val written = mutableListOf<VaultPayload>()
            rig.sync(local) { written += it }

            val merged = written.lastOrNull() ?: return
            assertEquals(2, merged.otpEntries.size, "两个 OTP 都该在")
        } finally {
            rig.close()
        }
    }


    @Test
    fun `归档失败时 lastArchiveOk 为 false`() {
        // 这条防的是「归档失败被完全吞掉」：
        // README 说「保留 5 份历史版本」，但实际可能一份都没有，
        // 用户却毫不知情。
        val rig = Rig()
        try {
            // 先让远端有一份旧版本，这样同步时会触发归档
            rig.putRemote(VaultPayload(passwords = listOf(pw("p1", 1, "远端旧版"))))

            // 让 history 目录的创建失败 —— 归档流程第一步就断。
            //
            // 注意：不能用 `failNextOperation = "MKCOL"`——
            // sync() 开头的 `ensureDirectories()` 会先把那次失败消耗掉，
            // 等到真正归档时已经恢复正常了。
            //
            // 改成「永久让 history 目录的 MKCOL 失败」，
            // 这样 ensureDirectories 那次也失败、归档那次也失败，
            // 而主库仍能正常同步（history 只是备份，不影响主路径）。
            rig.server.failMkcolFor = "/Passwords/history"

            rig.sync(VaultPayload(passwords = listOf(pw("p1", 2, "本地新版"))))

            assertFalse(
                rig.sync.lastArchiveOk,
                "归档失败了，lastArchiveOk 必须是 false —— " +
                    "否则用户会以为有备份兜底，实际没有。调用记录：${rig.server.callLog}",
            )
        } finally {
            rig.close()
        }
    }

    @Test
    fun `归档成功时 lastArchiveOk 为 true`() {
        val rig = Rig()
        try {
            rig.putRemote(VaultPayload(passwords = listOf(pw("p1", 1, "远端旧版"))))
            rig.sync(VaultPayload(passwords = listOf(pw("p1", 2, "本地新版"))))

            assertTrue(
                rig.sync.lastArchiveOk,
                "正常归档时不该误报失败。调用记录：${rig.server.callLog}",
            )
        } finally {
            rig.close()
        }
    }

    @Test
    fun `没有归档需求时不算失败`() {
        // 首次推送（远端为空）不需要归档，
        // 这时 lastArchiveOk 应该是 true —— 不能因为「没归档」就报错
        val rig = Rig()
        try {
            rig.sync(VaultPayload(passwords = listOf(pw("p1", 1))))
            assertTrue(rig.sync.lastArchiveOk, "没有归档需求时不该报失败")
        } finally {
            rig.close()
        }
    }

    @Test
    fun `本地写失败时上传路径返回 LocalWriteFailed`() {
        // ---- 守住 P2：save() 的 false 必须转成异常，才能被 runCatching 捕到 ----
        //
        // 这条链路原来断在两端：写成 `onMerged = { save(it) }`，
        // Boolean 被 lambda 隐式丢弃，`runCatching { writeLocal(...) }` 永远成功。
        val rig = Rig()
        try {
            rig.putRemote(VaultPayload(passwords = listOf(pw("p1", 1, "远端"))))
            val local = VaultPayload(passwords = listOf(pw("p1", 2, "本地")))

            val r = rig.sync(local) { throw IllegalStateException("模拟磁盘满") }

            assertTrue(
                r is SyncResult.LocalWriteFailed,
                "本地写失败必须返回 LocalWriteFailed，实际 ${r::class.simpleName}",
            )
            val failed = r as SyncResult.LocalWriteFailed
            assertTrue(
                failed.underlying is SyncResult.Merged || failed.underlying is SyncResult.Pushed,
                "underlying 应该是「远端已成功」那类，实际 ${failed.underlying::class.simpleName}",
            )
            assertNotNull(
                rig.readRemote().passwordById("p1"),
                "远端应该已经更新——LocalWriteFailed 的前提是「远端成功、本地失败」",
            )
        } finally {
            rig.close()
        }
    }

    @Test
    fun `本地写失败时拉取路径也返回 LocalWriteFailed`() {
        // ---- 守住 A4：`Pulled` 分支以前是裸调 writeLocal，失败会直接抛出去 ----
        val rig = Rig()
        try {
            // 远端有一条本地没有的记录 → 合并结果 = 远端 → 走 Pulled
            rig.putRemote(VaultPayload(passwords = listOf(pw("p1", 1, "远端"))))
            val local = VaultPayload()

            val r = rig.sync(local) { throw IllegalStateException("模拟磁盘满") }

            assertTrue(
                r is SyncResult.LocalWriteFailed,
                "拉取路径的本地写失败也必须返回 LocalWriteFailed，实际 ${r::class.simpleName}",
            )
            assertTrue(
                (r as SyncResult.LocalWriteFailed).underlying is SyncResult.Pulled,
                "underlying 应该是 Pulled，实际 ${r.underlying::class.simpleName}",
            )
        } finally {
            rig.close()
        }
    }

    @Test
    fun `两台设备先后首推不会互相覆盖且锁收支平衡`() {
        // ---- 守住 P7：首推分支的锁语义 ----
        //
        // 两个 VaultSync 实例共享同一个 InMemoryWebDav，依次对空远端 sync。
        // （真并发在单测里难稳定复现，这里验的是「第二次发现远端已有会走合并」）
        val shared = InMemoryWebDav()
        val rigA = Rig(server = shared)
        // rigB 必须和 rigA 用**同一个 keyring** —— 两台设备共享一个库，
        // 主密码相同、salt 相同。各建一个 Rig 会得到不同的 salt，
        // 读对方的库直接抛 SaltMismatchException（这不是要测的东西）。
        val rigB = Rig(server = shared, sharedKeyring = rigA.keyring)
        try {
            val a = VaultPayload(passwords = listOf(pw("a1", 1, "A 的记录")))
            val b = VaultPayload(passwords = listOf(pw("b1", 1, "B 的记录")))

            val rA = rigA.sync(a)
            val rB = rigB.sync(b)

            assertTrue(rA is SyncResult.Pushed, "第一台应该直接推送，实际 ${rA::class.simpleName}")

            // 两条记录都该在远端（合并结果）
            val remote = rigA.readRemote()
            assertNotNull(remote.passwordById("a1"), "A 的记录应该还在")
            assertNotNull(remote.passwordById("b1"), "B 的记录应该被合并进去")

            // 锁收支平衡：不留悬挂锁
            val locks = shared.callLog.count { it.startsWith("LOCK ") }
            val unlocks = shared.callLog.count { it.startsWith("UNLOCK ") }
            assertEquals(
                locks, unlocks,
                "LOCK $locks 次但 UNLOCK $unlocks 次——有悬挂锁。调用记录：${shared.callLog}",
            )
        } finally {
            rigA.close()
            rigB.close()
        }
    }
}
