package app.mybooks.updates

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class AppUpdateTest {
    private fun manifest(code: Int = 73, name: String = "2026.11.01.2", repository: String = UpdatePolicy.RELEASE_REPOSITORY) = """
        {"schemaVersion":1,"packageName":"no.nixo.kvekk","versionCode":$code,"versionName":"$name",
        "releaseUrl":"https://github.com/$repository/releases/tag/v$name",
        "apkUrl":"https://github.com/$repository/releases/download/v$name/Kvekk-v$name.apk"}
    """.trimIndent()

    @Test fun newerNumericCodeOffersOfficialUniversalApk() {
        val result = UpdatePolicy.select(manifest(), 72) as UpdateResult.Available
        assertEquals(73, result.manifest.versionCode)
        assertTrue(result.manifest.apkUrl.endsWith("/Kvekk-v2026.11.01.2.apk"))
    }

    @Test fun displayVersionDoesNotDetermineUpgradeOrder() {
        assertTrue(UpdatePolicy.select(manifest(code = 74, name = "0.1"), 73) is UpdateResult.Available)
        assertEquals(UpdateResult.Current, UpdatePolicy.select(manifest(code = 72, name = "9999.9"), 73))
    }

    @Test fun equalAndOlderCodesNeverOfferDowngrade() {
        assertEquals(UpdateResult.Current, UpdatePolicy.select(manifest(code = 72), 72))
        assertEquals(UpdateResult.Current, UpdatePolicy.select(manifest(code = 71), 72))
    }

    @Test fun absentMalformedOrWrongIdentityIsRejected() {
        listOf("", "{}", "not json", manifest().replace("no.nixo.kvekk", "other.app"),
            manifest().replace("\"schemaVersion\":1", "\"schemaVersion\":2"), manifest(code = 0),
            manifest().replace("\"versionCode\":73", "\"versionCode\":2147483648"),
            manifest().replace("\"versionCode\":73", "\"versionCode\":73.5"))
            .forEach { assertEquals(it, UpdateResult.InvalidRelease, UpdatePolicy.select(it, 72)) }
    }

    @Test fun unsafeOrMismatchedUrlsAreRejected() {
        listOf(
            "https://github.com/${UpdatePolicy.RELEASE_REPOSITORY}/releases/download/v2026.11.01.2/Kvekk-v2026.11.01.2.apk" to
                "https://evil.test/update.apk",
            "github.com" to "github.com.evil.test", "https://" to "http://",
            "github.com/" to "github.com:444/", "github.com/" to "user@github.com/",
            UpdatePolicy.RELEASE_REPOSITORY to "someone/kvekk", ".apk\"" to ".apk?token=secret\"",
            ".apk\"" to ".apk#fragment\"", "Kvekk-v" to "AnotherApp-v",
            "/tag/v" to "/tag/other-v",
        ).forEach { (old, new) ->
            assertEquals(new, UpdateResult.InvalidRelease, UpdatePolicy.select(manifest().replace(old, new), 72))
        }
    }

    @Test fun redirectsRemainWithinTrustedGithubReleaseInfrastructure() {
        assertTrue(UpdatePolicy.allowsManifestRedirect("https://github.com/${UpdatePolicy.RELEASE_REPOSITORY}/releases/download/v2026.11.01.2/update.json"))
        assertTrue(UpdatePolicy.allowsManifestRedirect("https://release-assets.githubusercontent.com/asset?signature=opaque"))
        listOf("http://release-assets.githubusercontent.com/asset", "https://release-assets.githubusercontent.com.evil.test/asset",
            "https://user@release-assets.githubusercontent.com/asset", "https://github.com/other/repo/releases/download/v1/update.json",
            "https://github.com/nixolas1/kvekk/releases/download/v1/unexpected.json", "https://github.com:444/nixolas1/kvekk/releases/download/v1/update.json",
            "https://github.com/nixolas1/kvekk/releases/download/v1/update.json?token=x", "https://example.org/update.json")
            .forEach { assertFalse(it, UpdatePolicy.allowsManifestRedirect(it)) }
    }

    @Test fun transportFollowsCanonicalChain() = runBlocking {
        val canonical = UpdatePolicy.MANIFEST_URL
        val versioned = "https://github.com/${UpdatePolicy.RELEASE_REPOSITORY}/releases/download/v2026.11.01.2/update.json"
        val cdn = "https://release-assets.githubusercontent.com/asset?signature=opaque"
        val seen = mutableListOf<String>()
        val reply = UpdateTransport.fetch { url ->
            seen += url
            when (url) {
                canonical -> UpdateTransport.Reply(302, "", versioned)
                versioned -> UpdateTransport.Reply(302, "", cdn)
                else -> UpdateTransport.Reply(200, manifest(), null)
            }
        }
        assertEquals(listOf(canonical, versioned, cdn), seen)
        assertTrue(UpdatePolicy.select(reply.body, 72) is UpdateResult.Available)
    }

    @Test fun transportRejectsUnsafeRedirectBeforeRequestingIt() = runBlocking {
        val base = "https://github.com/${UpdatePolicy.RELEASE_REPOSITORY}/releases/"
        for (unsafe in listOf("http://github.com/${UpdatePolicy.RELEASE_REPOSITORY}/releases/latest/download/update.json",
            "https://github.com/other/repo/releases/latest/download/update.json", "https://evil.test/update.json",
            base + "latest/download/other.json", base + "download/v1/update.json?token=x", base + "tag/v1/update.json")) {
            var count = 0
            try {
                UpdateTransport.fetch { count++; UpdateTransport.Reply(301, "", unsafe) }
                fail("Untrusted redirect accepted: $unsafe")
            } catch (_: InvalidUpdateResponse) { assertEquals(1, count) }
        }
    }

    @Test fun formerApplicationAndAssetsAreRejected() {
        for (old in listOf(manifest().replace("no.nixo.kvekk", "app.mybooks"),
            manifest().replace("Kvekk-v", "MyAudiobooks-v"), manifest(repository = "nixolas1/kvekk"))) {
            assertEquals(UpdateResult.InvalidRelease, UpdatePolicy.select(old, 72))
        }
    }

    @Test fun httpStatusAndNetworkFailuresHaveDistinctOutcomes() = runBlocking {
        suspend fun response(status: Int) = UpdateChecker { UpdateResponse(status, "") }.check(72)
        assertEquals(UpdateResult.NotPublished, response(404))
        assertEquals(UpdateResult.RateLimited, response(403))
        assertEquals(UpdateResult.RateLimited, response(429))
        assertEquals(UpdateResult.ServiceError, response(503))
        assertEquals(UpdateResult.InvalidRelease, response(200))
        assertEquals(UpdateResult.NetworkError, UpdateChecker { throw IOException() }.check(72))
        assertEquals(UpdateResult.InvalidRelease, UpdateChecker { throw InvalidUpdateResponse() }.check(72))
        assertTrue(UpdateChecker { UpdateResponse(200, manifest()) }.check(72) is UpdateResult.Available)
    }

    @Test fun lifecycleCancellationIsNotTurnedIntoNetworkError() = runBlocking {
        try {
            UpdateChecker { throw CancellationException("screen closed") }.check(72)
            fail("Cancellation must propagate")
        } catch (_: CancellationException) { }
    }
    @Test fun releaseNotesMustBelongToTheValidatedVersionAndRepository() {
        val release = (UpdatePolicy.select(manifest(), 72) as UpdateResult.Available).manifest
        val body = """{"tag_name":"v${release.versionName}","html_url":"${release.releaseUrl}","body":"Real published changes"}"""
        assertEquals("Real published changes", releaseNotesFromTag(body, release))
        assertEquals("", releaseNotesFromTag(body.replace(release.versionName, "other"), release))
        assertEquals("", releaseNotesFromTag(body.replace(UpdatePolicy.RELEASE_REPOSITORY, "someone/other"), release))
        assertEquals("", releaseNotesFromTag("invalid", release))
    }

    @Test fun markdownNotesRetainClaimsWithoutMarkup() {
        assertEquals("Changes\nFixed playback and progress.", plainReleaseNotes("## Changes\n- Fixed **playback** and [progress](https://example.test)."))
    }

    @Test fun optimizedArtifactNeedsSupportedArm64AndFallsBackToUniversal() {
        val base = (UpdatePolicy.select(manifest(), 72) as UpdateResult.Available).manifest
        val universal = UpdateArtifact("universal", base.apkUrl, "a".repeat(64), 100)
        val arm = universal.copy(abi = "arm64-v8a", url = base.apkUrl.removeSuffix(".apk") + "-arm64-v8a.apk")
        val release = base.copy(artifacts = listOf(universal, arm))
        assertEquals(arm, release.artifact(listOf("arm64-v8a", "armeabi-v7a")))
        assertEquals(universal, release.artifact(listOf("x86_64")))
        assertNull(base.copy(artifacts = listOf(arm)).artifact(listOf("x86_64")))
    }

    @Test fun artifactMetadataRejectsWrongOriginHashSizeAndDuplicateAbi() {
        val valid = """{"abi":"universal","url":"https://github.com/${UpdatePolicy.RELEASE_REPOSITORY}/releases/download/v2026.11.01.2/Kvekk-v2026.11.01.2.apk","sha256":"${"a".repeat(64)}","size":100}"""
        fun withAsset(asset: String) = manifest().dropLast(1) + ",\"artifacts\":[$asset]}"
        assertTrue(UpdatePolicy.select(withAsset(valid), 72) is UpdateResult.Available)
        for (asset in listOf(valid.replace("github.com", "evil.test"), valid.replace("a".repeat(64), "bad"),
            valid.replace("100", "0"), valid.replace("100", "999999999999"), "$valid,$valid")) {
            assertEquals(UpdateResult.InvalidRelease, UpdatePolicy.select(withAsset(asset), 72))
        }
    }

    @Test fun bridgedFutureRepositoryIsAcceptedWithoutMixingRepos() {
        val futureBody = manifest(repository = UpdatePolicy.FUTURE_REPOSITORY)
        val available = UpdatePolicy.select(futureBody, 72) as UpdateResult.Available
        assertEquals(UpdatePolicy.FUTURE_REPOSITORY, UpdatePolicy.repositoryOf(available.manifest))

        val mixedApk = futureBody.replace(
            "https://github.com/${UpdatePolicy.FUTURE_REPOSITORY}/releases/download/",
            "https://github.com/${UpdatePolicy.RELEASE_REPOSITORY}/releases/download/",
        )
        assertEquals(UpdateResult.InvalidRelease, UpdatePolicy.select(mixedApk, 72))

        val mixedArtifact = manifest(repository = UpdatePolicy.FUTURE_REPOSITORY).dropLast(1) +
            """, "artifacts":[{"abi":"universal","url":"https://github.com/${UpdatePolicy.RELEASE_REPOSITORY}/releases/download/v2026.11.01.2/Kvekk-v2026.11.01.2.apk","sha256":"${"a".repeat(64)}","size":100}]}"""
        assertEquals(UpdateResult.InvalidRelease, UpdatePolicy.select(mixedArtifact, 72))
    }

    @Test fun transportFollowsRepoRenameBridgeRedirects() = runBlocking {
        val start = UpdatePolicy.MANIFEST_URL
        val renamedLatest = "https://github.com/${UpdatePolicy.FUTURE_REPOSITORY}/releases/latest/download/update.json"
        val versioned = "https://github.com/${UpdatePolicy.FUTURE_REPOSITORY}/releases/download/v2026.11.01.2/update.json"
        val cdn = "https://release-assets.githubusercontent.com/asset?signature=opaque"
        val seen = mutableListOf<String>()
        val reply = UpdateTransport.fetch { url ->
            seen += url
            when (url) {
                start -> UpdateTransport.Reply(301, "", renamedLatest)
                renamedLatest -> UpdateTransport.Reply(302, "", versioned)
                versioned -> UpdateTransport.Reply(302, "", cdn)
                else -> UpdateTransport.Reply(200, manifest(repository = UpdatePolicy.FUTURE_REPOSITORY), null)
            }
        }
        assertEquals(listOf(start, renamedLatest, versioned, cdn), seen)
        assertTrue(UpdatePolicy.select(reply.body, 72) is UpdateResult.Available)
    }

    @Test fun apkRedirectsAllowBridgedRepoRenameAndRejectUntrustedTargets() {
        val artifact = UpdateArtifact(
            abi = "universal",
            url = "https://github.com/${UpdatePolicy.RELEASE_REPOSITORY}/releases/download/v2026.11.01.2/Kvekk-v2026.11.01.2.apk",
            sha256 = "a".repeat(64),
            size = 100,
        )
        assertTrue(UpdatePolicy.allowsApkRedirect(artifact.url, artifact))
        assertTrue(UpdatePolicy.allowsApkRedirect("https://github.com/${UpdatePolicy.FUTURE_REPOSITORY}/releases/download/v2026.11.01.2/Kvekk-v2026.11.01.2.apk", artifact))
        assertTrue(UpdatePolicy.allowsApkRedirect("https://release-assets.githubusercontent.com/asset?sig=ok", artifact))

        assertFalse(UpdatePolicy.allowsApkRedirect("https://github.com/${UpdatePolicy.FUTURE_REPOSITORY}/releases/download/v2026.11.01.2/Other.apk", artifact))
        assertFalse(UpdatePolicy.allowsApkRedirect("https://github.com/${UpdatePolicy.FUTURE_REPOSITORY}/releases/download/v2026.11.01.2/Kvekk-v2026.11.01.2.apk?x=1", artifact))
        assertFalse(UpdatePolicy.allowsApkRedirect("https://github.com/other/repo/releases/download/v2026.11.01.2/Kvekk-v2026.11.01.2.apk", artifact))
        assertFalse(UpdatePolicy.allowsApkRedirect("http://release-assets.githubusercontent.com/asset", artifact))
    }

    @Test fun simplifiedUnversionedApkNamesAreAccepted() {
        val base = "https://github.com/${UpdatePolicy.RELEASE_REPOSITORY}/releases/download/v2026.12.07"
        val body = """
            {"schemaVersion":1,"packageName":"no.nixo.kvekk","versionCode":99,"versionName":"2026.12.07",
            "releaseUrl":"https://github.com/${UpdatePolicy.RELEASE_REPOSITORY}/releases/tag/v2026.12.07",
            "apkUrl":"$base/kvekk-universal.apk",
            "artifacts":[
              {"abi":"universal","url":"$base/kvekk-universal.apk","sha256":"${"a".repeat(64)}","size":100},
              {"abi":"arm64-v8a","url":"$base/kvekk-arm64-v8a.apk","sha256":"${"b".repeat(64)}","size":90}
            ]}
        """.trimIndent()
        val result = UpdatePolicy.select(body, 98) as UpdateResult.Available
        assertEquals("$base/kvekk-arm64-v8a.apk", result.manifest.artifact(listOf("arm64-v8a"))?.url)
        assertEquals("$base/kvekk-universal.apk", result.manifest.artifact(listOf("x86_64"))?.url)
    }

}
