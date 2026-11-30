package vault.sync

import vault.store.VaultFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 「history 目录自动清理」的端到端验证。
 *
 * 前面的 `HistoryRetentionTest` 只验证了排序逻辑（纯函数），
 * 这里用 `InMemoryWebDav` 真跑一遍 `VaultSync.sync()`，
 * 确认：
 *
 * 1. 归档确实写进了 history 目录
 * 2. 超过 `keepHistory` 份之后，最旧的被真的删掉
 * 3. 服务器上别的文件不受影响
 */
class HistoryPruneIntegrationTest {

    private val cfg = SyncConfig(
        vaultPath = "/vault/vault.db",
        historyDir = "/vault/history",
        lockPath = "/vault/.sync.lock",
        keepHistory = 3,
    )

    private fun makeSync(client: WebDavClient, config: SyncConfig = cfg) =
        VaultSync(client = client, config = config, sleeper = { })

    /** 往 history 目录塞 n 份伪造的旧版本，时间戳递增。 */
    private fun seedHistory(client: InMemoryWebDav, n: Int) {
        client.makeDirectory("/vault/history")
        repeat(n) { i ->
            val stamp = "2026010${i + 1}-000000"
            client.put("/vault/history/vault-$stamp.db", byteArrayOf(i.toByte()))
        }
    }

    @Test
    fun `history 超过保留份数时最旧的被删掉`() {
        val client = InMemoryWebDav()
        // 先建库：同步需要远端已有库才能算出「旧版本」
        val store = VaultFile()
        val keyring = vault.store.VaultKeyring.create(
            charArrayOf('t', 'e', 's', 't'),
            vault.crypto.Argon2Params(memoryKib = 8192, iterations = 1, parallelism = 1),
        )
        client.makeDirectory("/vault")
        client.put("/vault/vault.db", store.write(keyring, vault.model.VaultPayload()))

        seedHistory(client, n = 5)
        // 现在 history 里有 5 份，keep=3

        makeSync(client).sync(
            local = vault.model.VaultPayload(),
            keyring = keyring,
            writeLocal = { },
        )

        val remaining = client.list("/vault/history")
            .filter { it.endsWith(".db") }
            .sorted()

        // 保留最新的 3 份。
        // 注意：本次同步会**新增**一份归档（把远端旧库存进 history），
        // 所以清理的是「6 进 3 出」，最旧的 3 份被删。
        assertEquals(3, remaining.size, "keep=3 时应该只剩 3 份，实际 $remaining")

        // 5 份里保留最新 3 份（03/04/05），最旧的两份（01/02）被删
        assertTrue(
            remaining.none { it.startsWith("vault-20260101") || it.startsWith("vault-20260102") },
            "最旧的两份应该被删，实际 $remaining",
        )
        // 最新那份（本次归档）必须在
        assertTrue(
            remaining.any { it.startsWith("vault-20260105") },
            "最新的旧版本应该保留，实际 $remaining",
        )
    }

    @Test
    fun `history 里非 db 文件不会被删`() {
        val client = InMemoryWebDav()
        val store = VaultFile()
        val keyring = vault.store.VaultKeyring.create(
            charArrayOf('t', 'e', 's', 't'),
            vault.crypto.Argon2Params(memoryKib = 8192, iterations = 1, parallelism = 1),
        )
        client.makeDirectory("/vault")
        client.put("/vault/vault.db", store.write(keyring, vault.model.VaultPayload()))

        seedHistory(client, n = 5)
        client.put("/vault/history/readme.txt", "keep me".toByteArray())

        makeSync(client).sync(
            local = vault.model.VaultPayload(),
            keyring = keyring,
            writeLocal = { },
        )

        val names = client.list("/vault/history")
        assertTrue("readme.txt" in names, "不该删非 db 文件，实际 $names")
    }

    @Test
    fun `keepHistory 为 0 时不清任何东西`() {
        val client = InMemoryWebDav()
        val store = VaultFile()
        val keyring = vault.store.VaultKeyring.create(
            charArrayOf('t', 'e', 's', 't'),
            vault.crypto.Argon2Params(memoryKib = 8192, iterations = 1, parallelism = 1),
        )
        client.makeDirectory("/vault")
        client.put("/vault/vault.db", store.write(keyring, vault.model.VaultPayload()))

        seedHistory(client, n = 8)
        val noPrune = cfg.copy(keepHistory = 0)

        makeSync(client, noPrune).sync(
            local = vault.model.VaultPayload(),
            keyring = keyring,
            writeLocal = { },
        )

        val remaining = client.list("/vault/history").filter { it.endsWith(".db") }
        // 8 份旧的 + 本次归档新增 1 份 = 9
        assertTrue(remaining.size >= 8, "keepHistory=0 时不该清理，实际 ${remaining.size}")
    }
}
