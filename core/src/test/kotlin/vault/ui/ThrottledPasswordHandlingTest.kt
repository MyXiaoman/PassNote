package vault.ui

import kotlin.test.Test
import kotlin.test.assertTrue
import java.io.File

/**
 * B1 回归：`PasswordThrottledException` 必须在所有验密入口被接住。
 *
 * ### 为什么需要这条
 *
 * b66 出现了一个「修 A 引入 B」的典型：
 *
 * 1. 限速下沉到 store —— `verifyPassword` 冷却时从「静默返回 false」
 *    改成**抛 `PasswordThrottledException`**
 * 2. 新增主密码确认框 —— 按「返回 Boolean」写，只接了 `finally` 没有 `catch`
 *
 * 两者组合的结果：用户连续输错 5 次后，第 6 次点确认 → 未捕获异常
 * 冒出 Compose 的 `onClick` 回调 → 桌面端界面异常、安卓端可能崩溃。
 *
 * 而 `pwThrottle` 是 store 成员，冷却状态还在，
 * 用户重开对话框再点**还是崩**，直到冷却结束。
 *
 * ### 为什么用源码断言
 *
 * 这四处调用点在 desktop / android 两个模块里，
 * core 的单测跑不到。用源码断言是当前能做的守卫——
 * 检查「`verifyPassword` / `onVerifyOld` 的每一处调用附近 20 行内
 * 有 `PasswordThrottledException`」。
 *
 * 它不能证明异常处理是对的，但能防「新增第 5 个调用点又忘了 catch」。
 *
 * ### ⚠️ 跑这个测试要加 `--rerun-tasks`
 *
 * 它读的是 `core` 模块**之外**的文件（desktop / android）。
 * Gradle 不知道这种依赖关系——改了 desktop 源码后不加这个参数，
 * 测试会显示 `UP-TO-DATE` 直接跳过，**看起来是绿的但其实没跑**。
 *
 * ```
 * ./gradle-8.13/bin/gradle :core:test --tests "vault.ui.*" --rerun-tasks
 * ```
 *
 * 更彻底的做法是把这类跨模块断言挪到根项目的 `check` 任务里，
 * 但当前构建没有那样的任务，先用注释提醒。
 */
class ThrottledPasswordHandlingTest {

    private fun readSource(relPath: String): String {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            val c = File(dir, relPath)
            if (c.isFile) return c.readText()
            dir = dir.parentFile
        }
        throw AssertionError("找不到 $relPath（从 ${System.getProperty("user.dir")} 向上找）")
    }

    /** 剥掉注释——避免把说明文字里的类名当成真实 catch。 */
    private fun codeOnly(src: String): String {
        val noBlock = src.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().map { it.substringBefore("//") }.joinToString("\n")
    }

    /**
     * 找出所有「会抛 `PasswordThrottledException` 的调用」，
     * 断言每一处后面 20 行内都有 `catch (… PasswordThrottledException`。
     *
     * @param callPattern 在剥掉注释的源码里找调用点的正则
     */
    private fun assertAllCallSitesGuarded(
        relPath: String,
        callPattern: Regex,
        what: String,
    ) {
        val code = codeOnly(readSource(relPath))
        val lines = code.lines()

        val callSites = lines.indices.filter { callPattern.containsMatchIn(lines[it]) }
        assertTrue(
            callSites.isNotEmpty(),
            "$relPath 里找不到 $what 的调用点——测试配置的路径或正则可能过期了",
        )

        for (idx in callSites) {
            // 看调用点前后 20 行内有没有 catch
            val window = (maxOf(0, idx - 4)..minOf(lines.lastIndex, idx + 20))
                .map { lines[it] }
                .joinToString("\n")

            assertTrue(
                window.contains("PasswordThrottledException"),
                "$relPath:${idx + 1} 调用了 $what，但附近没有 catch PasswordThrottledException。\n" +
                    "`verifyPassword` 在冷却期**会抛异常**（不是返回 false），\n" +
                    "不接住的话异常会冒出 Compose 回调，界面异常 / 崩溃。\n" +
                    "附近代码：\n$window",
            )
        }
    }

    @Test
    fun `桌面所有验密入口都接住了冷却异常`() {
        // ---- 只查「对话框内部」的调用 ----
        //
        // `VaultApp` 里的 `verify = { pw -> store.verifyPassword(pw) }` 是
        // **回调定义**——异常会传到对话框里，由那边的 submit() 接住。
        // 在这类定义处要求本地 catch 是错的（异常本来就是要往外抛的）。
        //
        // 所以这里查两个真正会直接抛到 UI 的地方：
        //   1. 确认框的 `verify(chars)`
        //   2. 改密码框的 `onVerifyOld(...)`
        assertAllCallSitesGuarded(
            "desktop/src/main/kotlin/vault/desktop/MasterPasswordConfirmDialog.kt",
            Regex("""^\s*verify\(chars\)"""),
            "verify(chars)",
        )
        assertAllCallSitesGuarded(
            "desktop/src/main/kotlin/vault/desktop/ChangePasswordDialog.kt",
            Regex("""onVerifyOld\s*\(\s*oldPw"""),
            "onVerifyOld(oldPw)",
        )

        // 顺带确认「清除所有数据」那处还有 catch（它是唯一一处直接调用）
        assertAllCallSitesGuarded(
            "desktop/src/main/kotlin/vault/desktop/VaultApp.kt",
            Regex("""^\s*store\.verifyPassword\(pw\)$"""),
            "store.verifyPassword(pw) 直接调用",
        )
    }

    @Test
    fun `安卓所有验密入口都接住了冷却异常`() {
        assertAllCallSitesGuarded(
            "android/src/main/kotlin/vault/android/AndroidMasterPasswordConfirmDialog.kt",
            Regex("""^\s*verify\(chars\)"""),
            "verify(chars)",
        )
        assertAllCallSitesGuarded(
            "android/src/main/kotlin/vault/android/AndroidChangePasswordDialog.kt",
            Regex("""onVerifyOld\s*\(\s*oldPw"""),
            "onVerifyOld(oldPw)",
        )
        assertAllCallSitesGuarded(
            "android/src/main/kotlin/vault/android/VaultScreen.kt",
            Regex("""^\s*store\.verifyPassword\(pw\)$"""),
            "store.verifyPassword(pw) 直接调用",
        )
    }

    @Test
    fun `存根层确实会在冷却时抛异常而不是返回 false`() {
        // 这条是上两条的前提：如果 verifyPassword 哪天改回「静默 false」，
        // 那所有 catch 都变成死代码——但测试仍然绿。
        // 所以这里直接断言「抛」这个行为存在。
        for (f in listOf(
            "desktop/src/main/kotlin/vault/desktop/DesktopVaultStore.kt",
            "android/src/main/kotlin/vault/android/VaultDiskStore.kt",
        )) {
            val code = codeOnly(readSource(f))
            assertTrue(
                code.contains("throw vault.store.PasswordThrottledException"),
                "$f 的 verifyPassword 不再抛 PasswordThrottledException 了——\n" +
                    "要么是改回自由 `false`（那 catch 就成了死代码，请一并清理），\n" +
                    "要么是改成返回结果类型（那请更新本测试）。",
            )
        }
    }
}
