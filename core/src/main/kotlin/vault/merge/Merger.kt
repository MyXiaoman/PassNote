package vault.merge

/**
 * 记录级合并。
 *
 * 合并以**记录**为单位，不以文件为单位。规则（来自规格 6.3）：
 *
 * - 只在一侧存在 → 直接采用
 * - 两侧都有：
 *   - version 不同 → **version 大的一方胜**（不管它是不是墓碑）
 *   - version 相同 + 内容相同 → 无变化
 *   - version 相同 + 内容不同 → **冲突**，两条都保留，
 *     远端那份以新 id 落地，绝不静默丢弃任何一方
 *
 * **禁止用 updatedAt 做冲突判定**：两端设备时钟可能有偏差，
 * 用户也可能手动改过系统时间。version 是唯一可靠的依据。
 */
class Merger<T : Mergeable>(
    private val idGenerator: ConflictIdGenerator = ConflictIdGenerator.DEFAULT,
) {

    /**
     * 合并两份记录列表。
     *
     * @param local     本地列表
     * @param remote    远端列表
     * @param now       用于生成冲突 id 的时间戳（测试时固定它以保证可重复）
     * @param recreate  把一条记录换成新 id 的工厂（冲突时给远端那份换 id）
     * @param contentEquals 判断「内容是否相同」——
     *        不能用 == 比 Mergeable 接口，因为接口只暴露 id/version 等元信息，
     *        真正的正文在各子类型里。所以由调用方提供比较器。
     */
    fun merge(
        local: List<T>,
        remote: List<T>,
        now: Long = System.currentTimeMillis(),
        recreate: (T, String) -> T,
        contentEquals: (T, T) -> Boolean,
    ): MergeOutcome<T> {
        val localById = local.associateBy { it.id }
        val remoteById = remote.associateBy { it.id }

        val merged = mutableListOf<T>()
        val conflicts = mutableListOf<ConflictPair<T>>()

        // 所有出现过的 id（两边并集）
        val allIds = LinkedHashSet<String>(local.size + remote.size)
        allIds.addAll(localById.keys)
        allIds.addAll(remoteById.keys)

        for (id in allIds) {
            val l = localById[id]
            val r = remoteById[id]

            when {
                l == null && r != null -> {
                    // 只在远端有：新记录
                    merged += r
                }

                l != null && r == null -> {
                    // 只在本地有：保留
                    merged += l
                }

                l != null && r != null -> {
                    when {
                        l.version > r.version -> merged += l
                        r.version > l.version -> merged += r
                        else -> {
                            // 版本号相同，比内容
                            if (contentEquals(l, r)) {
                                merged += l
                            } else {
                                // 真冲突：两条都留。
                                //
                                // 关键：先看本地是不是**已经有**这条冲突的副本了。
                                // 如果不检查，每次同步都会再生成一条新副本
                                // （p1-conflict-1000、p1-conflict-2000……），
                                // 记录无限增长，用户会看到几十条一模一样的「待合并」。
                                // 查 **两边**，不只本地。
                                //
                                // 原来只查 `local`：如果远端已经有一份副本
                                // （另一台设备生成的），这台设备看不到它，
                                // 于是又生成一份相同内容的副本。
                                // 同步几轮下来，每台设备都有一份，
                                // 用户会看到「同一条冲突被复制了 N 次」。
                                val existing = findExistingConflictCopy(
                                    originalId = id,
                                    remote = r,
                                    local = local,
                                    remoteList = remote,
                                    contentEquals = contentEquals,
                                )
                                if (existing != null) {
                                    // 已经有副本了，不再造新的
                                    merged += l
                                } else {
                                    val newId = uniqueConflictId(
                                        originalId = id,
                                        now = now,
                                        taken = allIds + merged.map { it.id },
                                    )
                                    conflicts += ConflictPair(l, r)
                                    merged += l
                                    merged += recreate(r, newId)
                                }
                            }
                        }
                    }
                }
            }
        }

        return MergeOutcome(merged, conflicts)
    }

    /**
     * 检查**两边已有记录**里是否存着「远端这一条」的冲突副本。
     *
     * 判据：id 以 `<原id>-conflict-` 开头，且正文与远端完全相同。
     * 命中就说明已经复制过了，不该再复制一份——
     * 否则每次同步都会多一条，记录无限增长。
     *
     * ### 为什么查两边而不是只查 local
     *
     * 只查 local 会有这个场景：
     *
     * ```
     * 设备 A：p1 冲突 → 生成 p1-conflict-1000（上传到远端）
     * 设备 B：同步时看到远端有 p1-conflict-1000，但 B 本地没有
     *         → B 查 local 找不到 → 又生成 p1-conflict-2000
     *         → 现在两端各有一份，内容一样
     * ```
     *
     * 同步几轮后用户会看到「同一条冲突被复制了好几次」。
     *
     * 查 `remoteList` 就能发现「远端已经有副本了」，
     * 直接跳过生成。
     *
     * ### 为什么不查 merged
     *
     * 冲突副本的 id 排在原 id 之后，遍历到原记录那一刻，
     * 副本还没进 merged 列表，查 merged 会漏。
     * 所以查的是**输入的原始列表**（local + remote），不是合并结果。
     */
    private fun findExistingConflictCopy(
        originalId: String,
        remote: T,
        local: List<T>,
        remoteList: List<T>,
        contentEquals: (T, T) -> Boolean,
    ): T? {
        val prefix = "$originalId-conflict-"
        val hit = { list: List<T> ->
            list.firstOrNull { candidate ->
                candidate.id.startsWith(prefix) && contentEquals(candidate, remote)
            }
        }
        return hit(local) ?: hit(remoteList)
    }

    /**
     * 生成一个不与任何已有记录冲突的 id。
     *
     * 为什么需要这个：默认策略是 `<原id>-conflict-<时间戳>`，
     * 但用户可能刚好有一条记录叫这个名字（比如手动改过 id，
     * 或者上一轮合并已经把同样后缀的副本落地了）。
     * 撞车会导致两条记录 id 相同，落库后互相覆盖——这是必须防住的。
     *
     * 撞了就加 `-2`、`-3`……直到空位。
     */
    private fun uniqueConflictId(
        originalId: String,
        now: Long,
        taken: Collection<String>,
    ): String {
        val takenSet = taken.toHashSet()
        val base = idGenerator.newId(originalId, now)
        check(base != originalId) { "冲突 id 不能与原 id 相同：$base" }

        if (base !in takenSet) return base

        var n = 2
        while (true) {
            val candidate = "$base-$n"
            if (candidate !in takenSet) return candidate
            n++
            check(n < 10_000) { "冲突 id 生成失败，已经有太多同名副本" }
        }
    }
}
