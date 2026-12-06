package app.mybooks.sources.audible

/** An Audible storefront. [domain] is the TLD suffix shared by amazon.* and audible.* hosts. */
data class AudibleMarket(
    val id: String,
    val label: String,
    internal val domain: String,
    internal val countryCode: String,
    internal val marketplaceId: String,
    /** Locale tag the Android app reports in its frc device info (AudibleApi `Localization`). */
    internal val language: String = "en-US",
) {
    internal val loginHost get() = "www.amazon.$domain"
    internal val storeHost get() = "www.audible.$domain"
}

/** Markets verified against the reference library's locale table (see docs/development/audible-source.md). */
object AudibleMarkets {
    val US = AudibleMarket("us", "Audible.com (United States)", "com", "us", "AF2M0KC94RCEA")
    val UK = AudibleMarket("uk", "Audible.co.uk (United Kingdom)", "co.uk", "uk", "A2I9A3Q2GNFNGQ", "en-GB")
    val DE = AudibleMarket("de", "Audible.de (Deutschland)", "de", "de", "AN7V1F1VY261K", "de-DE")
    val CA = AudibleMarket("ca", "Audible.ca (Canada)", "ca", "ca", "A2CQZ5RBY40XE", "en-CA")
    val BR = AudibleMarket("br", "Audible.com.br (Brasil)", "com.br", "br", "A10J1VAYUDTYRN", "pt-BR")
    val FR = AudibleMarket("fr", "Audible.fr (France)", "fr", "fr", "A2728XDNODOQ8T", "fr-FR")
    val IT = AudibleMarket("it", "Audible.it (Italia)", "it", "it", "A2N7FU2W2BU2ZC", "it-IT")
    val ES = AudibleMarket("es", "Audible.es (España)", "es", "es", "ALMIKO4SZCSAR", "es-ES")
    val AU = AudibleMarket("au", "Audible.com.au (Australia)", "com.au", "au", "AN7EY7DTAW63G", "en-AU")
    val IN = AudibleMarket("in", "Audible.in (India)", "in", "in", "AJO3FBRUE6J4S", "en-IN")
    val JP = AudibleMarket("jp", "Audible.co.jp (日本)", "co.jp", "jp", "A1QAP3MOU4173J", "ja-JP")

    // Keep the existing choices and saved IDs stable; each entry is a distinct Audible storefront.
    val all: List<AudibleMarket> = listOf(US, UK, DE, CA, BR, FR, IT, ES, AU, IN, JP)
    fun byId(id: String): AudibleMarket? = all.firstOrNull { it.id == id }
}

/**
 * Which device the app registers as. Existing registrations are never converted; a profile applies to one new sign-in.
 * New sign-ins use [ANDROID] (Libation's CurrentAndroid recipe, AudibleApi `95e1989`).
 * [IPHONE] remains an alternate method and the fallback for legacy stored registrations.
 */
enum class AudibleProfile(val id: String, internal val deviceType: String) {
    IPHONE("iphone", "A2CZJZGLK2JJVM"),
    ANDROID("android", "A10KISP2GWF0E4");

    companion object {
        val DEFAULT_SIGN_IN = ANDROID
        fun byId(id: String): AudibleProfile? = entries.firstOrNull { it.id == id }

        /** Profile of a stored registration; unknown or missing types (sign-ins saved before types were kept) are iPhone. */
        internal fun forDeviceType(deviceType: String?): AudibleProfile = entries.firstOrNull { it.deviceType == deviceType } ?: IPHONE
    }
}

/**
 * Device fields the Android registration reports. Supplied from outside [AudibleProtocol], which stays pure and
 * JVM-testable: [fromBuild] maps `android.os.Build` values and [UPSTREAM_EMULATOR] is the literal upstream recipe.
 * Values upstream writes with a literal backslash before each slash are stored that way here.
 */
internal data class AudibleDeviceMetadata(
    /** `registration_data.os_version`: the build fingerprint, each `/` written as `\/`. */
    val fingerprint: String,
    /** `device_metadata.os_version`: the SDK level. */
    val sdkLevel: String,
    val model: String,
    val manufacturer: String,
    val product: String,
    /** frc `DeviceName`: `<hardware>\/<manufacturer>\/<model>`. */
    val frcDeviceName: String,
    val screenWidthPixels: String = "1080",
    val screenHeightPixels: String = "2400",
) {
    companion object {
        private fun esc(s: String) = s.replace("/", "\\/")

        val UPSTREAM_EMULATOR = AudibleDeviceMetadata(
            fingerprint = "google\\/raven\\/raven:14\\/UPB5.230623.003\\/10615560:user\\/release-keys", sdkLevel = "34",
            model = "sdk_gphone64_x86_64", manufacturer = "Google", product = "sdk_gphone64_x86_64",
            frcDeviceName = "ranchu\\/Google\\/sdk_gphone64_x86_64",
        )

        fun fromBuild(fingerprint: String, sdkInt: Int, model: String, manufacturer: String, product: String, hardware: String) =
            AudibleDeviceMetadata(esc(fingerprint), sdkInt.toString(), model, manufacturer, product, esc("$hardware/$manufacturer/$model"))
    }
}

/**
 * What the parent UI must open: [url] in a WebView restricted to [allowedLoginHosts] (exact host match).
 * [callbackHost] is the only host whose `/ap/maplanding` navigation is the sign-in result.
 */
data class AudibleLoginRequest(val url: String, val allowedLoginHosts: Set<String>, val callbackHost: String = allowedLoginHosts.first())

/** Safe, user-presentable login failures. Messages never contain codes, tokens, URLs or response bodies. */
class AudibleLoginException(val reason: Reason) : Exception(reason.message) {
    enum class Reason(val message: String) {
        NO_SESSION("No sign-in is in progress. Start sign-in again."),
        INVALID_CALLBACK("The sign-in result was not the expected Audible response."),
        MISSING_CODE("Audible did not return an authorization code."),
        REJECTED("Audible rejected the device registration. Start sign-in again."),
        BAD_RESPONSE("Audible returned an unexpected registration response."),
    }
}

/** Persisted (via SecretStore) device registration. Never logged; [toString] is redacted. */
internal data class AudibleCredentials(
    val marketId: String,
    val adpToken: String,
    val devicePrivateKey: String,
    val accessToken: String,
    val refreshToken: String,
    val expiresAtEpochSec: Long,
    /** Device serial and customer id from the registration reply. Null for sign-ins stored before download support. */
    val deviceSerial: String? = null,
    val customerId: String? = null,
    val deviceType: String? = null,
) {
    override fun toString() = "AudibleCredentials(market=$marketId, ***)"
}

/**
 * Transient result of [AudibleSource.requestDownload]. Holds a signed, short-lived content URL and the AAXC key
 * and IV, so it must never be logged or persisted unencrypted. [toString] is redacted.
 */
data class AudibleDownload(
    val url: String,
    val keyHex: String,
    val ivHex: String,
    val suggestedFilename: String,
    val durationMs: Long?,
    /** Classic AAX account activation; mutually exclusive with AAXC key/IV. */
    val activationBytes: String? = null,
) {
    override fun toString() = "AudibleDownload(file=$suggestedFilename, ***)"
}

/** Safe, user-presentable download failures. Messages never contain URLs, tokens, keys or response bodies. */
class AudibleDownloadException(val reason: Reason) : Exception(reason.message) {
    enum class Reason(val message: String) {
        INVALID_ID("This title has no valid Audible ID."),
        SIGN_IN_REQUIRED("Sign in to Audible to download this title."),
        RESIGN_IN_REQUIRED("Audible downloads need a one-time fresh sign-in. Sign out of Audible, then sign in again."),
        NOT_OWNED("Audible did not grant a download licence for this title. It may not be in your library."),
        LICENSE_DENIED("Audible denied the download licence for this title."),
        THROTTLED("Audible refused this app's download request (CustomerThrottled). The official app may still work. Try reconnecting Audible in Sources or retry later; Audible gives no reset time."),
        NO_CONTENT_URL("Audible did not provide a download address for this title."),
        BAD_VOUCHER("Audible returned a licence this app could not read."),
        BAD_URL("Audible returned a download address this app does not trust."),
        AAX_UNAVAILABLE("Audible refused the standard download and its older service could not serve this title. Try the Android sign-in option in Sources."),
    }
}
