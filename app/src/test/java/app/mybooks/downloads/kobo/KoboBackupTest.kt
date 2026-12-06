package app.mybooks.downloads.kobo

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class KoboBackupTest {
    private val signed = "https://storedownloads.kobo.com/book?token=fixture"

    @Test fun manifestOrdersChaptersAndUsesSafeNames() {
        val chapters = KoboBackup.parseManifest("""{"Spine":[
            {"Id":"12","Url":"$signed","FileExtension":"MP3"},
            {"Id":"0","Url":"$signed","FileExtension":"m4a"}] }""")
        assertEquals(listOf(0, 12), chapters.map { it.id })
        assertEquals(listOf("Chapter 1.m4a", "Chapter 2.mp3"), chapters.map { it.fileName })
    }

    @Test fun providerChapterTitleSurvivesWhileUntitledPartsUseBookOrder() {
        val chapters = KoboBackup.parseManifest("""{"Spine":[
            {"Id":1,"Url":"$signed","FileExtension":"mp3","Title":"Opening the café"},
            {"Id":9,"Url":"$signed","FileExtension":"mp3"}]}""")
        assertEquals(listOf("Opening the café", "Chapter 2"), chapters.map { it.displayName })
        assertEquals("Opening the café.mp3", chapters.first().fileName)
    }

    @Test fun actualNavigationNamesMapOnlyUniqueZeroOffsetPartIds() {
        val spine = (0..2).joinToString(",") { """{"Id":$it,"Url":"$signed","FileExtension":"mp3"}""" }
        val chapters = KoboBackup.parseManifest("""{"Spine":[$spine],"Navigation":[
            {"PartId":0,"Offset":0,"Title":"Opening credits"},
            {"PartId":1,"Offset":0,"Title":"Part one"},
            {"PartId":1,"Offset":30,"Title":"Internal chapter"},
            {"PartId":2,"Offset":12,"Title":"Partial chapter"}]}""")
        assertEquals(listOf("Opening credits", "Chapter 2", "Chapter 3"), chapters.map { it.displayName })
    }

    @Test fun rejectsBadOrderingFormatsProtectionAndForeignHosts() {
        val items = listOf(
            """{"Id":"-1","Url":"$signed","FileExtension":"mp3"}""",
            """{"Id":"0","Url":"$signed","FileExtension":"../mp3"}""",
            """{"Id":"0","Url":"$signed","FileExtension":"mp3","DRMType":"KDRM"}""",
            """{"Id":"0","Url":"https://evil.test/a?token=x","FileExtension":"mp3"}""",
        )
        items.forEach { item -> rejected { KoboBackup.parseManifest("""{"Spine":[$item]}""") } }
        val valid = """{"Id":"0","Url":"$signed","FileExtension":"mp3"}"""
        rejected { KoboBackup.parseManifest("""{"Spine":[$valid,$valid]}""") }
        rejected { KoboBackup.parseManifest("""{"Spine":[],"ContentKeys":[]}""") }
    }

    @Test fun initialUrlsRequireKoboSignedHttpsWithoutCredentials() {
        assertNull(KoboBackup.urlProblem(signed))
        listOf(
            "http://storedownloads.kobo.com/book?token=x",
            "https://storedownloads.kobo.com.evil.test/book?token=x",
            "https://user:pass@storedownloads.kobo.com/book?token=x",
            "https://storedownloads.kobo.com:444/book?token=x",
            "https://storedownloads.kobo.com/book",
            "$signed&access_token=secret",
            "https://bucket.s3.amazonaws.com/book?X-Amz-Signature=fixture",
        ).forEach { assertNotNull(it, KoboBackup.urlProblem(it)) }
    }

    @Test fun s3RedirectsRequireSignedExactAwsHttpsHost() {
        assertTrue(KoboBackup.isSignedS3Redirect("https://bucket.s3.eu-west-1.amazonaws.com/a?X-Amz-Signature=fixture".toHttpUrl()))
        listOf(
            "https://bucket.s3.amazonaws.com.evil.test/a?Signature=x",
            "https://bucket.s3.amazonaws.com/a",
            "http://bucket.s3.amazonaws.com/a?Signature=x",
            "https://u:p@bucket.s3.amazonaws.com/a?Signature=x",
        ).forEach { assertFalse(it, KoboBackup.isSignedS3Redirect(it.toHttpUrl())) }
    }

    @Test fun accountBearerIsScopedToExactKoboDownloadOrigin() {
        val kobo = "https://storedownloads.kobo.com/download".toHttpUrl()
        val s3 = "https://bucket.s3.amazonaws.com/audio?X-Amz-Signature=fixture".toHttpUrl()
        assertNotNull(KoboBackup.urlProblem(kobo.toString()))
        assertNull(KoboBackup.urlProblem(kobo.toString(), true))
        assertNull(KoboBackup.urlProblem(s3.toString(), true))
        assertEquals("Bearer fixture-token", KoboBackup.downloadRequest(kobo, "fixture-token").header("Authorization"))
        assertNull(KoboBackup.downloadRequest(s3, "fixture-token").header("Authorization"))
        val chapters = KoboBackup.parseManifest("""{"Spine":[{"Id":0,"FileExtension":"mp3","Url":"$s3"}]}""", true)
        assertEquals(s3.toString(), chapters.single().url)
    }

    @Test fun signedKoboDeliveryRedirectOmitsAccountBearer() {
        val delivery = "https://audiobooks.kobo.com/chapter?X-Amz-Signature=fixture".toHttpUrl()
        assertTrue(KoboBackup.isSignedKoboRedirect(delivery))
        assertNotNull(KoboBackup.urlProblem(delivery.toString(), true))
        assertNull(KoboBackup.downloadRequest(delivery, "fixture-token").header("Authorization"))
        listOf(
            "https://audiobooks.kobo.com.evil.test/chapter?X-Amz-Signature=x",
            "https://evil-kobo.com/chapter?X-Amz-Signature=x",
            "https://audiobooks.kobo.com/chapter",
            "http://audiobooks.kobo.com/chapter?X-Amz-Signature=x",
            "https://u:p@audiobooks.kobo.com/chapter?X-Amz-Signature=x",
            "https://audiobooks.kobo.com/chapter?X-Amz-Signature=x&access_token=secret",
        ).forEach { assertFalse(KoboBackup.isSignedKoboRedirect(it.toHttpUrl())) }
    }

    private fun rejected(block: () -> Unit) {
        try { block(); fail("Expected unsupported manifest rejection") }
        catch (_: IllegalArgumentException) { }
    }
}
