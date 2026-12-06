package app.mybooks.sources

/** All source failures. Messages are user-presentable; [cause] carries technical detail. */
sealed class SourceException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** The package JSON was rejected at install time. */
    class InvalidPackage(val reason: String) : SourceException("Invalid source package: $reason")

    class SourceNotFound(val sourceId: String) : SourceException("No installed source with id '$sourceId'")

    class ProtectedSource(val sourceId: String) : SourceException("Built-in source '$sourceId' cannot be replaced or removed")

    class InvalidQuery(reason: String) : SourceException(reason)

    class Unsupported(val sourceId: String, val capability: String) :
        SourceException("Source '$sourceId' does not support $capability")

    /** Temporary network failure: offline, DNS, timeout, TLS. Retrying later may work. */
    class Network(cause: Throwable) : SourceException("Network error: ${cause.message ?: cause.javaClass.simpleName}", cause)

    class RateLimited(val retryAfterSeconds: Int?) :
        SourceException("The source is rate limiting requests" + (retryAfterSeconds?.let { "; retry in ${it}s" } ?: ""))

    class AuthRequired(val httpStatus: Int) : SourceException("The source requires authentication (HTTP $httpStatus)")

    class BadStatus(val httpStatus: Int) : SourceException("The source returned HTTP $httpStatus")

    /** Reply was not what the source contract says (not JSON, wrong shape, too large, disallowed redirect). */
    class SourceChanged(reason: String, cause: Throwable? = null) : SourceException("Unexpected source response: $reason", cause)
}
