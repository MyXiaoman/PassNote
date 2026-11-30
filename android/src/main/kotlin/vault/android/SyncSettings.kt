package vault.android

import android.content.Context
import vault.crypto.AesGcm
import vault.crypto.Kdf

/**
 * WebDAV 同步配置的本地存储。
 *
 * WebDAV 密码**不能明文存**——它和主密码一样敏感（拿到它就能改你 NAS 上的文件）。
 * 所以用当前库的 DEK 加密后再存 SharedPreferences：
 * 只有解锁状态下才能读出密码，锁着的时候即使有人拿到 SharedPreferences 也解不开。
 *
 * 这也是为什么配置只能在「已解锁」时编辑——没解锁就没有 DEK。
 */
class SyncSettings(context: Context) {

    private val prefs = context.getSharedPreferences("vault_sync", Context.MODE_PRIVATE)

    companion object {
        private const val K_URL = "url"
        private const val K_USER = "user"
        private const val K_PASS_ENC = "pass_enc"
        private const val K_ENABLED = "enabled"
        private const val K_LAST_AT = "lastSyncAt"
        private const val K_LAST_OK = "lastSyncOk"
        private const val K_CERT = "certFingerprint"
        private const val K_SKEW = "clockSkewSeconds"
    }

    data class Config(
        val url: String,
        val username: String,
        val password: String,
        val enabled: Boolean,
        /** 上次同步尝试的时间戳（毫秒）。0 = 从未同步过。 */
        val lastSyncAt: Long = 0L,
        /** 上次同步是否成功。 */
        val lastSyncOk: Boolean = false,
        /**
         * 服务端证书 SHA-256 指纹。自签证书必须填，否则连不上。
         *
         * 桌面端 `DesktopSyncSettings.Config` 没有这个字段——它是每次
         * 手填或用「探测」按钮取的，不持久化。安卓这边持久化，
         * 因为安卓没有探测能力，让用户每次手输不现实。
         */
        val certFingerprint: String = "",
        /** 上次同步测到的「本机 - 服务器」秒数偏差。0 = 没测过。 */
        val clockSkewSeconds: Long = 0L,
    ) {
        val isComplete: Boolean
            get() = url.isNotBlank() && username.isNotBlank() && password.isNotBlank()
    }

    fun baseUrl(): String = prefs.getString(K_URL, "") ?: ""
    fun username(): String = prefs.getString(K_USER, "") ?: ""
    fun isEnabled(): Boolean = prefs.getBoolean(K_ENABLED, false)

    /** 密码是加密存的，必须给 DEK 才能读出来。 */
    fun password(dek: ByteArray): String {
        val enc = prefs.getString(K_PASS_ENC, null) ?: return ""
        return runCatching {
            String(AesGcm.decrypt(dek, android.util.Base64.decode(enc, android.util.Base64.NO_WRAP)), Charsets.UTF_8)
        }.getOrDefault("")
    }

    fun lastSyncAt(): Long = prefs.getLong(K_LAST_AT, 0L)
    fun lastSyncOk(): Boolean = prefs.getBoolean(K_LAST_OK, false)

    /**
     * 记录一次同步结果。
     *
     * 和桌面端的 `recordSyncResult` 对称——成功和失败都记，
     * 「上次失败在 10 分钟前」同样是有用信息。
     */
    fun recordSyncResult(
        ok: Boolean,
        at: Long = System.currentTimeMillis(),
        /** 这次测到的偏差（秒）。null = 没测到，保留原值。 */
        clockSkewSeconds: Long? = null,
    ) {
        val e = prefs.edit().putLong(K_LAST_AT, at).putBoolean(K_LAST_OK, ok)
        if (clockSkewSeconds != null) e.putLong(K_SKEW, clockSkewSeconds)
        e.apply()
    }

    fun certFingerprint(): String = prefs.getString(K_CERT, "") ?: ""
    fun clockSkewSeconds(): Long = prefs.getLong(K_SKEW, 0L)

    fun load(dek: ByteArray): Config = Config(
        baseUrl(), username(), password(dek), isEnabled(),
        lastSyncAt(), lastSyncOk(), certFingerprint(), clockSkewSeconds(),
    )

    fun save(
        url: String,
        username: String,
        password: String,
        enabled: Boolean,
        dek: ByteArray,
        certFingerprint: String = "",
    ) {
        val enc = if (password.isEmpty()) {
            null
        } else {
            android.util.Base64.encodeToString(
                AesGcm.encrypt(dek, password.toByteArray(Charsets.UTF_8)),
                android.util.Base64.NO_WRAP,
            )
        }
        prefs.edit()
            .putString(K_URL, url.trimEnd('/'))
            .putString(K_USER, username)
            .apply {
                // 密码为空时要**删掉旧密文**，不能只是「不写入」。
                //
                // 原来的 `if (enc != null) putString(...)` 在密码清空时
                // 什么都不做，于是上一次保存的密文一直留在
                // SharedPreferences 里——用户以为「我把密码删了」，
                // 实际那份加密后的旧密码还在磁盘上。
                //
                // 虽然解它需要 DEK，但「以为删了其实没删」本身就是问题。
                if (enc != null) putString(K_PASS_ENC, enc) else remove(K_PASS_ENC)
                putBoolean(K_ENABLED, enabled)
            }
            .putString(K_CERT, certFingerprint)
            .apply()
    }
}
