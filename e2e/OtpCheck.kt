import vault.otp.Totp

fun main() {
    val secret = "JBSWY3DPEHPK3PXP"
    // 界面截图时刻：显示 095 986，剩 14s
    for (t in 1795515880L..1795515890L) {
        val code = Totp.generate(secret, t)
        val rem = Totp.secondsRemaining(t, 30)
        val mark = if (code == "095986") "  ← 匹配界面" else ""
        println("$t -> $code  剩 ${rem}s$mark")
    }
}
