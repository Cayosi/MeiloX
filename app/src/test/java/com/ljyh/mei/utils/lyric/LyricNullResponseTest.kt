package com.ljyh.mei.utils.lyric

import com.google.gson.Gson
import com.ljyh.mei.data.model.Lyric
import com.ljyh.mei.source.lyrics.parseCloudLyric
import com.ljyh.mei.ui.model.LyricSource
import com.ljyh.mei.ui.model.LyricSourceData
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine
import com.mocharealm.accompanist.lyrics.core.model.synced.SyncedLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricNullResponseTest {
    private fun source(json: String) =
        LyricSourceData.NetEase(Gson().fromJson(json, Lyric::class.java))

    @Test fun privateCloudResponsePreservesUsableLyricFormats() {
        val lrc = "[00:01.00]line"
        val yrc = "[1000,900](1000,900,0)word"
        assertNull(parseCloudLyric("{"))
        for (empty in listOf("null", "123", "{}", "\"\"", "\"[00:00.00]暂无歌词\"")) {
            assertNull(parseCloudLyric("""{"code":200,"lrc":$empty,"krc":null}"""))
        }
        assertNull(parseCloudLyric("""{"code":404,"lrc":"$lrc"}"""))
        assertEquals(lrc, parseCloudLyric("""{"code":200,"lrc":null,"krc":"$lrc"}""")?.lrc?.lyric)
        val words = parseCloudLyric("""{"code":200,"lrc":null,"krc":"$yrc"}""")
        assertEquals(yrc, words?.yrc?.lyric)
        assertNull(words?.lrc)
        assertEquals(lrc, parseCloudLyric("""{"code":200,"lrc":"$lrc","krc":"$yrc"}""")?.lrc?.lyric)
        val malformed = parseCloudLyric("""{"code":200,"lrc":"$lrc","krc":"[999999999999,5](0,5,0)word"}""")
        assertEquals(lrc, malformed?.lrc?.lyric)
        assertNull(malformed?.yrc)
    }

    @Test fun privateCloudPairsOnlyTranslationsWithMatchingWordTiming() {
        val lrc = """
            [offset:500]
            [0:1.00]The stars lit up
            [0:1.00][0:4.00]星星亮了
            [00:06.00]One
            [00:06.00]Two
            [00:06.00]Three
            [999999999999999999999:00.00]invalid timestamp
        """.trimIndent()
        val krc = """
            [500,900](500,900,0)星星亮了
            [3500,900](3500,900,0)星星亮了
            [5500,900](5500,900,0)One
        """.trimIndent()
        val response = Gson().toJson(mapOf("code" to 200, "lrc" to lrc, "krc" to krc))
        val lyric = requireNotNull(parseCloudLyric(response))
        assertEquals(lrc, lyric.lrc?.lyric)
        val source = LyricSourceData.NetEase(lyric)
        val variants = buildLyricVariants(listOf(source))
        val lineTimed = variants.single { !it.isVerbatim }.lyricLine.lines.filterIsInstance<SyncedLine>()
        assertEquals(listOf(500, 3500, 5500, 5500, 5500), lineTimed.map { it.start })
        assertEquals(listOf("星星亮了", "星星亮了", "One", "Two", "Three"), lineTimed.map { it.content })
        assertEquals(listOf("The stars lit up", null, null, null, null), lineTimed.map { it.translation })

        val wordTimed = variants.single { it.isVerbatim }
        val expectedTranslations = listOf("The stars lit up", null, null)
        for (data in listOf(wordTimed, mergeLyrics(listOf(source)), requireNotNull(DuetDetector().singleDuet(source)))) {
            assertEquals(expectedTranslations, data.lyricLine.lines.filterIsInstance<KaraokeLine.MainKaraokeLine>()
                .map { it.translation })
        }
    }

    @Test fun privateCloudPreservesMixedLyricsWhenTheSungTextIsUnknown() {
        val lrc = "[00:01.00]星星亮了\n[00:01.00]The stars lit up"
        for (krc in listOf(null, "[1000,900](1000,900,0)different text")) {
            val response = Gson().toJson(mapOf("code" to 200, "lrc" to mapOf("lyric" to lrc), "krc" to krc))
            val lyric = requireNotNull(parseCloudLyric(response))
            assertEquals(lrc, lyric.lrc?.lyric)
            val lines = buildLyricVariants(listOf(LyricSourceData.NetEase(lyric)))
                .single { !it.isVerbatim }.lyricLine.lines.filterIsInstance<SyncedLine>()
            assertEquals(listOf("星星亮了", "The stars lit up"), lines.map { it.content })
            assertTrue(lines.all { it.translation == null })
        }
    }

    @Test
    fun nullOrMissingYrcTextFallsBackToLrc() {
        for (yrc in listOf("null", "{}", """{"lyric":null}""", """{"lyric":""}""")) {
            val result = mergeLyrics(listOf(source(
                """{"code":200,"yrc":$yrc,"lrc":{"lyric":"[00:01.00]hello"}}"""
            )))
            assertEquals(LyricSource.NetEaseCloudMusic, result.source)
            assertFalse(result.isVerbatim)
            assertEquals(1, result.lyricLine.lines.size)
            assertEquals(1000, result.lyricLine.lines.single().start)
        }
    }

    @Test
    fun absentLyricsFallBackToEmptyLyrics() {
        for (json in listOf(
            """{"code":200}""",
            """{"code":200,"yrc":null,"lrc":null}""",
            """{"code":200,"yrc":{},"lrc":{}}""",
            """{"code":200,"yrc":{"lyric":null},"lrc":{"lyric":null}}"""
        )) {
            val netease = source(json)
            val result = mergeLyrics(listOf(netease))
            assertEquals(LyricSource.Empty, result.source)
            assertFalse(result.isVerbatim)
            assertNull(DuetDetector().singleDuet(netease))
        }
    }

    @Test
    fun pureMusicWithoutLyricsKeepsPureMusicState() {
        val result = mergeLyrics(
            listOf(source("""{"code":200,"pureMusic":true,"yrc":{},"lrc":null}""")),
            isPureMusic = true
        )
        assertTrue(result.isPureMusic)
        assertEquals(LyricSource.Empty, result.source)
    }

    @Test
    fun nullVerbatimTranslationFallsBackToRegularTranslation() {
        val result = mergeLyrics(listOf(source(
            """{"code":200,"yrc":{"lyric":"[1000,1000](1000,1000,0)hello"},"ytlrc":{"lyric":null},"tlyric":{"lyric":"[00:01.00]translation"}}"""
        )))
        assertTrue(result.isVerbatim)
        assertEquals(LyricSource.NetEaseCloudMusic, result.source)
        assertTrue(result.lyricLine.lines.isNotEmpty())
    }
}
