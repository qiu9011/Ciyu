package io.github.qiu9011.ciyu.search

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class SearchTest {
    private val song = Song(Provider.NET,"9007199254740993","回声 (Live)","林间来信","现场",222000)

    @Test fun allowsExactVersionsAndBothOrders() {
        assertTrue(confident(song,"林间来信 - 回声（Live）",222000))
        assertTrue(confident(song,"回声 (LIVE) 林间来信",219500))
        assertTrue(confident(song,"林间来信-回声（live）",224500))
    }

    @Test fun refusesUncertainVersionsAndDurations() {
        assertFalse(confident(song,"林间来信 - 回声",222000))
        assertFalse(confident(song,"另一个人 - 回声 (Live)",222000))
        assertFalse(confident(song,"回声 (Live)",222000))
        assertFalse(confident(song,"林间来信 - 回声 (Live)",224501))
        assertFalse(confident(song,"林间来信 - 回声 (Live)",0))
        assertFalse(confident(song.copy(ms=0),"林间来信 - 回声 (Live)",222000))
    }

    @Test fun keepsArtistBoundaryAndIdentifiers() {
        val x = song.copy(title="BC",artist="A",extras=mapOf("NETEASE_ID" to song.id,"GENRE" to " "))
        assertFalse(confident(x,"AB - C",222000))
        assertFalse(confident(x,"ABC",222000))
        assertTrue(confident(x,"A - BC",222000))
        assertEquals("9007199254740993", x.tags["NETEASE_ID"])
        assertFalse("GENRE" in x.tags)
    }

    @Test fun groupsTranslationsAtEqualTimeWithoutLosingOriginal() {
        val text=Lyrics("[00:01.200]甲\n[00:02.300]乙","[00:01.20]A\n[00:02.30]B","[00:01.2]jia")
        assertEquals(text.original,text.combine(false,false))
        assertEquals("[00:01.200]甲\n[00:01.20]A\n[00:01.2]jia\n[00:02.300]乙\n[00:02.30]B",text.combine(true,true))
        assertEquals("[00:01.200]甲\n[00:01.2]\n[00:01.2]jia\n[00:02.300]乙",text.combine(false,true))
        val partial = text.copy(translation = "[00:02.30]B")
        assertEquals("[00:01.200]甲\n[00:01.2]\n[00:01.2]jia\n[00:02.300]乙\n[00:02.30]B",partial.combine(true,true))
        assertEquals("唱\n唱\n\nA\nA",Lyrics("唱\n唱","A\nA").combine(true,false))
    }

    @Test fun keepsInstrumentalCatalogTagsWithoutOfferingLyrics() {
        val instrumental = song.copy(source = Provider.LRC, lrc = "")
        assertEquals(song.title, instrumental.tags["TITLE"])
        assertFalse(instrumental.canProvideLyrics)
        assertTrue(instrumental.copy(lrc = "[00:01]甲").canProvideLyrics)
        assertFalse(instrumental.copy(source = Provider.APPLE).canProvideLyrics)
    }

    @Test fun timeoutFallsThroughToWorkingRoute() = runBlocking {
        val notes = mutableListOf<String>()
        val result = runRoutes<String>(listOf(
            { awaitCancellation() }, { listOf("备用") }, { error("unnecessary attempt") }
        ), 100) { i,e -> notes.add("$i " + issue(e)) }
        assertEquals(listOf("备用"),result)
        assertEquals(listOf("0 请求超时"),notes)
    }

    @Test fun emptyListAndAuthorizationAreDistinct() = runBlocking {
        val result = runRoutes<String>(listOf({ throw IOException() },{ emptyList() }), 1000) { _,_ -> }
        assertTrue(result.isEmpty())
        var secondCalled = false
        try {
            runRoutes<String>(listOf({ throw RemoteIssue("受限",true) },{ secondCalled=true; emptyList() }), 1000) { _,_ -> }
            fail("expected a restricted endpoint")
        } catch (e: RemoteIssue) {
            assertTrue(e.stop)
        }
        assertFalse(secondCalled)
    }

    @Test fun neverRetriesCancellationOrExposesRemoteText() = runBlocking {
        try {
            runRoutes<Unit>(listOf({ throw CancellationException("cancel") },{ fail("retry"); emptyList() }),1000) { _,_ -> fail("logged cancellation") }
            fail("cancellation was swallowed")
        } catch (_: CancellationException) { /* expected */ }
        assertEquals("请求失败",issue(IOException("private-search-term")))
    }
}
