package vault.desktop

import java.io.File

/**
 * 找出「程序自己所在的目录」。
 *
 * ### 为什么不能直接用 `user.dir`
 *
 * `System.getProperty("user.dir")` 返回的是**进程启动时的工作目录**，
 * 不是 exe 所在的目录。
 *
 * 从桌面快捷方式启动时，如果快捷方式没设「起始位置」，
 * `user.dir` 可能是 `C:\Windows\System32`；从命令行启动时，
 * 就是你敲命令时所在的那个目录。
 *
 * 这会导致两个真实故障：
 *
 * 1. **Windows Hello 静默失效** —— JNA 要往 `user.dir\tmp` 解压
 *    `jnidispatch.dll`，目录不可写就解压失败。程序能启动，密码解锁也能用，
 *    但点 Hello 就报奇怪的错。
 *
 * 2. **数据目录回退到错误位置** —— 找不到可写目录时库文件可能落到
 *    别的地方，用户下次启动就看不到自己的库了。
 *
 * ### 怎么可靠地拿到 exe 目录
 *
 * 按可靠性从高到低试：
 *
 * 1. `sun.java.command` 的第一个参数（jpackage 启动器会传 jar 路径）
 * 2. `ProcessHandle.current().info().command()`（JDK 9+，进程自己的命令行）
 * 3. 兜底的 `user.dir`
 *
 * **都不碰的情况下最稳的是第 2 个**——它是操作系统给的、进程自己的可执行路径。
 * 但 jpackage 打包后进程可能是 `java.exe`，这时第 1 个更准。
 */
object AppHome {

    /** 缓存一次，避免重复探测。 */
    private val cached: File by lazy { resolve() }

    /** 程序所在目录。保证返回一个绝对路径。 */
    fun dir(): File = cached

    private fun resolve(): File {
        // 1) jpackage 启动器会设这个属性，值就是 exe 的完整路径。
        //    实测：D:\...\应用\密码库\密码库.exe —— 最直接可靠。
        System.getProperty("jpackage.app-path")?.let { p ->
            runCatching {
                val f = File(p).absoluteFile
                if (f.isFile) return f.parentFile ?: f.absoluteFile
            }
        }

        // 2) jpackage 的 runtime 目录是 <app>/runtime，父目录就是 app 目录。
        //    实测成立：java.home = D:\...\应用\密码库\runtime
        //              父目录      = D:\...\应用\密码库
        //    用特征目录（app/ 或 resources/）确认一下，避免开发模式下误判。
        System.getProperty("java.home")?.let { home ->
            runCatching {
                val parent = File(home).absoluteFile.parentFile ?: return@runCatching
                if (File(parent, "app").isDirectory || File(parent, "resources").isDirectory) {
                    return parent
                }
            }
        }

        // 3) ProcessHandle 给的可执行路径
        runCatching {
            ProcessHandle.current().info().command().orElse(null)?.let { cmd ->
                val f = File(cmd).absoluteFile
                if (f.isFile) return f.parentFile ?: f.absoluteFile
            }
        }

        // 4) 兜底：user.dir。这就是原来那个不可靠的来源，
        //    放在最后，只在上面所有办法都失败时用。
        System.err.println("[vault] 警告：无法确定程序目录，回退到 user.dir")
        return File(System.getProperty("user.dir") ?: ".").absoluteFile
    }
}
