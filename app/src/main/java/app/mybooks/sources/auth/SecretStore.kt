package app.mybooks.sources.auth

/** Provider-scoped secrets. Implementations must not log values. */
interface SecretStore {
    fun read(key: String): String?
    fun write(key: String, value: String)
    fun delete(key: String)
}
