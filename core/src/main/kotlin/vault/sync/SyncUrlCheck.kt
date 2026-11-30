package vault.sync

import vault.i18n.AppStrings
import vault.i18n.StringKey

/**
 * WebDAV 地址的协议检查。
 *
 * ### 为什么需要
 *
 * 用户填 `http://` 时，WebDAV 的 Basic Auth 凭据是**明文**过网的：
 *
 * ```
 * PUT /Passwords/vault.db HTTP/1.1
 * Authorization: Basic dXNlcjpwYXNz     ← base64 只是编码，不是加密
 * ```
 *
 * 局域网里任何人抓包都能拿到账号密码，然后下载密文库回去离线爆破。
 * 对一个密码管理器来说这是明确的降级。
 *
 * ### 为什么只警告不拒绝
 *
 * - 局域网里确实有人用 HTTP（老 NAS、临时调试、反向代理没配证书）
 * - 硬拒绝会让这些用户完全用不了
 *
 * 但**必须让用户知道**。所以这里返回一个警告级别，由界面决定怎么呈现。
 *
 * ### 为什么不在这里弹窗
 *
 * 这个类在 core，是纯逻辑层，没有 UI。弹窗/提示由两端各显。
 */
object SyncUrlCheck {

    /** 检查结果。 */
    enum class Level {
        /** 没问题。 */
        OK,

        /**
         * 明文 HTTP。
         *
         * 能连、能用，但凭据和库文件都是明文过网。
         */
        PLAINTEXT_HTTP,

        /** 完全不是 http/https（比如填成了 SMB 路径）。 */
        NOT_HTTP,
    }

    fun check(baseUrl: String): Level {
        val trimmed = baseUrl.trim()
        if (trimmed.isEmpty()) return Level.OK    // 空地址由调用方单独处理
        val scheme = runCatching {
            java.net.URI(trimmed).scheme?.lowercase()
        }.getOrNull() ?: return Level.NOT_HTTP

        return when (scheme) {
            "https" -> Level.OK
            "http" -> Level.PLAINTEXT_HTTP
            else -> Level.NOT_HTTP
        }
    }

    /**
     * 给用户看的提示文案；没问题时返回 null。
     *
     * 走 `AppStrings` 是因为这个类可能被逻辑层调用（如 `DesktopSync`），
     * 那里读不到 CompositionLocal。
     */
    fun warning(baseUrl: String): String? = when (check(baseUrl)) {
        Level.OK -> null
        Level.PLAINTEXT_HTTP -> AppStrings.of(StringKey.SYNC_HTTP_WARNING)
        Level.NOT_HTTP -> AppStrings.of(StringKey.SYNC_NOT_HTTP_WARNING)
    }
}
