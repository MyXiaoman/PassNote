package vault.desktop

import vault.store.RemoteVaultImporter
import java.io.File

/**
 * 桌面端的 [RemoteVaultImporter.LocalVault] 实现。
 *
 * 三个能力转发给 [DesktopVaultStore]，真正的逻辑在 core 的
 * `RemoteVaultImporter` 里 —— 和安卓端共用同一套。
 *
 * ### 为什么两端各写一个适配器
 *
 * 只有三个方法，且都是「转发 + 平台特有的文件操作」。
 * 强行合并会让 core 依赖平台 IO，得不偿失。
 */
class DesktopLocalVault(private val store: DesktopVaultStore) : RemoteVaultImporter.LocalVault {

    override fun exists(): Boolean = store.exists()

    /**
     * 备份本地库。
     *
     * 文件名带 UTC 时间戳（`RemoteVaultImporter.backupFileName()`），
     * 和安卓端生成的格式一致——这样两端的 .bak 文件能互相识别。
     */
    /**
     * 备份到**库文件自己所在的目录**（不再接受目录参数，见 N4）。
     *
     * ### 为什么改（b69 审查 P2）
     *
     * 原来 `runTakeover` 硬编码 `user.home/.vault-desktop`——
     * 而真实数据目录是 `%LOCALAPPDATA%\vault-desktop`。
     * `File.copyTo` 不会创建父目录，那个目录默认不存在 →
     * 抛 `FileNotFoundException` → 两层 runCatching 吞掉 →
     * `backupPath = null` → 界面照样显示「接管成功」。
     *
     * **也就是说桌面端的备份从来没有成功过。**
     *
     * 现在改用 `store.dbFile.parentFile`，和安卓一致，
     * 也保证备份和库在同一个目录（`DataWiper` 能清到）。
     */
    override fun backup(): String? {
        if (!store.exists()) return null
        val dir = store.dbFile.parentFile ?: return null
        val bak = File(dir, RemoteVaultImporter.backupFileName())
        return runCatching {
            // overwrite = false：同一秒两次接管不该覆盖掉唯一那份备份（P10）
            store.dbFile.copyTo(bak, overwrite = false)
            bak.absolutePath
        }.getOrNull()
    }

    /**
     * 用远端字节原子替换本地库。
     *
     * 走 `store.replaceWith()` → `writeAtomic()`：
     * 临时文件 → `fd.sync()` → `ATOMIC_MOVE`。
     */
    override fun replaceWith(bytes: ByteArray) {
        store.replaceWith(bytes)
    }
}
