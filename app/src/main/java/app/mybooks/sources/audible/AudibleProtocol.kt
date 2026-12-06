package app.mybooks.sources.audible

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** One-time PKCE login attempt. Lives in memory only; consumed by exactly one completeLogin call. */
internal class PendingLogin(
    val market: AudibleMarket, val verifier: String, val serial: String,
    val profile: AudibleProfile = AudibleProfile.IPHONE,
)

internal object AudibleProtocol {
    const val DEVICE_TYPE = "A2CZJZGLK2JJVM"
    const val ANDROID_DEVICE_TYPE = "A10KISP2GWF0E4"
    const val ANDROID_APP_NAME = "com.audible.application"
    const val ANDROID_APP_VERSION = "2090263407"
    private const val ANDROID_SOFTWARE_VERSION = "130050002"
    const val APP_VERSION = "3.56.2"
    // Match the iPhone registration, as in Oahu's September 2026 client update.
    const val API_USER_AGENT = "Audible/3.56.2 (iPhone; iOS 15.0.0; Scale/3.00)"
    private const val CALLBACK_PATH = "/ap/maplanding"
    private const val CODE_PARAM = "openid.oa2.authorization_code"
    private val rng = SecureRandom()
    private val b64url = Base64.getUrlEncoder().withoutPadding()

    fun newVerifier(random: SecureRandom = rng): String =
        ByteArray(32).also(random::nextBytes).let(b64url::encodeToString)

    fun challenge(verifier: String): String =
        b64url.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    /** iPhone: 32 uppercase hex chars (a GUID without dashes). */
    fun newSerial(random: SecureRandom = rng): String =
        ByteArray(16).also(random::nextBytes).joinToString("") { "%02X".format(it) }

    /** Android: 10 random bytes as 20 lowercase hex chars (the change Libation's fix hinges on). */
    fun newSerial(profile: AudibleProfile, random: SecureRandom = rng): String = when (profile) {
        AudibleProfile.IPHONE -> newSerial(random)
        AudibleProfile.ANDROID -> ByteArray(10).also(random::nextBytes).joinToString("") { "%02x".format(it) }
    }

    fun newRequestId(): String = ByteArray(20).also(rng::nextBytes).joinToString("") { "%02X".format(it) }

    /** Hex of "<serial>#<device type>", as the registration endpoint expects. */
    fun clientId(serial: String, profile: AudibleProfile = AudibleProfile.IPHONE): String =
        "$serial#${profile.deviceType}".toByteArray(Charsets.US_ASCII).joinToString("") { "%02x".format(it) }

    /** Host that serves the sign-in page and, for the iPhone profile, the callback. */
    fun callbackHost(market: AudibleMarket, profile: AudibleProfile): String = when (profile) {
        AudibleProfile.IPHONE -> market.loginHost
        // Upstream: the Android app's return_to is always www.audible.<tld>.
        AudibleProfile.ANDROID -> market.storeHost
    }

    /** Hosts the sign-in WebView may visit (exact match), per profile. */
    fun allowedLoginHosts(market: AudibleMarket, profile: AudibleProfile): Set<String> =
        linkedSetOf(market.loginHost, callbackHost(market, profile))

    fun loginUrl(market: AudibleMarket, verifier: String, serial: String, profile: AudibleProfile = AudibleProfile.IPHONE): HttpUrl {
        val android = profile == AudibleProfile.ANDROID
        val identifierSelect = "http://specs.openid.net/auth/2.0/identifier_select"
        val b = HttpUrl.Builder().scheme("https").host(market.loginHost).addPathSegments("ap/signin")
        listOf(
            "openid.oa2.response_type" to "code",
            "openid.oa2.code_challenge_method" to "S256",
            "openid.oa2.code_challenge" to challenge(verifier),
            "openid.return_to" to "https://${callbackHost(market, profile)}$CALLBACK_PATH",
            "openid.assoc_handle" to if (android) "amzn_audible_android_aui_${market.countryCode}" else "amzn_audible_ios_${market.countryCode}",
            "openid.identity" to identifierSelect,
            "pageId" to if (android) "amzn_audible_android_aui_v2_dark_${market.countryCode}" else "amzn_audible_ios",
            "accountStatusPolicy" to "P1",
            "openid.claimed_id" to identifierSelect,
            "openid.mode" to "checkid_setup",
            "openid.ns.oa2" to "http://www.amazon.com/ap/ext/oauth/2",
            "openid.oa2.client_id" to "device:${clientId(serial, profile)}",
            "openid.ns.pape" to "http://specs.openid.net/extensions/pape/1.0",
            "marketPlaceId" to market.marketplaceId,
            "openid.oa2.scope" to "device_auth_access",
            (if (android) "disableLoginPrepopulate" to "1" else "forceMobileLayout" to "true"),
            "openid.ns" to "http://specs.openid.net/auth/2.0",
            "openid.pape.max_auth_age" to "0",
        ).forEach { (k, v) -> b.addQueryParameter(k, v) }
        return b.build()
    }

    /**
     * Accepts only `https://<profile callback host>/ap/maplanding?...authorization_code=<code>` (www.amazon.<domain> for
     * iPhone, www.audible.<domain> for Android) with no userinfo, default port and exactly one non-empty code.
     */
    fun extractCode(market: AudibleMarket, callbackUrl: String, profile: AudibleProfile = AudibleProfile.IPHONE): String {
        val url = callbackUrl.trim().toHttpUrlOrNull()
        if (url == null || url.scheme != "https" || url.host != callbackHost(market, profile) || url.port != 443 ||
            url.encodedUsername.isNotEmpty() || url.encodedPassword.isNotEmpty() || url.encodedPath != CALLBACK_PATH
        ) throw AudibleLoginException(AudibleLoginException.Reason.INVALID_CALLBACK)
        val codes = url.queryParameterValues(CODE_PARAM)
        val code = codes.singleOrNull()
        if (code.isNullOrBlank() || code.length > 2048 || code.any { it.isISOControl() })
            throw AudibleLoginException(AudibleLoginException.Reason.MISSING_CODE)
        return code
    }

    /** `app_name` / `app_version` the token refresh reports for a stored registration's device type. */
    fun refreshApp(deviceType: String?): Pair<String, String> = when (AudibleProfile.forDeviceType(deviceType)) {
        AudibleProfile.IPHONE -> "Audible" to APP_VERSION
        AudibleProfile.ANDROID -> ANDROID_APP_NAME to ANDROID_APP_VERSION
    }

    /** Local environment the Android frc blob reports. Caller-supplied so this object stays pure. */
    class FrcEnvironment(val timeZone: String, val ipAddress: String)

    /** C# `TimeSpan` `hh\:mm` formatting as AudibleApi does it: a `-` for negative offsets, no `+`. */
    fun formatOffset(totalSeconds: Int): String {
        val abs = kotlin.math.abs(totalSeconds)
        return (if (totalSeconds < 0) "-" else "") + "%02d:%02d".format(abs / 3600, abs % 3600 / 60)
    }

    /**
     * The body for `POST auth/register`. iPhone is the original mkb79 body (no frc, no device_metadata); Android follows
     * AudibleApi `OAuth2.GetRegistrationBody` for `CurrentAndroid`, including `user_context_map.frc`.
     * [device] and [env] are only read for Android.
     */
    fun registrationBody(
        profile: AudibleProfile, market: AudibleMarket, serial: String, verifier: String, code: String,
        device: AudibleDeviceMetadata, env: FrcEnvironment, random: SecureRandom = rng,
    ): JSONObject {
        val android = profile == AudibleProfile.ANDROID
        val auth = JSONObject()
            .put("client_id", clientId(serial, profile)).put("authorization_code", code)
            .put("code_verifier", verifier).put("code_algorithm", "SHA-256").put("client_domain", "DeviceLegacy")
        val body = JSONObject()
            .put("requested_token_type", JSONArray(listOf("bearer", "mac_dms", "website_cookies", "store_authentication_cookie")))
            .put("cookies", JSONObject().put("website_cookies", JSONArray()).put("domain", if (android) market.loginHost else ".amazon.${market.domain}"))
            .put("auth_data", auth)
            .put("requested_extensions", JSONArray(listOf("device_info", "customer_info")))
        if (!android) {
            return body.put("registration_data", JSONObject()
                .put("domain", "Device").put("app_version", APP_VERSION).put("device_serial", serial)
                .put("device_type", DEVICE_TYPE)
                .put("device_name", "%FIRST_NAME%%FIRST_NAME_POSSESSIVE_STRING%%DUPE_STRATEGY_1ST%Audible for iPhone")
                .put("os_version", "15.0.0").put("software_version", "35602678")
                .put("device_model", "iPhone").put("app_name", "Audible"))
        }
        auth.put("use_global_authentication", "true")
        return body
            .put("user_context_map", JSONObject().put("frc", encodeFrc(serial, androidFrcJson(market, serial, device, env), random)))
            .put("registration_data", JSONObject()
                .put("domain", "DeviceLegacy").put("device_type", ANDROID_DEVICE_TYPE).put("device_serial", serial)
                .put("app_name", ANDROID_APP_NAME).put("app_version", ANDROID_APP_VERSION)
                .put("device_model", device.model).put("os_version", device.fingerprint)
                .put("software_version", ANDROID_SOFTWARE_VERSION)
                .put("device_name", "%FIRST_NAME%%FIRST_NAME_POSSESSIVE_STRING%%DUPE_STRATEGY_1ST%Audible for Android"))
            .put("device_metadata", JSONObject()
                .put("device_os_family", "android").put("device_type", ANDROID_DEVICE_TYPE).put("device_serial", serial)
                .put("manufacturer", device.manufacturer).put("model", device.model)
                .put("os_version", device.sdkLevel).put("product", device.product))
    }

    /** AudibleApi `create_android_frc_cookie` device info, in upstream field order. Contains the serial; never log it. */
    internal fun androidFrcJson(market: AudibleMarket, serial: String, device: AudibleDeviceMetadata, env: FrcEnvironment): String =
        listOf(
            "ApplicationName" to ANDROID_APP_NAME, "ApplicationVersion" to ANDROID_APP_VERSION,
            "DeviceOSVersion" to device.fingerprint, "DeviceName" to device.frcDeviceName,
            "ScreenWidthPixels" to device.screenWidthPixels, "ThirdPartyDeviceId" to serial, "FirstPartyDeviceId" to serial,
            "ScreenHeightPixels" to device.screenHeightPixels, "DeviceLanguage" to market.language,
            "TimeZone" to env.timeZone, "Carrier" to "T-Mobile", "IpAddress" to env.ipAddress,
        ).joinToString(",", "{", "}") { (k, v) -> "${JSONObject.quote(k)}:${JSONObject.quote(v)}" }

    /**
     * AudibleApi `FrcEncoder.Encode`: base64 of `0x00 | HMAC-SHA256(iv|data)[0..8] | iv | AES-128-CBC(gzip(json))`.
     * Both keys are PBKDF2-HMAC-SHA1(serial, 1000 iterations, 16 bytes) with salts `HmacSHA256` and `AES/CBC/PKCS7Padding`.
     */
    internal fun encodeFrc(serial: String, json: String, random: SecureRandom = rng): String {
        val gz = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(json.toByteArray(Charsets.UTF_8)) } }.toByteArray()
        val iv = ByteArray(16).also(random::nextBytes)
        val aes = Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(frcKey(serial, "AES/CBC/PKCS7Padding"), "AES"), IvParameterSpec(iv))
        }.doFinal(gz)
        val sig = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(frcKey(serial, "HmacSHA256"), "HmacSHA256")) }
            .doFinal(iv + aes).copyOf(8)
        return Base64.getEncoder().encodeToString(byteArrayOf(0) + sig + iv + aes)
    }

    private fun frcKey(serial: String, salt: String): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
            .generateSecret(PBEKeySpec(serial.toCharArray(), salt.toByteArray(Charsets.UTF_8), 1000, 128)).encoded

    /** Request text signed by the device key: `METHOD\nPATH?QUERY\nDATE\nBODY\nADP_TOKEN`. */
    fun signedHeaders(
        method: String, pathAndQuery: String, body: String, creds: AudibleCredentials, now: Instant,
    ): Map<String, String> {
        val date = DATE_FORMAT.format(now)
        val data = "$method\n$pathAndQuery\n$date\n$body\n${creds.adpToken}"
        val sig = Signature.getInstance("SHA256withRSA").run {
            initSign(parsePrivateKey(creds.devicePrivateKey))
            update(data.toByteArray(Charsets.UTF_8))
            sign()
        }
        return mapOf(
            "x-adp-token" to creds.adpToken,
            "x-adp-alg" to "SHA256withRSA:1.0",
            "x-adp-signature" to "${Base64.getEncoder().encodeToString(sig)}:$date",
        )
    }

    private val DATE_FORMAT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC)

    /** Accepts PKCS#8 and PKCS#1 ("RSA PRIVATE KEY") PEM; the JCA only reads PKCS#8, so PKCS#1 is wrapped. */
    fun parsePrivateKey(pem: String): PrivateKey {
        val pkcs1 = pem.contains("BEGIN RSA PRIVATE KEY")
        val der = Base64.getMimeDecoder().decode(pem.lines().filterNot { it.startsWith("-----") }.joinToString(""))
        val pkcs8 = if (pkcs1) wrapPkcs1(der) else der
        return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(pkcs8))
    }

    private fun derLen(n: Int): ByteArray = when {
        n < 0x80 -> byteArrayOf(n.toByte())
        n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
        else -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
    }

    private fun wrapPkcs1(pkcs1: ByteArray): ByteArray {
        val version = byteArrayOf(0x02, 0x01, 0x00)
        // AlgorithmIdentifier { rsaEncryption 1.2.840.113549.1.1.1, NULL }
        val alg = byteArrayOf(
            0x30, 0x0d, 0x06, 0x09, 0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 0x01, 0x01, 0x01, 0x05, 0x00,
        )
        val octet = byteArrayOf(0x04) + derLen(pkcs1.size) + pkcs1
        val inner = version + alg + octet
        return byteArrayOf(0x30) + derLen(inner.size) + inner
    }
}
