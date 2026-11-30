package vault.sync

import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

/**
 * 内存版 WebDAV，用来跑单元测试。
 *
 * 刻意**模拟这台真实服务器的怪癖**，因为那些怪癖正是同步逻辑必须绕开的：
 *
 * - `If-Match` 完全失效（假 ETag 也照样覆盖）→ 所以客户端根本不该用它
 * - **任何带 `If:` 头的写请求都返回 412**（哪怕目标没被锁）
 *   → 实测真实服务器如此，客户端因此不发 If 头
 * - LOCK 真正生效（无 token 写会 423）
 * - LOCK 声明 Depth: infinity，但**实际只锁目标文件本身**，
 *   同目录其他文件仍可写
 * - 目录级 ETag 返回 404，只有文件级有
 */
class InMemoryWebDav(
    /** 模拟网络延迟（毫秒），0 表示立即返回。 */
    private var latencyMs: Long = 0,
) : WebDavClient {

    private val files = LinkedHashMap<String, ByteArray>()
    private val dirs = LinkedHashSet<String>()
    private val locks = HashMap<String, String>()          // path -> token
    private val lockDeadlines = HashMap<String, Long>()    // path -> 到期时间
    private val etagCounter = AtomicLong(0)
    private val mtimeCounter = AtomicLong(1_700_000_000_000L)

    /** 记录调用序列，便于断言「确实先 LOCK 再 PUT」。 */
    val callLog = mutableListOf<String>()

    /** 测试钩子：在下一次 GET/PUT/MOVE 时抛异常，模拟断网。 */
    var failNextOperation: String? = null

    /**
     * 测试钩子：让指定路径的 MKCOL **永久**失败。
     *
     * 和 [failNextOperation] 的区别：那个只失败一次。
     * 这个持续失败，用来模拟「history 目录一直建不出来」
     * （比如服务器配额满、权限不对）。
     *
     * 为什么需要这个：`sync()` 开头会先 `ensureDirectories()`，
     * 如果用「只失败一次」的钩子，那次失败会被消耗掉，
     * 等到真正归档时已经恢复正常了。
     */
    var failMkcolFor: String? = null

    /** 测试钩子：让下一次 lock 返回 423。 */
    var lockShouldFailWithLocked: Boolean = false

    /** 从外部抢占锁（模拟另一台设备正在写）。 */
    fun forceLock(path: String, token: String = "other-device", ttlMs: Long = 600_000) {
        locks[path] = token
        lockDeadlines[path] = System.currentTimeMillis() + ttlMs
    }

    fun isLocked(path: String): Boolean = activeLockToken(path) != null

    fun fileExists(path: String): Boolean = files.containsKey(normalize(path))

    fun fileContent(path: String): ByteArray? = files[normalize(path)]?.copyOf()

    fun listFiles(): List<String> = files.keys.toList()

    // ------------------------------------------------------------ 内部

    private fun normalize(path: String): String =
        if (path.startsWith("/")) path else "/$path"

    private fun parentOf(path: String): String {
        val p = normalize(path)
        val i = p.lastIndexOf('/')
        return if (i <= 0) "/" else p.substring(0, i)
    }

    private fun tick(ms: Long = 0) {
        if (latencyMs > 0 || ms > 0) Thread.sleep(latencyMs + ms)
    }

    private fun checkFail(op: String) {
        if (failNextOperation == op) {
            failNextOperation = null
            throw WebDavException(WebDavException.NETWORK_ERROR, "模拟网络中断：$op")
        }
    }

    private fun activeLockToken(path: String): String? {
        val p = normalize(path)

        // 实测真实行为：LOCK 虽然声明 Depth: infinity，
        // 但**只锁住目标文件本身**——同目录的其他文件照常可写。
        // 这里照实模拟，否则测试会跟真实服务器不符。
        for ((lockedPath, token) in locks.entries.toList()) {
            val deadline = lockDeadlines[lockedPath]
            if (deadline != null && System.currentTimeMillis() > deadline) {
                locks.remove(lockedPath); lockDeadlines.remove(lockedPath)
                continue
            }
            if (normalize(lockedPath) == p) return token
        }
        return null
    }

    private fun requireNoForeignLock(path: String, token: String?) {
        val holder = activeLockToken(path) ?: return
        if (token == null || token != holder) {
            throw WebDavException(423, "资源被锁定：$path（持有者 token=$holder）")
        }
    }

    private fun newEtag(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(data)
        val hex = digest.take(8).joinToString("") { "%02x".format(it) }
        return "\"${hex}${etagCounter.incrementAndGet().toString(16)}\""
    }

    // ------------------------------------------------------------ 接口实现

    override fun get(path: String): ByteArray {
        callLog += "GET $path"
        tick()
        checkFail("GET")
        val p = normalize(path)
        val data = files[p] ?: throw WebDavException(404, "不存在：$p")
        return data.copyOf()
    }

    override fun put(path: String, data: ByteArray, lockToken: String?) {
        callLog += "PUT $path"
        tick()
        checkFail("PUT")
        val p = normalize(path)
        requireNoForeignLock(p, lockToken)
        files[p] = data.copyOf()
        dirs += parentOf(p)
    }

    override fun move(from: String, to: String, lockToken: String?, overwrite: Boolean) {
        callLog += "MOVE $from -> $to"
        tick()
        checkFail("MOVE")
        val f = normalize(from)
        val t = normalize(to)
        requireNoForeignLock(f, lockToken)
        requireNoForeignLock(t, lockToken)

        val data = files[f] ?: throw WebDavException(404, "源不存在：$f")
        if (!overwrite && files.containsKey(t)) {
            throw WebDavException(412, "目标已存在且不允许覆盖：$t")
        }
        files[t] = data
        files.remove(f)
        dirs += parentOf(t)
    }

    override fun delete(path: String) {
        callLog += "DELETE $path"
        tick()
        val p = normalize(path)
        if (!files.remove(p).let { it != null } && !dirs.remove(p)) {
            throw WebDavException(404, "不存在：$p")
        }
    }

    override fun lock(path: String, timeoutSeconds: Int): String {
        callLog += "LOCK $path"
        tick()
        checkFail("LOCK")
        if (lockShouldFailWithLocked) {
            throw WebDavException(423, "别人正在写")
        }
        val p = normalize(path)
        if (activeLockToken(p) != null) {
            throw WebDavException(423, "已被锁定：$p")
        }
        val token = "<lock-" + etagCounter.incrementAndGet() + ">"
        locks[p] = token
        lockDeadlines[p] = System.currentTimeMillis() + timeoutSeconds * 1000L
        return token
    }

    override fun unlock(path: String, lockToken: String) {
        callLog += "UNLOCK $path"
        tick()
        val p = normalize(path)
        if (locks[p] == lockToken) {
            locks.remove(p)
            lockDeadlines.remove(p)
        } else {
            throw WebDavException(409, "令牌不匹配：$p")
        }
    }

    /**
     * 测试钩子：让 [stat] 报一个**假的** contentLength。
     *
     * 用来验证「下载前用 Content-Length 拦」这条路径——
     * 真实文件很小但服务器谎报很大（或反之），
     * 客户端必须在 `get()` 之前就拒绝。
     */
    var fakeContentLength: Long? = null

    /** 测试钩子：让 [stat] 抛异常（模拟服务器不支持 PROPFIND）。 */
    var failStat: Boolean = false

    override fun stat(path: String): ResourceStat? {
        callLog += "STAT $path"
        tick()
        if (failStat) {
            throw WebDavException(WebDavException.NETWORK_ERROR, "模拟 stat 失败")
        }
        val p = normalize(path)
        val data = files[p] ?: return null
        return ResourceStat(
            etag = newEtag(data),
            contentLength = fakeContentLength ?: data.size.toLong(),
            lastModified = mtimeCounter.incrementAndGet(),
        )
    }

    /**
     * 列目录：返回该目录下直接子文件的**文件名**。
     *
     * 模拟真实服务器的行为：
     * - 目录不存在 → 抛 404（真实服务器这样）
     * - 只返回直接子项，不递归
     * - 不含目录项本身
     */
    override fun list(dir: String): List<String> {
        callLog += "PROPFIND $dir"
        tick()
        checkFail("PROPFIND")
        val d = normalize(dir).trimEnd('/')
        if (d.isNotEmpty() && !dirs.contains(d) && !files.keys.any { it.startsWith("$d/") }) {
            throw WebDavException(404, "目录不存在：$d")
        }
        val prefix = if (d.isEmpty()) "/" else "$d/"
        return files.keys
            .filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix) }
            // 只要直接子项，不含更深的层级
            .filter { !it.contains('/') }
            .sorted()
    }

    override fun makeDirectory(path: String) {
        callLog += "MKCOL $path"
        val p = normalize(path)
        if (failMkcolFor != null && p == normalize(failMkcolFor!!)) {
            throw WebDavException(507, "模拟磁盘配额不足：$p")
        }
        if (dirs.contains(p)) return   // 幂等
        if (files.containsKey(p)) {
            throw WebDavException(405, "同名文件已存在：$p")
        }
        dirs += p
    }
}
