import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Base64

/**
 * 最小复现：直接用 JDK HttpClient 发 PUT，把请求和响应的每个细节都打出来。
 *
 * 已知 curl 能 201，我们的客户端 403。差异一定在这几个请求头里。
 */
fun main() {
    val base = (System.getenv("VAULT_TEST_SERVER") ?: "") + "/Passwords"
    val user = System.getenv("VAULT_TEST_USER") ?: error("需要 VAULT_TEST_USER")
    val pass = System.getenv("VAULT_TEST_PASS") ?: error("需要 VAULT_TEST_PASS")
    val auth = "Basic " + Base64.getEncoder().encodeToString("$user:$pass".toByteArray())

    // ---- 用**单实例** SSLParameters，不要动 JVM 全局属性 ----
    //
    // 这个脚本连的是自签证书的家庭 NAS（IP 直连，证书里没有 IP SAN），
    // 主机名必然不匹配，所以需要关掉端点识别。
    //
    // 但**不能**用 `System.setProperty("jdk.internal.httpclient.disableHostnameVerification", ...)`：
    // 那是 JVM 全局的，设一次影响这个进程里所有 HTTPS 连接。
    // 生产代码（`HttpWebDavClient.kt`）早就不用它了，e2e 也不该用。
    //
    // 注意：这样关掉主机名校验后，证书链仍然校验。
    // 如果 NAS 用的是完全自签（不在信任库），还需要额外信任它——
    // 那属于 e2e 的环境配置，见 `VAULT_TEST_TRUSTSTORE`。
    val sslParams = javax.net.ssl.SSLParameters().apply {
        endpointIdentificationAlgorithm = null
    }

    val clientBuilder = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .sslParameters(sslParams)

    // 可选：如果提供了测试用 TrustStore，就用它（应对完全自签的证书）
    System.getenv("VAULT_TEST_TRUSTSTORE")?.takeIf { it.isNotBlank() }?.let { path ->
        val ts = java.security.KeyStore.getInstance(java.io.File(path), null)
        val tmf = javax.net.ssl.TrustManagerFactory.getInstance(
            javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()
        ).apply { init(ts) }
        val ctx = javax.net.ssl.SSLContext.getInstance("TLS").apply {
            init(null, tmf.trustManagers, null)
        }
        clientBuilder.sslContext(ctx)
    }

    val client = clientBuilder.build()

    fun show(label: String, req: HttpRequest) {
        println("--- $label ---")
        println("  ${req.method()} ${req.uri()}")
        req.headers().map().forEach { (k, v) ->
            val val2 = if (k.equals("Authorization", true)) "<隐藏>" else v.joinToString(",")
            println("  $k: $val2")
        }
    }

    // 1) 只带 Authorization 的 PUT
    val body = "hello".toByteArray()
    val req1 = HttpRequest.newBuilder(URI.create("$base/diagA.txt"))
        .timeout(Duration.ofSeconds(30))
        .header("Authorization", auth)
        .header("User-Agent", "vault-sync/1.0")
        .PUT(HttpRequest.BodyPublishers.ofByteArray(body))
        .build()
    show("方案1：Authorization + User-Agent", req1)
    val r1 = runCatching { client.send(req1, HttpResponse.BodyHandlers.ofString()) }
    r1.onSuccess {
        println("  → HTTP ${it.statusCode()}")
        println("  响应头: ${it.headers().map().entries.joinToString { e -> e.key + "=" + e.value.joinToString(",") }}")
        println("  响应体: ${it.body().take(500)}")
    }.onFailure { println("  → 异常: ${it::class.simpleName}: ${it.message}") }

    // 2) 带 Content-Type
    val req2 = HttpRequest.newBuilder(URI.create("$base/diagB.txt"))
        .timeout(Duration.ofSeconds(30))
        .header("Authorization", auth)
        .header("User-Agent", "vault-sync/1.0")
        .header("Content-Type", "application/octet-stream")
        .PUT(HttpRequest.BodyPublishers.ofByteArray(body))
        .build()
    show("方案2：再加 Content-Type", req2)
    val r2 = runCatching { client.send(req2, HttpResponse.BodyHandlers.ofString()) }
    r2.onSuccess {
        println("  → HTTP ${it.statusCode()}")
        println("  响应体: ${it.body().take(300)}")
    }.onFailure { println("  → 异常: ${it::class.simpleName}: ${it.message}") }

    // 3) 用 curl 的 User-Agent
    val req3 = HttpRequest.newBuilder(URI.create("$base/diagC.txt"))
        .timeout(Duration.ofSeconds(30))
        .header("Authorization", auth)
        .header("User-Agent", "curl/8.4.0")
        .PUT(HttpRequest.BodyPublishers.ofByteArray(body))
        .build()
    show("方案3：curl 的 UA", req3)
    val r3 = runCatching { client.send(req3, HttpResponse.BodyHandlers.ofString()) }
    r3.onSuccess { println("  → HTTP ${it.statusCode()}  响应体: ${it.body().take(200)}") }
        .onFailure { println("  → 异常: ${it.message}") }

    // 4) 不带任何 header（用 Authenticator）
    val client2 = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .authenticator(object : java.net.Authenticator() {
            override fun getPasswordAuthentication(): java.net.PasswordAuthentication =
                java.net.PasswordAuthentication(user, pass.toCharArray())
        })
        .build()
    val req4 = HttpRequest.newBuilder(URI.create("$base/diagD.txt"))
        .timeout(Duration.ofSeconds(30))
        .PUT(HttpRequest.BodyPublishers.ofByteArray(body))
        .build()
    show("方案4：Authenticator 而非手动 header", req4)
    val r4 = runCatching { client2.send(req4, HttpResponse.BodyHandlers.ofString()) }
    r4.onSuccess { println("  → HTTP ${it.statusCode()}  响应体: ${it.body().take(200)}") }
        .onFailure { println("  → 异常: ${it.message}") }

    println("\n=== 清理 ===")
    listOf("diagA.txt", "diagB.txt", "diagC.txt", "diagD.txt").forEach { f ->
        val d = HttpRequest.newBuilder(URI.create("$base/$f"))
            .header("Authorization", auth).DELETE().build()
        runCatching { client.send(d, HttpResponse.BodyHandlers.discarding()) }
    }
    println("已清理")
}
