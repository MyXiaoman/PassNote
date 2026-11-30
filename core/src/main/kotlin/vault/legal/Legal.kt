package vault.legal

/**
 * 许可与免责声明的文案（中英双语）。
 *
 * ### 为什么要放在代码里而不是读文件
 *
 * 三个地方要用同一份文本：
 * 1. Windows 安装向导的同意页（jpackage 的自定义对话框不太好做，改用程序内首启同意）
 * 2. 设置 → 关于（随时可查）
 * 3. 安卓 设置 → 关于
 *
 * 如果读外部文件，MSI 装到 Program Files 后路径解析又要踩坑
 * （resources 目录已经踩过一次）。**硬编码最稳**，反正文本不会变。
 *
 * ### 为什么分段落
 *
 * 免责声明是一整坨文字，UI 里必须能分段显示、能滚动。
 * 给成一整块字符串在窄屏上很难读。
 */
object Legal {

    /** 软件名（法律文本里用英文名，避免编码问题）。 */
    const val PRODUCT = "PassNote"

    /** 版权年份与持有人。 */
    const val COPYRIGHT = "Copyright (c) 2026 黄小满 (Huang Xiaoman), 水星 (Mercury)"

    // ---------------------------------------------------------------- 中文

    val MIT_ZH: List<String> = listOf(
        "MIT 许可证",
        "",
        COPYRIGHT,
        "",
        "特此免费授予任何获得本软件及相关文档文件（以下简称“软件”）副本的人不受限制地处理本软件的权利，" +
            "包括但不限于使用、复制、修改、合并、发布、分发、再许可和/或销售本软件副本的权利，" +
            "以及允许获得本软件的人这样做，但须满足以下条件：",
        "",
        "上述版权声明和本许可声明应包含在本软件的所有副本或主要部分中。",
        "",
        "本软件按“原样”提供，不附带任何形式的明示或暗示担保，包括但不限于对适销性、特定用途适用性和" +
            "非侵权性的担保。在任何情况下，作者或版权持有人均不对任何索赔、损害或其他责任负责，" +
            "无论是在合同诉讼、侵权行为或其他方面，由本软件或本软件的使用或其他交易引起、产生或与之相关。",
    )

    /**
     * 额外的免责声明（不是 MIT 原文，是本项目的补充说明）。
     *
     * 为什么需要：MIT 的免责是通用法律措辞，但密码管理器有**特定风险**——
     * 忘了主密码数据就永久打不开、同步冲突可能覆盖修改。
     * 这些该明说，不能让用户以为「有备份就万事大吉」。
     */
    val DISCLAIMER_ZH: List<String> = listOf(
        "重要提示（本项目补充声明）",
        "",
        "1. 主密码无法找回。本软件不保存主密码，也不上传任何数据到服务器。忘记主密码意味着数据永久无法解密，作者无法提供任何恢复手段。",
        "",
        "2. 数据安全由你自行负责。请自行做好备份（包括本地备份与 WebDAV 备份）。作者不对因设备损坏、误操作、同步冲突或第三方服务故障造成的数据丢失承担责任。",
        "",
        "3. 使用时请自行评估风险。本软件为个人开源项目，未经过商业级安全审计。若用于高价值资产的密码管理，请自行评估是否满足你的安全要求。",
        "",
        "4. 第三方服务不在本软件控制范围内。WebDAV 服务器由你自行提供，其可用性、安全性与数据保留策略由服务提供方负责。",
    )

    // ---------------------------------------------------------------- English

    val MIT_EN: List<String> = listOf(
        "MIT License",
        "",
        COPYRIGHT,
        "",
        "Permission is hereby granted, free of charge, to any person obtaining a copy " +
            "of this software and associated documentation files (the \"Software\"), to deal " +
            "in the Software without restriction, including without limitation the rights " +
            "to use, copy, modify, merge, publish, distribute, sublicense, and/or sell " +
            "copies of the Software, and to permit persons to whom the Software is " +
            "furnished to do so, subject to the following conditions:",
        "",
        "The above copyright notice and this permission notice shall be included in all " +
            "copies or substantial portions of the Software.",
        "",
        "THE SOFTWARE IS PROVIDED \"AS IS\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR " +
            "IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, " +
            "FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE " +
            "AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER " +
            "LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, " +
            "OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE " +
            "SOFTWARE.",
    )

    val DISCLAIMER_EN: List<String> = listOf(
        "Important Notes (Additional Disclaimer)",
        "",
        "1. The master password cannot be recovered. This software does not store your " +
            "master password and uploads nothing to any server. Forgetting it means the " +
            "data can never be decrypted; the author cannot provide any recovery.",
        "",
        "2. You are responsible for your own data safety. Keep your own backups " +
            "(local and WebDAV). The author is not liable for data loss caused by device " +
            "failure, user error, sync conflicts, or third-party service outages.",
        "",
        "3. Assess the risk yourself. This is a personal open-source project and has not " +
            "undergone a commercial-grade security audit. If you intend to store " +
            "high-value credentials, evaluate whether it meets your requirements.",
        "",
        "4. Third-party services are outside this software's control. Your WebDAV server " +
            "is provided by you; its availability, security, and retention policy are the " +
            "provider's responsibility.",
    )

    /** 按语言取 MIT 正文。 */
    fun mit(english: Boolean): List<String> = if (english) MIT_EN else MIT_ZH

    /** 按语言取免责声明。 */
    fun disclaimer(english: Boolean): List<String> =
        if (english) DISCLAIMER_EN else DISCLAIMER_ZH

    /** 拼成一段纯文本（用于复制到剪贴板、写文件、或简单展示）。 */
    fun fullText(english: Boolean): String =
        (mit(english) + listOf("", "") + disclaimer(english)).joinToString("\n")
}
