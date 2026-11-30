package vault.store

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import java.io.File
import java.nio.file.Files

/**
 * 库备份扫描的测试。
 *
 * ### 为什么需要（方案 B）
 *
 * 接管会把旧库备份成 `vault.db.bak-yyyyMMdd-HHmmss`，但用户基本不知道它存在。
 *
 * 现在「设置 → 数据」会列出来，靠的就是这个扫描。
 * 它必须：
 * - 只认自己生成的命名（别把 `vault.db` 本体或别的文件当成备份）
 * - 按时间倒序（最新的在最上面）
 * - 文件名坏了也不能崩
 */
class VaultBackupsTest {

    private fun tempDir(): File =
        Files.createTempDirectory("vault-backups-test").toFile()

    private fun touch(dir: File, name: String, size: Int = 16): File {
        val f = File(dir, name)
        f.writeBytes(ByteArray(size))
        return f
    }

    @Test
    fun `列出备份并按时间倒序`() {
        val dir = tempDir()
        try {
            touch(dir, "vault.db.bak-20261130-190400")
            touch(dir, "vault.db.bak-20261129-080000")
            touch(dir, "vault.db.bak-20261201-120000")
            touch(dir, "vault.db")            // 本体，不该列
            touch(dir, "notes.txt")           // 无关文件

            val list = VaultBackups.list(dir)

            assertEquals(3, list.size, "应该只认出 3 份备份，实际 ${list.map { it.path }}")
            // 倒序：12-01 在最前
            assertTrue(
                list[0].path.endsWith("vault.db.bak-20261201-120000"),
                "最新的应排第一，实际 ${list[0].path}",
            )
            assertTrue(
                list[2].path.endsWith("vault.db.bak-20261129-080000"),
                "最旧的应排最后，实际 ${list[2].path}",
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `目录不存在时返回空列表不抛异常`() {
        assertEquals(emptyList(), VaultBackups.list(File("/definitely/not/exist")))
        assertEquals(emptyList(), VaultBackups.list(null))
    }

    @Test
    fun `解析文件名为 UTC 时间戳`() {
        // vault.db.bak-20261130-190400 → 2026-11-30 19:04:00 UTC
        val ms = VaultBackups.parseTimestamp("vault.db.bak-20261130-190400")
        assertTrue(ms != null, "应该能解析")
        val expected = java.time.LocalDateTime.of(2026, 11, 30, 19, 4, 0)
            .toInstant(java.time.ZoneOffset.UTC)
            .toEpochMilli()
        assertEquals(expected, ms, "解析出的时间戳不对")
    }

    @Test
    fun `文件名格式不对时返回 null 但仍然列出来`() {
        val dir = tempDir()
        try {
            // 用户可能手动改过名
            touch(dir, "vault.db.bak-handmade")

            val list = VaultBackups.list(dir)
            assertEquals(1, list.size, "名字不合规也该列出来，让用户看到")
            assertNull(list[0].timestampMillis, "但时间解析不出来")
            assertNull(list[0].humanTime(), "humanTime 也应为 null")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `humanSize 在三个量级上都合理`() {
        val small = VaultBackups.Backup("/x", 512, null)
        val kb = VaultBackups.Backup("/x", 2048, null)
        val mb = VaultBackups.Backup("/x", 2L * 1024 * 1024, null)

        assertEquals("512 B", small.humanSize())
        assertEquals("2.0 KB", kb.humanSize())
        assertEquals("2.0 MB", mb.humanSize())
    }

    @Test
    fun `recent 最多只取 5 条`() {
        val dir = tempDir()
        try {
            // 造 8 份
            repeat(8) { i ->
                touch(dir, "vault.db.bak-2026120${i + 1}-120000")
            }

            val all = VaultBackups.list(dir)
            val recent = VaultBackups.recent(dir)

            assertEquals(8, all.size)
            assertEquals(VaultBackups.MAX_SHOWN, recent.size, "最多显示 5 条")
            // 且是最新的那 5 条
            assertEquals(all.take(5).map { it.path }, recent.map { it.path })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `前缀和 RemoteVaultImporter 生成的文件名一致`() {
        // 两端靠这个前缀互相识别。如果 RemoteVaultImporter 改了格式
        // 而这里没跟，备份就扫不出来了。
        val generated = RemoteVaultImporter.backupFileName(1_700_000_000_000L)
        assertTrue(
            generated.startsWith(VaultBackups.PREFIX),
            "生成的文件名 $generated 应该以 ${VaultBackups.PREFIX} 开头",
        )
        assertTrue(
            VaultBackups.parseTimestamp(generated) != null,
            "生成的 $generated 应该能被自己的解析器认出来——否则列表里查不到时间",
        )
    }
}
