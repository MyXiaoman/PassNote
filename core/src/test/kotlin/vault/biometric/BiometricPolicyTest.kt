package vault.biometric

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 生物识别策略层。
 *
 * 这组测试盯的是「会把人锁在门外」和「以为关了其实没关」这两类问题。
 */
class BiometricPolicyTest {

    /** 可控的假平台。 */
    private class FakePort(
        var availability: BiometricAvailability = BiometricAvailability.Available("指纹"),
        var keyValid: Boolean = true,
        /** 下次 unwrap 的行为：成功 / 认证失败 / 密钥失效。 */
        var unwrapBehavior: String = "ok",
        var removeKeyThrows: Exception? = null,
        var wrapThrows: Exception? = null,
    ) : BiometricPort {
        var removeKeyCallCount = 0
        var wrapCallCount = 0
        var lastWrappedInput: ByteArray? = null

        override fun availability() = availability

        override fun wrapDek(dek: ByteArray): ByteArray {
            warpThrowsMaybe()
            wrapCallCount++
            lastWrappedInput = dek.copyOf()
            return "wrapped:".toByteArray() + dek
        }

        private fun warpThrowsMaybe() {
            wrapThrows?.let { throw it }
        }

        override fun unwrapDek(wrapped: ByteArray): ByteArray = when (unwrapBehavior) {
            "ok" -> wrapped.copyOfRange("wrapped:".length, wrapped.size)
            "auth-fail" -> throw BiometricAuthException("指纹不匹配")
            "invalidated" -> throw BiometricKeyInvalidatedException("新增了指纹")
            "cancel" -> throw BiometricAuthException("用户取消")
            else -> error("未知行为 $unwrapBehavior")
        }

        override fun isKeyValid() = keyValid

        override fun removeKey() {
            removeKeyThrows?.let { throw it }
            removeKeyCallCount++
        }
    }

    private class FakeClock {
        var t = 1_000_000L
    }

    private fun rig(
        config: BiometricPolicy.Config = BiometricPolicy.Config(),
        port: FakePort = FakePort(),
    ): Triple<BiometricPolicy, FakePort, FakeClock> {
        val clock = FakeClock()
        val policy = BiometricPolicy(port, config) { clock.t }
        return Triple(policy, port, clock)
    }

    // ---------------------------------------------------- 可见性

    @Test
    fun `没有硬件时选项不显示`() {
        val (policy, port, _) = rig()
        port.availability = BiometricAvailability.NoHardware
        assertEquals(SettingVisibility.Hidden, policy.settingVisibility())
        assertEquals(
            SettingVisibility.Hidden,
            policy.unlockButtonVisibility(enabled = true),
            "没硬件时解锁页也不该有按钮"
        )
    }

    @Test
    fun `没录入时显示但带提示`() {
        val (policy, port, _) = rig()
        port.availability = BiometricAvailability.NotEnrolled
        val v = policy.settingVisibility()
        assertTrue(v is SettingVisibility.VisibleWithHint)
        assertTrue((v as SettingVisibility.VisibleWithHint).hint.contains("系统设置"))
    }

    @Test
    fun `没录入时解锁页不显示按钮`() {
        val (policy, port, _) = rig()
        port.availability = BiometricAvailability.NotEnrolled
        assertEquals(
            SettingVisibility.Hidden,
            policy.unlockButtonVisibility(enabled = true),
            "没录入就没法验，不该显示按钮让用户点了个必然失败的"
        )
    }

    @Test
    fun `可用时正常显示`() {
        val (policy, port, _) = rig()
        port.availability = BiometricAvailability.Available("指纹")
        assertEquals(SettingVisibility.Visible, policy.settingVisibility())
        assertEquals(SettingVisibility.Visible, policy.unlockButtonVisibility(enabled = true))
    }

    @Test
    fun `用户关掉开关后按钮不显示`() {
        val (policy, port, _) = rig()
        port.availability = BiometricAvailability.Available("指纹")
        assertEquals(
            SettingVisibility.Hidden,
            policy.unlockButtonVisibility(enabled = false),
            "用户主动关了就不该显示"
        )
    }

    // ---------------------------------------------------- 解锁成功

    @Test
    fun `正常解锁返回 dek`() {
        val (policy, _, _) = rig()
        val dek = ByteArray(32) { it.toByte() }
        val wrapped = "wrapped:".toByteArray() + dek

        val r = policy.unlock(wrapped)
        assertTrue(r is UnlockResult.Success)
        assertTrue((r as UnlockResult.Success).dek.contentEquals(dek))
    }

    // ---------------------------------------------------- 失败与冷却

    @Test
    fun `认证失败返回 NeedPassword 并给出剩余次数`() {
        val (policy, port, _) = rig()
        port.unwrapBehavior = "auth-fail"

        val r = policy.unlock("wrapped:x".toByteArray())
        assertTrue(r is UnlockResult.NeedPassword)
        r as UnlockResult.NeedPassword
        assertEquals(4, r.remaining, "5 次上限，失败一次后剩 4 次")
    }

    @Test
    fun `连续失败到达上限触发冷却`() {
        val (policy, port, _) = rig(BiometricPolicy.Config(maxFailures = 3, cooldownMs = 30_000))
        port.unwrapBehavior = "auth-fail"

        assertTrue(policy.unlock("wrapped:x".toByteArray()) is UnlockResult.NeedPassword)
        assertTrue(policy.unlock("wrapped:x".toByteArray()) is UnlockResult.NeedPassword)

        val third = policy.unlock("wrapped:x".toByteArray())
        assertTrue(third is UnlockResult.Cooldown, "第三次应触发冷却，实际 $third")
        assertEquals(30_000L, (third as UnlockResult.Cooldown).waitMs)
    }

    @Test
    fun `冷却期间直接返回冷却 不再调用平台`() {
        val (policy, port, _) = rig(BiometricPolicy.Config(maxFailures = 2, cooldownMs = 10_000))
        port.unwrapBehavior = "auth-fail"
        policy.unlock("wrapped:x".toByteArray())
        policy.unlock("wrapped:x".toByteArray())   // 触发冷却

        port.unwrapBehavior = "ok"   // 即使现在能成功，也该被冷却拦住
        val r = policy.unlock("wrapped:x".toByteArray())
        assertTrue(r is UnlockResult.Cooldown, "冷却期间不该放行，实际 $r")
    }

    @Test
    fun `冷却到期后可以再试`() {
        val (policy, port, clock) = rig(BiometricPolicy.Config(maxFailures = 2, cooldownMs = 10_000))
        port.unwrapBehavior = "auth-fail"
        policy.unlock("wrapped:x".toByteArray())
        policy.unlock("wrapped:x".toByteArray())

        clock.t += 10_001
        assertFalse(policy.isInCooldown())

        port.unwrapBehavior = "ok"
        val r = policy.unlock("wrapped:x".toByteArray())
        assertTrue(r is UnlockResult.Success, "冷却到期后应能成功，实际 $r")
    }

    @Test
    fun `成功一次后失败计数清零`() {
        val (policy, port, _) = rig(BiometricPolicy.Config(maxFailures = 3))
        port.unwrapBehavior = "auth-fail"
        policy.unlock("wrapped:x".toByteArray())
        policy.unlock("wrapped:x".toByteArray())

        port.unwrapBehavior = "ok"
        policy.unlock("wrapped:x".toByteArray())

        port.unwrapBehavior = "auth-fail"
        val r = policy.unlock("wrapped:x".toByteArray()) as UnlockResult.NeedPassword
        assertEquals(2, r.remaining, "成功过之后计数应重置，剩 3-1=2")
    }

    @Test
    fun `主密码解锁后重置计数`() {
        val (policy, port, _) = rig(BiometricPolicy.Config(maxFailures = 3))
        port.unwrapBehavior = "auth-fail"
        policy.unlock("wrapped:x".toByteArray())

        policy.onPasswordUnlocked()
        assertEquals(3, policy.remainingAttempts())

        port.unwrapBehavior = "auth-fail"
        val r = policy.unlock("wrapped:x".toByteArray()) as UnlockResult.NeedPassword
        assertEquals(2, r.remaining)
    }

    // ---------------------------------------------------- 密钥失效

    @Test
    fun `密钥失效时要求主密码 不计入失败次数`() {
        val (policy, port, _) = rig(BiometricPolicy.Config(maxFailures = 3))
        port.keyValid = false

        val r = policy.unlock("wrapped:x".toByteArray())
        assertTrue(r is UnlockResult.NeedPassword)
        r as UnlockResult.NeedPassword
        assertTrue(r.reason.contains("失效"), "应明确告诉用户密钥失效了：${r.reason}")
        assertEquals(3, r.remaining, "密钥失效不是用户输错，不该消耗尝试次数")
    }

    @Test
    fun `unwrap 抛失效异常也走 NeedPassword`() {
        val (policy, port, _) = rig()
        port.unwrapBehavior = "invalidated"
        val r = policy.unlock("wrapped:x".toByteArray())
        assertTrue(r is UnlockResult.NeedPassword)
    }

    @Test
    fun `用户取消也算失败但能回落`() {
        val (policy, port, _) = rig()
        port.unwrapBehavior = "cancel"
        val r = policy.unlock("wrapped:x".toByteArray())
        assertTrue(r is UnlockResult.NeedPassword, "取消必须能回到主密码，不能卡住")
    }

    @Test
    fun `任何失败路径都不会把人锁在门外`() {
        // 这个测试是把「所有失败路径」都过一遍，确认每种都能拿到 NeedPassword 或 Cooldown，
        // 而不是某种状态让人既不能生物解锁也不能输密码
        val behaviors = listOf("auth-fail", "invalidated", "cancel")
        for (b in behaviors) {
            val (policy, port, _) = rig()
            port.unwrapBehavior = b
            val r = policy.unlock("wrapped:x".toByteArray())
            assertTrue(
                r is UnlockResult.NeedPassword || r is UnlockResult.Cooldown,
                "行为 $b 的结果 $r 应能回落主密码"
            )
        }
    }

    // ---------------------------------------------------- 启用

    @Test
    fun `启用成功返回包裹后的 dek`() {
        val (policy, port, _) = rig()
        val dek = ByteArray(32) { 7 }
        val r = policy.enable(dek)
        assertTrue(r is EnableResult.Success)
        r as EnableResult.Success
        assertEquals("指纹", r.label)
        assertTrue(port.wrapCallCount == 1)
    }

    @Test
    fun `没有硬件时启用失败`() {
        val (policy, port, _) = rig()
        port.availability = BiometricAvailability.NoHardware
        val r = policy.enable(ByteArray(32))
        assertTrue(r is EnableResult.Failure)
        assertEquals(0, port.wrapCallCount, "没硬件时不该调用平台 API")
    }

    @Test
    fun `没录入时启用失败`() {
        val (policy, port, _) = rig()
        port.availability = BiometricAvailability.NotEnrolled
        val r = policy.enable(ByteArray(32))
        assertTrue(r is EnableResult.Failure)
        assertTrue((r as EnableResult.Failure).reason.contains("录入"))
    }

    @Test
    fun `包裹失败时返回失败`() {
        val (policy, port, _) = rig()
        port.wrapThrows = RuntimeException("Keystore 出错")
        val r = policy.enable(ByteArray(32))
        assertTrue(r is EnableResult.Failure)
    }

    // ---------------------------------------------------- 关闭

    @Test
    fun `关闭时必须真的删掉系统密钥`() {
        val (policy, port, _) = rig()
        val r = policy.disable()
        assertTrue(r is DisableResult.Success)
        assertEquals(1, port.removeKeyCallCount, "必须调用 removeKey，不能只清本地标志")
    }

    @Test
    fun `删除密钥失败要如实上报`() {
        val (policy, port, _) = rig()
        port.removeKeyThrows = RuntimeException("系统拒绝")
        val r = policy.disable()
        assertTrue(r is DisableResult.Failure)
        assertTrue(
            (r as DisableResult.Failure).reason.contains("仍在系统里"),
            "要明确告诉用户密钥可能还没删掉，否则他以为关了其实没关"
        )
    }

    @Test
    fun `关闭后重置失败计数`() {
        val (policy, port, _) = rig(BiometricPolicy.Config(maxFailures = 3))
        port.unwrapBehavior = "auth-fail"
        policy.unlock("wrapped:x".toByteArray())
        policy.disable()
        assertEquals(3, policy.remainingAttempts())
    }

    // ---------------------------------------------------- 改密码后重新包裹

    @Test
    fun `改主密码后重新包裹成功`() {
        val (policy, port, _) = rig()
        val newDek = ByteArray(32) { 9 }
        val r = policy.rewrapAfterPasswordChange(newDek)

        assertTrue(r is ReWrapResult.Success)
        assertTrue(port.wrapCallCount >= 1, "应该用新 DEK 重新包裹")
        assertTrue(
            port.lastWrappedInput!!.contentEquals(newDek),
            "包裹的应是新 DEK"
        )
    }

    @Test
    fun `改密码后先删旧密钥再建新的`() {
        val (policy, port, _) = rig()
        policy.rewrapAfterPasswordChange(ByteArray(32))
        assertEquals(1, port.removeKeyCallCount, "必须先删旧密钥")
        assertEquals(1, port.wrapCallCount)
    }

    @Test
    fun `重新包裹失败时明确告知生物识别已失效`() {
        val (policy, port, _) = rig()
        port.wrapThrows = RuntimeException("TPM 不可用")
        val r = policy.rewrapAfterPasswordChange(ByteArray(32))
        assertTrue(r is ReWrapResult.Failure)
        assertTrue((r as ReWrapResult.Failure).reason.contains("失效"))
    }

    // ---------------------------------------------------- 剩余次数

    @Test
    fun `剩余次数初始为上限`() {
        val (policy, _, _) = rig(BiometricPolicy.Config(maxFailures = 5))
        assertEquals(5, policy.remainingAttempts())
    }

    @Test
    fun `初始不在冷却`() {
        val (policy, _, _) = rig()
        assertFalse(policy.isInCooldown())
        assertEquals(0L, policy.cooldownRemainingMs())
    }
}
