package vault.sync

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import java.io.File

/**
 * TLS 主机名校验的回归测试。
 *
 * ### 这个项目在这件事上错过两次
 *
 * 1. 第一版 `trustAll` —— 证书链完全不校验
 * 2. 第二版「只关主机名」—— 看起来对了，但 `allowIpMismatch` 默认 `true`，
 *    等于主机名一次都没比对，任何**合法 CA 证书**都能冒充 NAS
 *
 * 两份第三方审查报告都独立发现了第 2 次的问题。
 *
 * ### 测试分两层
 *
 * **行为层**：真实 TLS 握手时，主机名不匹配必须失败
 * （`主机名不匹配时真实握手必须失败`）
 *
 * **源码层**：生产代码确实**用了**校验器，没偷偷放宽
 * （其余四条）
 *
 * 两层缺一不可：行为层证明「校验有效」，源码层证明「我们用了它」。
 */
class TlsHostnameVerificationTest {

    // ============================================================
    // 行为层
    // ============================================================

    @Test
    fun `主机名不匹配时真实握手必须失败_对照组证明主机名是唯一原因`() {
        // ---- 为什么必须做真实握手 ----
        //
        // 源码断言只能防「有人把开关加回来」，测不到「这段代码真的会拒」。
        // 报告两次要求补行为测试是对的。
        //
        // 前两次尝试都死在脚手架：
        //   1. SSLServerSocket + HttpClient → 超时（阻塞语义 + ALPN）
        //   2. HttpsURLConnection.getDefaultHostnameVerifier() → 它只比字符串，
        //      不解析证书 SAN，对照组就失败了
        //
        // 这次直接用 SSLSocket + SSLParameters.endpointIdentificationAlgorithm
        // ——那是 JDK 内部真正走 HostnameChecker 的路径。

        val material = generateKeyPairAndCertificate()

        // 服务端：用这张证书起 TLS
        val ks = java.security.KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry(
                "srv", material.keyPair.private, "changeit".toCharArray(),
                arrayOf(material.certificate),
            )
        }
        val kmf = javax.net.ssl.KeyManagerFactory.getInstance(
            javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm()
        ).apply { init(ks, "changeit".toCharArray()) }
        val serverCtx = javax.net.ssl.SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, null)
        }

        val server = serverCtx.serverSocketFactory.createServerSocket(
            0, 8, java.net.InetAddress.getByName("127.0.0.1")
        )
        val port = server.localPort

        // 服务端循环 accept。
        //
        // 关键：**必须完成握手**再关闭。
        // 之前写成 `accept().close()`——accept 返回后立刻断开，
        // 客户端还在等 ServerHello 就收到 RST，
        // 报 `SocketException: 你的主机中的软件中止了一个已建立的连接`。
        //
        // 所以要 accept → startHandshake() → 再关。
        // 客户端因主机名不匹配主动中止时，startHandshake 抛异常，吞掉即可。
        val serverThread = Thread {
            while (!server.isClosed) {
                runCatching {
                    val s = server.accept() as javax.net.ssl.SSLSocket
                    s.use {
                        it.startHandshake()
                        // 握手成功后再读一下——给客户端一点时间完成校验
                        runCatching { it.inputStream.read() }
                    }
                }
            }
        }.apply { isDaemon = true; start() }

        // 客户端：放行所有证书链，把「证书链」这一关绕开，
        // 只留主机名校验 —— 这样失败的只可能是主机名
        val trustAllChains = object : javax.net.ssl.X509TrustManager {
            override fun checkClientTrusted(
                chain: Array<out java.security.cert.X509Certificate>?, authType: String?,
            ) = Unit

            override fun checkServerTrusted(
                chain: Array<out java.security.cert.X509Certificate>?, authType: String?,
            ) = Unit

            override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> =
                emptyArray()
        }
        val clientCtx = javax.net.ssl.SSLContext.getInstance("TLS").apply {
            init(
                null,
                arrayOf<javax.net.ssl.TrustManager>(trustAllChains),
                java.security.SecureRandom(),
            )
        }

        fun handshake(host: String): Result<Unit> = runCatching {
            val sock = clientCtx.socketFactory.createSocket(host, port) as javax.net.ssl.SSLSocket
            sock.use {
                it.sslParameters = javax.net.ssl.SSLParameters().apply {
                    endpointIdentificationAlgorithm = "HTTPS"
                }
                it.startHandshake()
            }
        }

        try {
            // ---- 对照组：localhost 必须成功 ----
            val local = handshake("localhost")
            assertTrue(
                local.isSuccess,
                "证书 SAN 是 localhost，用 localhost 握手应该**成功**。实际失败：" +
                    "${local.exceptionOrNull()}",
            )

            // ---- 被测：127.0.0.1 必须失败 ----
            val ip = handshake("127.0.0.1")
            assertTrue(
                ip.isFailure,
                "证书 SAN 只有 localhost，用 127.0.0.1 握手**必须**失败。" +
                    "如果成功了，说明主机名校验被放宽了。",
            )

            val msg = ip.exceptionOrNull()?.let { "${it.javaClass.name}: ${it.message}" } ?: ""
            val looksLikeHostname =
                msg.contains("No subject alternative", true) ||
                    msg.contains("No name matching", true) ||
                    msg.contains("SSLPeerUnverifiedException", true) ||
                    msg.contains("hostname", true)

            assertTrue(
                looksLikeHostname,
                "127.0.0.1 的失败原因不是主机名不匹配：$msg",
            )
        } finally {
            runCatching { server.close() }
            serverThread.join(2000)
        }
    }

    // ============================================================
    // 源码层
    // ============================================================

    @Test
    fun `安卓客户端不允许放宽主机名校验`() {
        val src = readCodeOnly("android/src/main/kotlin/vault/android/AndroidWebDavClient.kt")
        assertFalse(
            Regex("""allowIpMismatch\s*:\s*Boolean""").containsMatchIn(src),
            "allowIpMismatch 参数被加回来了。主机名校验不能做成可关的开关。",
        )
    }

    @Test
    fun `桌面客户端不允许改 JVM 全局属性关主机名校验`() {
        val src = readCodeOnly("core/src/main/kotlin/vault/sync/HttpWebDavClient.kt")
        assertFalse(
            src.contains("disableHostnameVerification"),
            "发现有 disableHostnameVerification。这是 JVM 全局的，会影响整个进程所有 HTTPS。",
        )
    }

    @Test
    fun `有指纹时用单实例 SSLParameters 而不是全局开关`() {
        val src = readCodeOnly("core/src/main/kotlin/vault/sync/HttpWebDavClient.kt")
        assertTrue(
            src.contains("endpointIdentificationAlgorithm = null"),
            "桌面端在给了证书指纹时，应该用 SSLParameters 单实例关主机名比对。找不到这行了。",
        )
    }

    @Test
    fun `安卓的 hostnameVerifier 必须落在有指纹的分支里`() {
        val src = readCodeOnly("android/src/main/kotlin/vault/android/AndroidWebDavClient.kt")

        // 只数次数是不够的：b33 的原始漏洞是「无指纹分支里放一个放宽的
        // hostnameVerifier」，那种代码也只出现一次。
        //
        // 判据：往上找**缩进比它小**的第一个 `if`，那才是真正包住它的分支。
        // （这条依赖代码格式，所以只当「防手滑」用，真正的保证是行为测试。）
        val lines = src.lines()
        val hits = lines.indices.filter {
            Regex("""hostnameVerifier\s*\(HostnameVerifier""").containsMatchIn(lines[it])
        }

        assertTrue(hits.size <= 1, "hostnameVerifier 出现了 ${hits.size} 次（最多允许 1 次）")

        fun indentOf(s: String) = s.length - s.trimStart().length

        for (idx in hits) {
            val myIndent = indentOf(lines[idx])
            val guard = (idx - 1 downTo maxOf(0, idx - 60))
                .map { lines[it] }
                .firstOrNull { line ->
                    line.trimStart().startsWith("if (") && indentOf(line) < myIndent
                }

            assertTrue(
                guard != null,
                "第 ${idx + 1} 行的 hostnameVerifier 往上找不到包含它的 if 分支。",
            )
            assertTrue(
                "trustedCertSha256" in guard!! || "expected" in guard,
                "hostnameVerifier（第 ${idx + 1} 行）所在的 if 分支不是「有指纹」那条。" +
                    "找到的守卫是：${guard.trim()}",
            )
        }
    }

    // ============================================================
    // 辅助
    // ============================================================

    /** 证书 + 配套私钥（服务端握手要用私钥）。 */
    private class KeyMaterial(
        val keyPair: java.security.KeyPair,
        val certificate: java.security.cert.X509Certificate,
    )

    /**
     * 生成一张 SAN 只有 `localhost` 的自签证书。
     *
     * **故意不加 IP SAN** —— 这样 127.0.0.1 必然不匹配。
     */
    private fun generateKeyPairAndCertificate(): KeyMaterial {
        val kpg = java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val kp = kpg.generateKeyPair()

        val now = System.currentTimeMillis()
        val name = org.bouncycastle.asn1.x500.X500Name("CN=localhost")
        val builder = org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder(
            name,
            java.math.BigInteger.valueOf(now),
            java.util.Date(now - 86_400_000L),
            java.util.Date(now + 86_400_000L),
            name,
            kp.public,
        )
        builder.addExtension(
            org.bouncycastle.asn1.x509.Extension.subjectAlternativeName,
            false,
            org.bouncycastle.asn1.x509.GeneralNames(
                org.bouncycastle.asn1.x509.GeneralName(
                    org.bouncycastle.asn1.x509.GeneralName.dNSName, "localhost",
                ),
            ),
        )
        val signer = org.bouncycastle.operator.jcajce.JcaContentSignerBuilder("SHA256withRSA")
            .build(kp.private)
        val cert = org.bouncycastle.cert.jcajce.JcaX509CertificateConverter()
            .getCertificate(builder.build(signer))
        return KeyMaterial(kp, cert)
    }

    /**
     * 读源码并**剥掉注释**。
     *
     * 为什么必须剥：这些文件里有意保留了「这里曾经写过 XXX，已删除」
     * 的说明注释。不剥的话，断言会把历史记录当成现存代码。
     */
    private fun readCodeOnly(relPath: String): String {
        val raw = readSource(relPath)
        val noBlock = raw.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines()
            .map { it.substringBefore("//") }
            .joinToString("\n")
    }

    private fun readSource(relPath: String): String {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            val candidate = File(dir, relPath)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        throw AssertionError(
            "找不到源文件：$relPath（从 ${System.getProperty("user.dir")} 向上找）",
        )
    }
}
