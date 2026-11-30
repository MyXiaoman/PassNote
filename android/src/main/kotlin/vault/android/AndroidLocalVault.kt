package vault.android

import vault.store.RemoteVaultImporter
import java.io.File

/**
 * 安卓端的 [RemoteVaultImporter.LocalVault] 实现。
 *
 * 三个能力都直接转发给 [VaultDiskStore]，
 * 真正的逻辑在 core 的 `RemoteVaultImporter` 里，两端共用。
 */
class AndroidLocalVault(private val store: VaultDiskStore) : RemoteVaultImporter.LocalVault {

    override fun exists(): Boolean = store.exists()

    /**
     * 备份本地库。
     *
     * 文件名带时间戳（UTC），同一个目录里可以留多份。
     * 失败返回 null——备份失败不该阻断接管，但用户会失去回滚余地，
     * 所以界面上的提示里会提一句「旧库已另存为 .bak」。
     */
    /**
     * 备份到**库文件自己所在的目录**（和桌面端一致）。
     *
     * 不再接受目录参数（N4）——两端都该备份到库旁边，
     * 这样 `DataWiper` 的「清除所有数据」才能一并清掉。
     */
    override fun backup(): String? {
        if (!store.exists()) return null
        val dir = store.dbFile.parentFile ?: return null
        val bak = File(dir, RemoteVaultImporter.backupFileName())
        return runCatching {
            // overwrite = false：避免同一秒两次接管覆盖掉唯一备份
            store.dbFile.copyTo(bak, overwrite = false)
            bak.absolutePath
        }.getOrNull()
    }

    /**
     * 用远端字节原子替换本地库。
     *
     * 走 `store.replaceWith()` → `writeAtomic()`，
     * 内部是「写临时文件 → fsync → ATOMIC_MOVE」。
     *
     * **不能直接 `dbFile.writeBytes()`**：写一半断电会留下损坏的库，
     * 而这时备份可能也来不及做（已经在覆盖流程里了）。
     */
    override fun replaceWith(bytes: ByteArray) {
        store.replaceWith(bytes)
    }
}
