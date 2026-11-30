package vault.clipboard

/**
 * 实际剪贴板操作的抽象。
 *
 * 抽出来是为了让「30 秒自动清除」这套逻辑能脱离平台单独测试——
 * Android 和 Windows 的剪贴板 API 完全不同，但清除的策略必须是同一套。
 */
interface ClipboardPort {
    /** 写入剪贴板。 */
    fun write(text: String)

    /** 读当前剪贴板内容；空或无文本时返回 null。 */
    fun read(): String?

    /** 清空剪贴板。 */
    fun clear()
}

/**
 * 剪贴板守卫：复制密码/验证码后定时清除。
 *
 * 为什么必须定时清除：剪贴板是全局共享的，任何应用都能读。
 * 密码在剪贴板里躺一整天，等于对全系统的所有程序公开。
 *
 * 为什么要「清除前先校验」：用户复制密码 10 秒后可能又复制了别的东西
 * （一段重要文字），如果我们 30 秒一到就无条件 clear()，
 * 用户刚复制的那段内容也没了。所以清除前要确认剪贴板里还是我们放的那份。
 */
class ClipboardGuard(
    private val port: ClipboardPort,
    /** 多久后自动清除（毫秒）。规格要求 30 秒。 */
    private val clearAfterMs: Long = 30_000,
    /** 取当前时间，测试时可注入固定时钟。 */
    private val now: () -> Long = { System.currentTimeMillis() },
    /** 调度延时任务；测试时注入假的。 */
    private val scheduler: (delayMs: Long, action: () -> Unit) -> Unit = { delay, action ->
        val t = Thread {
            try {
                Thread.sleep(delay)
                action()
            } catch (_: InterruptedException) {
                // 程序退出时中断很正常
            }
        }
        t.isDaemon = true
        t.start()
    },
) {

    /**
     * 我们最后一次放进剪贴板的内容 + 时间。
     *
     * `@Volatile`：这些字段被**主线程**写、被**定时器 daemon 线程**读
     * （见下面的 scheduler）。没有 volatile 的话，定时器可能读到 CPU
     * 缓存里的旧值，导致「该清没清」。
     */
    @Volatile
    private var lastWritten: String? = null
    @Volatile
    private var lastWrittenAt: Long = 0L

    /**
     * 是否已安排过清除任务（避免重复堆积）。
     *
     * `@Volatile` 只保证可见性，「判断 + 设置」这个复合操作仍然不是原子的，
     * 所以下面用 [lock] 包住。
     */
    @Volatile
    private var clearPending = false

    /** 保护 `clearPending` 的复合操作。 */
    private val lock = Any()

    /**
     * 复制敏感内容（密码、验证码）。
     *
     * 写完之后 [clearAfterMs] 毫秒自动清除，前提是期间用户没有复制别的东西。
     */
    fun copySensitive(text: String) {
        port.write(text)
        lastWritten = text
        lastWrittenAt = now()

        // 「判断 + 设置」必须原子：两个线程同时进来若都看到 false，
        // 会安排两个清除任务，其中一个在内容已被替换后执行，行为不可预期。
        val shouldSchedule = synchronized(lock) {
            if (clearPending) {
                false
            } else {
                clearPending = true
                true
            }
        }
        if (shouldSchedule) {
            scheduler(clearAfterMs) {
                synchronized(lock) { clearPending = false }
                clearIfStillOurs()
            }
        }
    }

    /**
     * 到点执行清除：**只在剪贴板内容仍是自己放的那份时才清**。
     *
     * 如果用户中途复制了别的东西，这里什么都不做——
     * 不能因为我们的定时器到期就把用户的新内容删了。
     */
    fun clearIfStillOurs() {
        val expected = lastWritten ?: return
        val current = port.read()

        if (current == expected) {
            // 还是我们放的那份，正常清除
            port.clear()
            lastWritten = null
            lastWrittenAt = 0L
            return
        }

        if (current == null) {
            // ---- 读不到内容 ----
            //
            // 常见原因：剪贴板被别的进程占用、里面是图片/文件、
            // 系统正在写。**这些场景恰恰最需要清除**——
            // 密码可能还躺在里面，而我们 30 秒后想清却读不到。
            //
            // 原来这里直接 `return`，等于「读不到就不清了」，
            // 密码会一直留着。
            //
            // 现在的选择是**宁可误伤也要清**：
            //   - 误伤：用户刚复制的别的东西没了，重复制一次即可
            //   - 不清：密码在剪贴板里躺一整天，任何程序都能读
            //
            // 对密码管理器来说，后者不可接受。
            port.clear()
            lastWritten = null
            lastWrittenAt = 0L
            return
        }

        // 用户已经复制了别的内容，我们的那份早就不在了，
        // 只清状态，不碰剪贴板（避免误删他新复制的东西）
        lastWritten = null
        lastWrittenAt = 0L
    }

    /** 立即清除（比如用户手动点了「清除剪贴板」）。 */
    fun clearNow() {
        clearIfStillOurs()
    }

    /** 当前还剩多少毫秒自动清除；没有待清除内容时返回 null。 */
    fun remainingMs(): Long? {
        if (lastWritten == null) return null
        val elapsed = now() - lastWrittenAt
        return (clearAfterMs - elapsed).coerceAtLeast(0)
    }

    /** 剪贴板里当前是否还是我们放的那份。 */
    fun isStillOurs(): Boolean {
        val expected = lastWritten ?: return false
        return port.read() == expected
    }
}
