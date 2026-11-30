package vault.i18n

/**
 * 全局「当前界面文案」。
 *
 * ### 为什么需要它
 *
 * 界面层用 `LocalStrings.current`（CompositionLocal）能拿到当前语言，
 * 但**逻辑层**（同步、导入、生物识别）是普通 Kotlin 类，
 * 读不到 Compose 的 CompositionLocal。
 *
 * 而逻辑层返回的字符串同样要显示给用户：
 * 「同步失败：证书校验失败」这种，切成英文之后也应该是英文。
 *
 * ### 用法
 *
 * - 界面层切换语言时调 [set]（在 UI 线程）
 * - 逻辑层用 [current] 读（可能在后台线程）
 *
 * ### 为什么是 @Volatile
 *
 * 写发生在 UI 线程，读可能发生在同步线程。
 * 不加 volatile 的话，后台线程可能一直读到旧值——
 * 和 `ClipboardGuard` 那个坑是同一个原因。
 */
object AppStrings {

    @Volatile
    var current: Strings = ChineseStrings
        private set

    /** 界面层切换语言时调用。 */
    fun set(strings: Strings) {
        current = strings
    }

    /** 便捷写法，等价于 `current.of(key)`。 */
    fun of(key: StringKey): String = current.of(key)
}
