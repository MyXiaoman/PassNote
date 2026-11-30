package vault.sync

/**
 * WebDAV 服务器返回的错误。
 *
 * [status] 是 HTTP 状态码；网络层失败（连不上、超时）时用 [NETWORK_ERROR]。
 */
class WebDavException(
    val status: Int,
    message: String,
    cause: Throwable? = null,
) : Exception("[$status] $message", cause) {

    /** 资源被锁（别人正在写）。语义上要「等一会儿再试」。 */
    val isLocked: Boolean get() = status == 423

    /** 资源不存在。 */
    val isNotFound: Boolean get() = status == 404

    /** 前置条件失败（如果哪天服务器支持了条件请求，这个会用来表达）。 */
    val isPreconditionFailed: Boolean get() = status == 412

    /** 认证失败。重试没意义。 */
    val isUnauthorized: Boolean get() = status == 401 || status == 403

    override fun toString(): String = "WebDavException(${message})"

    companion object {
        const val NETWORK_ERROR = -1
    }
}
