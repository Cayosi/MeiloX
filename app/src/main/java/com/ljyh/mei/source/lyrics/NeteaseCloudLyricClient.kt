package com.ljyh.mei.source.lyrics

import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.ljyh.mei.data.model.Lyric
import com.ljyh.mei.data.model.isNeteasePlaceholderLrc
import com.ljyh.mei.source.script.ScriptNetworkPolicy
import com.ljyh.mei.utils.lyric.LRCParser
import com.ljyh.mei.utils.lyric.YRCParser
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

internal class NeteaseCloudLyricClient(private val policy: ScriptNetworkPolicy) {
    private companion object {
        const val MAX_RESPONSE_BYTES = 1_048_576L
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    }

    private class Session(val ensureCurrent: () -> Unit)

    private val client = policy.client.newBuilder().followRedirects(false).addNetworkInterceptor { chain ->
        policy.guardExchange {
            checkNotNull(chain.request().tag(Session::class.java)).ensureCurrent()
            chain.proceed(chain.request())
        }
    }.build()

    /**
     * 云盘歌词接口只认 songId + userId，**不需要 Cookie / MUSIC_U 令牌**
     * （实测：不带 Cookie 时 `code=200` 正常返回 lrc；userId 不对才 404）。
     */
    suspend fun fetch(songId: String, userId: String, ensureCurrent: () -> Unit): Lyric? {
        if (!positiveLyricId(songId) || !positiveLyricId(userId)) return null
        val url = "https://interface.music.163.com/api/cloud/lyric/get".toHttpUrl().newBuilder()
            .addQueryParameter("songId", songId).addQueryParameter("userId", userId)
            .addQueryParameter("kv", "0").addQueryParameter("lv", "0").build()
        val request = Request.Builder().url(url).tag(Session::class.java, Session(ensureCurrent))
            .header("User-Agent", USER_AGENT)
            .header("Referer", "https://music.163.com/").build()
        ensureCurrent()
        return policy.exchange(client.newCall(request), ensureCurrent) { response, _ ->
            if (!response.isSuccessful) return@exchange null
            val source = response.body.source()
            if (source.request(MAX_RESPONSE_BYTES + 1L)) return@exchange null
            parseCloudLyric(source.readUtf8())
        }
    }
}

internal fun parseCloudLyric(text: String): Lyric? {
    val json = try {
        JsonParser.parseString(text).takeIf { it.isJsonObject }?.asJsonObject ?: return null
    } catch (_: JsonParseException) { return null }
    if (json.get("code")?.takeIf { it.isJsonPrimitive }?.asString != "200") return null

    // 云盘接口的 lrc/krc 是字符串；其它接口可能是 { "lyric": ... } 对象，这里都兼容。
    fun field(name: String): String? {
        val node = json.get(name) ?: return null
        if (node.isJsonObject) {
            return node.asJsonObject.get("lyric")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf(String::isNotBlank)
        }
        return node.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.takeIf(String::isNotBlank)
    }

    fun parseLrc(value: String?) = value?.takeUnless(::isNeteasePlaceholderLrc)
        ?.takeIf { LRCParser.parse(it, null).lines.isNotEmpty() }

    val karaoke = field("krc")
    val wordTimed = karaoke?.takeIf {
        try {
            YRCParser.canParse(it) && YRCParser.parse(it, null).lines.isNotEmpty()
        } catch (_: RuntimeException) { false }
    }

    // 云盘歌词是行级 LRC，常出现"原文 + 翻译"同一时间戳两行混排；先拆双语：中文=翻译、非中文=主。
    val rawLrc = field("lrc") ?: if (wordTimed == null) karaoke else null
    val split = rawLrc?.let(::splitCloudBilingual)
    val lineTimed = split?.main?.takeUnless(::isNeteasePlaceholderLrc)
        ?.takeIf { it.isNotBlank() && LRCParser.parse(it, null).lines.isNotEmpty() }
        ?: parseLrc(field("lrc"))
        ?: if (wordTimed == null) parseLrc(karaoke) else null
    if (lineTimed == null && wordTimed == null) return null

    return Lyric(
        code = 200, klyric = null, lrc = lineTimed?.let { Lyric.Lrc(it, 0) },
        qfy = false, romalrc = null, sfy = false, sgc = false,
        tlyric = split?.translation?.takeIf { it.isNotBlank() }?.let { Lyric.Tlyric(it, 0) },
        ytlrc = null, yrc = wordTimed?.let { Lyric.Yrc(it, 0) }, pureMusic = false,
    )
}

/**
 * 云盘双语 lrc 预拆：同一时间戳恰两行、一行含中文一行不含 → 非中文=主歌词、中文=翻译。
 * 其余行（含无时间戳的元信息行）原样归主歌词；没有可拆配对时 translation 为 null。
 */
internal fun splitCloudBilingual(lrc: String): CloudBilingualSplit {
    val head = Regex("""^\[(\d+):(\d+)(?:[.:](\d+))?](.*)$""")
    val cjk = Regex("[\\u4e00-\\u9fff]")
    val rows = ArrayList<SplitRow>()
    val order = ArrayList<Any>()
    for (line in lrc.split('\n')) {
        val text = line.trim()
        if (text.isEmpty()) continue
        val match = head.matchEntire(text)
        if (match == null) {
            order += text
            continue
        }
        val frac = match.groupValues[3]
        val startMs = match.groupValues[1].toLong() * 60_000L + match.groupValues[2].toLong() * 1_000L +
            if (frac.isEmpty()) 0L else frac.padEnd(3, '0').take(3).toLong()
        val row = SplitRow(text, startMs, match.groupValues[4])
        rows += row
        order += row
    }
    if (rows.size < 2) return CloudBilingualSplit(lrc, null)

    val byStart = rows.groupBy { it.startMs }
    val mainLines = ArrayList<String>()
    val translationLines = ArrayList<String>()
    val handled = HashSet<Long>()
    var paired = false
    for (item in order) {
        if (item is String) {
            mainLines += item
            continue
        }
        val row = item as SplitRow
        if (!handled.add(row.startMs)) continue
        val group = byStart.getValue(row.startMs)
        if (group.size == 2 && group[0].body.isNotBlank() && group[1].body.isNotBlank() &&
            cjk.containsMatchIn(group[0].body) != cjk.containsMatchIn(group[1].body)
        ) {
            val cn = if (cjk.containsMatchIn(group[0].body)) group[0] else group[1]
            val nonCn = if (cn === group[0]) group[1] else group[0]
            mainLines += nonCn.raw
            translationLines += cn.raw
            paired = true
        } else {
            for (r in group) mainLines += r.raw
        }
    }
    return if (!paired) CloudBilingualSplit(lrc, null)
    else CloudBilingualSplit(mainLines.joinToString("\n"), translationLines.joinToString("\n").ifBlank { null })
}

private class SplitRow(val raw: String, val startMs: Long, val body: String)

internal data class CloudBilingualSplit(val main: String, val translation: String?)
