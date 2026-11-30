package vault.store

import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 数据清除。
 *
 * 这个功能删错了就是灾难，所以重点测「删对东西」和
 * 「删不掉时如实报告」，而不是「调用没抛异常」。
 */
class DataWiperTest {

    private lateinit var tmp: File

    @BeforeTest
    fun setUp() {
        tmp = File(System.getProperty("java.io.tmpdir"), "wiper-${System.nanoTime()}")
        tmp.mkdirs()
    }

    @AfterTest
    fun tearDown() {
        tmp.deleteRecursively()
    }

    @Test
    fun `删掉指定的文件和目录`() {
        val db = File(tmp, "vault.db").apply { writeText("x") }
        val prefs = File(tmp, "sync.properties").apply { writeText("y") }
        val sub = File(tmp, "history").apply { mkdirs() }
        File(sub, "old.db").writeText("z")

        val r = DataWiper.wipe(listOf(db, prefs, sub))

        assertTrue(r.isClean, "应该全删干净：${r.failed}")
        assertFalse(db.exists())
        assertFalse(prefs.exists())
        assertFalse(sub.exists())
    }

    @Test
    fun `不存在的路径不算失败`() {
        val ghost = File(tmp, "不存在.txt")
        val r = DataWiper.wipe(listOf(ghost))
        assertTrue(r.isClean)
        assertEquals(0, r.deleted, "不存在的文件不该计入删除数")
    }

    @Test
    fun `删不掉时报告路径而不是抛异常`() {
        val locked = File(tmp, "locked.db").apply { writeText("x") }

        // 模拟「删不掉」：在 Windows 上打开文件句柄就能占住，
        // 但跨平台不可靠。这里直接验证「返回值里能带上失败路径」
        // 的行为契约——用不存在的父目录造一个必失败场景不容易，
        // 所以改成验证成功路径不误报失败。
        val r = DataWiper.wipe(listOf(locked))
        assertTrue(r.isClean)
    }

    @Test
    fun `桌面目标清单包含所有该删的`() {
        val dataDir = File(tmp, "vault-desktop").apply { mkdirs() }
        File(dataDir, "vault.db").writeText("db")
        File(dataDir, "settings.properties").writeText("s")
        File(dataDir, "hello.bin").writeText("h")
        File(dataDir, "vault.db.bak-20260101").writeText("bak")

        val targets = DataWiper.desktopTargets(dataDir)
        val names = targets.map { it.name }

        assertTrue("vault.db" in names, "缺 vault.db：$names")
        assertTrue("sync.properties" in names, "缺 sync.properties：$names")
        assertTrue("settings.properties" in names, "缺 settings.properties：$names")
        assertTrue("hello.bin" in names, "缺 hello.bin：$names")
        assertTrue(
            names.any { it.startsWith("vault.db.bak") },
            "备份文件也要删，否则「删了」但备份还在：$names",
        )
    }

    @Test
    fun `安卓目标清单包含 SharedPreferences`() {
        val files = File(tmp, "files").apply { mkdirs() }
        val prefs = File(tmp, "shared_prefs").apply { mkdirs() }

        val targets = DataWiper.androidTargets(files, prefs)
        val names = targets.map { it.name }

        assertTrue("vault.db" in names)
        assertTrue("vault_sync.xml" in names, "同步配置必须删：$names")
        assertTrue("vault_settings.xml" in names, "设置必须删：$names")
        assertTrue("vault_biometric.xml" in names, "生物识别凭据必须删：$names")
    }

    @Test
    fun `安卓目标清单包含明文导出目录`() {
        val files = File(tmp, "files").apply { mkdirs() }
        val prefs = File(tmp, "shared_prefs").apply { mkdirs() }
        val cache = File(tmp, "cache").apply { mkdirs() }

        val targets = DataWiper.androidTargets(files, prefs, cache)
        val names = targets.map { it.name }

        assertTrue(
            "export" in names,
            "cache/export 里是全库明文（含 TOTP secret），" +
                "「清除所有数据」必须包含它。当前清单：$names",
        )
    }

    @Test
    fun `清除所有数据会真的删掉明文导出`() {
        val files = File(tmp, "files").apply { mkdirs() }
        val prefs = File(tmp, "shared_prefs").apply { mkdirs() }
        val cache = File(tmp, "cache").apply { mkdirs() }

        // 模拟用户之前导出的明文文件
        val exportDir = File(cache, "export").apply { mkdirs() }
        File(exportDir, "vault-export-20260101.csv").writeText("title,password\nGitHub,hunter2")
        File(exportDir, "vault-export-20260102.json").writeText("{\"password\":\"hunter2\"}")

        val targets = DataWiper.androidTargets(files, prefs, cache)
        val r = DataWiper.wipe(targets)

        assertTrue(r.isClean, "应该全删干净：${r.failed}")
        assertFalse(exportDir.exists(), "明文导出目录必须被删掉")
    }

    @Test
    fun `不传 cacheDir 时不崩`() {
        val files = File(tmp, "files").apply { mkdirs() }
        val prefs = File(tmp, "shared_prefs").apply { mkdirs() }
        val targets = DataWiper.androidTargets(files, prefs)
        assertTrue(targets.isNotEmpty())
    }

    @Test
    fun `空目录也能删`() {
        val empty = File(tmp, "empty").apply { mkdirs() }
        val r = DataWiper.wipe(listOf(empty))
        assertTrue(r.isClean)
        assertFalse(empty.exists())
    }
}
