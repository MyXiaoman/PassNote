package vault.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 库结构的版本迁移。
 *
 * ### 什么时候需要它
 *
 * `VaultPayload` 的 `schemaVersion` 高于当前代码认识的值 → 说明这个库
 * 是**更新的版本**写的，当前程序不该去动它。
 *
 * 低于当前值 → 需要逐级迁移到最新。
 *
 * ### 现在的状态：只有版本 1
 *
 * 所以迁移链是空的。但**框架先搭好**，将来加版本时只改这一处，
 * 不用回头翻 `VaultFile` 怎么解析的。
 *
 * ### 一个重要的行为：拒绝「未来版本」的库
 *
 * 如果用户把新版本程序建的库拷到旧版本上打开，
 * **必须明确拒绝**而不是硬读。硬读的后果是：
 * 反序列化可能"成功"（忽略了不认识的字段），然后用户保存一次，
 * **新版本的数据就被旧版本悄悄抹掉了**——这是最坏的一种数据丢失。
 */
object SchemaMigration {

    sealed class Result {
        /** 版本正常，可以直接用。 */
        data class Ok(val payload: VaultPayload) : Result()

        /**
         * 库比程序新。必须拒绝，否则会丢数据。
         */
        data class TooNew(val vaultVersion: Int, val appVersion: Int) : Result()

        /** 迁移失败。 */
        data class Failed(val reason: String) : Result()
    }

    /**
     * 反序列化并做必要的迁移。
     *
     * 不直接用 `decodeFromString`，而是先探一下版本号，
     * 确认不是"未来库"再解析——否则可能已经把数据读坏了一半。
     */
    fun decode(
        json: Json,
        text: String,
        appVersion: Int = VaultPayload.CURRENT_SCHEMA_VERSION,
    ): Result {
        // 1) 先只用 JsonObject 探版本号，不碰完整解析
        val version = runCatching {
            val root = json.parseToJsonElement(text).jsonObject
            root["schemaVersion"]?.jsonPrimitive?.int
        }.getOrNull() ?: 1   // 没有这个字段 = V1.0 初版之前的库，按 1 处理

        if (version > appVersion) {
            return Result.TooNew(version, appVersion)
        }

        // 2) 版本正常，完整解析
        val payload = try {
            json.decodeFromString(VaultPayload.serializer(), text)
        } catch (e: Throwable) {
            // ---- 绝不把 e.message 放进结果，也不放进日志 ----
            //
            // kotlinx-serialization 的解析异常 message 里**会带 JSON 片段**，
            // 而那个 JSON 是**解密后的库内容**——明文密码、TOTP 密钥全在里面。
            //
            // b56 的写法是把 message 交给 println，等于从「界面泄露」
            // 换成「标准输出泄露」——而 Android 的 System.out 会进 Logcat，
            // 比界面更持久、更容易被别的组件读到。
            //
            // 现在只走 StoreDiagnostics：事件名是 enum（不是自由文本），
            // 异常只输出类名，不读 message。
            // 而且默认关闭。生产构建下这一行什么都不做。
            vault.store.StoreDiagnostics.trace(vault.store.StoreEvent.PARSE_FAILED, e)
            return Result.Failed(
                vault.i18n.AppStrings.of(vault.i18n.StringKey.STORE_PARSE_FAIL)
            )
        }

        // 3) 逐级迁移（现在只有 1，链条为空）
        return runCatching {
            Result.Ok(migrate(json, payload, from = version, to = appVersion))
        }.getOrElse {
            // 同 2 号分支：只输出类型，且默认关闭
            vault.store.StoreDiagnostics.trace(vault.store.StoreEvent.MIGRATION_FAILED, it)
            Result.Failed(vault.i18n.AppStrings.of(vault.i18n.StringKey.STORE_MIGRATE_FAIL))
        }
    }

    /**
     * 逐级迁移。
     *
     * 每个 case 只负责「从 N 到 N+1」，不要跳级——跳级会让链条难以维护，
     * 而且中间态容易漏。
     *
     * 现在 `from` 只可能是 1，`to` 也是 1，所以直接返回。
     * 将来加了版本 2，就在这里写 `1 -> 2` 的转换。
     */
    private fun migrate(json: Json, payload: VaultPayload, from: Int, to: Int): VaultPayload {
        var current = payload
        var v = from
        while (v < to) {
            current = when (v) {
                // 示例（将来启用）：
                // 1 -> current.copy(passwords = current.passwords.map { it.copy(pinned = false) })
                1 -> current          // 1 → 1，无变化
                else -> error("没有从版本 $v 迁移的规则")
            }
            v++
        }
        return current
    }
}
