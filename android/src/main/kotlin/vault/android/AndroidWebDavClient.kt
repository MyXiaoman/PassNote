package vault.android

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import vault.sync.ResourceStat
import vault.sync.WebDavClient
import vault.sync.WebDavException
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.security.MessageDigest
import java.security.cert.CertificateException
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import java.security.cert.X509Certificate

/**
 * Android 版 WebDAV 客户端。
 *
 * ### 为什么不用 core 里的 HttpWebDavClient
 *
 * 那是 `java.net.http.HttpClient` 实现的，**Java 11 的 API，Android 上没有**。
 * 编译能过（core 编在 JVM target 上），运行时才炸：
 * `Failed resolution of: Ljava/net/http/HttpClient;`
 *
 * ### 为什么不用 HttpURLConnection
 *
 * 我第一版用 `HttpURLConnection.requestMethod`，它只接受标准 HTTP 方法，
 * 设置 `LOCK` 会直接抛：
 * ```
 * Expected one of [OPTIONS, GET, HEAD, POST, PUT, DELETE, TRACE, PATCH] but was LOCK
 * ```
 * WebDAV 依赖 LOCK/UNLOCK/MOVE/PROPFIND 这些扩展方法，所以必须用 OkHttp
 * （它的 `.method("LOCK", body)` 不限制方法名）。
 *
 * ### 保留的实测结论
 *
 * 这些都是在这台 NAS 上验证过的，换实现也必须遵守：
 * - **不发 If 头**：任何带 If 的写请求都会被回 412
 * - **锁哨兵文件而不是库文件**：锁了 vault.db 会让 MOVE 失败（423）
 * - **tmp + MOVE**：直接 PUT 覆盖主文件不安全
 */
class AndroidWebDavClient(
    baseUrl: String,
    private val username: String,
    private val password: String,
    private val connectTimeoutSeconds: Long = 15,
    private val readTimeoutSeconds: Long = 30,
    // 这里曾经有一个 `allowIpMismatch: Boolean = true` 参数，
    // 作用是「只放宽主机名比对，证书链照旧校验」。
    //
    // **已删除。** 理由：
    //   1. 「NAS 用 IP 访问、证书只有域名」是**用户可修的配置问题**，
    //      正确做法是给证书加 IP SAN（RFC 5280 支持），而不是关校验
    //   2. 只要开关在，用户连不上就会去打开它——
    //      开关的存在本身就在鼓励不安全配置
    //   3. 真的需要信任某张「主机名对不上」的证书时，
    //      用下面的 `trustedCertSha256` 指纹，那是更强的信任锚
    //
    // 现在的策略只有两条：
    //   有指纹 → 只信这张证书
    //   无指纹 → 系统默认校验（证书链 + 有效期 + 主机名），不放宽
    /**
     * 期望的服务端证书 SHA-256 指纹（去掉分隔符、小写）。
     *
     * 给了就**只信任这一张证书**；不给则走系统默认的证书链校验。
     * 和桌面端 `HttpWebDavClient.trustedCertSha256` 语义完全一致。
     */
    private val trustedCertSha256: String? = null,
) : WebDavClient {

    /** 只到「协议+主机+端口」，不带路径。路径由每次请求的 path 参数给。 */
    private val base = baseUrl.trimEnd('/')

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
        .writeTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
        .followRedirects(true)
        .apply {
            val expected = trustedCertSha256
                ?.replace(":", "")
                ?.replace(" ", "")
                ?.lowercase()

            if (!expected.isNullOrBlank()) {
                // ---- 有指纹：只信任这一张证书 ----
                //
                // 指纹才是真正的信任锚。主机名不匹配也无所谓了——
                // 冒充者拿不到那张证书的私钥，指纹一定对不上。
                val pinned = object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

                    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                        val leaf = chain?.firstOrNull()
                            ?: throw java.security.cert.CertificateException(
                                vault.i18n.AppStrings.of(vault.i18n.StringKey.SSL_NO_CERT))
                        val actual = MessageDigest.getInstance("SHA-256")
                            .digest(leaf.encoded)
                            .joinToString("") { "%02x".format(it) }
                        if (actual != expected) {
                            throw java.security.cert.CertificateException(
                                String.format(vault.i18n.AppStrings.of(vault.i18n.StringKey.AW_FP_MISMATCH), expected, actual) +
                                    vault.i18n.AppStrings.of(vault.i18n.StringKey.AW_FP_HINT)
                            )
                        }
                    }

                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }
                val ctx = SSLContext.getInstance("TLS")
                ctx.init(null, arrayOf<TrustManager>(pinned), java.security.SecureRandom())
                sslSocketFactory(ctx.socketFactory, pinned)

                // 有指纹时**才**允许跳过主机名比对。
                //
                // 为什么这时可以：上面 `pinned` 这个 TrustManager
                // 已经比对过证书的 SHA-256。攻击者要冒充必须碰撞 SHA-256，
                // 不可行。指纹是比主机名更强的信任锚——
                // 用户是用指纹明确表态「我只信这一张证书」。
                //
                // 这个 `hostnameVerifier` 只在**给了指纹**这条分支里，
                // 没给指纹时完全走系统默认。
                hostnameVerifier(HostnameVerifier { _, _ -> true })
            }
            // 没给指纹时**什么都不配**：
            // OkHttp 会用系统默认的 SSLSocketFactory（校验证书链 + 有效期）
            // 和默认 HostnameVerifier（比对主机名/SAN）。
            //
            // 这里曾经有一个 `else if (allowIpMismatch)` 分支，
            // 会套一个 `hostnameVerifier { _, _ -> true }` —— 那等于
            // 主机名一次都不比对，任何持合法 CA 证书的中间人都能冒充。
            // 已删除。

            // 编译期就挡住：else 分支不能出现
        }
        .build()

    private val authHeader = "Basic " + Base64.getEncoder()
        .encodeToString("$username:$password".toByteArray(Charsets.UTF_8))

    private fun urlOf(path: String): String {
        val p = if (path.startsWith("/")) path else "/$path"
        return base + p
    }

    private fun request(path: String, method: String, body: RequestBody? = null): Request =
        Request.Builder()
            .url(urlOf(path))
            .header("Authorization", authHeader)
            .header("User-Agent", "vault-android/1.0")
            .method(method, body)
            .build()

    private fun execute(req: Request): Pair<Int, ByteArray> {
        return try {
            client.newCall(req).execute().use { resp ->
                resp.code to (resp.body?.bytes() ?: ByteArray(0))
            }
        } catch (e: Exception) {
            throw WebDavException(
                WebDavException.NETWORK_ERROR,
                String.format(vault.i18n.AppStrings.of(vault.i18n.StringKey.AW_NET_FAIL), req.method, req.url.encodedPath, e.message),
                e,
            )
        }
    }

    /**
     * 带响应头的 execute。
     *
     * 原来的 [execute] 只回 (code, body)，把响应头丢了。
     * 大部分情况下够用，但 LOCK 的令牌**某些服务器只放在
     * `Lock-Token` 响应头里**，XML body 里没有。
     *
     * 桌面端 `HttpWebDavClient` 一直是「先看响应头、再看 XML」，
     * 安卓端只看 XML——这就是两个实现的语义差异，
     * 在那种服务器上会表现为「电脑能同步、手机拿不到锁」。
     *
     * @param onResponse 拿到响应时回调（可以读头和 body）
     */
    private fun <T> executeWithHeaders(
        req: Request,
        onResponse: (okhttp3.Response) -> T,
    ): T {
        return try {
            client.newCall(req).execute().use { resp -> onResponse(resp) }
        } catch (e: WebDavException) {
            throw e
        } catch (e: Exception) {
            throw WebDavException(
                WebDavException.NETWORK_ERROR,
                String.format(vault.i18n.AppStrings.of(vault.i18n.StringKey.AW_NET_FAIL), req.method, req.url.encodedPath, e.message),
                e,
            )
        }
    }

    private fun fail(code: Int, what: String, body: ByteArray): Nothing {
        val preview = runCatching { String(body, Charsets.UTF_8) }.getOrDefault("").take(200)
        throw WebDavException(code, "$what 返回 $code：$preview")
    }

    override fun get(path: String): ByteArray {
        val (code, body) = execute(request(path, "GET"))
        if (code != 200) fail(code, "GET $path", body)
        return body
    }

    override fun put(path: String, data: ByteArray, lockToken: String?) {
        // 刻意不发 If 头（这台服务器对任何 If 写请求都回 412）
        val body = data.toRequestBody("application/octet-stream".toMediaType())
        val (code, respBody) = execute(request(path, "PUT", body))
        if (code !in setOf(200, 201, 204)) fail(code, "PUT $path", respBody)
    }

    override fun move(from: String, to: String, lockToken: String?, overwrite: Boolean) {
        val req = Request.Builder()
            .url(urlOf(from))
            .header("Authorization", authHeader)
            .header("User-Agent", "vault-android/1.0")
            .header("Destination", urlOf(to))
            .header("Overwrite", if (overwrite) "T" else "F")
            .method("MOVE", null)
            .build()
        val (code, body) = execute(req)
        if (code !in setOf(200, 201, 204)) fail(code, "MOVE $from -> $to", body)
    }

    override fun delete(path: String) {
        val (code, body) = execute(request(path, "DELETE"))
        if (code !in setOf(200, 204)) fail(code, "DELETE $path", body)
    }

    override fun lock(path: String, timeoutSeconds: Int): String {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:lockinfo xmlns:D="DAV:">
              <D:lockscope><D:exclusive/></D:lockscope>
              <D:locktype><D:write/></D:locktype>
              <D:owner><D:href>vault-android</D:href></D:owner>
            </D:lockinfo>
        """.trimIndent()
        val req = Request.Builder()
            .url(urlOf(path))
            .header("Authorization", authHeader)
            .header("User-Agent", "vault-android/1.0")
            .header("Timeout", "Second-$timeoutSeconds")
            .method("LOCK", xml.toRequestBody("text/xml; charset=utf-8".toMediaType()))
            .build()

        return executeWithHeaders(req) { resp ->
            val body = resp.body?.bytes() ?: ByteArray(0)
            if (resp.code != 200) fail(resp.code, "LOCK $path", body)

            // 和桌面端一致：**优先看响应头**。
            // 有些服务器只把令牌放在 Lock-Token 头里，XML body 没有。
            resp.header("Lock-Token")?.trim()?.takeIf { it.isNotEmpty() }?.let { return@executeWithHeaders it }

            val text = String(body, Charsets.UTF_8)
            val m = Regex("<[Dd]:?locktoken>\\s*<[Dd]:?href>([^<]+)</[Dd]:?href>").find(text)
            m?.groupValues?.get(1)?.trim()
                ?: throw WebDavException(200, "LOCK 成功但拿不到令牌")
        }
    }

    override fun unlock(path: String, lockToken: String) {
        val token = if (lockToken.startsWith("<")) lockToken else "<$lockToken>"
        val req = Request.Builder()
            .url(urlOf(path))
            .header("Authorization", authHeader)
            .header("User-Agent", "vault-android/1.0")
            .header("Lock-Token", token)
            .method("UNLOCK", null)
            .build()
        val (code, body) = execute(req)
        if (code !in setOf(200, 204)) fail(code, "UNLOCK $path", body)
    }

    override fun stat(path: String): ResourceStat? {
        // 这里不能用上面的 execute()——它只回 body，把响应头丢了。
        // HEAD 的元信息（ETag / Content-Length）全在头里，必须单独拿。
        return try {
            client.newCall(request(path, "HEAD")).execute().use { resp ->
                when (resp.code) {
                    404 -> null
                    200 -> ResourceStat(
                        etag = resp.header("ETag"),
                        contentLength = resp.header("Content-Length")?.toLongOrNull() ?: 0L,
                        lastModified = resp.header("Last-Modified")?.let { parseHttpDate(it) } ?: 0L,
                        // 服务器时间：HTTP 规定每个响应都带 Date 头。
                        // 用来判断本机时钟偏了多少（TOTP 依赖它）。
                        serverTimeMillis = resp.header("Date")?.let { parseHttpDate(it) } ?: 0L,
                    )
                    else -> fail(resp.code, "HEAD $path", resp.body?.bytes() ?: ByteArray(0))
                }
            }
        } catch (e: WebDavException) {
            throw e
        } catch (e: Exception) {
            throw WebDavException(WebDavException.NETWORK_ERROR, "HEAD $path 失败：${e.message}", e)
        }
    }

    private fun parseHttpDate(s: String): Long = runCatching {
        java.time.ZonedDateTime.parse(s, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
            .toInstant().toEpochMilli()
    }.getOrDefault(0L)

    /**
     * 列目录（PROPFIND Depth: 1）。
     *
     * 和 `HttpWebDavClient.list` 是同一套逻辑，但用的是 OkHttp
     * （Android 上不能用 java.net.http，运行时没有那个类）。
     */
    override fun list(dir: String): List<String> {
        val xmlBody = """<?xml version="1.0" encoding="utf-8"?>
            <d:propfind xmlns:d="DAV:">
              <d:prop><d:resourcetype/></d:prop>
            </d:propfind>""".trimIndent()

        val req = request(dir, "PROPFIND").newBuilder()
            .header("Depth", "1")
            .header("Content-Type", "application/xml; charset=utf-8")
            .method("PROPFIND", okhttp3.RequestBody.create(
                null, xmlBody.toByteArray(Charsets.UTF_8),
            ))
            .build()

        // ---- 复用 execute()，别自己起 newCall ----
        //
        // 原来这里直接调 `client.newCall(req).execute()`，
        // 网络断开时抛的是 OkHttp 的原始 IOException，
        // 而不是统一的 WebDavException(NETWORK_ERROR)。
        //
        // 后果：上层 `catch (WebDavException)` 接不住，异常会一路
        // 冒到 UI 变成崩溃，或者被兜底的 `catch (Throwable)` 报成
        // 「未知错误」——用户看不到「检查网络」这类有用提示。
        //
        // `execute()` 已经把 IOException 包成 WebDavException，
        // 直接用它就一致了。
        val (code, respBody) = execute(req)
        if (code == 404) return emptyList()
        if (code !in setOf(200, 207)) {
            fail(code, "PROPFIND $dir", respBody)
        }

        val xml = String(respBody, Charsets.UTF_8)
        val hrefs = Regex(
            "<[^>]*href[^>]*>([^<]+)</[^>]*href>",
            RegexOption.IGNORE_CASE,
        ).findAll(xml).map { it.groupValues[1].trim() }.toList()

        return hrefs.mapNotNull { raw ->
            val decoded = runCatching {
                java.net.URLDecoder.decode(raw, "UTF-8")
            }.getOrDefault(raw)
            val noQuery = decoded.substringBefore('?')
            if (noQuery.endsWith("/")) return@mapNotNull null
            val name = noQuery.trimEnd('/').substringAfterLast('/')
            name.takeIf { it.isNotBlank() }
        }.distinct()
    }

    override fun makeDirectory(path: String) {
        val (code, body) = execute(request(path, "MKCOL"))
        if (code == 405) return   // 已存在
        if (code !in setOf(200, 201)) fail(code, "MKCOL $path", body)
    }
}
