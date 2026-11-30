package vault.desktop

import vault.biometric.BiometricAuthException
import vault.biometric.BiometricAvailability
import vault.biometric.BiometricKeyInvalidatedException
import vault.biometric.BiometricPort
import java.io.File
import java.util.concurrent.TimeUnit
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Windows 版生物识别（Windows Hello）。
 *
 * ### 为什么用 PowerShell 而不是 JNA 直接调 COM
 *
 * Windows Hello 的 API 是 **WinRT** 的（`UserConsentVerifier`），不是 Win32。
 * 从 JVM 调 WinRT 要手写 IUnknown / IActivationFactory 的 vtable，
 * 极其容易出错，而且没法用 JNA 的简单函数映射。
 *
 * 我一开始用了 `CredUIPromptForWindowsCredentials`——**那是错的**，
 * 那个 API 弹的是「输入用户名密码」的对话框，根本不碰生物识别。
 * 结果是：能编译、能打包、点了没反应或报奇怪的错。
 *
 * 现在的方案：调用一个 PowerShell 脚本，它用 WinRT 投影弹真正的 Hello 对话框。
 * PowerShell 5.1 原生支持 WinRT，这条路最稳。
 *
 * ### 保护强度（必须让用户知道）
 *
 * 这里用 DPAPI 保护 DEK。DPAPI 绑当前 Windows 账户，
 * 拿到账户密码就能解开——**强度低于 Android 的 Keystore 硬件密钥**。
 * 它防的是「别人趁你离开碰你电脑」，不防「硬盘被拆走」。
 */
class WindowsHelloPort(
    private val dir: File,
    /** PowerShell 脚本路径。打包后放在程序目录的 resources\\ 下。 */
    private val verifyScript: File,
) : BiometricPort {

    companion object {
        private const val FILE_NAME = "hello.bin"
        private const val MAGIC = "VHL1"
        private const val TIMEOUT_SECONDS = 90L
    }

    private val file = File(dir, FILE_NAME).also { dir.mkdirs() }

    override fun availability(): BiometricAvailability {
        if (!verifyScript.isFile) return BiometricAvailability.NoHardware

        return runCatching {
            val out = runPowerShell(listOf("--check-only"))
            when {
                out.contains("AVAIL:Available") -> BiometricAvailability.Available("Windows Hello")
                out.contains("NotConfiguredForUser") -> BiometricAvailability.NotEnrolled
                out.contains("DeviceNotPresent") -> BiometricAvailability.NoHardware
                else -> BiometricAvailability.NoHardware
            }
        }.getOrDefault(BiometricAvailability.NoHardware)
    }

    override fun wrapDek(dek: ByteArray): ByteArray {
        // 先用随机 AES 密钥加密 DEK，再用 DPAPI 保护那把 AES 密钥。
        // 两层的原因：DPAPI 输出有体积膨胀，我们希望自己的文件格式可控。
        val aesKey = vault.crypto.Kdf.randomBytes(32)
        try {
            val ct = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").run {
                init(javax.crypto.Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"))
                iv + doFinal(dek)
            }
            val protectedKey = com.sun.jna.platform.win32.Crypt32Util.cryptProtectData(aesKey)
            val payload = buildBytes(protectedKey, ct)
            writeAtomic(payload)
            return payload
        } finally {
            vault.crypto.Kdf.wipe(aesKey)
        }
    }

    override fun unwrapDek(wrapped: ByteArray): ByteArray {
        // 1. 先过 Windows Hello
        verifyIdentity()

        // 2. 解 DPAPI
        val (protectedKey, ct) = parseBytes(wrapped)
        val aesKey = try {
            com.sun.jna.platform.win32.Crypt32Util.cryptUnprotectData(protectedKey)
        } catch (e: Throwable) {
            throw BiometricKeyInvalidatedException(vault.i18n.AppStrings.of(vault.i18n.StringKey.WH_DPAPI_FAIL), e)
        }

        try {
            val iv = ct.copyOfRange(0, 12)
            val body = ct.copyOfRange(12, ct.size)
            return javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").run {
                init(javax.crypto.Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, iv))
                doFinal(body)
            }
        } catch (e: Throwable) {
            throw BiometricAuthException(vault.i18n.AppStrings.of(vault.i18n.StringKey.WH_DECRYPT_FAIL), e)
        } finally {
            vault.crypto.Kdf.wipe(aesKey)
        }
    }

    override fun isKeyValid(): Boolean = file.isFile && file.length() > 16

    /**
     * 删除 hello.bin 凭据。
     *
     * ### 为什么要检查 delete() 的返回值
     *
     * `File.delete()` 失败时**只返回 false，不抛异常**——
     * 文件被别的进程占着、权限不够、路径是只读的，全都是静默失败。
     *
     * 原来这里直接丢弃返回值，于是 `BiometricPolicy.disable()`
     * 里的失败分支永远走不到，用户看到「已关闭」而文件还在。
     */
    override fun removeKey() {
        val problems = mutableListOf<String>()

        if (file.exists() && !file.delete()) {
            problems += "hello.bin"
        }
        val tmp = File(dir, "hello.bin.tmp")
        if (tmp.exists() && !tmp.delete()) {
            problems += "hello.bin.tmp"
        }

        if (problems.isNotEmpty()) {
            throw BiometricAuthException(
                "凭据文件删除失败：${problems.joinToString(", ")}",
            )
        }
    }

    fun hasCredential(): Boolean = isKeyValid()

    fun readStored(): ByteArray? =
        if (file.isFile) runCatching { file.readBytes() }.getOrNull() else null

    // ---------------------------------------------------------- 内部

    /**
     * 弹 Windows Hello 对话框。
     *
     * 退出码约定见 `hello_verify.ps1`。
     */
    private fun verifyIdentity() {
        val out = runPowerShell(listOf(vault.i18n.AppStrings.of(vault.i18n.StringKey.WH_VERIFY_REASON)))

        val avail = Regex("AVAIL:(\\w+)").find(out)?.groupValues?.get(1)
        if (avail != null && avail != "Available") {
            when (avail) {
                "NotConfiguredForUser" ->
                    throw BiometricAuthException(vault.i18n.AppStrings.of(vault.i18n.StringKey.WH_NOT_SETUP))
                "DeviceNotPresent" ->
                    throw BiometricAuthException(vault.i18n.AppStrings.of(vault.i18n.StringKey.WH_NO_DEVICE))
                "DisabledByPolicy" ->
                    throw BiometricAuthException(vault.i18n.AppStrings.of(vault.i18n.StringKey.WH_GPO_DISABLED))
                else ->
                    throw BiometricAuthException("Windows Hello 不可用：$avail")
            }
        }

        val result = Regex("RESULT:(\\w+)").find(out)?.groupValues?.get(1) ?: "Unknown"
        when (result) {
            "Verified" -> return
            "Canceled" -> throw BiometricAuthException(vault.i18n.AppStrings.of(vault.i18n.StringKey.CANCELLED))
            "RetriesExhausted" -> throw BiometricAuthException(vault.i18n.AppStrings.of(vault.i18n.StringKey.WH_RETRIES_OUT))
            "DeviceBusy" -> throw BiometricAuthException(vault.i18n.AppStrings.of(vault.i18n.StringKey.WH_DEVICE_BUSY))
            "DeviceNotPresent" -> throw BiometricAuthException(vault.i18n.AppStrings.of(vault.i18n.StringKey.WH_NO_DEVICE))
            "NotConfiguredForUser" -> throw BiometricAuthException("还没配置 Windows Hello")
            "DisabledByPolicy" -> throw BiometricAuthException("Windows Hello 被策略禁用")
            else -> throw BiometricAuthException("验证未通过：$result")
        }
    }

    /**
     * 跑 PowerShell 脚本。
     *
     * 注意：用 `-NoProfile` 避免加载用户的 profile 拖慢启动；
     * `-ExecutionPolicy Bypass` 因为这个脚本是本程序自带的、不受签名限制。
     */
    private fun runPowerShell(extraArgs: List<String>): String {
        val cmd = mutableListOf(
            "powershell.exe",
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy", "Bypass",
            "-File", verifyScript.absolutePath,
        )
        cmd.addAll(extraArgs)

        val proc = ProcessBuilder(cmd)
            .redirectErrorStream(true)
            .start()

        val output = proc.inputStream.bufferedReader().use { it.readText() }
        val finished = proc.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)

        if (!finished) {
            proc.destroyForcibly()
            throw BiometricAuthException("Windows Hello 超时未响应")
        }

        val code = proc.exitValue()
        if (code == 3) {
            throw BiometricAuthException(
                vault.i18n.AppStrings.of(vault.i18n.StringKey.WH_CALL_ERROR) + output.lines().firstOrNull { it.startsWith("ERROR:") }
            )
        }
        return output
    }

    private fun buildBytes(protectedKey: ByteArray, ct: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(MAGIC.toByteArray(Charsets.US_ASCII))
        val buf = java.nio.ByteBuffer.allocate(8)
        buf.putInt(protectedKey.size)
        buf.putInt(ct.size)
        out.write(buf.array())
        out.write(protectedKey)
        out.write(ct)
        return out.toByteArray()
    }

    private fun parseBytes(b: ByteArray): Pair<ByteArray, ByteArray> {
        require(b.size > 12 && String(b, 0, 4, Charsets.US_ASCII) == MAGIC) { "hello.bin 格式不对" }
        val buf = java.nio.ByteBuffer.wrap(b, 4, 8)
        val kl = buf.int
        val cl = buf.int
        require(kl > 0 && cl > 0 && 12 + kl + cl <= b.size) { "hello.bin 长度字段异常" }
        return b.copyOfRange(12, 12 + kl) to b.copyOfRange(12 + kl, 12 + kl + cl)
    }

    /** 原子写入，避免程序自己占着文件时覆盖失败。 */
    private fun writeAtomic(bytes: ByteArray) {
        val tmp = File(dir, "hello.bin.tmp")
        tmp.writeBytes(bytes)
        val moved = runCatching {
            java.nio.file.Files.move(
                tmp.toPath(), file.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
            true
        }.getOrDefault(false)
        if (!moved) {
            tmp.delete()
            throw java.io.IOException("写入 hello.bin 失败（文件被占用？）")
        }
    }
}
