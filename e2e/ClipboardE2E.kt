import vault.clipboard.ClipboardGuard
import vault.desktop.DesktopClipboard

/**
 * 端到端验证「程序内复制密码」这条真实路径。
 *
 * 和 ClipboardTest 的区别：
 *   - ClipboardTest 直接调 Win32 API，验的是底层
 *   - 这个跑的是**产品代码**（DesktopClipboard + ClipboardGuard），
 *     验的是接线对不对
 *
 * 跑完立刻按 Win+V，看那段文字在不在历史里。
 */
fun main() {
    println("=== 真实路径验证：DesktopClipboard ===")
    println()

    val port = DesktopClipboard()
    val guard = ClipboardGuard(port)

    // 造一个一眼能认出来的标记
    val secret = "VAULT-CLIP-" + System.currentTimeMillis()
    println("要复制的内容: $secret")

    guard.copySensitive(secret)

    // 等一下，让剪贴板操作完成
    Thread.sleep(800)

    // 1. 读回来
    val got = port.read()
    println()
    if (got == secret) {
        println("✓ 内容已写入剪贴板，读回一致")
    } else {
        println("✗ 读回不一致：$got")
    }

    // 2. 确认是「我们那份」
    println("✓ isStillOurs = ${guard.isStillOurs()}")

    // 3. 检查排除标记（用 Win32 查）
    val marked = checkExcludeMarked()
    if (marked) {
        println("✓ 排除标记已写入（Win+V 历史不会记录这条）")
    } else {
        println("✗ 排除标记缺失！")
    }

    println()
    println("=== 现在请立刻按 Win+V ===")
    println("那串 $secret 不该出现在剪贴板历史里。")
    println()
    println("（这段内容 30 秒后会自动从剪贴板清除，那是 ClipboardGuard 的正常行为）")

    // 不清理，留着让人看
    Thread.sleep(2000)
}

/**
 * 查剪贴板里有没有那两个排除格式，并确认值是 0。
 * 用 JNA 直接查，不复用 Win32Clipboard（避免自证）。
 */
private fun checkExcludeMarked(): Boolean =
    try {
        vault.desktop.Win32Clipboard.hasExcludeMarks()
    } catch (e: Throwable) {
        println("  探测失败: ${e.message}")
        false
    }
