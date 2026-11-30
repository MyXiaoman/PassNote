package vault.merge

import vault.model.OtpEntry
import vault.model.PasswordEntry
import vault.model.VaultPayload

/**
 * 库级合并结果。
 *
 * 冲突分成两类返回，因为给用户展示时长得不一样：
 * 密码冲突要显示标题和账号，OTP 冲突要显示发行方和账号。
 */
data class VaultMergeOutcome(
    val merged: VaultPayload,
    val passwordConflicts: List<ConflictPair<PasswordEntry>> = emptyList(),
    val otpConflicts: List<ConflictPair<OtpEntry>> = emptyList(),
) {
    val hasConflict: Boolean
        get() = passwordConflicts.isNotEmpty() || otpConflicts.isNotEmpty()

    val conflictCount: Int
        get() = passwordConflicts.size + otpConflicts.size
}

/**
 * 把 [Merger] 接到 [VaultPayload] 上。
 *
 * 两个集合**各自独立合并**：它们有各自独立的 id 空间，互不干扰。
 * 合并密码时不会去看 OTP 列表，反之亦然。
 */
object VaultMerger {

    /**
     * 合并两份 payload。
     *
     * @param now 用于生成冲突 id 的时间戳（测试时固定它以保证可重复）
     */
    fun merge(
        local: VaultPayload,
        remote: VaultPayload,
        now: Long = System.currentTimeMillis(),
    ): VaultMergeOutcome {
        val pwMerger = Merger<PasswordEntry>()
        val otpMerger = Merger<OtpEntry>()

        val pw = pwMerger.merge(
            local = local.passwords,
            remote = remote.passwords,
            now = now,
            recreate = { e, newId -> e.copy(id = newId) },
            contentEquals = ::passwordContentEquals,
        )

        val otp = otpMerger.merge(
            local = local.otpEntries,
            remote = remote.otpEntries,
            now = now,
            recreate = { e, newId -> e.copy(id = newId) },
            contentEquals = ::otpContentEquals,
        )

        return VaultMergeOutcome(
            merged = VaultPayload(
                // schemaVersion 取两边的较大值。
                //
                // 原来这里没传，一律用默认值 `CURRENT_SCHEMA_VERSION`。
                // 现在只有 v1 所以无感，但一旦出现 v2：
                //
                //   设备 A（新版本，v2）和设备 B（新版本，v2）合并
                //   → merged 被写成 v1
                //   → 下次读回来时 v2 的新字段按默认值处理，**静默丢字段**
                //
                // `SchemaMigration` 特意设计了「拒绝未来版本」的保护，
                // 而合并成了唯一的降级写入口——这个洞必须堵。
                schemaVersion = maxOf(local.schemaVersion, remote.schemaVersion),
                passwords = pw.merged,
                otpEntries = otp.merged,
            ),
            passwordConflicts = pw.conflicts,
            otpConflicts = otp.conflicts,
        )
    }

    /**
     * 只比较「正文」，不比较 id / version / updatedAt。
     *
     * updatedAt 刻意排除：同一份内容在两台设备上修改时间必然不同，
     * 如果把它算进内容比较，任何一次保存都会被误判成冲突。
     *
     * ### `pinned` 必须算进内容
     *
     * 原来漏了它。后果是：两边只有置顶状态不同（正文一模一样）时，
     * 会被判成「内容相同」，于是按「版本号相同时保留本地」的规则
     * **静默丢掉远端改的置顶状态**。
     *
     * 用户看到的现象是「我在 A 设备取消置顶，同步后 B 设备还是置顶的」——
     * 而且没有任何冲突提示，因为系统认为两条记录「一样」。
     */
    fun passwordContentEquals(a: PasswordEntry, b: PasswordEntry): Boolean =
        a.deleted == b.deleted &&
            a.title == b.title &&
            a.username == b.username &&
            a.password == b.password &&
            a.url == b.url &&
            a.notes == b.notes &&
            a.tags == b.tags &&
            a.pinned == b.pinned

    fun otpContentEquals(a: OtpEntry, b: OtpEntry): Boolean =
        a.deleted == b.deleted &&
            a.issuer == b.issuer &&
            a.account == b.account &&
            a.secret == b.secret &&
            a.algorithm == b.algorithm &&
            a.digits == b.digits &&
            a.period == b.period &&
            a.notes == b.notes &&
            a.tags == b.tags &&
            a.sortOrder == b.sortOrder &&
            a.pinned == b.pinned
}
