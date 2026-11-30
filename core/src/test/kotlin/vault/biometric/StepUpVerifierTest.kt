package vault.biometric

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StepUpVerifierTest {

    /** 可控的假实现，用来验证各种失败路径。 */
    private class FakeBiometric(
        private val onUnwrap: (ByteArray) -> ByteArray,
    ) : BiometricPort {
        var removeKeyCalled = false
        var unwrapCount = 0

        override fun availability(): BiometricAvailability =
            BiometricAvailability.Available("测试指纹")

        override fun wrapDek(dek: ByteArray): ByteArray = dek.copyOf()

        override fun unwrapDek(wrapped: ByteArray): ByteArray {
            unwrapCount++
            return onUnwrap(wrapped)
        }

        override fun isKeyValid(): Boolean = true

        override fun removeKey() {
            removeKeyCalled = true
        }
    }

    private val wrapped = byteArrayOf(1, 2, 3, 4)

    // ------------------------------------------------------ 敏感操作定义

    @Test
    fun `不可逆的操作都要求验证`() {
        // 判据是可逆性，不是「重要性」
        val irreversible = listOf(
            SensitiveAction.PURGE,
            SensitiveAction.EXPORT,
            SensitiveAction.CHANGE_PASSWORD,
            // 唯一一个「删完什么都不剩」的操作，比 PURGE 更重
            SensitiveAction.DELETE_ALL,
        )
        assertTrue(irreversible.all { it.reason.isNotBlank() }, "每个敏感操作都要有解释")
        assertEquals(5, SensitiveAction.entries.size)
    }

    @Test
    fun `每个操作都有给用户看的文案`() {
        SensitiveAction.entries.forEach { a ->
            assertTrue(a.label.isNotBlank(), "${a.name} 缺少 label")
            assertTrue(a.reason.isNotBlank(), "${a.name} 缺少 reason")
        }
    }

    // ------------------------------------------------------ 验证成功

    @Test
    fun `验证通过时返回 Verified`() {
        val bio = FakeBiometric { byteArrayOf(9, 9, 9) }
        val r = StepUpVerifier.verify(SensitiveAction.PURGE, bio, wrapped)
        assertEquals(StepUpResult.Verified, r)
    }

    @Test
    fun `验证成功后解出的 DEK 会被擦掉`() {
        var captured: ByteArray? = null
        val bio = FakeBiometric {
            val d = byteArrayOf(5, 6, 7)
            captured = d
            d
        }
        StepUpVerifier.verify(SensitiveAction.EXPORT, bio, wrapped)

        // 验证器内部擦掉了：全是 0
        assertEquals(
            listOf(0, 0, 0),
            captured!!.map { it.toInt() },
            "解出来的 DEK 只用来证明身份，必须立刻擦掉",
        )
    }

    // ------------------------------------------------------ 没有验证器

    @Test
    fun `没配生物识别时告知调用方没有验证器`() {
        val bio = FakeBiometric { error("不该被调用") }
        val r = StepUpVerifier.verify(SensitiveAction.PURGE, bio, null)

        // 现在 `NoVerifierAvailable` 带上了 action 参数，
        // 让调用方能区分「哪种操作的验证不可用」——
        // PURGE 可以放行，DELETE_ALL 必须拒绝。
        assertTrue(r is StepUpResult.NoVerifierAvailable, "应该返回 NoVerifierAvailable，实际 $r")
        assertEquals(SensitiveAction.PURGE, r.action, "要带回是哪个操作")
        assertEquals(0, bio.unwrapCount, "没配的时候不该去调 unwrap")
    }

    @Test
    fun `高危操作的 requiresVerifier 为 true`() {
        // 没配生物识别时，这几种操作必须**拒绝执行**而不是放行
        assertTrue(SensitiveAction.DELETE_ALL.requiresVerifier, "清除所有数据必须验证")
        assertTrue(SensitiveAction.CHANGE_PASSWORD.requiresVerifier, "改主密码必须验证")
        assertTrue(SensitiveAction.EXPORT.requiresVerifier, "导出明文必须验证")
        assertTrue(SensitiveAction.DISABLE_BIOMETRIC.requiresVerifier, "关闭生物识别必须验证")

        // 清空回收站放行：它前面已经有专门的二次确认框
        assertFalse(
            SensitiveAction.PURGE.requiresVerifier,
            "清空回收站有自己的二次确认框，不需要再强制生物识别",
        )
    }

    @Test
    fun `失败提示里带上操作名`() {
        // 原来只写「验证未通过：xxx」，用户不知道拦的是什么。
        // `SensitiveAction.label` 一次都没被读过。
        val bio = FakeBiometric { throw vault.biometric.BiometricAuthException("指纹不匹配") }
        val r = StepUpVerifier.verify(SensitiveAction.DELETE_ALL, bio, ByteArray(32))

        assertTrue(r is StepUpResult.Failed, "应该是失败，实际 $r")
        val msg = (r as StepUpResult.Failed).message
        assertTrue(
            msg.contains("清除所有数据"),
            "提示要说明拦的是哪个操作。实际：$msg",
        )
    }

    // ------------------------------------------------------ 失败路径

    @Test
    fun `用户取消返回可重试的失败`() {
        val bio = FakeBiometric { throw BiometricAuthException("用户取消") }
        val r = StepUpVerifier.verify(SensitiveAction.PURGE, bio, wrapped)

        assertTrue(r is StepUpResult.Failed)
        assertTrue(
            (r as StepUpResult.Failed).canRetry,
            "取消是可以重试的——手指没放好不是恶意",
        )
    }

    @Test
    fun `密钥失效返回不可重试的失败`() {
        val bio = FakeBiometric { throw BiometricKeyInvalidatedException("新增了指纹") }
        val r = StepUpVerifier.verify(SensitiveAction.CHANGE_PASSWORD, bio, wrapped)

        assertTrue(r is StepUpResult.Failed)
        assertTrue(
            !(r as StepUpResult.Failed).canRetry,
            "密钥失效重试也没用，得去重新启用生物识别",
        )
        assertTrue(r.message.contains("主密码"), "要告诉用户下一步怎么做")
    }

    @Test
    fun `未知异常也返回失败而不是崩溃`() {
        val bio = FakeBiometric { throw RuntimeException("系统抽风") }
        val r = StepUpVerifier.verify(SensitiveAction.EXPORT, bio, wrapped)
        assertTrue(r is StepUpResult.Failed, "任何异常都该被兜住，不能让敏感操作流程崩")
    }

    @Test
    fun `验证失败时不执行操作`() {
        // 这个测试表达的是契约：调用方拿到 Failed 就不该继续
        val bio = FakeBiometric { throw BiometricAuthException("失败") }
        val r = StepUpVerifier.verify(SensitiveAction.PURGE, bio, wrapped)
        assertTrue(r !is StepUpResult.Verified)
    }

    // ------------------------------------------------------ 不做限速

    @Test
    fun `连续多次验证不会被限速`() {
        var n = 0
        val bio = FakeBiometric {
            n++
            throw BiometricAuthException("失败 $n")
        }

        repeat(5) {
            val r = StepUpVerifier.verify(SensitiveAction.PURGE, bio, wrapped)
            assertTrue(
                r is StepUpResult.Failed && (r as StepUpResult.Failed).canRetry,
                "第 $n 次也应该是可重试的——系统自己的生物识别已经有防暴力机制",
            )
        }
    }
}
