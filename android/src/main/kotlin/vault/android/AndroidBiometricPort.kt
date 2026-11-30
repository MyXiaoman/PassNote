package vault.android

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import vault.biometric.BiometricAuthException
import vault.biometric.BiometricAvailability
import vault.biometric.BiometricKeyInvalidatedException
import vault.biometric.BiometricPort
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties

/**
 * Android 生物识别实现。
 *
 * 密钥层次（与规格 4.6 一致）：
 * - 在 Android Keystore 里生成一把 AES 密钥，要求每次使用都验生物特征
 * - 用它加密 DEK，密文存本地
 * - 解锁时系统弹指纹框，通过后 Keystore 才放行这把密钥
 *
 * 关键参数 `setInvalidatedByBiometricEnrollment(true)`：
 * 用户在系统里新增一枚指纹后，旧密钥自动失效，必须重新输主密码。
 * 没有它，别人拿你解锁着的手机加一枚自己的指纹，就能永久打开你的库。
 */
class AndroidBiometricPort(
    private val activity: FragmentActivity,
    private val prefsName: String = "vault_biometric",
) : BiometricPort {

    /**
     * 界面文案。
     *
     * 这个类是普通类（不是 Composable），读不到 CompositionLocal，
     * 所以由 VaultScreen 在语言切换时把当前文案同步进来。
     * 默认中文，保证任何情况下都有文案可用。
     */
    var strings: vault.i18n.Strings = vault.i18n.ChineseStrings

    companion object {
        /** 老的固定 alias（兼容历史数据）。 */
        private const val LEGACY_ALIAS = "vault_dek_key"

        /** 双 alias 交替用的两个名字。 */
        private const val ALIAS_A = "vault_dek_key_a"
        private const val ALIAS_B = "vault_dek_key_b"

        /** prefs 里记「当前用哪个 alias」。 */
        private const val PREF_ALIAS = "wrapped_alias"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val PREF_WRAPPED = "wrapped_dek"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val IV_BYTES = 12
    }

    private val prefs = activity.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    override fun availability(): BiometricAvailability {
        val manager = BiometricManager.from(activity)
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG
        return when (manager.canAuthenticate(authenticators)) {
            BiometricManager.BIOMETRIC_SUCCESS ->
                BiometricAvailability.Available(vault.i18n.AppStrings.of(vault.i18n.StringKey.AB_BIOMETRIC))

            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE ->
                BiometricAvailability.NoHardware

            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE,
            ->
                BiometricAvailability.NotEnrolled

            else -> BiometricAvailability.NoHardware
        }
    }

    /**
     * 包裹 DEK：生成「新 alias」的密钥、认证、加密，成功后才写盘。
     *
     * ### 为什么用双 alias 交替
     *
     * 原来的流程是：
     * ```
     * removeKey()  ← 一开始就删旧密钥
     * generateKey()
     * cipher.init → 弹指纹（用户可取消）→ 加密 → 写盘
     * ```
     *
     * **用户点取消的话，旧密钥已经被删了** —— 他原有的生物识别凭据
     * 就这么没了，下次得重新设置。
     *
     * 换成 `nextAlias`：这次用 _a，下次用 _b。
     * 认证成功后才删另一个 alias，失败时旧的原封不动。
     */
    override fun wrapDek(dek: ByteArray): ByteArray {
        val newAlias = nextAlias()
        val oldAlias = currentAlias()

        // 先在**新 alias** 上生成密钥（旧的不动）
        val key = generateKeyFor(newAlias)
        val cipher = Cipher.getInstance(TRANSFORMATION)

        // 关键：`setUserAuthenticationRequired(true)` 的密钥，**加密时也要先认证**。
        // 直接 cipher.init + doFinal 会抛 IllegalBlockSizeException
        // （堆栈指向 AndroidKeyStoreCipherSpiBase.engineDoFinal），
        // 界面上只显示「启用失败」，完全看不出是没认证。
        //
        // 所以这里也必须走一次 BiometricPrompt，拿到授权后的 cipher 才能用。
        cipher.init(Cipher.ENCRYPT_MODE, key)

        val authorized = authorizeCipher(cipher)
        val iv = authorized.iv
        val ct = authorized.doFinal(dek)
        val packed = iv + ct

        // 认证 + 加密都成功了，这时才写盘，并记下用的是哪个 alias。
        // 之前任何一步失败（用户取消指纹）都不会走到这里——
        // 旧 alias 的密钥原封不动，用户的生物识别凭据还在。
        prefs.edit()
            .putString(PREF_WRAPPED, android.util.Base64.encodeToString(packed, android.util.Base64.NO_WRAP))
            .putString(PREF_ALIAS, newAlias)
            .apply()

        // 新密钥已经生效，删掉另一个 alias（旧的那个）
        if (oldAlias != null && oldAlias != newAlias) {
            deleteAlias(oldAlias)
        }
        return packed
    }

    /**
     * 下一个可用的 alias。
     *
     * 两个名字轮流用，这样「生成新密钥」永远不覆盖「当前在用的那个」。
     */
    private fun nextAlias(): String {
        val cur = prefs.getString(PREF_ALIAS, null)
        return if (cur == ALIAS_A) ALIAS_B else ALIAS_A
    }

    /** 当前在用的 alias；没有记录时返回老的固定名（兼容旧数据）。 */
    private fun currentAlias(): String? {
        val cur = prefs.getString(PREF_ALIAS, null)
        if (cur != null) return cur
        // 老版本只有一个固定 alias。如果它有密文，说明是老数据——返回它
        val hasOld = prefs.getString(PREF_WRAPPED, null) != null
        return if (hasOld) LEGACY_ALIAS else null
    }

    /** 删掉某个 alias 的密钥（**不动 prefs 里的密文**）。 */
    private fun deleteAlias(alias: String) {
        runCatching {
            val ks = java.security.KeyStore.getInstance(ANDROID_KEYSTORE)
            ks.load(null)
            if (ks.containsAlias(alias)) ks.deleteEntry(alias)
        }
    }

    /**
     * 用 BiometricPrompt 拿到一个「已授权」的 cipher。
     *
     * 阻塞当前线程直到用户完成验证——调用方在后台线程里用它，
     * 所以不会卡 UI。BiometricPrompt 本身必须 post 到主线程去弹。
     */
    private fun authorizeCipher(cipher: Cipher): Cipher {
        val latch = java.util.concurrent.CountDownLatch(1)
        var result: Cipher? = null
        var failure: Throwable? = null

        activity.runOnUiThread {
            val prompt = BiometricPrompt(
                activity,
                ContextCompat.getMainExecutor(activity),
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) {
                        result = r.cryptoObject?.cipher ?: cipher
                        latch.countDown()
                    }

                    override fun onAuthenticationError(code: Int, msg: CharSequence) {
                        failure = BiometricAuthException("$msg (code=$code)")
                        latch.countDown()
                    }

                    override fun onAuthenticationFailed() {
                        // 单次失败不结束，系统自己会允许重试
                    }
                },
            )

            val info = BiometricPrompt.PromptInfo.Builder()
                .setTitle(vault.i18n.AppStrings.of(vault.i18n.StringKey.MSG_BIOMETRIC_ENABLED))
                .setSubtitle(vault.i18n.AppStrings.of(vault.i18n.StringKey.SECURITY_BIOMETRIC_HINT))
                .setNegativeButtonText(vault.i18n.AppStrings.of(vault.i18n.StringKey.COMMON_CANCEL))
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .build()

            prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
        }

        // ---- 必须带超时 ----
        //
        // 原来是裸的 `latch.await()`：如果系统一直不回调
        // （指纹硬件卡住、BiometricPrompt 被别的应用抢走、
        // 某些国产 ROM 的兼容问题），这个后台线程会**永久阻塞**。
        //
        // 用户看到的现象是「请验证指纹…」一直转，既不成功也不失败，
        // 而且因为线程被占着，再点一次也没用——只能杀进程重启。
        //
        // 60 秒：真人指纹验证不超过几秒，60 秒足够宽松，
        // 又不至于让用户等太久。
        val finished = latch.await(60, java.util.concurrent.TimeUnit.SECONDS)
        if (!finished) {
            throw BiometricAuthException(
                vault.i18n.AppStrings.of(vault.i18n.StringKey.AB_VERIFY_TIMEOUT)
            )
        }
        failure?.let { throw it }
        return result ?: throw BiometricAuthException(vault.i18n.AppStrings.of(vault.i18n.StringKey.AB_VERIFY_INCOMPLETE))
    }

    override fun unwrapDek(wrapped: ByteArray): ByteArray {
        val key = loadKey() ?: throw BiometricKeyInvalidatedException(vault.i18n.AppStrings.of(vault.i18n.StringKey.AB_NO_KEY))
        val iv = wrapped.copyOfRange(0, IV_BYTES)
        val ct = wrapped.copyOfRange(IV_BYTES, wrapped.size)

        val cipher = Cipher.getInstance(TRANSFORMATION)
        try {
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        } catch (e: KeyPermanentlyInvalidatedException) {
            removeKey()
            throw BiometricKeyInvalidatedException(vault.i18n.AppStrings.of(vault.i18n.StringKey.AB_KEY_INVALIDATED), e)
        }

        // 触发系统指纹验证
        val latch = java.util.concurrent.CountDownLatch(1)
        var result: ByteArray? = null
        var failure: Throwable? = null

        activity.runOnUiThread {
            val prompt = BiometricPrompt(
                activity,
                ContextCompat.getMainExecutor(activity),
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) {
                        try {
                            val authorized = r.cryptoObject?.cipher ?: cipher
                            result = authorized.doFinal(ct)
                        } catch (e: Throwable) {
                            failure = e
                        }
                        latch.countDown()
                    }

                    override fun onAuthenticationError(code: Int, msg: CharSequence) {
                        failure = BiometricAuthException("$msg (code=$code)")
                        latch.countDown()
                    }

                    override fun onAuthenticationFailed() {
                        // 单次失败不结束，系统会自动允许重试
                    }
                }
            )

            val info = BiometricPrompt.PromptInfo.Builder()
                .setTitle(vault.i18n.AppStrings.of(vault.i18n.StringKey.AB_UNLOCK_VAULT))
                .setSubtitle(vault.i18n.AppStrings.of(vault.i18n.StringKey.AB_VERIFY_BIO))
                .setNegativeButtonText(vault.i18n.AppStrings.of(vault.i18n.StringKey.AB_USE_PW))
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .build()

            prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
        }

        // ---- 必须带超时 ----
        //
        // 原来是裸的 `latch.await()`：如果系统一直不回调
        // （指纹硬件卡住、BiometricPrompt 被别的应用抢走、
        // 某些国产 ROM 的兼容问题），这个后台线程会**永久阻塞**。
        //
        // 用户看到的现象是「请验证指纹…」一直转，既不成功也不失败，
        // 而且因为线程被占着，再点一次也没用——只能杀进程重启。
        //
        // 60 秒：真人指纹验证不超过几秒，60 秒足够宽松，
        // 又不至于让用户等太久。
        val finished = latch.await(60, java.util.concurrent.TimeUnit.SECONDS)
        if (!finished) {
            throw BiometricAuthException(
                vault.i18n.AppStrings.of(vault.i18n.StringKey.AB_VERIFY_TIMEOUT)
            )
        }
        failure?.let { throw it }
        return result ?: throw BiometricAuthException(vault.i18n.AppStrings.of(vault.i18n.StringKey.AB_VERIFY_INCOMPLETE))
    }

    override fun isKeyValid(): Boolean {
        val key = loadKey() ?: return false
        // 试着用它初始化一次 Cipher：失效的密钥会抛 KeyPermanentlyInvalidatedException
        return try {
            Cipher.getInstance(TRANSFORMATION).init(Cipher.ENCRYPT_MODE, key)
            true
        } catch (e: KeyPermanentlyInvalidatedException) {
            false
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 移除 Keystore 里的密钥。
     *
     * ### 为什么失败要抛，不能静默
     *
     * 接口注释写的是「必须真的删掉，不能只清本地标志位」。
     * 但 b61 的实现在外面套了 `runCatching {}`，异常全被吞——
     * 于是 `BiometricPolicy.disable()` 里那个
     * `catch (e) { DisableResult.Failure(...) }` 是**死分支**，
     * 用户永远看到「已关闭生物识别」。
     *
     * 残留的密钥本身解不开任何数据（`wrapped_dek` 已清），
     * 所以这不是泄密；但「我以为删了、其实没删」在密码管理器里
     * 不该存在——宁可报错让用户重试。
     */
    override fun removeKey() {
        val failed = mutableListOf<String>()

        runCatching {
            val ks = java.security.KeyStore.getInstance(ANDROID_KEYSTORE)
            ks.load(null)
            // 三个都要删：双 alias 交替，加上兼容用的老 alias
            listOf(LEGACY_ALIAS, ALIAS_A, ALIAS_B).forEach { alias ->
                runCatching {
                    if (ks.containsAlias(alias)) ks.deleteEntry(alias)
                }.onFailure {
                    failed += alias
                }
            }
        }.onFailure {
            // 连 KeyStore 都打不开——三个 alias 都算失败
            failed += listOf(LEGACY_ALIAS, ALIAS_A, ALIAS_B)
        }

        // prefs 无论如何都清：这是「当前有效凭据」的指针，
        // 留着反而会让 UI 以为生物识别还可用。
        prefs.edit().remove(PREF_WRAPPED).remove(PREF_ALIAS).apply()

        if (failed.isNotEmpty()) {
            throw BiometricAuthException(
                "密钥删除失败：${failed.distinct().joinToString(", ")}",
            )
        }
    }

    /** 取本地存的包裹 DEK；没有返回 null。 */
    fun storedWrappedDek(): ByteArray? {
        val s = prefs.getString(PREF_WRAPPED, null) ?: return null
        return android.util.Base64.decode(s, android.util.Base64.NO_WRAP)
    }

    private fun generateKeyFor(alias: String): SecretKey {        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                // 新增生物特征后旧密钥作废——这一行不写等于没做生物识别保护
                .setInvalidatedByBiometricEnrollment(true)
                .build()
        )
        return generator.generateKey()
    }

    /**
     * 取出当前在用的密钥。
     *
     * 用 [currentAlias] 而不是固定名——双 alias 交替时，
     * 当前生效的那个可能是 _a 也可能是 _b，还可能是老数据的固定名。
     */
    private fun loadKey(): SecretKey? = runCatching {
        val alias = currentAlias() ?: return@runCatching null
        val ks = java.security.KeyStore.getInstance(ANDROID_KEYSTORE)
        ks.load(null)
        ks.getKey(alias, null) as? SecretKey
    }.getOrNull()
}
