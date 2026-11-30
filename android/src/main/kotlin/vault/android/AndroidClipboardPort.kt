package vault.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import vault.clipboard.ClipboardPort

/**
 * Android 剪贴板实现。
 *
 * 关键点：`ClipDescription.EXTRA_IS_SENSITIVE` 标记。
 * 标记之后，系统会在通知栏预览、输入法候选、剪贴板历史里**不显示内容**。
 * 不标的话，你复制的密码会出现在聊天软件的候选栏里。
 */
class AndroidClipboardPort(private val context: Context) : ClipboardPort {

    private val manager =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    override fun write(text: String) {
        // ClipData 的 label 只是给系统看的说明，不渲染给用户，
        // 所以不走 i18n（这里也读不到 CompositionLocal——不是 Composable）。
        val clip = ClipData.newPlainText("vault", text)
        // 标记为敏感：让系统在预览、历史、输入法里都不显示
        clip.description.extras = PersistableBundle().apply {
            putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
        manager.setPrimaryClip(clip)
    }

    override fun read(): String? = runCatching {
        val clip = manager.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        clip.getItemAt(0).coerceToText(context)?.toString()
    }.getOrNull()

    override fun clear() {
        // Android 10+ 不允许程序清空别人的剪贴板，
        // 只能写入空内容覆盖（这也是为什么「清除前要校验」很重要）
        manager.setPrimaryClip(ClipData.newPlainText("", ""))
    }
}
