package vault.edit

import vault.model.PasswordEntry
import vault.model.VaultPayload

/**
 * 编辑操作的结果。
 *
 * 把「校验失败」和「找不到记录」做成明确的类型，而不是抛异常或返回 null——
 * UI 需要区分这两种情况给不同提示，而且测试要能断言具体原因。
 */
sealed class EditResult {
    data class Success(val payload: VaultPayload, val entry: PasswordEntry) : EditResult()

    /** 找不到这条记录（可能已被另一台设备删掉）。 */
    data class NotFound(val id: String) : EditResult()

    /** 输入不合法。 */
    data class Invalid(val reason: String) : EditResult()

    val isSuccess: Boolean get() = this is Success
}

/**
 * 密码记录的编辑操作。
 *
 * 所有修改都走这里，而不是让 UI 直接 `copy()` 后 upsert——
 * 因为「改完必须递增版本号」这条规则如果靠调用方自觉，漏一次就会导致
 * 修改在下次同步时被对端静默覆盖。
 */
object PasswordEditor {

    /** 名称最大长度。太长会撑破列表行。 */
    const val MAX_TITLE_LEN = 200

    /** 备注最大长度。 */
    const val MAX_NOTES_LEN = 10_000

    /** 账号/密码的合理上限。 */
    const val MAX_FIELD_LEN = 2_000

    fun create(
        payload: VaultPayload,
        title: String,
        username: String = "",
        password: String = "",
        url: String? = null,
        notes: String? = null,
        tags: List<String> = emptyList(),
        id: String = newId(),
        now: Long = System.currentTimeMillis(),
    ): EditResult {
        val trimmedTitle = title.trim()
        validateTitle(trimmedTitle)?.let { return EditResult.Invalid(it) }
        validateNotes(notes)?.let { return EditResult.Invalid(it) }
        validateField("账号", username)?.let { return EditResult.Invalid(it) }
        validateField("密码", password)?.let { return EditResult.Invalid(it) }

        if (payload.passwordById(id) != null) {
            return EditResult.Invalid("记录 id 已存在：$id")
        }

        val entry = PasswordEntry(
            id = id,
            version = 1,
            updatedAt = now,
            title = trimmedTitle,
            username = username,
            password = password,
            url = url?.trim()?.takeIf { it.isNotEmpty() },
            notes = notes?.takeIf { it.isNotEmpty() },
            tags = tags.map { it.trim() }.filter { it.isNotEmpty() },
        )
        return EditResult.Success(payload.upsertPassword(entry), entry)
    }

    /**
     * 编辑已有记录的全部正文字段。
     *
     * ### 为什么需要这个方法
     *
     * `create()` 有完整的校验（标题长度、备注长度、账号/密码长度），
     * 但**编辑时界面直接调了 `payload.upsertPassword(cur.copy(...).modified())`**——
     * 绕过了所有校验。
     *
     * 后果：
     * - 标题可以改到 10 万字符（列表渲染卡死）
     * - 备注可以超过 `MAX_NOTES_LEN`（导出/同步时体积失控）
     * - 版本号递增由调用方 `.modified()` 自己保证，漏了就同步冲突
     *
     * 而且双端各写一遍这段「复制 + modified + upsert」，
     * 迟早分叉（这项目的双端文案就分叉过好几次）。
     *
     * @return [EditResult.Invalid] 校验不过；[EditResult.Success] 带着 upsert 后的 payload
     */
    fun update(
        payload: VaultPayload,
        id: String,
        title: String,
        username: String = "",
        password: String = "",
        url: String? = null,
        notes: String? = null,
        tags: List<String> = emptyList(),
        now: Long = System.currentTimeMillis(),
    ): EditResult {
        val cur = payload.passwordById(id)
            ?: return EditResult.Invalid("记录不存在：$id")
        if (cur.deleted) {
            return EditResult.Invalid("记录已删除：$id")
        }

        val trimmedTitle = title.trim()
        validateTitle(trimmedTitle)?.let { return EditResult.Invalid(it) }
        validateNotes(notes)?.let { return EditResult.Invalid(it) }
        validateField("账号", username)?.let { return EditResult.Invalid(it) }
        validateField("密码", password)?.let { return EditResult.Invalid(it) }

        val updated = cur.copy(
            title = trimmedTitle,
            username = username,
            password = password,
            url = url?.trim()?.takeIf { it.isNotEmpty() },
            notes = notes?.takeIf { it.isNotEmpty() },
            tags = tags.map { it.trim() }.filter { it.isNotEmpty() },
        ).modified(now)

        return EditResult.Success(payload.upsertPassword(updated), cur)
    }

    /** 改名。空字符串会被拒绝——名字是列表里唯一能认人的东西。 */
    fun rename(
        payload: VaultPayload,
        id: String,
        newTitle: String,
        now: Long = System.currentTimeMillis(),
    ): EditResult {
        val current = payload.passwordById(id) ?: return EditResult.NotFound(id)
        if (current.deleted) return EditResult.NotFound(id)

        val trimmed = newTitle.trim()
        validateTitle(trimmed)?.let { return EditResult.Invalid(it) }

        val updated = current.copy(title = trimmed).modified(now)
        return EditResult.Success(payload.upsertPassword(updated), updated)
    }

    /** 改备注。允许清空（传 null 或空串即清除备注）。 */
    fun updateNotes(
        payload: VaultPayload,
        id: String,
        notes: String?,
        now: Long = System.currentTimeMillis(),
    ): EditResult {
        val current = payload.passwordById(id) ?: return EditResult.NotFound(id)
        if (current.deleted) return EditResult.NotFound(id)

        validateNotes(notes)?.let { return EditResult.Invalid(it) }

        val updated = current.copy(notes = notes?.takeIf { it.isNotEmpty() }).modified(now)
        return EditResult.Success(payload.upsertPassword(updated), updated)
    }

    fun updateUsername(
        payload: VaultPayload,
        id: String,
        username: String,
        now: Long = System.currentTimeMillis(),
    ): EditResult {
        val current = payload.passwordById(id) ?: return EditResult.NotFound(id)
        if (current.deleted) return EditResult.NotFound(id)
        validateField("账号", username)?.let { return EditResult.Invalid(it) }

        val updated = current.copy(username = username).modified(now)
        return EditResult.Success(payload.upsertPassword(updated), updated)
    }

    fun updatePassword(
        payload: VaultPayload,
        id: String,
        password: String,
        now: Long = System.currentTimeMillis(),
    ): EditResult {
        val current = payload.passwordById(id) ?: return EditResult.NotFound(id)
        if (current.deleted) return EditResult.NotFound(id)
        validateField("密码", password)?.let { return EditResult.Invalid(it) }

        val updated = current.copy(password = password).modified(now)
        return EditResult.Success(payload.upsertPassword(updated), updated)
    }

    /**
     * 切换置顶。
     *
     * 幂等：已经是目标状态时**不递增 version**——
     * 否则每次点都会产生一次"变更"，同步时白白多一轮合并。
     */
    fun setPinned(
        payload: VaultPayload,
        id: String,
        pinned: Boolean,
        now: Long = System.currentTimeMillis(),
    ): EditResult {
        val current = payload.passwordById(id) ?: return EditResult.NotFound(id)
        if (current.deleted) return EditResult.NotFound(id)

        // 状态没变：原样返回，不动 version
        if (current.pinned == pinned) return EditResult.Success(payload, current)

        val updated = current.copy(pinned = pinned).modified(now)
        return EditResult.Success(payload.upsertPassword(updated), updated)
    }

    /** 删除 = 打墓碑。 */
    fun delete(
        payload: VaultPayload,
        id: String,
        now: Long = System.currentTimeMillis(),
    ): EditResult {
        val current = payload.passwordById(id) ?: return EditResult.NotFound(id)
        if (current.deleted) return EditResult.NotFound(id)
        val updated = payload.deletePassword(id, now)
        return EditResult.Success(updated, updated.passwordById(id)!!)
    }

    // ---------------------------------------------------------- 校验

    private fun validateTitle(title: String): String? = when {
        title.isEmpty() -> "名称不能为空"
        title.length > MAX_TITLE_LEN -> "名称太长（最多 $MAX_TITLE_LEN 字，当前 ${title.length}）"
        title.contains('\n') -> "名称不能包含换行"
        else -> null
    }

    private fun validateNotes(notes: String?): String? =
        if (notes != null && notes.length > MAX_NOTES_LEN) {
            "备注太长（最多 $MAX_NOTES_LEN 字，当前 ${notes.length}）"
        } else null

    private fun validateField(label: String, value: String): String? =
        if (value.length > MAX_FIELD_LEN) {
            "$label 太长（最多 $MAX_FIELD_LEN 字，当前 ${value.length}）"
        } else null

    private fun newId(): String = java.util.UUID.randomUUID().toString()
}
