package io.github.qiu9011.ciyu.search

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RouteTest {
    @Test fun transientErrorsBackOffButRefusalsStop()=runBlocking {
        var n=0
        val v=retryCatalog(2,0) { if(++n<3)throw RemoteIssue("HTTP 503"); "ok" }
        assertEquals(3,n)
        assertEquals("ok",v)
        n=0
        val failure=runCatching { retryCatalog(2,0){ n++; throw RemoteIssue("HTTP 503",true) } }
        assertTrue(failure.isFailure)
        assertEquals(1,n)
    }

    @Test fun noPrivateAnswersOrAmbiguousNumericNames(){
        for(value in listOf("127.0.0.1","0.0.0.0","192.168.1.1","10.1.1.1","169.254.1.1","100.64.1.1","224.0.0.1"))
            assertFalse(publicAddress(parseV4(value)!!))
        for(value in listOf("0127.0.0.1","1.2.3.4.x","1.2.3.999","127.1","-1.0.0.1","+1.0.0.1","localhost"))
            assertNull(parseV4(value))
        assertTrue(publicAddress(parseV4("223.5.5.5")!!))
    }

    @Test fun wordClocks(){
        assertEquals(29231L,ttmlMs("00:29.231"))
        assertEquals(3723004L,ttmlMs("01:02:03.004"))
        assertEquals(1500L,ttmlMs("1.5s"))
        assertNull(ttmlMs("NaN"))
        assertNull(ttmlMs("-1"))
    }

    @Test fun spotifyLinksAndSearchTerms(){
        val id="0F02KChKwbcQ3tk4q1YxLH"
        assertEquals(id, spotifyId("spotify:track:$id"))
        assertEquals(id, spotifyId("https://open.spotify.com/intl-zh/track/$id?si=abc"))
        assertNull(spotifyId("https://example.org/track/$id"))
        assertNull(spotifyId("spotify:track:abc"))
        assertTrue(("Jay Chou" to "晴天") in spotifyTerms("Jay Chou 晴天"))
        assertEquals("Adele" to "Hello",spotifyTerms("Adele - Hello").first())
    }

    @Test fun samplesMustMatchTitleAndArtist(){
        val original=Song(Provider.KW,"1","晴天","周杰伦","叶惠美",269000)
        assertTrue(original.matchesSample("周杰伦 晴天"))
        assertFalse(original.copy(title="晴天 (KTV版伴奏)").matchesSample("周杰伦 晴天"))
        assertFalse(original.copy(artist="周杰伦 / 五月天").matchesSample("周杰伦 晴天"))
        assertEquals(9,Provider.entries.size)
    }

    @Test fun exactTracksLeadButVariantsRemainAvailable(){
        val song=Song(Provider.SPOTIFY,"1","晴天","Jay Chou","",269000)
        val local=song.copy(id="2",artist="周杰伦")
        val variant=song.copy(id="3",title="晴天 (Live)")
        val unrelated=song.copy(id="4",title="夜曲")
        assertEquals(listOf(song,local,variant,unrelated),
            rankForDisplay(listOf(unrelated,variant,local,song),"Jay Chou - 晴天"))
    }

    @Test fun chooseOnlyOtherCoverWithMatchingMetadata(){
        val base=Song(Provider.SPOTIFY,"1","回声","某人","清风",191000)
        val alt=base.copy(source=Provider.QQ,cover="https://example.com/img")
        assertEquals(alt,base.alternativeArt(listOf(alt)))
        assertNull(base.alternativeArt(listOf(alt.copy(ms=291000),alt.copy(artist="别人"),alt.copy(album="现场"))))
        val sameId=alt.copy(isrc="TWK123456789",album="清風")
        assertEquals(sameId,base.copy(isrc=sameId.isrc).alternativeArt(listOf(sameId)))
    }
}
