package io.github.qiu9011.ciyu
import org.junit.Test
import org.junit.Assert.*
class ToolsTest {
    @Test fun safeName() {
        assertEquals("青屿 - 晴_雨.MP3",fileName("{artist} - {title}",mapOf("TITLE" to "晴/雨","ARTIST" to "青屿"),"1.MP3"))
        assertTrue(runCatching{fileName("{artist}",emptyMap(),"1.m4a")}.isFailure)
    }
    @Test fun fillOnlyMissing() {
        assertEquals(mapOf("TITLE" to "abc"),missingTags(mapOf("LYRICS" to "已有"),mapOf("TITLE" to "abc","LYRICS" to "xyz","QQMUSIC_ID" to "23")))
    }
    @Test fun duplicateHints(){
        assertEquals(normalizedKey(" Song","Artist",3456),normalizedKey("song","ARTIST",3467))
        assertNull(normalizedKey("Song","",3400))
    }
}
