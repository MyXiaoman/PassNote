package vault.ui

import vault.clipboard.ClipboardGuard
import vault.edit.EditResult
import vault.edit.PasswordEditor
import vault.model.VaultPayload

/**
 * 列表页的行内操作。
 *
 * 这一层把「点按钮复制」这件事完整封装起来：
 * 从库里取明文 → 交给剪贴板守卫 → 返回给 UI 一个提示文案。
 *
 * 为什么需要这一层而不是让 UI 直接做：复制密码是**唯一**会把明文
 * 送进剪贴板的路径，必须集中管理。散在 UI 各处的话，
 * 迟早有人写一句 `clipboard.write(entry.password)` 绕过定时清除。
 */
class RowActions(
    private val clipboard: ClipboardGuard,
) {

    /**
     * 复制账号。账号不算高度敏感，但同样会定时清除。
     */
    fun copyUsername(payload: VaultPayload, id: String): RowActionResult {
        val entry = payload.passwordById(id)
            ?: return RowActionResult.Failure("记录不存在")
        if (entry.deleted) return RowActionResult.Failure("记录已删除")

        if (entry.username.isEmpty()) {
            return RowActionResult.Failure("这条记录没有账号")
        }

        clipboard.copySensitive(entry.username)
        return RowActionResult.Copied("账号已复制", clearAfterSeconds = 30)
    }

    /**
     * 复制密码。
     */
    fun copyPassword(payload: VaultPayload, id: String): RowActionResult {
        val entry = payload.passwordById(id)
            ?: return RowActionResult.Failure("记录不存在")
        if (entry.deleted) return RowActionResult.Failure("记录已删除")

        if (entry.password.isEmpty()) {
            return RowActionResult.Failure("这条记录没有密码")
        }

        clipboard.copySensitive(entry.password)
        return RowActionResult.Copied("密码已复制，30 秒后清除剪贴板", clearAfterSeconds = 30)
    }

    /** 长按密码按钮 → 直接进编辑。这里只返回意图，具体导航由 UI 做。 */
    fun editIntent(payload: VaultPayload, id: String): RowActionResult {
        val entry = payload.passwordById(id)
            ?: return RowActionResult.Failure("记录不存在")
        if (entry.deleted) return RowActionResult.Failure("记录已删除")
        return RowActionResult.NavigateToEdit(id)
    }

    /** 行内改名（长按标题时用）。 */
    fun renameInline(
        payload: VaultPayload,
        id: String,
        newTitle: String,
    ): Pair<EditResult, RowActionResult> {
        val r = PasswordEditor.rename(payload, id, newTitle)
        return r to when (r) {
            is EditResult.Success -> RowActionResult.Copied("已改名", clearAfterSeconds = 0)
            is EditResult.NotFound -> RowActionResult.Failure("记录不存在")
            is EditResult.Invalid -> RowActionResult.Failure(r.reason)
        }
    }
}

/** 行内操作的结果，UI 据此显示 toast 或跳转。 */
sealed class RowActionResult {
    /**
     * 操作完成，显示 [message]。
     * [clearAfterSeconds] 为 0 表示这次不是剪贴板操作。
     */
    data class Copied(val message: String, val clearAfterSeconds: Int) : RowActionResult()

    /** 操作失败，显示原因。 */
    data class Failure(val reason: String) : RowActionResult()

    /** 需要跳转到编辑页。 */
    data class NavigateToEdit(val id: String) : RowActionResult()
}
