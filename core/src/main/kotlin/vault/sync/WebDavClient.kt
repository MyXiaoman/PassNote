package vault.sync

/**
 * WebDAV 客户端抽象。
 *
 * 抽成接口有两个理由：
 * 1. 单元测试能用内存实现跑，不依赖网络、可重复、速度快
 * 2. 以后换服务器（群晖、Nextcloud、坚果云）只需换实现，同步逻辑不用动
 */
interface WebDavClient {

    /**
     * 获取资源内容。
     *
     * @return 文件字节；不存在时抛 [WebDavException]（[WebDavException.isNotFound]）
     */
    fun get(path: String): ByteArray

    /**
     * 上传内容到临时路径。**不要直接覆盖正式文件**——
     * 中途断网会在服务器上留半个坏库，那比丢一次同步严重得多。
     */
    fun put(path: String, data: ByteArray, lockToken: String? = null)

    /**
     * 原子移动/重命名。
     *
     * 用「PUT 到 tmp + MOVE 覆盖」替代「直接 PUT 覆盖正式文件」，
     * 因为 MOVE 在同一文件系统内是原子的：要么全新版本，要么旧版本，
     * 不会出现半个文件。
     *
     * @param overwrite 目标已存在时是否覆盖
     */
    fun move(from: String, to: String, lockToken: String?, overwrite: Boolean = true)

    /** 删除文件。不存在时抛 [WebDavException]。 */
    fun delete(path: String)

    /**
     * 加排他写锁。
     *
     * **这是本服务器唯一可用的并发保护手段。**
     * 实测该服务器的 `If-Match` 完全失效（用假 ETag 也返回 201 覆盖成功），
     * 所以不能依赖条件请求，只能靠 LOCK。
     *
     * @param timeoutSeconds 锁的存活时间，服务器会计时释放
     * @return 锁令牌（用于后续 PUT/MOVE 的 If 头，以及 UNLOCK）
     */
    fun lock(path: String, timeoutSeconds: Int = 600): String

    /** 释放锁。**必须**在 finally 里调用，否则锁会挂到超时。 */
    fun unlock(path: String, lockToken: String)

    /**
     * 取文件元信息。
     *
     * 注意：本服务器**目录级 ETag 返回 404**，只有文件级才有。
     * 所以判断「远端变没变」只能 HEAD 文件本身。
     *
     * @return null 表示文件不存在
     */
    fun stat(path: String): ResourceStat?

    /** 创建目录。已存在时应视为成功（幂等）。 */
    fun makeDirectory(path: String)

    /**
     * 列出目录下的文件名（不含路径前缀，只要文件名）。
     *
     * ### 为什么需要它
     *
     * history 目录每同步一次就多一份旧库，用久了会把 NAS 塞满。
     * 要自动清理就必须先知道「里面有哪些文件」——这需要 PROPFIND。
     *
     * ### 返回什么
     *
     * 只返回**文件名**，不返回完整路径、不返回目录项本身。
     * 调用方自己拼路径，这样接口不依赖具体路径写法（服务器相对 vs 绝对）。
     *
     * ### 排序
     *
     * **不保证顺序**。调用方要按时间清理的话自己排（文件名里的时间戳
     * 是定宽的，字符串排序就等于时间排序）。
     *
     * 目录不存在时返回空列表，不抛异常——清理逻辑不该因为
     * 「目录还没建」而失败。
     */
    fun list(dir: String): List<String>
}

/** 远端资源元信息。 */
data class ResourceStat(
    /** 强 ETag，形如 `"18ea92af57e1e6aa12"`（含引号）。 */
    val etag: String?,
    val contentLength: Long,
    /** 毫秒时间戳，仅作参考，**不要用来判冲突**。 */
    val lastModified: Long,
    /**
     * 服务器响应头里的 `Date`，转成毫秒时间戳。
     *
     * 用来检测本机时间和服务器差多少——TOTP 依赖系统时间，
     * 差得多了验证码一定不对，而用户不会想到去看系统时间。
     *
     * 拿不到就是 0。
     */
    val serverTimeMillis: Long = 0L,
)
