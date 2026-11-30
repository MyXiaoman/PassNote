package vault.export

import vault.model.OtpEntry
import vault.model.PasswordEntry
import vault.model.VaultPayload

/**
 * 明文导出。
 *
 * ### 为什么要做这个
 *
 * 一个密码管理器如果让人「进得来出不去」，本质上是一种绑架。
 * 数据是用户的，他随时该能拿走——哪怕拿走的是一份明文。
 *
 * ### 安全上怎么处理
 *
 * **只在用户明确要求时导出**，界面上要：
 * 1. 二次确认（说明这是明文）
 * 2. 建议导出后立刻转移走、删掉本地副本
 *
 * 不做自动导出、不做后台导出、不写进任何日志。
 *
 * ### 格式选 CSV 的理由
 *
 * - 所有密码管理器都认（Chrome、Edge、1Password、Bitwarden、KeePass）
 * - 用户能直接用 Excel 打开检查
 * - 缺点是没有结构（不能嵌套），但我们本来也没有嵌套数据
 *
 * 另一份 JSON 导出是给程序读的（含 OTP 的完整字段），CSV 是给人/别的软件读的。
 */
object VaultExporter {

    /** 导出结果。 */
    data class ExportResult(
        val content: String,
        val entryCount: Int,
        /** 建议的文件名（含扩展名）。 */
        val suggestedFileName: String,
    )

    /**
     * 导出成 CSV（RFC 4180）。
     *
     * 列：name,url,username,password,notes
     *
     * 这是 Chrome / Edge / Bitwarden 都认的通用列名。
     * OTP 不在 CSV 里——大多数密码管理器的 CSV 格式不含 OTP 字段，
     * 硬塞进去会让对方解析失败。
     */
    fun toCsv(payload: VaultPayload): ExportResult {
        val visible = payload.visiblePasswords()

        val sb = StringBuilder()
        // BOM：让 Excel 正确识别 UTF-8，否则中文会变乱码
        sb.append('\uFEFF')
        sb.append("name,url,username,password,notes")
        sb.append("\r\n")

        visible.forEach { e ->
            sb.append(csvField(e.title)).append(',')
            sb.append(csvField(e.url ?: "")).append(',')
            // username 也豁免防注入。
            //
            // 理由和 password 一样：`+86...`（手机号）、`+alias`（Gmail 别名）
            // 这些合法用户名以 `+` 开头，加了单引号导入别的管理器就登不上。
            // 而 username 被构造成公式的风险同样极低。
            //
            // 剩下 title / url / notes 三列仍然防护——那才是粘贴内容的高危入口。
            sb.append(csvField(e.username, guardFormula = false)).append(',')
            // password 列不防护：保真优先（见 csvField 的说明）
            sb.append(csvField(e.password, guardFormula = false)).append(',')
            sb.append(csvField(e.notes ?: ""))
            sb.append("\r\n")
        }

        return ExportResult(
            content = sb.toString(),
            entryCount = visible.size,
            suggestedFileName = "vault-export-${timestamp()}.csv",
        )
    }

    /**
     * 导出成 JSON（完整字段，给程序读）。
     *
     * 包含 OTP。**不含密钥的加密形式**——这是明文导出，
     * 里面就是 TOTP 的 Base32 secret，用户要清楚这一点。
     */
    fun toJson(payload: VaultPayload): ExportResult {
        val sb = StringBuilder()
        sb.append("{\n")
        sb.append("  \"exportedAt\": ").append(System.currentTimeMillis()).append(",\n")

        // ---- 先算一次，循环里复用 ----
        //
        // 原来在循环体里反复调 `payload.visiblePasswords()`，
        // 而它内部是 `filter + sortedWith`（排序）。n 条记录下
        // 每轮都重排一次全表 → 整体 O(n² log n)。
        //
        // 几千条的库导出会明显卡住，而且这个操作是在 UI 线程触发的。
        val passwords = payload.visiblePasswords()
        val otps = payload.visibleOtpEntries()

        // 密码
        sb.append("  \"passwords\": [\n")
        passwords.forEachIndexed { i, e ->
            sb.append(passwordJson(e))
            if (i < passwords.lastIndex) sb.append(',')
            sb.append('\n')
        }
        sb.append("  ],\n")

        // OTP
        sb.append("  \"otpEntries\": [\n")
        otps.forEachIndexed { i, e ->
            sb.append(otpJson(e))
            if (i < otps.lastIndex) sb.append(',')
            sb.append('\n')
        }
        sb.append("  ]\n")
        sb.append("}\n")

        val count = passwords.size + otps.size
        return ExportResult(
            content = sb.toString(),
            entryCount = count,
            suggestedFileName = "vault-export-${timestamp()}.json",
        )
    }

    // ---------------------------------------------------------- 内部

    /**
     * CSV 字段转义（RFC 4180）。
     *
     * 含逗号、引号、换行的字段要用双引号包起来，
     * 内部的引号要变成两个引号。漏了这条会破坏整个文件结构。
     */
    /**
     * CSV 字段转义 + **公式注入防护**。
     *
     * ### 为什么要防公式注入
     *
     * Excel / WPS 打开 CSV 时，会把以 `=` `+` `-` `@` 开头的单元格
     * **当公式执行**。攻击者只要在一条记录的备注里写
     * `=HYPERLINK("http://evil","点我")`，用户导出后一打开就中招。
     * 这是 OWASP 列出的 CSV Injection。
     *
     * ### 修法
     *
     * 以那四类字符开头的，前面补一个单引号 —— Excel 见到会当纯文本。
     *
     * ### 为什么只改输出的 CSV，不改库里的数据
     *
     * 如果在写入库时就加引号，那用户下次同步会把引号也带回来，
     * 而且界面上显示的内容会莫名其妙多一个 `'`。
     * 防护只属于「导出」这个动作，不该污染存储。
     */
    /**
     * CSV 字段转义。
     *
     * ### CSV 各列的防护策略（显式清单，不要「将来看情况」）
     *
     * | 列 | 防护 | 理由 |
     * |---|---|---|
     * | `name`（标题） | **是** | 用户自由输入，会粘贴各种东西 |
     * | `url` | **是** | 同上 |
     * | `notes` | **是** | 注入高危入口 |
     * | `username` | 否 | 保真优先，见下 |
     * | `password` | 否 | 保真优先，见下 |
     *
     * 第三轮验收还提到：`name` 列同样可能被污染（比如用户把 `-TODO` 当标题）。
     * 所以 `name` **保持防护**——这也是上表把它列为「是」的原因。
     *
     * 如果将来要豁免某一列，请先把理由写进这张表，再改代码。
     *
     * @param guardFormula 是否做公式注入防护。
     *   **`username` / `password` 两列传 false** —— 见下。
     *
     * ### 为什么 username / password 两列不防护
     *
     * 防护的做法是在字段前面加 `'`。但 CSV 里的 `'` 是**数据本身**，
     * 不是 Excel 的转义语法——别的密码管理器导入时会把它当成第一个字符。
     *
     * 于是 `-Kf9!x` 导出成 `'-Kf9!x`，迁移过去就登不上；
     * `+8613800138000` 这种手机号用户名也会变成 `'+86...`。
     * 用户不会逐字符比对，可能几个月后才发现。
     *
     * 而这两列被改成公式的风险极低（内容来自用户自己或生成器，
     * 不会有人往密码里塞 `=HYPERLINK(...)`）。
     *
     * **title / url / notes 才是注入的高危入口**——用户会往那里粘贴各种东西，
     * 这三列照旧防护。
     *
     * 所以：username / password 保真优先，其余字段防护。
     *
     * ### 顺便修的第二个问题
     *
     * 原来只检查 `value[0]`。但 `\t=HYPERLINK(...)`（前导制表符）
     * 在部分表格软件里也会被当公式（OWASP 的 CSV Injection 明确提到）。
     * 现在改成「去掉前导空白后看第一个字符」。
     */
    private fun csvField(value: String, guardFormula: Boolean = true): String {
        val guarded = if (!guardFormula) {
            value
        } else {
            // 去掉前导空白（空格/制表符/换行）后再看第一个字符
            val firstMeaningful = value.indexOfFirst { !it.isWhitespace() }
            val dangerous = firstMeaningful >= 0 && value[firstMeaningful] in "=+-@"
            if (dangerous) "'$value" else value
        }

        val needsQuote = guarded.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        if (!needsQuote) return guarded
        return "\"" + guarded.replace("\"", "\"\"") + "\""
    }

    private fun jsonStr(s: String): String {
        val sb = StringBuilder("\"")
        s.forEach { c ->
            when (c) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') {
                    sb.append("\\u").append("%04x".format(c.code))
                } else sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    private fun passwordJson(e: PasswordEntry): String = buildString {
        append("    {")
        append("\"id\": ").append(jsonStr(e.id)).append(", ")
        append("\"title\": ").append(jsonStr(e.title)).append(", ")
        append("\"username\": ").append(jsonStr(e.username)).append(", ")
        append("\"password\": ").append(jsonStr(e.password)).append(", ")
        append("\"url\": ").append(if (e.url != null) jsonStr(e.url) else "null").append(", ")
        append("\"notes\": ").append(if (e.notes != null) jsonStr(e.notes) else "null").append(", ")
        append("\"pinned\": ").append(e.pinned).append(", ")
        append("\"tags\": [")
        e.tags.forEachIndexed { i, t ->
            append(jsonStr(t))
            if (i < e.tags.lastIndex) append(", ")
        }
        append("]}")
    }

    private fun otpJson(e: OtpEntry): String = buildString {
        append("    {")
        append("\"id\": ").append(jsonStr(e.id)).append(", ")
        append("\"issuer\": ").append(jsonStr(e.issuer)).append(", ")
        append("\"account\": ").append(jsonStr(e.account)).append(", ")
        append("\"secret\": ").append(jsonStr(e.secret)).append(", ")
        append("\"algorithm\": ").append(jsonStr(e.algorithm)).append(", ")
        append("\"digits\": ").append(e.digits).append(", ")
        append("\"period\": ").append(e.period).append(", ")
        // 补上漏掉的两个字段。
        //
        // 之前 otpJson 只导了 id/issuer/account/secret/algorithm/digits/period/pinned，
        // **没有 notes 和 tags** —— 用户导出再导入就丢了 OTP 的备注和标签。
        //
        // 报告建议改用 kotlinx-serialization 重写整个 toJson，
        // 但那要动 25 行 + 一堆测试，风险大于收益。
        // 只补字段更稳。
        append("\"notes\": ").append(jsonStr(e.notes ?: "")).append(", ")
        append("\"tags\": [")
        e.tags.forEachIndexed { i, t ->
            if (i > 0) append(", ")
            append(jsonStr(t))
        }
        append("], ")
        append("\"pinned\": ").append(e.pinned)
        append("}")
    }

    // DateTimeFormatter 是**线程安全的**，可以提到 companion object 复用。
    //
    // 原来用 SimpleDateFormat——它不安全，所以只能每次新建（用分配换安全）。
    // core 是 JVM 模块，java.time 本来就能用（VaultSync 已经在用了）。
    private fun timestamp(): String = STAMP_FORMAT.format(java.time.LocalDateTime.now())


    /**
     * 导出文件名用的时间戳格式。
     *
     * `DateTimeFormatter` 是线程安全的，可以复用；
     * 原来的 `SimpleDateFormat` 不是，只能每次新建。
     */
    private val STAMP_FORMAT: java.time.format.DateTimeFormatter =
        java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
}
