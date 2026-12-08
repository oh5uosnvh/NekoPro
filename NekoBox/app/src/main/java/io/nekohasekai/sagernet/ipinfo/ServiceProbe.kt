package io.nekohasekai.sagernet.ipinfo

import okhttp3.Headers
import okhttp3.HttpUrl
import io.nekohasekai.sagernet.R
import java.util.Locale

internal data class ProbeReply(val code: Int, val url: HttpUrl, val headers: Headers, val body: String)
internal interface ProbeTransport {
    suspend fun postJson(url: String, payload: String, limit: Long): ProbeReply? = null
    suspend fun fetch(url: String, follow: Boolean = true, head: Boolean = false, limit: Long = 0): ProbeReply?
}

internal enum class QueryPage { REPORT, AI, STREAMING }
internal enum class ProbeStatus { AVAILABLE, BLOCKED, LIMITED, UNKNOWN }
internal data class ProbeResult(val status: ProbeStatus, val region: String = "", val ms: Long = -1)

internal enum class QueryService(val page: QueryPage, val label: String, val icon: Int, val traceHost: String? = null) {
    OPENAI(QueryPage.AI, "ChatGPT", R.drawable.query_openai, "chatgpt.com"),
    CLAUDE(QueryPage.AI, "Claude", R.drawable.query_claude, "api.anthropic.com"),
    GEMINI(QueryPage.AI, "Gemini", R.drawable.query_googlegemini),
    GROK(QueryPage.AI, "Grok", R.drawable.query_x, "api.x.ai"),
    PERPLEXITY(QueryPage.AI, "Perplexity", R.drawable.query_perplexity, "www.perplexity.ai"),
    OPENROUTER(QueryPage.AI, "OpenRouter", R.drawable.query_openrouter, "openrouter.ai"),
    OPENCODE(QueryPage.AI, "OpenCode", R.drawable.query_opencode, "opencode.ai"),
    SUNO(QueryPage.AI, "Suno", R.drawable.query_suno, "suno.com"),
    CLOUDFLARE(QueryPage.AI, "Cloudflare", R.drawable.query_cloudflare, "api.cloudflare.com"),
    YOUTUBEMUSIC(QueryPage.STREAMING, "YouTube Music", R.drawable.query_youtubemusic),
    IQIYI(QueryPage.STREAMING, "iQIYI", R.drawable.query_iqiyi),
    CRUNCHYROLL(QueryPage.STREAMING, "Crunchyroll", R.drawable.query_crunchyroll, "crunchyroll.com"),
    MYTVSUPER(QueryPage.STREAMING, "myTV SUPER", R.drawable.query_mytvsuper),
    VIUTV(QueryPage.STREAMING, "ViuTV", R.drawable.query_viutv),
    HOYTV(QueryPage.STREAMING, "HOY TV", R.drawable.query_hoytv),
    RTHK(QueryPage.STREAMING, "RTHK", R.drawable.query_rthk),
    NETFLIX(QueryPage.STREAMING, "Netflix", R.drawable.query_netflix),
    YOUTUBE(QueryPage.STREAMING, "YouTube", R.drawable.query_youtube),
    DISNEY(QueryPage.STREAMING, "Disney+", R.drawable.query_disney),
    SPOTIFY(QueryPage.STREAMING, "Spotify", R.drawable.query_spotify),
    TIKTOK(QueryPage.STREAMING, "TikTok", R.drawable.query_tiktok),
}

/** Region/reachability probes, not a playback or authenticated account test. */
internal object ServiceProbe {
    private val openAiBlocked = "CN HK MO RU IR KP SY CU VE BY AF SS YE ZW MM SD SO CF".split(' ')
    private val claudeBlocked = "CN HK MO RU IR KP SY CU BY VN TR AF SS YE ZW MM SD SO CF VE".split(' ')
    private val iso = Locale.getISOCountries().toSet()
    private fun region(code: String?) = code?.uppercase(Locale.ROOT)?.takeIf { it in iso }.orEmpty()
    private fun match(pattern: String, text: String) = Regex(pattern).find(text)?.groupValues?.get(1)

    suspend fun check(service: QueryService, net: ProbeTransport): ProbeResult {
        val start = System.nanoTime()
        fun result(ok: Boolean?, cc: String? = null) = ProbeResult(when (ok) {
            true -> ProbeStatus.AVAILABLE; false -> ProbeStatus.BLOCKED; null -> ProbeStatus.UNKNOWN
        }, region(cc), (System.nanoTime() - start) / 1_000_000)
        service.traceHost?.let { host ->
            val r = net.fetch("https://$host/cdn-cgi/trace", follow = true, limit = 4096) ?: return result(null)
            val lines = r.body.lineSequence().associate { it.substringBefore('=') to it.substringAfter('=', "").trim() }
            val cc = region(lines["loc"])
            if (r.code != 200 || ReportAddress.literal(lines["ip"].orEmpty()) == null || cc.isBlank()) return result(null)
            return result(when (service) {
                QueryService.OPENAI -> cc !in openAiBlocked
                QueryService.CLAUDE -> cc !in claudeBlocked
                else -> true
            }, cc)
        }
        return when (service) {
            QueryService.GEMINI -> {
                val r = net.fetch("https://gemini.google.com/", limit = 2 * 1024 * 1024) ?: return result(null)
                val body = r.body.replace("\\\"", "\"")
                val three = match(",2,1,200,\"([A-Z]{3})\"", body) ?: match("\\[1,null,null,\\d+,\\d+,\"([A-Z]{3})\"", body)
                val cc = iso.firstOrNull { Locale("", it).isO3Country == three }
                val unavailable = listOf("not supported in your country", "isn't supported in your country", "not available in your country",
                    "unavailable in your country", "not currently supported", "isn't currently supported", "不支持您所在的国家", "ご利用いただけません")
                result(when {
                    r.url.host == "sorry.google.com" || "unavailable" in r.url.encodedPath -> false
                    r.code != 200 || r.url.host != "gemini.google.com" -> null
                    unavailable.any { body.contains(it, ignoreCase = true) } || cc in setOf("CN", "RU", "BY", "IR", "KP", "SY", "CU", "VE", "MM", "SD", "AF", "SS", "YE", "ZW") -> false
                    cc != null || "\"45631641\":true" in body || "45631641,null,true" in body -> true
                    else -> null
                }, cc)
            }
            QueryService.NETFLIX -> {
                suspend fun title(id: String) = net.fetch("https://www.netflix.com/title/$id", follow = false)
                val r = title("70143836") ?: return result(null)
                val loc = r.headers["Location"].orEmpty()
                if (r.code == 200 || (r.code in 301..302 && "/title/70143836" in loc)) result(true, match("/([a-z]{2})(?:-[a-z]{2})?/title/", loc))
                else if (r.code == 404) {
                    val original = title("81280792") ?: return result(null)
                    when { original.code == 200 || (original.code in 301..302 && "/title/81280792" in original.headers["Location"].orEmpty()) -> result(null).copy(status = ProbeStatus.LIMITED)
                        original.code == 404 -> result(false); else -> result(null) }
                } else result(null)
            }
            QueryService.YOUTUBE -> {
                val r = net.fetch("https://www.youtube.com/premium", limit = 192 * 1024) ?: return result(null)
                val cc = match("\"(?:INNERTUBE_CONTEXT_GL|countryCode|REQUEST_DOMAIN)\"\\s*:\\s*\"([A-Z]{2})\"", r.body)
                result(when { "unavailable in your country" in r.body || "not available in your country" in r.body -> false
                    r.code == 200 && cc != null -> true; else -> null }, cc)
            }
            QueryService.DISNEY -> {
                val r = net.fetch("https://www.disneyplus.com/", head = true) ?: return result(null)
                val cc = r.headers["physical-location"] ?: r.headers["region"]
                result(when { "unavailable" in r.url.encodedPath -> false; r.code == 200 && r.url.host in setOf("disneyplus.com", "www.disneyplus.com") && r.headers["cf-mitigated"] != "challenge" -> true; else -> null }, cc)
            }
            QueryService.SPOTIFY -> {
                val r = net.fetch("https://www.spotify.com/signup", limit = 64 * 1024) ?: return result(null)
                val cc = match("^/([a-z]{2})(?:-[a-z]{2})?/", r.url.encodedPath) ?: match("geoCountry\"?\\s*:\\s*\"([A-Z]{2})\"", r.body)
                result(when { "why-not-available" in r.url.encodedPath -> false; r.code == 200 && r.url.host in setOf("spotify.com", "www.spotify.com") && (cc != null || "signup" in r.url.encodedPath) && r.headers["cf-mitigated"] != "challenge" -> true; else -> null }, cc)
            }
            QueryService.TIKTOK -> {
                val r = net.fetch("https://perfops1.byteperf.com/500b-bench.jpg", head = true)?.takeIf { it.code == 200 }
                    ?: net.fetch("https://perfops2.byteperf.com/500b-bench.jpg", head = true) ?: return result(null)
                val cc = match("(?i)oversea-([a-z]{2})-", r.headers["via"].orEmpty())
                result(if (r.code == 200 && cc != null) true else null, cc)
            }
            QueryService.YOUTUBEMUSIC -> {
                val r = net.fetch("https://music.youtube.com/", limit = 150 * 1024) ?: return result(null)
                val cc = match(""""(?:INNERTUBE_CONTEXT_GL|countryCode|GL)"\s*:\s*"([A-Z]{2})"""", r.body)
                result(when { "unavailable" in r.url.encodedPath || cc in setOf("CN", "RU") ||
                    listOf("not available in your area", "not available in your country", "unavailable in your country").any { it in r.body } -> false
                    r.code == 200 && r.url.host == "music.youtube.com" && cc != null -> true; else -> null }, cc)
            }
            QueryService.IQIYI -> {
                val r = net.fetch("https://www.iq.com/", head = true) ?: return result(null)
                val market = match("(?i)(?:^|[;,\\s])mod=([a-z]+)(?:[;,\\s]|$)", (r.headers.values("set-cookie") + r.headers.values("x-custom-client-ip")).joinToString(";"))
                when {
                    r.code == 451 -> result(false)
                    r.code != 200 || r.url.host !in setOf("iq.com", "www.iq.com") || r.headers["cf-mitigated"] == "challenge" -> result(null)
                    market.equals("intl", ignoreCase = true) -> result(true).copy(region = "INTL")
                    else -> result(true, market)
                }
            }
            QueryService.MYTVSUPER, QueryService.VIUTV -> {
                val viu = service == QueryService.VIUTV
                val r = if (viu) net.postJson("https://api.viu.now.com/p8/3/getLiveURL",
                    """{"callerReferenceNo":"${System.currentTimeMillis()}","contentId":"099","contentType":"Channel","channelno":"099","mode":"prod","deviceId":"${java.util.UUID.randomUUID().toString().replace("-", "").take(18)}","deviceType":"ANDROID_WEB"}""", 16384)
                    else net.fetch("https://www.mytvsuper.com/api/auth/getSession/self/", limit = 16384)
                if (r == null || r.code != 200) return result(null)
                val body = runCatching { com.google.gson.JsonParser.parseString(r.body).asJsonObject }.getOrNull() ?: return result(null)
                if (viu) when (body.get("responseCode")?.takeIf { it.isJsonPrimitive }?.asString) {
                    "SUCCESS" -> result(true, "HK"); "GEO_CHECK_FAIL" -> result(false); else -> result(null)
                } else result(body.get("supported_country")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean,
                    body.get("country_code")?.takeIf { it.isJsonPrimitive }?.asString)
            }
            QueryService.HOYTV, QueryService.RTHK -> {
                val url = if (service == QueryService.HOYTV) "https://hoytv-live-stream.hoy.tv/ch77/index-fhd.m3u8"
                    else "https://rthktv31-live.akamaized.net/hls/live/2036818/RTHKTV31/stream1/streamPlaylist.m3u8"
                val r = net.fetch(url, follow = false, head = true) ?: return result(null)
                when { r.code == 200 && r.headers["Content-Type"].orEmpty().contains("mpegurl", true) -> result(true, "HK")
                    r.code in setOf(403, 451) && r.headers["cf-mitigated"] != "challenge" -> result(false); else -> result(null) }
            }
            else -> error("Missing trace host for $service")
        }
    }
}
