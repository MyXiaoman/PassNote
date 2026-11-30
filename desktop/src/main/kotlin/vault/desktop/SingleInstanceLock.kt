package vault.desktop

import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException

/**
 * 单实例锁。
 *
 * 为什么需要：密码库是**独占资源**——两个进程同时打开同一个 vault.db，
 * 一个在写、另一个在写，互相覆盖；表现就是各种「拒绝访问」和
 * 数据莫名其妙的丢失。
 *
 * 我实际踩过：开了两个实例后，创建库报 `vault.db.tmp (拒绝访问。)`，
 * 启用 Windows Hello 报 `hello.bin (拒绝访问。)`——都是自己跟自己抢。
 *
 * 用文件锁而不是单例变量：单例只在单进程内有效，跨进程要靠系统锁。
 */
class SingleInstanceLock(lockDir: File) {

    // 锁文件必须放在**确定可写**的地方。
    // 数据目录在某些受限环境下是只读的（C:\Users\... 就是），
    // 放在那里会导致锁根本建不起来，退化成「允许多开」——等于没锁。
    private val lockFile = File(lockDir, ".instance.lock").also { lockDir.mkdirs() }
    private var raf: RandomAccessFile? = null
    private var lock: FileLock? = null

    /** 尝试获取独占锁。成功返回 true。 */
    fun tryAcquire(): Boolean {
        return try {
            val f = RandomAccessFile(lockFile, "rw")
            val l = f.channel.tryLock()
            if (l == null) {
                f.close()
                false
            } else {
                raf = f
                lock = l
                true
            }
        } catch (e: OverlappingFileLockException) {
            false
        } catch (e: Throwable) {
            // 拿不到锁文件也不要卡死启动——退化成「允许多开」，
            // 总比完全打不开好
            true
        }
    }

    fun release() {
        runCatching { lock?.release() }
        runCatching { raf?.close() }
        lock = null
        raf = null
        runCatching { lockFile.delete() }
    }
}
