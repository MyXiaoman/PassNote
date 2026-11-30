package vault.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import javax.net.ssl.SSLParameters

/**
 * `SSLParameters.endpointIdentificationAlgorithm` 的**语义**验证。
 *
 * ### 这条测什么，不测什么
 *
 * **测**：设成 `null` 后，getter 读回来确实是 `null`（JDK 没有把它
 * 归回默认值 `"HTTPS"` 或空串）。
 *
 * **不测**：握手时 null 是否真的跳过主机名校验。
 *
 * ### 为什么不测握手
 *
 * 试过三次，都死在测试脚手架上：
 *
 * 1. `SSLServerSocket.accept()` 阻塞到握手完成 → 客户端 `HttpConnectTimeoutException`
 * 2. `ServerSocket` + 手动升级 TLS → `unexpected_message: client_hello`
 * 3. 最小化服务端（accept 一次、握手完即关）→ 客户端 `Read timed out`
 *
 * 这些失败**与服务端关闭时机、JDK HttpClient 的 ALPN 期望有关**，
 * 和被测行为无关，但难以稳定绕开。
 *
 * 与其留一个「脚手架脆弱到随时会红」的测试，
 * 不如如实标注：**这一项需要真机验证**（见下）。
 *
 * ### 真机验证方法（人工）
 *
 * 找一台自签证书的 WebDAV 服务器（群晖 / 老 NAS），
 * 用 IP 直连、填上证书指纹，看能否同步成功。
 * - 能连上 → null 生效，当前实现可用
 * - 报「主机名不匹配」→ null 没生效，需要改用
 *   `HostnameVerifier { _, _ -> true }`（OkHttp 侧）
 *   或对 `java.net.http` 换掉整个 SSLContext
 *
 * 不影响安全（不生效只是连不上），影响的是「这台 NAS 能不能用」。
 */
class TlsEndpointParametersTest {

    @Test
    fun `设为 null 后 getter 读回来还是 null`() {
        val p = SSLParameters()
        p.endpointIdentificationAlgorithm = "HTTPS"
        assertEquals("HTTPS", p.endpointIdentificationAlgorithm)

        p.endpointIdentificationAlgorithm = null
        assertNull(
            p.endpointIdentificationAlgorithm,
            "设成 null 后 getter 应返回 null。如果 JDK 把它归回 \"HTTPS\" 或空串，" +
                "生产代码里「填了指纹就关主机名校验」那条路径会失效。",
        )
    }

    @Test
    fun `生产代码确实在指纹分支里设了 null`() {
        // 源码断言：确认 HttpWebDavClient 里有这一行。
        // 行为层验证（null 是否真的生效）见类注释「真机验证方法」。
        val f = java.io.File(System.getProperty("user.dir")).let { d ->
            var cur: java.io.File? = d
            var found: java.io.File? = null
            while (cur != null && found == null) {
                val c = java.io.File(cur, "core/src/main/kotlin/vault/sync/HttpWebDavClient.kt")
                if (c.isFile) found = c
                cur = cur.parentFile
            }
            found ?: error("找不到 HttpWebDavClient.kt")
        }
        val code = f.readText().lines()
            .map { it.substringBefore("//") }
            .joinToString("\n")

        assertTrueIn(code)
    }

    private fun assertTrueIn(code: String) {
        kotlin.test.assertTrue(
            code.contains("endpointIdentificationAlgorithm = null"),
            "HttpWebDavClient 里找不到 `endpointIdentificationAlgorithm = null`。\n" +
                "这行是「填了指纹后允许 IP 直连自签证书」的关键，" +
                "删了的话自签 NAS 用户会连不上。",
        )
    }
}
