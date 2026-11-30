package vault.model

import kotlinx.serialization.Serializable

/**
 * 整个库的内容——加密前的明文结构。
 *
 * 两个集合完全独立，各自有独立的 id 空间，互不引用。
 * 合并时也各自独立做（见第 3 步）。
 */
@Serializable
data class VaultPayload(
    /**
     * 数据结构版本号。
     *
     * ### 为什么现在就要加
     *
     * 这个字段本身不存任何业务数据，但它决定了**将来能不能平滑升级**：
     *
     * - 加字段（比如 V1.1 的 `pinned`）：kotlinx-serialization 有默认值兜底，
     *   旧库读进来会自动补 `false`，不需要版本号
     * - 改字段名 / 改类型 / 重组结构：**没有版本号就没办法迁移**——
     *   旧库读进来会直接反序列化失败，用户的数据就"打不开"了
     *
     * 所以版本号的价值不在「读旧库」，而在「将来真做破坏性改动时有路可走」。
     * 等库文件多了再加就来不及了。
     *
     * ### 规则
     *
     * - 只加可选字段（有默认值）→ **不改**版本号
     * - 做任何破坏性改动 → 版本号 +1，并在 [SchemaMigration] 里写迁移逻辑
     */
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,

    val passwords: List<PasswordEntry> = emptyList(),
    val otpEntries: List<OtpEntry> = emptyList(),
) {
    companion object {
        /**
         * 当前代码写出的版本号。
         *
         * 历史：
         * - 1 = V1.0 初版（passwords + otpEntries）
         */
        const val CURRENT_SCHEMA_VERSION = 1
    }
    /**
     * 未删除的密码条目（UI 用）。
     *
     * 排序：**置顶优先，其余按名称**（不区分大小写，中文按 Unicode 顺序）。
     *
     * 为什么置顶要在这里而不是界面层：两端界面各排一次必然分叉，
     * 而且同步合并后的顺序也会不一致。排序规则应该只有一处。
     */
    fun visiblePasswords(): List<PasswordEntry> =
        passwords.filter { !it.deleted }
            .sortedWith(
                compareByDescending<PasswordEntry> { it.pinned }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
            )

    /**
     * 未删除的 OTP 条目。
     *
     * 排序：置顶优先，其余按 sortOrder（用户手动排的顺序）。
     */
    fun visibleOtpEntries(): List<OtpEntry> =
        otpEntries.filter { !it.deleted }
            .sortedWith(
                compareByDescending<OtpEntry> { it.pinned }
                    .thenBy { it.sortOrder }
            )

    /**
     * 已删除的密码记录（「最近删除」用）。
     *
     * 为什么不复用 [tombstones]：那个返回 Pair，是给清理逻辑用的；
     * 界面要的是一个有顺序的列表。而且这里**按删除时间倒序**——
     * 刚删的排最前，符合「最近删除」的语义。
     *
     * 时间来源是 `updatedAt`：墓碑的 updatedAt 就是删除时刻
     * （见 `PasswordEntry.tombstone()`）。
     */
    fun deletedPasswords(): List<PasswordEntry> =
        passwords.filter { it.deleted }
            .sortedByDescending { it.updatedAt }

    /** 已删除的 OTP 记录（「最近删除」用），按删除时间倒序。 */
    fun deletedOtpEntries(): List<OtpEntry> =
        otpEntries.filter { it.deleted }
            .sortedByDescending { it.updatedAt }

    /**
     * 恢复一条已删除的密码。
     *
     * ### 恢复不是「把 deleted 改成 false」那么简单
     *
     * 必须递增 version。因为删除本身也递增了 version：
     *
     * - 原本 v3 → 删除变 v4（墓碑）
     * - 现在要恢复，如果版本还是 v4 或更小，别的设备同步时会认为
     *   「我这边的 v4 墓碑比较新」，于是**恢复被覆盖掉，记录又没了**。
     * - 所以恢复后必须是 v5。
     *
     * 这是墓碑机制的一个反直觉之处：删除也是一种「修改」。
     */
    fun restorePassword(id: String, now: Long = System.currentTimeMillis()): VaultPayload {
        val e = passwordById(id) ?: return this
        if (!e.deleted) return this   // 本来就没删，幂等
        return upsertPassword(
            e.copy(deleted = false, version = e.version + 1, updatedAt = now)
        )
    }

    /** 恢复一条已删除的 OTP。规则同 [restorePassword]。 */
    fun restoreOtp(id: String, now: Long = System.currentTimeMillis()): VaultPayload {
        val e = otpById(id) ?: return this
        if (!e.deleted) return this
        return upsertOtp(
            e.copy(deleted = false, version = e.version + 1, updatedAt = now)
        )
    }

    /**
     * 永久删除（清空回收站里的一条）。
     *
     * **只该在「最近删除」界面上由用户明确点击时调用。**
     * 这个操作不可撤销，而且会让其他设备永远收不到这条的删除通知
     * （墓碑没了，它们会以为从没存在过——这正是我们想要的最终状态）。
     */
    fun purgePassword(id: String): VaultPayload {
        val e = passwordById(id) ?: return this
        if (!e.deleted) return this   // 只能清墓碑，不能清活记录
        return copy(passwords = passwords.filterNot { it.id == id })
    }

    /** 永久删除一条 OTP 墓碑。 */
    fun purgeOtp(id: String): VaultPayload {
        val e = otpById(id) ?: return this
        if (!e.deleted) return this
        return copy(otpEntries = otpEntries.filterNot { it.id == id })
    }

    /** 墓碑条目（清理时用）。 */
    fun tombstones(): Pair<List<PasswordEntry>, List<OtpEntry>> =
        passwords.filter { it.deleted } to otpEntries.filter { it.deleted }

    fun passwordById(id: String): PasswordEntry? = passwords.firstOrNull { it.id == id }

    fun otpById(id: String): OtpEntry? = otpEntries.firstOrNull { it.id == id }

    // ---------------------------------------------------------- 密码 CRUD

    /** 新增或替换一条密码记录（按 id 匹配）。 */
    fun upsertPassword(entry: PasswordEntry): VaultPayload {
        val idx = passwords.indexOfFirst { it.id == entry.id }
        return if (idx < 0) {
            copy(passwords = passwords + entry)
        } else {
            copy(passwords = passwords.toMutableList().also { it[idx] = entry })
        }
    }

    /**
     * 删除 = 打墓碑，不是移除。
     *
     * 幂等：已经删过的再删一次，原样返回，**不递增 version**。
     * 否则每次同步前的「确保删除」调用都会把版本号推高，
     * 造成无意义的冲突。
     */
    fun deletePassword(id: String, now: Long = System.currentTimeMillis()): VaultPayload {
        val e = passwordById(id) ?: return this
        if (e.deleted) return this
        return upsertPassword(e.tombstone(now))
    }

    // ---------------------------------------------------------- OTP CRUD

    fun upsertOtp(entry: OtpEntry): VaultPayload {
        val idx = otpEntries.indexOfFirst { it.id == entry.id }
        return if (idx < 0) {
            copy(otpEntries = otpEntries + entry)
        } else {
            copy(otpEntries = otpEntries.toMutableList().also { it[idx] = entry })
        }
    }

    /** 删除 OTP 条目，同样幂等。 */
    /**
     * 切换 OTP 置顶。
     *
     * 和 [PasswordEditor.setPinned] 一样幂等：状态没变就不递增 version。
     * 这里没有对应的 Editor 类，因为 OTP 的编辑逻辑更简单，
     * 全部塞进 payload 就够了，不必再造一层。
     */
    fun setOtpPinned(id: String, pinned: Boolean, now: Long = System.currentTimeMillis()): VaultPayload {
        val e = otpById(id) ?: return this
        if (e.deleted || e.pinned == pinned) return this
        return upsertOtp(e.copy(pinned = pinned).modified(now))
    }

    fun deleteOtp(id: String, now: Long = System.currentTimeMillis()): VaultPayload {
        val e = otpById(id) ?: return this
        if (e.deleted) return this
        return upsertOtp(e.tombstone(now))
    }
}
