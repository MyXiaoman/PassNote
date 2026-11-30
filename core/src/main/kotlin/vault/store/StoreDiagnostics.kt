package vault.store

/**
 * 存储层的调试输出开关。
 *
 * ### 为什么需要它
 *
 * `SchemaMigration` 在反序列化失败时想留点诊断线索，
 * 但**绝对不能输出 `e.message`** ——
 * kotlinx-serialization 的解析异常 message 里会带 JSON 片段，
 * 而那个 JSON 是**解密后的库内容**：明文密码、TOTP 密钥全在里面。
 *
 * b56 曾经写成 `println(... e.message ...)`，
 * 等于把泄露点从界面挪到了标准输出——
 * 而 Android 的 `System.out` 会进 Logcat，比界面更持久、更容易被读。
 *
 * ### 怎么用
 *
 * - 默认 `false`：生产构建完全静默
 * - 调试时手动打开；**即使打开也只输出异常类型**，
 *   不含任何库内容
 *
 * core 是双端共用模块，不能直接引 Android 的 `BuildConfig` /
 * 桌面的构建标记，所以做成可注入的开关，由各端在 debug 构建里打开。
 */
object StoreDiagnostics {

    /**
     * 是否输出存储层的诊断信息。
     *
     * 默认 **false**。只有 debug 构建才该打开。
     */
    @Volatile
    var enabled: Boolean = false

    /**
     * 输出一条诊断信息。
     *
     * ### 参数类型是刻意设计的
     *
     * `event` 是 **enum** 而不是 `String`，`e` 只取 `javaClass.simpleName`。
     *
     * b64 第一版写的是 `trace(context: String, e: Throwable)`，
     * 注释里声称「从签名上堵死『顺手把 message 传进来』」——
     * **但第一个参数就是 String**，那句话是假的。
     *
     * 现在两个参数都不可能是自由文本：
     * - `event` 只能是枚举里那几个
     * - 异常只输出类名，`message` 永远不会被读到
     */
    fun trace(event: StoreEvent, e: Throwable) {
        if (!enabled) return
        // 只取类名。e.message 可能含解密后的库内容，永远不进这里。
        System.err.println("[store] ${event.name}: ${e.javaClass.simpleName}")
    }
}

/**
 * 存储层可以记录的诊断事件。
 *
 * 用 enum 而不是自由字符串：调用方**无法**把密码、库内容、
 * 异常 message 顺手塞进来。
 */
enum class StoreEvent {
    /** `VaultPayload` 反序列化失败。 */
    PARSE_FAILED,

    /** schema 版本迁移失败。 */
    MIGRATION_FAILED,
}
