package app.mybooks.support

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DependencyNoticesTest {
    private val sample = """{"schema":1,"disclaimer":"d","extra":true,
        "licenses":[{"id":"a","name":"Apache","spdx":"Apache-2.0","file":"notices/licenses/a.txt","source":"s","sha256":"x"},
                    {"id":"m","name":"MIT","spdx":"MIT","file":"notices/licenses/m.txt","source":"s","sha256":null}],
        "components":[{"id":"g:x:1","name":"g:x","version":"1","licenses":["a"],"evidence":"pom","url":null},
                      {"id":"g:y:2","name":"g:y","version":"2","licenses":["a"],"evidence":"artifact"}],
        "native":[{"id":"n","name":"n","via":"g:x:1","licenses":["m","a"],"evidence":"prose"}],
        "gaps":["one"]}"""

    @Test fun parsesIndexAndIgnoresUnknownFields() {
        val index = parseNoticeIndex(sample)
        assertEquals(2, index.components.size)
        assertEquals("g:x:1", index.native.single().via)
        assertEquals(listOf("one"), index.gaps)
    }

    @Test fun licenseCountsAreLargestFirst() {
        val counts = parseNoticeIndex(sample).countByLicense().map { it.first.id to it.second }
        assertEquals(listOf("a" to 3, "m" to 1), counts)
    }

    @Test fun committedIndexParsesAndEveryLicenseTextIsBundled() {
        val assets = File("src/main/assets")
        val index = parseNoticeIndex(File(assets, "notices/index.json").readText())
        assertTrue(index.components.isNotEmpty())
        assertTrue(index.gaps.isNotEmpty())
        val known = index.licenses.map { it.id }.toSet()
        index.licenses.forEach { assertTrue(it.file, File(assets, it.file).isFile) }
        (index.components + index.native).forEach { assertTrue(it.id, known.containsAll(it.licenses)) }
    }
}
