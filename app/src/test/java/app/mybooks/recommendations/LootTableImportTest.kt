package app.mybooks.recommendations

import org.junit.Assert.*
import org.junit.Test

class LootTableImportTest {
    @Test fun mergesEditionIdentityAndCompactsOccupiedRanksWithoutRecordingFacts() {
        val source = """{
          "format":1,"builtAt":"2026-10-17","works":[
            {"key":"a","ident":"same|Author","title":"Same","authors":["Author"],"firstAsin":"A000000001","core":true,"mentions":2,"narrators":["Not copied"]},
            {"key":"b","ident":"same|Author","title":"Same","authors":["Author"],"firstAsin":"A000000002","core":true,"mentions":1},
            {"key":"c","ident":"other|Author","title":"Other","authors":["Author"],"core":false}],
          "tags":{"a":{"story":["time loop"]}},"books":{"b":[["A000000003","Book two","2",null,null,null]]},
          "lists":[[["a",0,"S"],["b",2,"B"],["c",5,"F"]]],"quality":{"a":1.2},"status":{"a":["complete","Finished","manual"]}
        }"""
        val catalog = LootTableImport.parse(source)
        assertEquals(2, catalog.works.size)
        val same = catalog.works.single { it.id == "same|Author" }
        assertEquals(setOf("A000000001", "A000000002", "A000000003"), same.asins)
        assertEquals(setOf("story:time loop"), same.tags)
        assertEquals(1.2, same.quality!!, 0.0)
        assertEquals("complete", same.status)
        assertEquals(mapOf("same|Author" to 0, "other|Author" to 1), catalog.lists.single())
    }
    @Test(expected = IllegalArgumentException::class) fun rejectsUnsupportedFormat() {
        LootTableImport.parse("""{"format":2,"builtAt":"today","works":[],"tags":{},"books":{},"lists":[],"quality":{}}""")
    }
}
