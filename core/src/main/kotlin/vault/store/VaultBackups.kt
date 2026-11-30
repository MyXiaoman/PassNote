package vault.store

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 扫描本地的库备份文件（`vault.db.bak-*`）。
 *
 * ### 为什么需要这个（方案 B）
 *
 * 「从远端接管」会先把旧库备份成 `vault.db.bak-yyyyMMdd-HHmmss`，
 * 然后用远端库覆盖。
 *
 * 备份是**唯一**的回滚手段，但用户基本不知道它存在：
 * 接管成功时只 toast 一句「旧库已另存为 .bak」，几秒就消失了。
 *
 * 这里提供一个只读扫描，让「设置 → 数据」里能列出所有备份，
 * 用户至少知道**有什么、在哪儿**。
 *
 * ### 为什么不做「一键回滚」
 *
 * 回滚要问用户**旧库的主密码**（接管换了 keyring，当前内存里的解不开备份），
 * 那又是一个验密入口 —— 要接限速、擦密码、处理冷却异常，
 * 出错概率和接管本身一样高。
 *
 * 所以本版只做「看得见」，恢复仍是手动改文件名。
 */
object VaultBackups {

    /** 一条备份记录。 */
    data class Backup(
        /** 完整路径。 */
        val path: String,
        /** 文件大小（字节）。 */
        val sizeBytes: Long,
        /**
         * 从文件名解析出的时间（UTC 时间戳）。
         *
         * 解析失败时为 null —— 那种情况说明文件名不是我们生成的，
         * 但仍然列出来（用户可能手动改过名）。
         */
        val timestampMillis: Long?,
    ) {
        /** 人类可读的大小，如 "1.2 MB"。 */
        fun humanSize(): String {
            val kb = sizeBytes / 1024.0
            return when {
                kb < 1.0 -> "$sizeBytes B"
                kb < 1024.0 -> String.format(java.util.Locale.US, "%.1f KB", kb)
                else -> String.format(java.util.Locale.US, "%.1f MB", kb / 1024.0)
            }
        }

        /**
         * 人类可读的时间。
         *
         * 用**本地时区**展示（文件名里存的是 UTC，但用户看的是自己手表上的时间）。
         */
        fun humanTime(): String? {
            val ms = timestampMillis ?: return null
            val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                .withZone(ZoneId.systemDefault())
            return fmt.format(Instant.ofEpochMilli(ms))
        }
    }

    /** 文件名前缀。和 `RemoteVaultImporter.backupFileName()` 保持一致。 */
    const val PREFIX = "vault.db.bak-"

    private val NAME_PATTERN = Regex("""vault\.db\.bak-(\d{8})-(\d{6})""")

    /**
     * 列出 [dir] 下所有备份，**按时间倒序**（最新的在前）。
     *
     * @return 空列表表示没有备份，或目录不存在。
     */
    fun list(dir: File?): List<Backup> {
        if (dir == null || !dir.isDirectory) return emptyList()

        return runCatching {
            dir.listFiles()
                ?.filter { it.isFile && it.name.startsWith(PREFIX) }
                ?.map { f ->
                    Backup(
                        path = f.absolutePath,
                        sizeBytes = f.length(),
                        timestampMillis = parseTimestamp(f.name),
                    )
                }
                // 时间倒序；解析不出的排在最后（按文件名倒序兜底）
                ?.sortedWith(
                    compareByDescending<Backup> { it.timestampMillis ?: Long.MIN_VALUE }
                        .thenByDescending { it.path }
                )
                ?: emptyList()
        }.getOrDefault(emptyList())
    }

    /**
     * 从文件名解析 UTC 时间戳。
     *
     * `vault.db.bak-20261130-190400` → 2026-11-30 19:04:00 UTC 的毫秒值。
     */
    fun parseTimestamp(fileName: String): Long? {
        val m = NAME_PATTERN.matchEntire(fileName) ?: return null
        val (date, time) = m.destructured
        return runCatching {
            val year = date.substring(0, 4).toInt()
            val month = date.substring(4, 6).toInt()
            val day = date.substring(6, 8).toInt()
            val hour = time.substring(0, 2).toInt()
            val minute = time.substring(2, 4).toInt()
            val second = time.substring(4, 6).toInt()

            java.time.LocalDateTime.of(year, month, day, hour, minute, second)
                .toInstant(java.time.ZoneOffset.UTC)
                .toEpochMilli()
        }.getOrNull()
    }

    /** 最多列多少条。 */
    const val MAX_SHOWN = 5

    /**
     * 只取最近的 [MAX_SHOWN] 条。
     *
     * 不列全是因为：反复接管可能攒出几十个 .bak，
     * 全列出来会把「数据」页撑得很长，反而不好找。
     */
    fun recent(dir: File?): List<Backup> = list(dir).take(MAX_SHOWN)
}
