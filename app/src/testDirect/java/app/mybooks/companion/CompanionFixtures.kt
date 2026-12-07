package app.mybooks.companion

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal fun png(width: Int, height: Int): ByteArray = ByteArray(24).apply {
    byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10).copyInto(this)
    "IHDR".toByteArray().copyInto(this, 12)
    ByteBuffer.wrap(this, 16, 8).putInt(width).putInt(height)
}

internal fun epubBytes(ncx: Boolean = false, images: Boolean = true): ByteArray {
    val entries = linkedMapOf(
        "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""".toByteArray(),
        "OEBPS/content.opf" to """
            <package xmlns:dc="urn:dc"><metadata><dc:title>Test Edition</dc:title><dc:creator>Test Author</dc:creator></metadata>
            <manifest>
            <item id="cover" href="images/cover.png" media-type="image/png" properties="cover-image"/>
            <item id="x" href="images/X.png" media-type="image/png"/>
            <item id="y" href="images/y.png" media-type="image/png"/>
            <item id="icon" href="images/icon.gif" media-type="image/gif"/>
            <item id="svg" href="images/map.svg" media-type="image/svg+xml"/>
            <item id="front" href="text/front.xhtml" media-type="application/xhtml+xml"/>
            <item id="one" href="text/one.xhtml" media-type="application/xhtml+xml"/>
            <item id="two" href="text/two.xhtml" media-type="application/xhtml+xml"/>
            <item id="back" href="text/back.xhtml" media-type="application/xhtml+xml"/>
            <item id="skip" href="text/skip.xhtml" media-type="application/xhtml+xml"/>
            ${if (ncx) "<item id=\"toc\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>" else "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>"}
            </manifest><spine><itemref idref="front"/><itemref idref="one"/><itemref idref="two"/><itemref idref="back"/><itemref idref="skip" linear="no"/></spine></package>
        """.trimIndent().toByteArray(),
        "OEBPS/nav.xhtml" to """<html><nav epub:type="toc"><ol><li><a href="text/front.xhtml">Frontispiece</a></li><li><a href="text/one.xhtml#chapter">1. Warriors in the Mist</a></li><li><a href="text/two.xhtml">2. The Loosing of the Names</a></li><li><a href="text/back.xhtml">Appendix</a></li></ol></nav></html>""".toByteArray(),
        "OEBPS/toc.ncx" to """<ncx><navMap><navPoint><navLabel><text>Chapter I</text></navLabel><content src="text/one.xhtml#start"/><navPoint><navLabel><text>Chapter II</text></navLabel><content src="text/two.xhtml"/></navPoint></navPoint></navMap></ncx>""".toByteArray(),
        "OEBPS/text/front.xhtml" to "<html><body><h1>Frontispiece</h1>${if (images) "<img src='../images/cover.png'/>" else ""}</body></html>".toByteArray(),
        "OEBPS/text/one.xhtml" to """<html><body><h1>Warriors in the Mist</h1><p>Some words to count in this chapter.</p>${if (images) "<figure><img src='../images/x.png'/><figcaption>A warrior</figcaption></figure><img src='../images/icon.gif'/>" else ""}</body></html>""".toByteArray(),
        "OEBPS/text/two.xhtml" to "<html><body><h1>The Loosing of the Names</h1>${if (images) "<img src='../images/y.png' alt='The Names'/><svg><image xlink:href='../images/map.svg'/></svg>" else ""}</body></html>".toByteArray(),
        "OEBPS/text/back.xhtml" to "<html><body>Appendix${if (images) "<img src='../images/y.png'/>" else ""}</body></html>".toByteArray(),
        "OEBPS/images/cover.png" to png(600, 900),
        "OEBPS/images/X.png" to png(400, 300),
        "OEBPS/images/y.png" to png(500, 600),
        "OEBPS/images/icon.gif" to byteArrayOf(71, 73, 70, 56, 57, 97, 16, 0, 16, 0),
        "OEBPS/images/map.svg" to "<svg/>".toByteArray(),
    )
    return ByteArrayOutputStream().use { output ->
        ZipOutputStream(output).use { zip -> entries.forEach { (name, bytes) -> zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() } }
        output.toByteArray()
    }
}

internal fun tempEpub(bytes: ByteArray = epubBytes()): File = File.createTempFile("companion-", ".epub").apply { writeBytes(bytes); deleteOnExit() }
internal fun fixture(name: String): String = checkNotNull(CompanionCandidate::class.java.getResource("/companion/libgen/$name")).readText()
internal fun result(title: String = "Earthsea Illustrated", author: String = "Le Guin, Ursula K.", extension: String = "epub", size: String = "20 MB", year: Int? = 2017, md5: String = "f3535f851484bda98499d1b4670a9726") =
    LibGenResult(title, author, "", year, "English", extension, size, parseCompanionSize(size), 100, md5, "97809228")
