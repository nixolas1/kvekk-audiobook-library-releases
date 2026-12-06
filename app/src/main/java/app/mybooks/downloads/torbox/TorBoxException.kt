package app.mybooks.downloads.torbox

/**
 * Failures from [TorBoxClient]. Messages are fixed strings: they never contain the API key,
 * a response body, or a URL, so they are safe to log and show. [code] is TorBox's own error
 * code (e.g. `ACTIVE_LIMIT`) when it matched `[A-Z0-9_]{3,40}`, otherwise null.
 */
sealed class TorBoxException(message: String, val code: String? = null) : Exception(message) {
    /** No usable API key is stored. */
    class NotSignedIn : TorBoxException("TorBox is not signed in.")

    /** TorBox rejected the key. [keyCleared] is true when a stored key was removed because of it. */
    class Auth(val keyCleared: Boolean = false, code: String? = null) :
        TorBoxException("TorBox rejected the API key.", code)

    class RateLimited(val retryAfterSeconds: Int?, code: String? = null) :
        TorBoxException("TorBox is rate limiting requests. Try again later.", code)

    /** Plan, monthly, cooldown or active-slot limit, or a torrent too large for the plan. */
    class LimitReached(code: String? = null) : TorBoxException("A TorBox account limit was reached.", code)

    /** The torrent was queued (no active slot); it has no torrent id yet. */
    class Queued : TorBoxException("TorBox queued the torrent because no download slot is free.")

    /** The account/plan may not use this feature (not a bad key). */
    class PlanRestricted(code: String? = null) : TorBoxException("The TorBox plan does not allow this.", code)

    class NotFound(code: String? = null) : TorBoxException("TorBox could not find that item.", code)

    /** Any other 4xx / `success:false` answer. */
    class Rejected(code: String? = null) : TorBoxException("TorBox rejected the request.", code)

    class Server : TorBoxException("TorBox had a server error.")
    class Network : TorBoxException("Could not reach TorBox.")
    class InvalidResponse(reason: String = "unexpected response") :
        TorBoxException("TorBox sent an unusable response ($reason).")

    class InvalidArgument(reason: String) : TorBoxException(reason)

    /** The link TorBox returned failed structural checks. */
    class UnsafeUrl : TorBoxException("TorBox returned a link that is not a safe https URL.")
}
