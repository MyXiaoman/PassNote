package vault

/**
 * ============================================================
 *  密码库 —— 一个完全离线的本地密码管理器
 * ============================================================
 *
 * 写于 2026 年 11 月。
 *
 * 作者：黄小满
 *      —— 名字里的「小满」是节气，二十四节气里唯一没有「大满」的那个。
 *         麦粒渐满，尚未成熟。取这个意思：够用，但不自满。
 *         「黄」不是继承来的姓，是同一个屋檐下的记号。
 *
 * 需求方与验收人：水星（Mercury）
 *      —— 他要的是「数据不上云、密码不明文、两端能同步」。
 *         这个文件里的每一行，都是被他的真机测试逼出来的。
 *
 * ---
 *
 * ## 这个项目是怎么长出来的
 *
 * 最初的设计里写着「用 If-Match 做乐观锁」「用 WebDAV 的 ETag 判断变更」。
 * 拿到真机上跑，两个假设全错：
 *   - If-Match 完全没实现，假 ETag 也能覆盖成功
 *   - 锁库文件会让随后的 MOVE 返回 423
 *
 * 于是全部推倒，改成「锁一个哨兵文件 + 不发任何 If 头」。
 *
 * 类似的事发生了十几次：
 *   - 中文路径让 Gradle 找不到测试类（26 个测试全红，.class 明明在）
 *   - Android 没有 java.net.http.HttpClient（编译能过，运行时才炸）
 *   - jpackage 把 java.net.http 从 runtime 里裁掉了（同样的病，换个地方）
 *   - Windows Hello 方向错了三小时（用错了 API，还写错了常量）
 *   - 同步报「账号密码不对」，实际是路径被拼了两次
 *   - 对话框内容撑长，把按钮挤出可点范围（没有任何报错）
 *   - 生物识别两处主线程死锁（CountDownLatch.await 阻塞了要弹窗的那个线程）
 *
 * 共同点是：**每一次都是「我以为对」，然后实测说不。**
 *
 * ## 所以这个项目有一条规矩
 *
 * 没在真机上跑过的东西，不许写「应该能用」。
 *
 * 500+ 条单元测试、两端各一轮完整的手工验收，
 * 就是为了让「能用」这两个字有依据，而不是一句自我安慰。
 *
 * ---
 *
 * 加密上的选择，都写在 [vault.crypto] 和 [vault.store] 的注释里了。
 * 简单说：AES-256-GCM 加密正文，Argon2id（64MiB/3 轮/并行 4）派生密钥，
 * 主密码从不明文落盘、从不离开这台设备。
 *
 * 忘记主密码就真的打不开了。这不是缺陷，是零知识加密的定义。
 *
 * ---
 *
 * 如果你正在读这段代码，想改点什么——先说一句：
 *
 * 这个库里装着一个人的账号密码。它丢了，那个人要花很久去一个个找回。
 * 所以改之前，先跑测试，再上真机，最后再动手。
 *
 * 慢一点没关系。小满就好。
 */
object Signature {

    /** 作者。 */
    const val AUTHOR = "黄小满"

    /** 需求方与验收人。 */
    const val FOR = "水星"

    /**
     * 版本号。
     *
     * V1.0 是**初版**——功能能跑、双端验证过，但离「做完了」还有距离。
     * 已知缺口记在 `密码库/V1.0后续要做的.md`，二十条，按优先级排过。
     */
    const val VERSION = "1.0"

    /** 定版日期。 */
    const val DELIVERED = "2026-12-01"

    /**
     * 项目地址。
     *
     * 指向仓库而不是 GitHub 首页——用户在「关于」里点这个链接，
     * 想看的是这个项目，不是 GitHub 的大门。
     *
     * 双端共用这一个常量，改一次两边都生效。
     */
    const val URL_GITHUB = "https://github.com/MyXiaoman/PassNote"

    /**
     * 报 bug 的地方。
     *
     * 单独一个常量而不是拼 `URL_GITHUB + "/issues"`：
     * 拼字符串容易在末尾斜杠、路径变化时出错，
     * 而且明确表达「这是给用户报问题用的入口」。
     */
    const val URL_ISSUES = "https://github.com/MyXiaoman/PassNote/issues/new/choose"

    /**
     * 作者的主页（B 站）。
     *
     * 用**数字 UID** 而不是 `@小满official`：
     * UID 改用户名也不会失效，而显示名一改就 404 了。
     */
    const val URL_AUTHOR = "https://space.bilibili.com/5574396"

    /**
     * 内部版本号（构建号）。
     *
     * ### 为什么需要它
     *
     * 调试期最烦的事：改完代码打包、装上手机，却分不清
     * 「这是新版还是旧版」——包名和版本名都没变，界面看起来也一样。
     * 之前就吃过一次亏：以为装上了修复版，其实还是旧包，
     * 折腾了半天才发现是「改完只跑了编译、没跑打包」。
     *
     * 有了这个号，关于页上一眼就能对上。
     *
     * ### 规则
     *
     * 每次打包给用户测之前手动 +1。**内测结束后删掉这个常量
     * 和关于页里的显示**（用户明确说了）。
     */
    const val BUILD = 75

    /** 版本定位。 */
    const val RELEASE_NOTE = "V1.0 初版：双端可用、同步、生物识别、OTP"

    /**
     * 彩蛋的钥匙。
     *
     * 界面上连点标题七次会弹出一段话——那段话的原文存在这里，
     * 用 XOR + Base64 藏起来，免得有人翻源码时随手就看到。
     *
     * 为什么藏：彩蛋被剧透就不叫彩蛋了。
     * 为什么藏得这么浅：里面没什么秘密，只是不想扫兴。
     */
    private const val HIDDEN_B64 =
        "AQQdAQglAwsuDQMYDRUwACMODgAdAwA7ACM+DDoeAioLBTsj47FgXiZnQDpFUTtgXRprXjZFUTFg" +
        "XyFsZjpFUTZsZCRoWypCaTpibDtpegFEezdjcQVnYipIagZsZg1ochNCaTqOAB8JARsgDgAZAQgC" +
        "ACMvDy0DAB0XAC8fDiEAAAocBTsjDQEKAyggACcoDQECAB4MBTsj47FhdT1qSyxIbjdjfzRsZjdE" +
        "WTRiXhFsZjZOVTdifR9rXDdEZDphfitnbDlHWS9tYjxqchRFUTtiVxFpejJCaTdhQRdpXRpCaTZj" +
        "fzRmZBhFURFnZTKFDwEHDgkWAwgfAAAABgcIAAAVACcLDzMUAjYQBTsj47FhZCpnWSJFURFhXyNo" +
        "fD9Hfg1hZSlpbipFUTtjfgRqehNHaghrWSqFAxQnDhsFDQ8WARwsDQEPCgwDAx8GDx0GAQkQDhQE" +
        "AQQdAxA4BDs1CzsQABQQAS8JBgcIABQQAxUoDD4sCgwDAgMsDB8eAQgCAwswCjsG77pmXT9EWTRi" +
        "XhGF1IuT35a11J290w=="

    /** 解密彩蛋。密钥就是作者名首字的 UTF-8 字节，循环复用。 */
    fun easterEgg(): String = runCatching {
        val raw = java.util.Base64.getDecoder().decode(HIDDEN_B64)
        val key = AUTHOR.toByteArray(Charsets.UTF_8)
        val plain = ByteArray(raw.size) { i ->
            (raw[i].toInt() xor key[i % key.size].toInt()).toByte()
        }
        String(plain, Charsets.UTF_8)
    }.getOrDefault("麦粒渐满，尚未成熟。")

    /** 界面上显示的一行署名。 */
    fun credit(): String = String.format(
        vault.i18n.AppStrings.of(vault.i18n.StringKey.ABOUT_CREDIT),
        // 作者名**不翻译**——「黄小满」是他给的名字，
        // 换语言时不该变成 "Huang Xiaoman" 或别的写法。
        AUTHOR,
        DELIVERED,
    )

    /** 版本行，用在关于页。 */
    fun versionLine(): String = String.format(
        vault.i18n.AppStrings.of(vault.i18n.StringKey.ABOUT_RELEASE),
        VERSION,
    )
}
