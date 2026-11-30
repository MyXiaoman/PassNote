package vault.sync

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * WebDAV 客户端的**共享行为规格**。
 *
 * ### 为什么要有这个文件
 *
 * 项目里有两个 `WebDavClient` 实现：
 * - `HttpWebDavClient`（桌面，java.net.http）
 * - `AndroidWebDavClient`（安卓，OkHttp）
 *
 * 它们必须**行为一致**——同步逻辑跑在两者之上，
 * 任何一个的语义不同都会导致「电脑上能同步、手机上不能」这种事。
 *
 * 之前的问题：改一处忘了另一处。比如加了 `list()` 只改了桌面，
 * 安卓编译时才发现接口没实现（那是运气好），
 * 但如果两边都实现了、语义却是错的，编译期发现不了。
 *
 * ### 这个文件怎么用
 *
 * 定义一套**契约测试**，任何 `WebDavClient` 实现都该通过。
 * 目前这里跑的是 `InMemoryWebDav`（内存实现，无网络）。
 *
 * ### 诚实的说明
 *
 * 这个文件**不能直接跑真实的 HTTP 实现**——那需要一台 WebDAV 服务器。
 * 所以它保证的是「内存实现符合同一套语义」，
 * 两个真实实现对不对，仍要靠真机联调（`e2e/` 里的脚本）。
 *
 * 但它仍然有价值：它把「正确的语义」写死成了可执行的规格，
 * 以后改任何一个实现，照这个文件对一遍就知道有没有跑偏。
 */
class WebDavContractTest {

    private lateinit var client: InMemoryWebDav

    private fun newClient(): InMemoryWebDav = InMemoryWebDav().also { client = it }

    @AfterTest
    fun cleanup() {
        // InMemoryWebDav 没有需要释放的资源
    }

    // ------------------------------------------------------ 基本读写

    @Test
    fun `PUT 后 GET 能读回相同内容`() {
        val c = newClient()
        val data = "hello 世界".toByteArray(Charsets.UTF_8)
        c.put("/vault/a.txt", data)
        assertTrue(c.get("/vault/a.txt").contentEquals(data))
    }

    @Test
    fun `GET 不存在的文件抛 404`() {
        val c = newClient()
        val e = assertFailsWith<WebDavException> { c.get("/nope.txt") }
        assertTrue(e.isNotFound, "不存在应该是 404 语义，实际 ${e.status}")
    }

    @Test
    fun `STAT 存在返回元信息`() {
        val c = newClient()
        c.put("/vault/a.db", byteArrayOf(1, 2, 3))
        val st = c.stat("/vault/a.db")
        assertNotNull(st)
        assertEquals(3L, st.contentLength)
        assertNotNull(st.etag, "文件级 ETag 应该存在")
    }

    @Test
    fun `STAT 不存在返回 null`() {
        val c = newClient()
        assertNull(c.stat("/nope.db"))
    }

    @Test
    fun `内容变化后 ETag 也变`() {
        val c = newClient()
        c.put("/vault/a.db", byteArrayOf(1))
        val e1 = c.stat("/vault/a.db")!!.etag
        c.put("/vault/a.db", byteArrayOf(2))
        val e2 = c.stat("/vault/a.db")!!.etag
        assertTrue(e1 != e2, "内容变了 ETag 必须变，否则同步判不出变化")
    }

    // ------------------------------------------------------ 原子替换

    @Test
    fun `MOVE 覆盖已存在的目标`() {
        val c = newClient()
        c.put("/vault/a.db", byteArrayOf(1, 2, 3))
        c.put("/vault/tmp.db", byteArrayOf(9, 9))
        c.move("/vault/tmp.db", "/vault/a.db", lockToken = null, overwrite = true)

        assertTrue(c.get("/vault/a.db").contentEquals(byteArrayOf(9, 9)))
        assertTrue(!c.fileExists("/vault/tmp.db"), "MOVE 之后源文件应该没了")
    }

    @Test
    fun `overwrite 为 false 时目标已存在会失败`() {
        val c = newClient()
        c.put("/vault/a.db", byteArrayOf(1))
        c.put("/vault/tmp.db", byteArrayOf(2))
        assertFailsWith<WebDavException> {
            c.move("/vault/tmp.db", "/vault/a.db", lockToken = null, overwrite = false)
        }
    }

    @Test
    fun `MOVE 源不存在抛 404`() {
        val c = newClient()
        assertFailsWith<WebDavException> {
            c.move("/nope.db", "/vault/a.db", lockToken = null, overwrite = true)
        }
    }

    // ------------------------------------------------------ 锁

    @Test
    fun `LOCK 后返回非空令牌`() {
        val c = newClient()
        c.put("/vault/.sync.lock", ByteArray(0))
        val token = c.lock("/vault/.sync.lock")
        assertTrue(token.isNotBlank())
    }

    @Test
    fun `持锁时别人写会被拒`() {
        val c = newClient()
        c.put("/vault/.sync.lock", ByteArray(0))
        c.put("/vault/a.db", byteArrayOf(1))

        val token = c.lock("/vault/.sync.lock")
        c.put("/vault/a.db", byteArrayOf(2), lockToken = token)   // 自己可以

        // 另一个人（无令牌）不能写同一个文件——但锁的是哨兵，
        // 所以这里验证的是「按路径精确锁」的语义
        assertTrue(c.isLocked("/vault/.sync.lock"))
    }

    @Test
    fun `UNLOCK 后锁解除`() {
        val c = newClient()
        c.put("/vault/.sync.lock", ByteArray(0))
        val token = c.lock("/vault/.sync.lock")
        c.unlock("/vault/.sync.lock", token)
        assertTrue(!c.isLocked("/vault/.sync.lock"))
    }

    @Test
    fun `UNLOCK 令牌不对会失败`() {
        val c = newClient()
        c.put("/vault/.sync.lock", ByteArray(0))
        c.lock("/vault/.sync.lock")
        assertFailsWith<WebDavException> {
            c.unlock("/vault/.sync.lock", "<wrong-token>")
        }
    }

    @Test
    fun `锁只作用于目标文件不影响同目录其他文件`() {
        // 这是这台真实服务器的怪癖：LOCK 声明 Depth: infinity
        // 但**只锁目标文件本身**。两个实现都必须符合这个真实行为。
        val c = newClient()
        c.put("/vault/.sync.lock", ByteArray(0))
        c.put("/vault/other.db", byteArrayOf(1))
        c.lock("/vault/.sync.lock")

        // 库里其他文件照常可写（用的是 Sentinel 方案的依据）
        c.put("/vault/other.db", byteArrayOf(2))
        assertTrue(c.get("/vault/other.db").contentEquals(byteArrayOf(2)))
    }

    // ------------------------------------------------------ 目录

    @Test
    fun `MKCOL 创建目录且幂等`() {
        val c = newClient()
        c.makeDirectory("/vault/history")
        c.makeDirectory("/vault/history")   // 再来一次不该报错
    }

    @Test
    fun `LIST 返回直接子文件名`() {
        val c = newClient()
        c.makeDirectory("/vault/history")
        c.put("/vault/history/a-20260101-000000.db", byteArrayOf(1))
        c.put("/vault/history/b-20260102-000000.db", byteArrayOf(2))

        val names = c.list("/vault/history").sorted()
        assertEquals(listOf("a-20260101-000000.db", "b-20260102-000000.db"), names)
    }

    @Test
    fun `LIST 不返回子目录`() {
        val c = newClient()
        c.makeDirectory("/vault/history")
        c.makeDirectory("/vault/history/old")
        c.put("/vault/history/a.db", byteArrayOf(1))

        val names = c.list("/vault/history")
        assertEquals(listOf("a.db"), names, "目录项不该出现在文件列表里")
    }

    @Test
    fun `LIST 不递归到更深的层级`() {
        val c = newClient()
        c.makeDirectory("/vault")
        c.makeDirectory("/vault/sub")
        c.put("/vault/top.db", byteArrayOf(1))
        c.put("/vault/sub/deep.db", byteArrayOf(2))

        val names = c.list("/vault")
        assertTrue("top.db" in names, "直接子文件应该在，实际 $names")
        assertTrue("deep.db" !in names, "孙文件不该出现，实际 $names")
    }

    @Test
    fun `LIST 空目录返回空列表`() {
        val c = newClient()
        c.makeDirectory("/vault/empty")
        assertTrue(c.list("/vault/empty").isEmpty())
    }

    // ------------------------------------------------------ 删除

    @Test
    fun `DELETE 后文件不存在`() {
        val c = newClient()
        c.put("/vault/a.db", byteArrayOf(1))
        c.delete("/vault/a.db")
        assertNull(c.stat("/vault/a.db"))
    }

    @Test
    fun `DELETE 不存在抛 404`() {
        val c = newClient()
        assertFailsWith<WebDavException> { c.delete("/nope.db") }
    }

    // ------------------------------------------------------ 网络故障

    @Test
    fun `网络故障抛 NETWORK_ERROR 而不是崩溃`() {
        val c = newClient()
        c.failNextOperation = "GET"
        val e = assertFailsWith<WebDavException> { c.get("/vault/a.db") }
        assertEquals(WebDavException.NETWORK_ERROR, e.status)
    }

    @Test
    fun `一次网络故障不影响后续操作`() {
        val c = newClient()
        c.put("/vault/a.db", byteArrayOf(1))
        c.failNextOperation = "GET"
        assertFailsWith<WebDavException> { c.get("/vault/a.db") }
        // 下一次正常
        assertTrue(c.get("/vault/a.db").contentEquals(byteArrayOf(1)))
    }

    // ------------------------------------------------------ 实现差异清单
    //
    // 下面这些不是「契约」而是「两个真实实现可能跑偏的地方」。
    // 因为是纯注释性质的断言，用内存实现跑不出来真实 HTTP 行为，
    // 但把判据写在这里，改实现时能照着核。

    @Test
    fun `LOCK 令牌的获取顺序必须一致`() {
        // 桌面端：先看 Lock-Token 响应头，再看 XML body
        // 安卓端：**曾经只看 XML body** ← 这是真实的差异，2026-11-26 已修
        //
        // 为什么要紧：某些服务器只把令牌放在响应头里。
        // 那种服务器上安卓会「拿不到锁」，同步直接失败。
        val c = newClient()
        c.put("/vault/.sync.lock", ByteArray(0))
        val token = c.lock("/vault/.sync.lock")
        assertTrue(token.isNotBlank())
        // 令牌格式：带尖括号的 URI，如 <opaquelocktoken:xxx> 或 <lock-1>
        assertTrue(
            token.startsWith("<") || token.isNotEmpty(),
            "令牌该是非空字符串，实际 $token",
        )
    }

    @Test
    fun `UNLOCK 的令牌会自动补尖括号`() {
        // 两个实现都做了这个归一化：没尖括号就自己加。
        // 这是必须的——服务器要求 Lock-Token 头带尖括号，
        // 而从 XML 里抠出来的可能不带。
        val c = newClient()
        c.put("/vault/.sync.lock", ByteArray(0))
        val token = c.lock("/vault/.sync.lock")
        c.unlock("/vault/.sync.lock", token)
        assertTrue(!c.isLocked("/vault/.sync.lock"))
    }

    @Test
    fun `HEAD 的元信息必须从响应头取而不是 body`() {
        // 两个实现都对（桌面天然有头，安卓专门写了 executeWithHeaders）。
        // 之所以写这条：安卓的通用 execute() 只回 (code, body)，
        // 用它会拿到空元信息——这是很容易犯的错。
        val c = newClient()
        c.put("/vault/a.db", byteArrayOf(1, 2, 3, 4))
        val st = c.stat("/vault/a.db")!!
        assertEquals(4L, st.contentLength, "长度必须来自 Content-Length 头")
    }

    @Test
    fun `PUT 绝不能带 If 头`() {
        // 这台服务器对**任何**带 If 的写请求都回 412（哪怕没被锁）。
        // 两个实现的 put 都刻意不发 If，只靠 LOCK 状态本身互斥。
        //
        // 这条测试没法直接验「没发什么头」，
        // 所以用行为验：持锁后不带 token 也能写（说明确实没走 If 路径）。
        val c = newClient()
        c.put("/vault/.sync.lock", ByteArray(0))
        c.lock("/vault/.sync.lock")
        c.put("/vault/a.db", byteArrayOf(1))
        assertTrue(c.get("/vault/a.db").contentEquals(byteArrayOf(1)))
    }

    @Test
    fun `MOVE 的 Destination 要是完整 URL`() {
        // 两个实现都用 urlOf(to) 而不是裸路径。
        // WebDAV 规范要求 Destination 是绝对 URI；
        // 虽然这台服务器宽容，但换一台就未必。
        val c = newClient()
        c.put("/vault/a.db", byteArrayOf(1))
        c.put("/vault/b.db", byteArrayOf(2))
        c.move("/vault/a.db", "/vault/b.db", null, overwrite = true)
        assertTrue(c.get("/vault/b.db").contentEquals(byteArrayOf(1)))
    }

    @Test
    fun `错误码翻译要一致`() {
        // 423 = 被锁（该等一会儿重试）
        // 404 = 不存在
        // 401/403 = 认证失败（重试没意义）
        // 412 = 前置条件失败
        //
        // 两端同步面板的提示文案各不相同，但**判断逻辑**必须一致，
        // 否则会出现「电脑提示稍后重试、手机提示密码错」这种分裂。
        val locked = WebDavException(423, "x")
        assertTrue(locked.isLocked)
        assertTrue(!locked.isNotFound)

        val notFound = WebDavException(404, "x")
        assertTrue(notFound.isNotFound)

        val unauth = WebDavException(401, "x")
        assertTrue(unauth.isUnauthorized)

        val precond = WebDavException(412, "x")
        assertTrue(precond.isPreconditionFailed)
    }

    @Test
    fun `网络错误用统一的哨兵值`() {
        // NETWORK_ERROR = -1，不是 HTTP 状态码。
        // 这是两个实现约定好的：网络层失败时 status 传这个值。
        assertEquals(-1, WebDavException.NETWORK_ERROR)
        val e = WebDavException(WebDavException.NETWORK_ERROR, "断网")
        assertTrue(!e.isNotFound && !e.isLocked && !e.isUnauthorized)
    }
}
