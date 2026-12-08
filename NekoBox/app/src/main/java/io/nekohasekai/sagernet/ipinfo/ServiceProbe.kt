package io.nekohasekai.sagernet.ipinfo

import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.Request
import io.nekohasekai.sagernet.R
import java.util.Locale

internal data class ProbeReply(val code: Int, val url: HttpUrl, val headers: Headers, val body: String)
internal fun serviceRequest(url: String, head: Boolean): Request {
    val chrome = when (url) {
        "https://gemini.google.com/" -> 133
        "https://music.youtube.com/" -> 128
        else -> 143
    }
    val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chrome.0.0.0 Safari/537.36"
    return Request.Builder().url(url).header("User-Agent", ua).header("Accept-Language", "en-US,en;q=0.9").apply {
        if (head) head()
        if (url == "https://gemini.google.com/") {
            header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.7")
            header("sec-ch-ua", "\"Not(A:Brand\";v=\"99\", \"Google Chrome\";v=\"133\", \"Chromium\";v=\"133\"")
            header("sec-ch-ua-mobile", "?0")
            header("sec-ch-ua-platform", "\"Windows\"")
            header("sec-fetch-dest", "document")
            header("sec-fetch-mode", "navigate")
            header("sec-fetch-site", "none")
            header("sec-fetch-user", "?1")
            header("upgrade-insecure-requests", "1")
        }
    }.build()
}

internal interface ProbeTransport {
    suspend fun fetchService(url: String, follow: Boolean = true, head: Boolean = false, limit: Long = 0): ProbeReply? =
        fetch(url, follow, head, limit)
    suspend fun fetch(url: String, follow: Boolean = true, head: Boolean = false, limit: Long = 0): ProbeReply?
}

internal enum class QueryPage { REPORT, AI, STREAMING }
internal enum class ProbeStatus { AVAILABLE, BLOCKED, LIMITED, FLAGGED, UNKNOWN }
internal data class ProbeResult(val status: ProbeStatus, val region: String = "", val ms: Long = -1)

internal enum class QueryService(val page: QueryPage, val label: String, val icon: Int, val traceHost: String? = null) {
    OPENAI(QueryPage.AI, "ChatGPT", R.drawable.query_openai, "chatgpt.com"),
    CLAUDE(QueryPage.AI, "Claude", R.drawable.query_claude, "api.anthropic.com"),
    GEMINI(QueryPage.AI, "Gemini", R.drawable.query_googlegemini),
    GROK(QueryPage.AI, "Grok", R.drawable.query_x, "api.x.ai"),
    OPENROUTER(QueryPage.AI, "OpenRouter", R.drawable.query_openrouter, "openrouter.ai"),
    OPENCODE(QueryPage.AI, "OpenCode", R.drawable.query_opencode, "opencode.ai"),
    SUNO(QueryPage.AI, "Suno", R.drawable.query_suno, "suno.com"),
    CLOUDFLARE(QueryPage.AI, "Cloudflare", R.drawable.query_cloudflare, "api.cloudflare.com"),
    PERPLEXITY(QueryPage.AI, "Perplexity", R.drawable.query_perplexity, "www.perplexity.ai"),
    NETFLIX(QueryPage.STREAMING, "Netflix", R.drawable.query_netflix),
    DISNEY(QueryPage.STREAMING, "Disney+", R.drawable.query_disney),
    YOUTUBE(QueryPage.STREAMING, "YouTube", R.drawable.query_youtube),
    YOUTUBEMUSIC(QueryPage.STREAMING, "YouTube Music", R.drawable.query_youtubemusic),
    SPOTIFY(QueryPage.STREAMING, "Spotify", R.drawable.query_spotify),
    TIKTOK(QueryPage.STREAMING, "TikTok", R.drawable.query_tiktok),
    IQIYI(QueryPage.STREAMING, "iQIYI", R.drawable.query_iqiyi),
    CRUNCHYROLL(QueryPage.STREAMING, "Crunchyroll", R.drawable.query_crunchyroll, "crunchyroll.com"),
}

/** Region and service reachability checks from Bettbox. */
internal object ServiceProbe {
    private val openAiBlocked = "CN HK MO RU IR KP SY CU VE BY AF SS YE ZW MM SD SO CF".split(' ').toSet()
    private val claudeBlocked = openAiBlocked + setOf("VN", "TR")
    private val geminiBlocked = "CN CHN RU RUS BY BLR IR IRN KP PRK SY SYR CU CUB VE VEN MM MMR SD SDN AF AFG SS SSD YE YEM ZW ZWE".split(' ').toSet()
    private val countries = Locale.getISOCountries().toSet()
    private val iso3 = countries.associateBy { Locale("", it).isO3Country }

    // Bettbox utils.normalizeRegion also recognizes currency, market and edge-location codes.
    private val marketAliases = buildMap {
        val groups = """
        HK HKG HKD HONGKONG EASTASIA
        MO MFM MAC MOP MACAU
        TW TPE TSA KHH TXG TWN NTW TWD TAIPEI TAIWAN ROC
        JP NRT HND KIX ITM FUK NGO CTS OKA SDJ HIJ KMQ KOJ FSZ KIJ JPN JPY
        JP JAPAN JAPANEAST JAPANWEST TOKYO OSAKA
        KR ICN GMP PUS CJU TAE KOR KRW KOREA KOREACENTRAL KOREASOUTH SEOUL
        SG SIN SGP SGD SINGAPORE SOUTHEASTASIA
        MY KUL JHB BKI KCH PEN MYS MYR MALAYSIA
        TH THA THB BKK DMK CNX HKT THAILAND
        VN VNM VND HAN SGN DAD VIETNAM
        ID IDN IDR CGK DPS SUB INDONESIA
        PH PHP MNL CEB CRK PHILIPPINES
        GB GBR GBP LHR LGW LCY STN LTN MAN EDI BHX GLA BRS NCL UK UKSOUTH UKWEST
        GB LONDON
        DE DEU FRA MUC BER TXL HAM DUS STR CGN LEJ NUE HAJ GERMANY GERMANYWESTCENTRAL GERMANYNORTH FRANKFURT
        EU EUR
        CA CAD YYZ YVR YUL YYC YEG YOW YWG YHZ CANADA CANADACENTRAL CANADAEAST
        AU AUD SYD MEL BNE PER ADL CBR HBA DRW CNS OOL AUSTRALIA AUSTRALIAEAST AUSTRALIASOUTHEAST AUSTRALIACENTRAL SYDNEY
        AU MELBOURNE
        CN CNY PEK PKX PVG SHA CAN SZX CTU TFU CKG WUH XIY HGH NKG CGO TAO
        CN CSX XMN KMG URC TSN DLC SHE CHN CHINA
        IN BOM DEL BLR MAA HYD CCU AMD COK PNQ JAI NAG PAT INDIA CENTRALINDIA SOUTHINDIA WESTINDIA
        IN MUMBAI
        NZ AKL WLG CHC NEWZEALAND
        US LAX SFO SJC SAN OAK SMF BUR ONT SEA PDX DFW IAH AUS SAT DAL HOU
        US JFK EWR LGA BUF ORD MDW ATL MIA MCO TPA FLL JAX IAD DCA BOS DEN
        US PHX LAS RNO PHL PIT DTW MSP CLE CMH CVG CLT RDU BNA MEM SLC STL
        US MCI IND MKE OKC TUL SDF MSY ANC HNL OGG OMA BOI BHM USA USD EASTUS
        US EASTUS2 WESTUS WESTUS2 WESTUS3 CENTRALUS NORTHCENTRALUS SOUTHCENTRALUS WESTCENTRALUS
        FR CDG ORY MRS LYS NCE TLS BOD FRANCE FRANCECENTRAL FRANCESOUTH PARIS
        NL AMS RTM NETHERLANDS WESTEUROPE AMSTERDAM
        IE DUB ORK IRELAND NORTHEUROPE
        CH ZRH GVA BSL SWITZERLAND SWITZERLANDNORTH SWITZERLANDWEST ZURICH
        SE ARN BMA GOT MMX SWEDEN SWEDENCENTRAL STOCKHOLM
        NO OSL BGO SVG NORWAY NORWAYEAST NORWAYWEST
        DK CPH BLL DENMARK
        FI HEL FINLAND
        IS KEF ICELAND
        IT MXP LIN FCO CIA BLQ NAP VCE ITALY ITALYNORTH MILAN
        ES MAD BCN VLC AGP SVQ BIO SPAIN SPAINCENTRAL MADRID
        PT LIS OPO FAO PORTUGAL
        BE BRU BELGIUM
        AT VIE AUSTRIA
        PL WAW KRK GDN WRO POLAND POLANDCENTRAL WARSAW
        CZ PRG CZECH
        HU BUD HUNGARY
        RO OTP CLJ ROMANIA
        GR ATH SKG GREECE
        TR IST SAW ESB AYT ADB TURKEY TURKIYE
        UA KBP IEV ODS UKRAINE
        RU SVO DME VKO LED OVB SVX RUS RUSSIA
        BY MSQ BELARUS
        BG SOF
        HR ZAG
        SK BTS
        SI LJU
        EE TLL
        LV RIX
        LT VNO
        RS BEG
        CY LCA
        LU LUX
        AE DXB AUH DWC SHJ UAE UAENORTH UAECENTRAL DUBAI
        SA RUH JED DMM SAUDI
        QA DOH QATAR
        IL TLV ISRAEL ISRAELCENTRAL
        BH BAH
        OM MCT
        KW KWI
        JO AMM
        EG CAI EGYPT
        ZA JNB CPT DUR SOUTHAFRICA SOUTHAFRICANORTH SOUTHAFRICAWEST
        KE NBO
        NG LOS ABV
        MA CMN
        MX MEX GDL MTY QRO CUN TIJ MEXICO MEXICOCENTRAL
        BR GRU GIG BSB CGH SDU CNF POA REC SSA CWB FOR BRAZIL BRAZILSOUTH BRAZILSOUTHEAST
        AR EZE AEP COR ARGENTINA
        CL SCL CHILE CHILECENTRAL
        CO BOG COLOMBIA
        PE LIM PERU
        PA PTY PANAMA
        """.trimIndent()
        for (line in groups.lineSequence()) {
            val codes = line.split(' ')
            for (alias in codes.drop(1)) put(alias, codes.first())
        }
    }

    private fun match(pattern: String, text: String) = Regex(pattern).find(text)?.groupValues?.get(1)
    private fun market(raw: String?): String {
        val code = raw.orEmpty().uppercase(Locale.ROOT)
        return marketAliases[code] ?: iso3[code] ?: code
    }

    private fun ProbeReply.onSite(domain: String) = url.isHttps && (url.host == domain || url.host == "www.$domain")
    private fun ProbeReply.challenge(): Boolean {
        if (headers["cf-mitigated"].equals("challenge", true)) return true
        if (headers["cf-ray"] == null && headers["server"]?.contains("cloudflare", true) != true) return false
        return code == 403 || code == 503 || listOf("challenges.cloudflare.com", "cf-chl-", "/cdn-cgi/challenge-platform/",
            "cf-turnstile", "__CF\$cv\$params").any { it in body }
    }

    private val unknown = ProbeResult(ProbeStatus.UNKNOWN)
    private val blocked = ProbeResult(ProbeStatus.BLOCKED)

    suspend fun check(service: QueryService, net: ProbeTransport): ProbeResult {
        val start = System.nanoTime()
        val verdict = when (service) {
            QueryService.GEMINI -> gemini(net.fetchService("https://gemini.google.com/", limit = 2 * 1024 * 1024))
            QueryService.NETFLIX -> netflix(net)
            QueryService.DISNEY -> disney(net.fetchService("https://www.disneyplus.com/", head = true))
            QueryService.YOUTUBE -> youtube(net.fetchService("https://www.youtube.com/premium", limit = 150 * 1024), music = false)
            QueryService.YOUTUBEMUSIC -> youtube(net.fetchService("https://music.youtube.com/", limit = 150 * 1024), music = true)
            QueryService.SPOTIFY -> spotify(net.fetchService("https://www.spotify.com/signup", limit = 48 * 1024))
            QueryService.TIKTOK -> tiktok(net)
            QueryService.IQIYI -> iqiyi(net.fetchService("https://www.iq.com/", head = true))
            else -> trace(service, net)
        }
        return verdict.copy(ms = (System.nanoTime() - start) / 1_000_000)
    }

    private suspend fun trace(service: QueryService, net: ProbeTransport): ProbeResult {
        val host = requireNotNull(service.traceHost)
        val r = net.fetchService("https://$host/cdn-cgi/trace", limit = 4096) ?: return unknown
        if (r.challenge()) return ProbeResult(ProbeStatus.FLAGGED)
        if (!r.onSite(host.removePrefix("www.")) || r.code !in 200..299 || '<' in r.body) return unknown
        val lines = r.body.lineSequence().filter { '=' in it }.associate {
            it.substringBefore('=').trim() to it.substringAfter('=').trim()
        }
        if (ReportAddress.literal(lines["ip"].orEmpty()) == null) return unknown
        val country = lines["loc"]?.uppercase(Locale.ROOT)?.takeIf { it in countries }.orEmpty()
        val excluded = when (service) {
            QueryService.OPENAI -> openAiBlocked
            QueryService.CLAUDE -> claudeBlocked
            else -> emptySet()
        }
        if (country.isEmpty() && excluded.isNotEmpty()) return unknown
        return ProbeResult(if (country in excluded) ProbeStatus.BLOCKED else ProbeStatus.AVAILABLE, country)
    }

    private fun gemini(r: ProbeReply?): ProbeResult {
        if (r == null) return unknown
        if (r.url.host == "sorry.google.com") return blocked
        if (!r.onSite("gemini.google.com") || r.challenge()) return unknown
        if ("unavailable" in r.url.encodedPath) return blocked
        if (r.code != 200) return unknown
        val body = r.body.replace("\\\"", "\"")
        val raw = match(",2,1,200,\"([A-Z]{3})\"", body) ?: match("\\[1,null,null,\\d+,\\d+,\"([A-Z]{3})\"", body)
        val country = iso3[raw] ?: marketAliases[raw].orEmpty()
        val unavailable = listOf("not supported in your country", "isn't supported in your country", "not available in your country",
            "unavailable in your country", "not currently supported", "isn't currently supported", "不支持您所在的国家",
            "不支持你所在的国家", "无法在您所在的国家", "無法在您所在的國家", "ご利用いただけません")
        val status = when {
            raw in geminiBlocked || country in geminiBlocked || unavailable.any { body.contains(it, true) } -> ProbeStatus.BLOCKED
            country.isNotEmpty() || "\"45631641\":true" in body || "45631641,null,true" in body -> ProbeStatus.AVAILABLE
            else -> ProbeStatus.UNKNOWN
        }
        return ProbeResult(status, country)
    }

    private fun ProbeReply.titleRedirect(id: String): HttpUrl? {
        if (code !in 301..302) return null
        val target = headers["location"]?.let(url::resolve) ?: return null
        return target.takeIf { it.isHttps && it.host in setOf("netflix.com", "www.netflix.com") &&
            Regex("^/(?:[a-z]{2}(?:-[a-z]{2})?/)?title/$id/?$").matches(it.encodedPath) }
    }

    private suspend fun netflix(net: ProbeTransport): ProbeResult {
        suspend fun title(id: String) = net.fetchService("https://www.netflix.com/title/$id", follow = false)
        fun region(target: HttpUrl?) = target?.let { match("^/([a-z]{2})(?:-[a-z]{2})?/title/", it.encodedPath) }?.uppercase(Locale.ROOT).orEmpty()
        val first = title("70143836") ?: return unknown
        val full = first.titleRedirect("70143836")
        if (first.onSite("netflix.com") && !first.challenge() && (first.code == 200 || full != null)) {
            return ProbeResult(ProbeStatus.AVAILABLE, region(full))
        }
        val second = title("81280792") ?: return unknown
        if (!second.onSite("netflix.com") || second.challenge()) return unknown
        val original = second.titleRedirect("81280792")
        // A first-title outage cannot establish that the catalog is originals-only.
        if (first.challenge() || !first.onSite("netflix.com") || first.code == 429 || first.code >= 500) return unknown
        if (original != null) return ProbeResult(ProbeStatus.LIMITED, region(original))
        return if (first.code in setOf(403, 404, 451) && second.code in setOf(403, 404, 451)) blocked else unknown
    }

    private fun disney(r: ProbeReply?): ProbeResult {
        if (r == null || !r.onSite("disneyplus.com") || r.challenge()) return unknown
        val region = (r.headers["physical-location"] ?: r.headers["region"]).orEmpty().trim().uppercase(Locale.ROOT)
        val status = when {
            "unavailable" in r.url.encodedPath || r.code == 451 -> ProbeStatus.BLOCKED
            r.code == 200 -> ProbeStatus.AVAILABLE
            else -> ProbeStatus.UNKNOWN
        }
        return ProbeResult(status, region)
    }

    private fun youtube(r: ProbeReply?, music: Boolean): ProbeResult {
        if (r == null) return unknown
        if (r.url.host == "sorry.google.com") return blocked
        if (!r.onSite(if (music) "music.youtube.com" else "youtube.com") || r.challenge()) return unknown
        if (music && "unavailable" in r.url.encodedPath) return blocked
        if (r.code != 200) return unknown
        val body = r.body
        val raw = if (music) match(""""(?:INNERTUBE_CONTEXT_GL|countryCode|GL)"\s*:\s*"([A-Z]{2})"""", body) else
            match(""""INNERTUBE_CONTEXT_GL"\s*:\s*"([A-Z]{2})"""", body)
                ?: match(""""countryCode"\s*:\s*"([A-Z]{2})"""", body)
                ?: match(""""REQUEST_DOMAIN"\s*:\s*"([a-zA-Z]{2})"""", body)
        val country = raw?.uppercase(Locale.ROOT)?.takeIf { it in countries }.orEmpty()
        val unavailable = body.contains("unavailable in your country", true) || body.contains("not available in your country", true)
        val status = when {
            music && (unavailable || body.contains("not available in your area", true) || country in setOf("CN", "RU")) -> ProbeStatus.BLOCKED
            unavailable -> ProbeStatus.FLAGGED
            country.isNotEmpty() -> ProbeStatus.AVAILABLE
            else -> ProbeStatus.UNKNOWN
        }
        return ProbeResult(status, country)
    }

    private fun spotify(r: ProbeReply?): ProbeResult {
        if (r == null || !r.onSite("spotify.com") || r.challenge()) return unknown
        val path = r.url.encodedPath
        val raw = match("^/([a-z]{2})(?:-[a-z]{2})?/", path) ?: match("geoCountry\"?\\s*:\\s*\"([A-Z]{2})\"", r.body)
        val status = when {
            "why-not-available" in path || r.code in setOf(403, 429, 451) -> ProbeStatus.BLOCKED
            r.code in 200..299 && ("signup" in r.url.pathSegments || raw != null) -> ProbeStatus.AVAILABLE
            else -> ProbeStatus.UNKNOWN
        }
        return ProbeResult(status, market(raw))
    }

    private suspend fun tiktok(net: ProbeTransport): ProbeResult {
        val first = net.fetchService("https://perfops1.byteperf.com/500b-bench.jpg", head = true)
        val r = first?.takeIf { it.code == 200 } ?: net.fetchService("https://perfops2.byteperf.com/500b-bench.jpg", head = true) ?: return unknown
        if (!r.url.isHttps || r.url.host !in setOf("perfops1.byteperf.com", "perfops2.byteperf.com") || r.challenge()) return unknown
        if (r.code == 451) return blocked
        if (r.code !in 200..299 || r.url.encodedPath != "/500b-bench.jpg" || r.headers["Content-Type"].orEmpty().contains("html", true)) return unknown
        val cinfo = (r.headers["x-response-cinfo"] ?: r.headers["x-request-ip"]).orEmpty().replace(Regex("""\d+\.\d+\.\d+\.\d+"""), "")
        val country = match("(?i)oversea-([a-z]{2})-", r.headers["via"].orEmpty()) ?: match("""\b([A-Z]{2})\b""", cinfo)
        return ProbeResult(ProbeStatus.AVAILABLE, market(country))
    }

    private fun iqiyi(r: ProbeReply?): ProbeResult {
        if (r == null || !r.onSite("iq.com") || r.challenge()) return unknown
        if (r.code == 451) return blocked
        if (r.code != 200) return unknown
        val headers = r.headers.values("set-cookie") + r.headers.values("x-custom-client-ip")
        val mod = match("(?i)\\bmod=([a-z]+)\\b", headers.joinToString(";"))
        return ProbeResult(ProbeStatus.AVAILABLE, market(mod))
    }
}
