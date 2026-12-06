package app.mybooks.downloads.audible

import org.junit.Assert.*
import org.junit.Test

class NativeAudioPolicyTest {
    private val id = "c3a154be-4fe2-4f41-b24f-b485c0a85182"

    @Test fun opaquePackageUriRoundTripsOnlyCanonicalJobIdentity() {
        assertEquals(id, NativeAudioPolicy.jobId(id.uppercase()))
        assertEquals(id, NativeAudioPolicy.id(NativeAudioPolicy.uri(id)))
        assertEquals("audible-offline://$id", NativeAudioPolicy.uri(id))
    }

    @Test fun pathsQueriesCredentialsAndOtherSchemesCannotAddressPackages() {
        for (uri in listOf("audible-offline://$id/", "audible-offline://$id/../other", "audible-offline://$id?token=secret",
            "audible-offline://$id#fragment", "audible-offline://user@$id", "audible-offline://$id:443",
            "file:///$id", "https://$id", "audible-offline://../other", "audible-offline://%2e%2e", "audible-offline:")) {
            assertNull(uri, NativeAudioPolicy.id(uri))
        }
        for (value in listOf("../outside", "$id/../../outside", "", "$id.pending-other", "$id%2fother")) {
            assertThrows(IllegalArgumentException::class.java) { NativeAudioPolicy.jobId(value) }
        }
    }

    @Test fun protectedDownloadsNeedHttpsWithoutPrivateOrCredentialEndpoints() {
        assertEquals("https://cdn.example.org/audio.mp4?token=x", NativeAudioPolicy.https("https://cdn.example.org/audio.mp4?token=x"))
        for (url in listOf("http://cdn.example.org/audio", "https://user:pass@cdn.example.org/audio",
            "https://127.0.0.1/audio", "https://localhost/audio", "https://[::1]/audio", "https://cdn.example.org:444/audio",
            "https://cdn.example.org/audio#fragment", "file:///tmp/audio")) {
            assertThrows(NativeAudioUnsupported::class.java) { NativeAudioPolicy.https(url) }
        }
    }

    @Test fun ordinaryAacConfigReportsLcInsteadOfTrustingTheManifestLabel() {
        assertEquals(2, NativeAudioPolicy.audioObjectType(byteArrayOf(0x13, 0x90.toByte())))
    }

    @Test fun escapedAudioObjectTypeReportsActualXhe42() {
        // Five-bit escape 11111, followed by six-bit extension 001010: 32 + 10 = 42.
        assertEquals(42, NativeAudioPolicy.audioObjectType(byteArrayOf(0xf9.toByte(), 0x40)))
    }

    @Test fun truncatedAudioObjectTypeDoesNotInventACodec() {
        assertNull(NativeAudioPolicy.audioObjectType(byteArrayOf()))
        assertNull(NativeAudioPolicy.audioObjectType(byteArrayOf(0)))
        assertNull(NativeAudioPolicy.audioObjectType(byteArrayOf(0xf9.toByte())))
    }

    @Test fun defaultManifestBaseUrlIsNotMistakenForAnAudioFile() {
        val manifest = "https://cdn.example.org/manifest.mpd?token=one"
        assertNull(NativeAudioPolicy.singleFileUrl(manifest, manifest))
        assertNull(NativeAudioPolicy.singleFileUrl("https://cdn.example.org:443/manifest.mpd",
            "https://CDN.EXAMPLE.ORG/manifest.mpd"))
        assertEquals("https://cdn.example.org/audio.mp4?token=one",
            NativeAudioPolicy.singleFileUrl(manifest, "https://cdn.example.org/audio.mp4?token=one"))
        assertNull(NativeAudioPolicy.singleFileUrl(manifest, "http://cdn.example.org/audio.mp4"))
    }

    @Test fun onlyXheOffersJustifyReplacingThePortableLegacyPath() {
        assertTrue(NativeAudioPolicy.eligible("mp4a.40.42", 44_100))
        assertTrue(NativeAudioPolicy.eligible(" mp4a.40.42 ", 22_050))
        assertFalse(NativeAudioPolicy.eligible("mp4a.40.2", 44_100))
        assertFalse(NativeAudioPolicy.eligible("mp4a.40.2", 22_050))
        assertFalse(NativeAudioPolicy.eligible("ec+3", 48_000))
        assertFalse(NativeAudioPolicy.eligible(null, 48_000))
    }

    @Test fun drmOnlyModeAcceptsWidevineAacLcAlongsideXhe() {
        assertTrue(NativeAudioPolicy.eligible("mp4a.40.2", 44_100, allowAacLc = true, allowXhe = true))
        assertTrue(NativeAudioPolicy.eligible("mp4a.40.2", 22_050, allowAacLc = true, allowXhe = false))
        assertFalse(NativeAudioPolicy.eligible("mp4a.40.42", 44_100, allowAacLc = true, allowXhe = false))
        assertTrue(NativeAudioPolicy.decodedAudioAllowed(42))
        assertFalse(NativeAudioPolicy.decodedAudioAllowed(2))
        assertTrue(NativeAudioPolicy.decodedAudioAllowed(2, allowAacLc = true, allowXhe = false))
        assertFalse(NativeAudioPolicy.decodedAudioAllowed(42, allowAacLc = true, allowXhe = false))
    }
}
