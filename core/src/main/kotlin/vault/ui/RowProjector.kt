package vault.ui

/**
 * 列表行的展示数据。
 *
 * 刻意**不含密码明文**——列表永远只显示圆点。
 * 这是规格里明确要求的，也是这一层存在的意义：
 * 让 UI 拿不到明文，就不会不小心把它画出来。
 */
data class PasswordRow(
    val id: String,
    /** 名称（列表里最大的那行字）。 */
    val title: String,
    /** 账号（小字）。空字符串时 UI 显示「（无账号）」。 */
    val username: String,
    /** 网址的主机名，便于一眼认出是什么站。 */
    val host: String?,
    val tags: List<String>,
    /** 是否置顶。列表上要显示图钉标记。 */
    val pinned: Boolean,

    /**
     * 是否同步冲突副本。
     *
     * 冲突副本是从别处合并进来的另一版本，id 形如 `xxx-conflict-<时间戳>`。
     * 界面上要明确标出来——否则用户看到两条同名记录不知道哪条是哪条。
     */
    val isConflict: Boolean,
) {
    val displayUsername: String get() = username.ifEmpty { "（无账号）" }
}

/**
 * 把记录列表投影成 UI 行。
 *
 * 有意做成单向投影：UI 只能拿到 [PasswordRow]，拿不到原始 [PasswordEntry]，
 * 因此不可能误取 `entry.password` 并渲染出来。
 */
object RowProjector {

    fun project(payload: vault.model.VaultPayload): List<PasswordRow> =
        payload.visiblePasswords().map { e ->
            PasswordRow(
                id = e.id,
                title = e.title,
                username = e.username,
                host = hostOf(e.url),
                tags = e.tags,
                pinned = e.pinned,
                isConflict = vault.merge.ConflictResolver.isConflictCopy(e.id),
            )
        }

    /** 从 URL 里抠出主机名；不合法的 URL 直接返回 null，不抛异常。 */
    fun hostOf(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return runCatching {
            val uri = java.net.URI(url.trim())
            uri.host ?: uri.authority ?: url.trim()
        }.getOrNull()?.removePrefix("www.")?.takeIf { it.isNotBlank() }
    }
}

/**
 * 列表行的搜索过滤。
 *
 * 规格要求「输入即筛、无延迟」，所以就地在内存里过滤，不搞防抖、不搞异步。
 * 几条到几百条的数据量，这点开销可以忽略。
 */
object RowSearch {

    /**
     * 按关键词过滤。
     *
     * 匹配 title / username / host / tags，**大小写不敏感**。
     * 空关键词返回全部。
     */
    fun filter(rows: List<PasswordRow>, query: String): List<PasswordRow> {
        val q = query.trim()
        if (q.isEmpty()) return rows

        return rows.filter { row ->
            row.title.contains(q, ignoreCase = true) ||
                row.username.contains(q, ignoreCase = true) ||
                (row.host?.contains(q, ignoreCase = true) == true) ||
                row.tags.any { it.contains(q, ignoreCase = true) }
        }
    }

    /**
     * 取出匹配到的片段，供 UI 高亮。
     *
     * 返回 (前缀, 匹配, 后缀)，没有匹配时返回 null。
     */
    fun highlight(text: String, query: String): Triple<String, String, String>? {
        val q = query.trim()
        if (q.isEmpty()) return null
        val idx = text.indexOf(q, ignoreCase = true)
        if (idx < 0) return null
        return Triple(
            text.substring(0, idx),
            text.substring(idx, idx + q.length),
            text.substring(idx + q.length),
        )
    }
}
