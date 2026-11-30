package vault.store

import java.io.File

/**
 * 清除所有本地数据。
 *
 * ### 为什么放在 core
 *
 * 「该删哪些文件」是**跨平台一致的规则**，不该两端各写一遍。
 * 各平台只需要提供一个「数据目录」和「额外要删的文件清单」。
 *
 * ### 删不掉怎么办
 *
 * 逐个删，**收集失败项而不是中途抛异常**。
 * 理由：能删多少删多少，比「因为一个文件被占用就全部没删」好。
 * 但要把失败清单返回给调用方，界面必须如实告诉用户「有 N 个没删掉」——
 * 不能假装删干净了。
 */
object DataWiper {

    /**
     * 删除结果。
     *
     * @param deleted 成功删掉的文件/目录数
     * @param failed 删失败的路径（用户需要知道）
     */
    data class Result(
        val deleted: Int,
        val failed: List<String>,
    ) {
        val isClean: Boolean get() = failed.isEmpty()
    }

    /**
     * 递归删除，但**不抛异常**。
     *
     * @param targets 要删的文件或目录
     */
    fun wipe(targets: List<File>): Result {
        var count = 0
        val failed = mutableListOf<String>()

        for (t in targets) {
            if (!t.exists()) continue
            val ok = runCatching {
                if (t.isDirectory) {
                    // deleteRecursively 返回 false 表示有删不掉的
                    t.deleteRecursively()
                } else {
                    t.delete()
                }
            }.getOrDefault(false)

            if (ok && !t.exists()) {
                count++
            } else {
                failed += t.absolutePath
            }
        }

        return Result(count, failed)
    }

    /**
     * Windows 端的标准目标清单。
     *
     * @param dataDir `%LOCALAPPDATA%\vault-desktop`
     */
    fun desktopTargets(dataDir: File): List<File> = listOf(
        File(dataDir, "vault.db"),
        File(dataDir, "sync.properties"),
        File(dataDir, "settings.properties"),
        File(dataDir, "hello.bin"),
        // vault.db.bak-* 这种备份也要清，否则「删了」但备份还在
        *dataDir.listFiles { f -> f.name.startsWith("vault.db.bak") }.orEmpty(),
        dataDir,
    )

    /**
     * 安卓端的标准目标清单。
     *
     * @param filesDir   `context.filesDir`
     * @param prefsDir   `context.filesDir.parentFile/shared_prefs`
     * @param cacheDir   `context.cacheDir`（可以为 null，老调用方兼容）
     */
    fun androidTargets(
        filesDir: File,
        prefsDir: File,
        cacheDir: File? = null,
    ): List<File> = buildList {
        add(File(filesDir, "vault.db"))
        addAll(filesDir.listFiles { f -> f.name.startsWith("vault.db.bak") }.orEmpty())
        add(File(prefsDir, "vault_sync.xml"))
        add(File(prefsDir, "vault_settings.xml"))
        add(File(prefsDir, "vault_biometric.xml"))

        // ---- 明文导出残留 ----
        //
        // `cacheDir/export/` 里是用户点「导出」时写下的**全库明文**
        // （CSV 或 JSON，含所有密码和 TOTP secret）。
        //
        // 原来这里没包含它，导致一个很尴尬的情况：
        // 用户点「清除所有数据」，vault.db 删了、配置删了，
        // **但明文导出文件还躺在 cache 里**。
        //
        // 要整个目录删，不是只删文件——目录里可能有多个历史导出。
        cacheDir?.let { add(File(it, "export")) }
    }
}
