package vault.sync

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.time.Duration
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.X509TrustManager

/**
 * 真实 WebDAV 客户端（JDK 自带 HttpClient，不引第三方库）。
 *
 * 针对这台服务器的实测结论写死在实现里：
 *
 * 1. **绝不用 If-Match**。实测用假 ETag 发 PUT 仍返回 201 覆盖成功，
 *    条件请求完全没实现。用它做并发保护会静默丢数据。
 * 2. **并发保护只靠 LOCK/UNLOCK**，锁的作用域是 Depth: infinity。
 * 3. **路径大小写敏感**：`/SSD` 正确，`/ssd` 返回 404。
 * 4. **目录级 ETag 返回 404**，只有文件级有。
 * 5. **Allow 响应头不可信**（内网漏报 MOVE/DELETE 但实测可用），
 *    所以不做启动时能力探测，直接调用并处理错误码。
 * 6. **带 `If:` 头的写请求一律返回 412**，哪怕操作的是完全没被锁的文件。
 *    实测：LOCK 住 main.txt 后，`PUT main.txt.tmp` 带 `If: (<token>)` → 412，
 *    不带 `If` → 201。所以**不要发 If 头**——锁本身已经起了保护作用：
 *    LOCK 生效时，别人不带 token 写会被 423 拒掉，而持有者不加 `If` 也能写。
 *    这一点与 RFC 4918 的常规做法不同，但实测如此，以实测为准。
 * 7. **LOCK 的 Depth 是 infinity，但实际只锁住目标文件本身**。
 *    实测：锁住 main.txt 后，同目录的 other.txt 仍可正常 PUT（201），
 *    而 main.txt 被拦（423）。所以不必为「锁会波及同目录」而迁就。
 *
 * ### 关于自签证书
 *
 * 家用 NAS 常用自签证书，用 IP 直连时还会因证书里没有对应 SAN 而报
 * `certificate_unknown`。本客户端不用「关闭校验」来解决，而是提供
 * [trustedCertSha256]：**只信任指纹完全匹配的那一张证书**。
 *
 * 为什么不能图省事全局 trustAll：关掉校验后，同一个网络里任何人都能冒充
 * 你的 NAS，把加密库骗走去离线爆破主密码。信任一张特定指纹，
 * 安全强度等价于「信任这张自签证书」，且不受中间人影响。
 */
class HttpWebDavClient(
    private val baseUrl: String,
    private val username: String,
    private val password: String,
    /** 单次请求超时。上传大文件时可能需要放宽。 */
    private val requestTimeout: Duration = Duration.ofSeconds(30),
    /**
     * 只信任 SHA-256 指纹等于该值的服务端证书（十六进制，可带冒号或空格）。
     * 留空 = 使用系统默认信任链（公网正规证书适用）。
     */
    private val trustedCertSha256: String? = null,
) : WebDavClient {

    private val client: HttpClient = buildClient()

    private fun buildClient(): HttpClient {
        val builder = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)

        val expected = trustedCertSha256
            ?.replace(":", "")
            ?.replace(" ", "")
            ?.lowercase()

        // 处理策略（1.0）：
        //
        //   给了指纹 → 只信任那一张证书，**并且**关掉主机名校验
        //              （家庭 NAS 常用自签证书、CN 绑域名，用 IP 访问
        //               必然报「No subject alternative names matching IP」）
        //   没给指纹 → **什么都不配**，让 JDK 走完整的
        //              证书链 + 有效期 + 主机名校验
        //
        // ### 为什么「没给指纹」时什么都不配
        //
        // b33 版在这里放行主机名不匹配（指望证书链兜底）。
        // 但家庭 NAS 用的自签证书**过不了证书链校验**，
        // 结果就是：要么整条同步不可用，要么有人加 `trustAll` 图省事 ——
        // 而 `trustAll` 才是真正的漏洞（任何人都能中间人）。
        //
        // 所以宁可让自签证书的用户显式填一次指纹，也不默认放宽任何校验。
        // 指纹不匹配时会显示两个指纹让用户判断，见 pinnedTrustManager。
        if (!expected.isNullOrBlank()) {
            val tm = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    val leaf = chain?.firstOrNull()
                        ?: throw SSLException(vault.i18n.AppStrings.of(vault.i18n.StringKey.SSL_NO_CERT))
                    val actual = sha256Hex(leaf.encoded)
                    if (actual != expected) {
                        throw SSLException(
                            "证书指纹不匹配。\n  期望: $expected\n  实际: $actual\n" +
                                "如确认这台服务器可信，把上面的「实际」值填进配置。"
                        )
                    }
                }

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val ctx = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf(tm), java.security.SecureRandom())
            }
            builder.sslContext(ctx)

            // ---- 只对**这一个 client** 关主机名校验 ----
            //
            // 为什么可以关：指纹已在上面 TrustManager 里比对过 SHA-256。
            // 攻击者要冒充必须碰撞 SHA-256，不可行。指纹是比主机名
            // 更强的信任锚——用户已经用指纹明确表态「我只信这张证书」。
            //
            // 为什么不改 System.setProperty：
            // 那个是 **JVM 全局**的，设一次影响整个进程所有 HTTPS。
            // 而且原来那句是**无条件执行**的，连不相关的主机也关了。
            //
            // `sslParameters.endpointIdentificationAlgorithm = null`
            // 是 JDK 官方支持的**单实例**做法。
            builder.sslParameters(
                javax.net.ssl.SSLParameters().apply {
                    endpointIdentificationAlgorithm = null
                }
            )
        }

        // ---- 没给指纹：什么都不配 ----
        //
        // JDK HttpClient 默认就是「证书链 + 有效期 + 主机名」全校验。
        // 这里曾经有一句无条件的 System.setProperty(...disableHostnameVerification...)
        // —— 那等于整个进程的所有 HTTPS 都不校验主机名，
        // 任何持合法 CA 证书的中间人都能冒充。已删除。
        //
        // 如果用户遇到「IP 直连 + 证书没 IP SAN」连不上：
        // 正确做法是让他给证书加 IP SAN，或者填证书指纹。
        // 不是关校验。

        return builder.build()
    }

    private fun sha256Hex(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    private val authHeader: String = "Basic " + Base64.getEncoder()
        .encodeToString("$username:$password".toByteArray(Charsets.UTF_8))

    private fun urlOf(path: String): URI {
        val base = baseUrl.trimEnd('/')
        val p = if (path.startsWith("/")) path else "/$path"
        return URI.create(base + p)
    }

    private fun baseRequest(path: String): HttpRequest.Builder =
        HttpRequest.newBuilder(urlOf(path))
            .timeout(requestTimeout)
            .header("Authorization", authHeader)
            .header("User-Agent", "vault-sync/1.0")

    private fun send(req: HttpRequest, what: String): HttpResponse<ByteArray> =
        try {
            client.send(req, HttpResponse.BodyHandlers.ofByteArray())
        } catch (e: java.io.IOException) {
            throw WebDavException(
                WebDavException.NETWORK_ERROR,
                "$what 网络失败：${e.message}",
                e,
            )
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw WebDavException(WebDavException.NETWORK_ERROR, "$what 被中断", e)
        }

    private fun expect(
        resp: HttpResponse<ByteArray>,
        what: String,
        vararg okCodes: Int,
    ) {
        if (resp.statusCode() in okCodes) return
        throw WebDavException(
            resp.statusCode(),
            "$what 返回 ${resp.statusCode()}：${bodyPreview(resp)}",
        )
    }

    private fun bodyPreview(resp: HttpResponse<ByteArray>): String {
        val text = runCatching { String(resp.body(), Charsets.UTF_8) }.getOrDefault("")
        return text.take(200).replace("\n", " ")
    }

    override fun get(path: String): ByteArray {
        val resp = send(baseRequest(path).GET().build(), "GET $path")
        expect(resp, "GET $path", 200)
        return resp.body()
    }

    override fun put(path: String, data: ByteArray, lockToken: String?) {
        val b = baseRequest(path)
            .PUT(HttpRequest.BodyPublishers.ofByteArray(data))
            .header("Content-Type", "application/octet-stream")

        // 刻意不发 If 头：实测这台服务器对任何带 If 的写请求都回 412
        // （哪怕目标文件没被锁）。锁的保护靠 LOCK 状态本身实现：
        // 别人不带 token 写会被 423 挡下，我们持有锁则无需 If 也能写。
        // 详见类注释第 6 条。

        val resp = send(b.build(), "PUT $path")
        expect(resp, "PUT $path", 200, 201, 204)
    }

    override fun move(from: String, to: String, lockToken: String?, overwrite: Boolean) {
        val b = baseRequest(from)
            .method("MOVE", HttpRequest.BodyPublishers.noBody())
            .header("Destination", urlOf(to).toString())
            .header("Overwrite", if (overwrite) "T" else "F")

        // 同样不发 If（见 put 的说明）

        val resp = send(b.build(), "MOVE $from -> $to")
        expect(resp, "MOVE $from -> $to", 200, 201, 204)
    }

    override fun delete(path: String) {
        val resp = send(baseRequest(path).DELETE().build(), "DELETE $path")
        expect(resp, "DELETE $path", 200, 204)
    }

    override fun lock(path: String, timeoutSeconds: Int): String {
        val body = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:lockinfo xmlns:D="DAV:">
              <D:lockscope><D:exclusive/></D:lockscope>
              <D:locktype><D:write/></D:locktype>
              <D:owner><D:href>vault-sync</D:href></D:owner>
            </D:lockinfo>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val req = baseRequest(path)
            .method("LOCK", HttpRequest.BodyPublishers.ofByteArray(body))
            .header("Content-Type", "text/xml; charset=utf-8")
            .header("Timeout", "Second-$timeoutSeconds")
            .build()

        val resp = send(req, "LOCK $path")
        expect(resp, "LOCK $path", 200)

        resp.headers().firstValue("Lock-Token").orElse(null)?.let { return it.trim() }

        val xml = String(resp.body(), Charsets.UTF_8)
        val m = Regex("<[Dd]:?locktoken>\\s*<[Dd]:?href>([^<]+)</[Dd]:?href>").find(xml)
        return m?.groupValues?.get(1)?.trim()
            ?: throw WebDavException(200, "LOCK 成功但拿不到令牌，响应：${xml.take(300)}")
    }

    override fun unlock(path: String, lockToken: String) {
        val token = if (lockToken.startsWith("<")) lockToken else "<$lockToken>"
        val req = baseRequest(path)
            .method("UNLOCK", HttpRequest.BodyPublishers.noBody())
            .header("Lock-Token", token)
            .build()

        val resp = send(req, "UNLOCK $path")
        expect(resp, "UNLOCK $path", 200, 204)
    }

    override fun stat(path: String): ResourceStat? {
        val req = baseRequest(path).method("HEAD", HttpRequest.BodyPublishers.noBody()).build()
        val resp = send(req, "HEAD $path")
        if (resp.statusCode() == 404) return null
        expect(resp, "HEAD $path", 200)

        val etag = resp.headers().firstValue("ETag").orElse(null)
        val len = resp.headers().firstValue("Content-Length").orElse("0").toLongOrNull() ?: 0L
        val lm = resp.headers().firstValue("Last-Modified").orElse(null)
            ?.let {
                runCatching {
                    java.time.ZonedDateTime.parse(
                        it,
                        java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME,
                    ).toInstant().toEpochMilli()
                }.getOrNull()
            } ?: 0L

        // 服务器时间。HTTP 规定每个响应都该带 Date 头——
        // 有它就顺手取一下，用来判断本机时钟偏了多少（TOTP 依赖它）。
        val serverMs = resp.headers().firstValue("Date").orElse(null)
            ?.let {
                runCatching {
                    java.time.ZonedDateTime.parse(
                        it,
                        java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME,
                    ).toInstant().toEpochMilli()
                }.getOrNull()
            } ?: 0L

        return ResourceStat(etag, len, lm, serverMs)
    }

    /**
     * 列目录（PROPFIND Depth: 1）。
     *
     * ### Depth 为什么是 1 不是 infinity
     *
     * `Depth: infinity` 很多服务器直接禁用（安全原因），
     * 而且 history 是平铺的，不需要递归。1 = 自己 + 直接子项。
     *
     * ### 为什么要过滤
     *
     * 响应里**包含目录本身**（href 以 / 结尾），必须跳过，
     * 否则调用方会把目录名当文件去删。
     *
     * 另外服务器可能返回 URL 编码过的 href（%20 之类），要解码回真实文件名。
     */
    override fun list(dir: String): List<String> {
        val body = """<?xml version="1.0" encoding="utf-8"?>
            <d:propfind xmlns:d="DAV:">
              <d:prop><d:resourcetype/></d:prop>
            </d:propfind>""".trimIndent()

        val req = baseRequest(dir)
            .method("PROPFIND", HttpRequest.BodyPublishers.ofString(body))
            .header("Depth", "1")
            .header("Content-Type", "application/xml; charset=utf-8")
            .build()

        val resp = send(req, "PROPFIND $dir")
        // 目录不存在：某些服务器返回 404，有些返回 207 空集
        if (resp.statusCode() == 404) return emptyList()
        expect(resp, "PROPFIND $dir", 207, 200)

        val xml = String(resp.body() ?: ByteArray(0), Charsets.UTF_8)
        // 用正则抠 href 里每个条目。这里不引 XML 解析库：
        // 响应结构固定（一层 response/href），正则够用。
        val hrefs = Regex(
            "<[^>]*href[^>]*>([^<]+)</[^>]*href>",
            RegexOption.IGNORE_CASE,
        ).findAll(xml).map { it.groupValues[1].trim() }.toList()

        return hrefs.mapNotNull { raw ->
            // 解码 %20 之类
            val decoded = runCatching {
                java.net.URLDecoder.decode(raw, "UTF-8")
            }.getOrDefault(raw)

            val noQuery = decoded.substringBefore('?')
            // 跳过目录项（以 / 结尾）
            if (noQuery.endsWith("/")) return@mapNotNull null

            val name = noQuery.trimEnd('/').substringAfterLast('/')
            name.takeIf { it.isNotBlank() }
        }.distinct()
    }

    override fun makeDirectory(path: String) {
        val req = baseRequest(path)
            .method("MKCOL", HttpRequest.BodyPublishers.noBody())
            .build()
        val resp = send(req, "MKCOL $path")
        if (resp.statusCode() == 405) return   // 已存在
        expect(resp, "MKCOL $path", 200, 201)
    }

    companion object {
        /**
         * 探测服务器证书指纹，用于首次配置时填入配置项。
         *
         * 只读取证书、不做任何认证，不发送密码。
         */
        fun probeCertificateSha256(host: String, port: Int): String {
            val ctx = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf(object : X509TrustManager {
                    override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) = Unit
                    override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) = Unit
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }), java.security.SecureRandom())
            }
            val socket = ctx.socketFactory.createSocket() as javax.net.ssl.SSLSocket
            socket.connect(java.net.InetSocketAddress(host, port), 10_000)
            try {
                socket.startHandshake()
                val leaf = socket.session.peerCertificates.first() as X509Certificate
                return MessageDigest.getInstance("SHA-256")
                    .digest(leaf.encoded)
                    .joinToString("") { "%02x".format(it) }
            } finally {
                socket.close()
            }
        }
    }
}
