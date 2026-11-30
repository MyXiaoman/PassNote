package vault.merge

import vault.model.PasswordEntry
import vault.model.VaultPayload

/**
 * 冲突记录的识别与处理。
 *
 * ### 背景
 *
 * 同步时如果两台设备改了同一条、版本号又相同但内容不同，
 * `Merger` 会**保留两边**：原记录继续用原 id，远端那份以
 * `<原id>-conflict-<时间戳>` 落地。这样谁的数据都不会丢。
 *
 * ### 问题
 *
 * 界面上这两条长得一模一样：同名、同账号，用户看到两条「GitHub」
 * 不知道哪条是冲突副本、该留哪个。之前的实现完全没标记。
 *
 * ### 这个类的职责
 *
 * 从 id 就能判断是不是冲突副本（`-conflict-` 是固定分隔符），
 * 不需要额外字段——这样也不用动 schema。
 *
 * 但光看 id 只能知道「这是个副本」，还需要知道**原记录是谁**，
 * 才能在界面上把两条放在一起对比。
 */
object ConflictResolver {

    /** id 里的冲突标记分隔符。和 [Merger] 生成时用的保持一致。 */
    private const val MARKER = "-conflict-"

    /**
     * 这条记录是不是冲突副本。
     *
     * 判据只认 id 里的 `-conflict-`。为什么不看内容（比如 title 里有没有
     * 「冲突」字样）：用户自己可能就把记录命名成「冲突……」，那会误判。
     * id 是程序生成的，可信。
     */
    fun isConflictCopy(id: String): Boolean = id.contains(MARKER)

    /**
     * 从冲突副本的 id 里还原出原记录的 id。
     *
     * `p1-conflict-1700000000000` → `p1`
     *
     * 不是冲突副本则返回 null。
     *
     * 注意用 `substringBeforeLast`：原 id 本身理论上可能含 `-conflict-`
     * （虽然极不可能），取最后一个能对上正确边界。
     */
    fun originalIdOf(conflictId: String): String? =
        if (!isConflictCopy(conflictId)) null
        else conflictId.substringBeforeLast(MARKER)

    /**
     * 找出一个冲突副本对应的原记录。
     *
     * 原记录可能已经被删掉了（用户先删了原件、冲突副本还留着），
     * 这时返回 null——界面上只标「冲突副本」，但不显示「和谁冲突」。
     */
    fun findOriginal(payload: VaultPayload, conflictId: String): PasswordEntry? {
        val originalId = originalIdOf(conflictId) ?: return null
        return payload.passwordById(originalId)
    }

    /**
     * 解决冲突：保留一条，删掉另一条。
     *
     * @param keepId 要保留的那条的 id
     * @param dropId 要丢弃的那条的 id（会被打墓碑）
     *
     * 为什么两条都必须是「同组」的才允许：
     * 防止误调用（比如把两条不相干的记录传进来）直接删掉用户的数据。
     * 校验不通过就原样返回，让调用方知道没生效。
     */
    fun resolve(
        payload: VaultPayload,
        keepId: String,
        dropId: String,
        now: Long = System.currentTimeMillis(),
    ): VaultPayload {
        if (keepId == dropId) return payload

        val keep = payload.passwordById(keepId) ?: return payload
        val drop = payload.passwordById(dropId) ?: return payload
        if (keep.deleted || drop.deleted) return payload

        // 必须属于同一组：一条是原件、另一条是它的冲突副本
        val sameGroup = originalIdOf(dropId) == keepId ||
            originalIdOf(keepId) == dropId ||
            (originalIdOf(keepId) != null && originalIdOf(keepId) == originalIdOf(dropId))
        if (!sameGroup) return payload

        return payload.deletePassword(dropId, now)
    }

    /**
     * 把冲突副本「升正」：用副本的内容覆盖原记录，然后删掉副本。
     *
     * 用户对比之后觉得「远端那份才是对的」时用这个。
     *
     * 注意生成的新记录**沿用原 id**：这样其他设备同步时
     * 看到的是「原记录被修改了」，而不是「原记录被删 + 新增一条」。
     */
    fun promoteCopy(
        payload: VaultPayload,
        conflictId: String,
        now: Long = System.currentTimeMillis(),
    ): VaultPayload {
        val copy = payload.passwordById(conflictId) ?: return payload
        val originalId = originalIdOf(conflictId) ?: return payload
        val original = payload.passwordById(originalId) ?: return payload
        if (copy.deleted || original.deleted) return payload

        // 副本内容搬到原 id 上，版本号取两者较大值 +1
        val promoted = copy.copy(
            id = originalId,
            version = maxOf(original.version, copy.version) + 1,
            updatedAt = now,
        )
        val withPromoted = payload.upsertPassword(promoted)
        return withPromoted.deletePassword(conflictId, now)
    }
}
