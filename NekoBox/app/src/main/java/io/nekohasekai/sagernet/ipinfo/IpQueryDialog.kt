package io.nekohasekai.sagernet.ipinfo

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatButton
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.getColour
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ui.LargeEditorSheet
import io.nekohasekai.sagernet.widget.GroupPillTabLayout
import io.nekohasekai.sagernet.widget.GroupTabPill
import kotlinx.coroutines.*
import okhttp3.*
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

object IpQueryDialog {

    private const val TIMEOUT_S = 10L

    // ipx.al API — real endpoints verified against live response
    // GET /json          → current egress IP
    // GET /json?ip=X     → query specific IP
    private const val IPX_AL_BASE = "https://ipx.al/json"
    private const val IPX_AL_QUERY = "https://ipx.al/json?ip="

    // ── HTTP client ───────────────────────────────────────────────────────────

    private fun httpClient(): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .callTimeout(TIMEOUT_S, TimeUnit.SECONDS)
            .connectTimeout(TIMEOUT_S, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_S, TimeUnit.SECONDS)
            .followRedirects(true)
        val isConnected = runCatching { DataStore.serviceState.connected }.getOrDefault(false)
        val mixedPort = if (isConnected) runCatching { DataStore.mixedPort }.getOrDefault(0) else 0
        if (mixedPort in 1..65535) {
            builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", mixedPort)))
        }
        return builder.build()
    }

    // ── ipx.al query ─────────────────────────────────────────────────────────
    // Real response shape (truncated fields shown):
    //   ip, asn (int), org, location.{country,city}, native.{verdict,regCountry},
    //   type.verdict, health.{score,grade,ipType}

    suspend fun queryIpxAl(ip: String = ""): IpxAlResult? = withContext(Dispatchers.IO) {
        try {
            val url = if (ip.isBlank()) IPX_AL_BASE else "$IPX_AL_QUERY$ip"
            val req = Request.Builder().url(url)
                .header("User-Agent", IpInfoStore.PROBE_USER_AGENT)
                .header("Accept", "application/json").build()
            val body = httpClient().newCall(req).execute().use { it.body?.string() }
                ?: return@withContext null
            val obj = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull()
                ?: return@withContext null
            val loc = obj.getAsJsonObject("location")
            val nat = obj.getAsJsonObject("native")
            val typ = obj.getAsJsonObject("type")
            val hlt = obj.getAsJsonObject("health")
            IpxAlResult(
                ip              = obj["ip"]?.asString.orEmpty(),
                countryCode     = loc?.get("country")?.asString.orEmpty(),
                city            = loc?.get("city")?.asString.orEmpty(),
                asn             = obj["asn"]?.asInt?.let { "AS$it" }.orEmpty(),
                org             = obj["org"]?.asString.orEmpty(),
                isNative        = nat?.get("verdict")?.asString == "native",
                type            = typ?.get("verdict")?.asString.orEmpty(),   // "residential"/"datacenter"/"mobile"
                grade           = hlt?.get("grade")?.asString.orEmpty(),
                blacklist       = (hlt?.get("score")?.asInt ?: 100) < 60,
                registeredCountry = nat?.get("regCountry")?.asString.orEmpty(),
            )
        } catch (_: Exception) { null }
    }

    // ── Entry IP resolution ───────────────────────────────────────────────────
    // 1. If host is already an IP literal → query ipx.al directly.
    // 2. Otherwise resolve via physical network DNS (avoids TUN FakeDNS), then
    //    query ipx.al for each resolved IP to get location/ASN info.

    suspend fun resolveEntryIps(host: String): List<EntryIpResult> = withContext(Dispatchers.IO) {
        if (IpInfoStore.isIpLiteral(host)) {
            val r = queryIpxAl(host) ?: return@withContext emptyList()
            return@withContext listOf(EntryIpResult(r.ip, buildGeoLabel(r), "IP"))
        }
        val addresses = runCatching {
            SagerNet.underlyingNetwork?.getAllByName(host)
        }.getOrNull() ?: runCatching {
            java.net.InetAddress.getAllByName(host)
        }.getOrNull() ?: return@withContext emptyList()

        val ips = addresses.asSequence()
            .mapNotNull { it.hostAddress?.split("%")?.first() }
            .filter { IpInfoStore.isUsableEntryIp(it) }
            .distinct()
            .take(3)
            .toList()

        if (ips.isEmpty()) return@withContext emptyList()

        ips.map { ip ->
            async {
                val r = runCatching { queryIpxAl(ip) }.getOrNull()
                EntryIpResult(ip, r?.let { buildGeoLabel(it) }.orEmpty(), "")
            }
        }.awaitAll().filter { it.ip.isNotBlank() }
    }

    private fun buildGeoLabel(r: IpxAlResult): String {
        val parts = listOf(r.countryCode, r.city).filter(String::isNotBlank)
        val isp = r.org.ifBlank { r.asn }
        return buildString {
            append(parts.joinToString(" "))
            if (isp.isNotBlank()) { if (isNotEmpty()) append(" "); append(isp) }
        }.trim()
    }

    // ── AI unlock detection ──────────────────────────────────────────────────

    private val OPENAI_BLOCKED = setOf("CN","HK","MO","RU","IR","KP","SY","CU","VE","BY","AF","SS","YE","ZW","MM","SD","SO","CF")
    private val CLAUDE_BLOCKED = setOf("CN","HK","MO","RU","IR","KP","SY","CU","BY","VN","TR","AF","SS","YE","ZW","MM","SD","SO","CF","VE")

    suspend fun checkAiUnlock(): List<UnlockResult> = withContext(Dispatchers.IO) {
        val client = httpClient()
        listOf(
            async { checkCfTrace(client, "chatgpt.com", OPENAI_BLOCKED, "ChatGPT") },
            async { checkCfTrace(client, "api.anthropic.com", CLAUDE_BLOCKED, "Claude") },
            async { checkGemini(client) },
            async { checkCfTrace(client, "api.x.ai", emptySet(), "Grok") },
            async { checkCfTrace(client, "www.perplexity.ai", emptySet(), "Perplexity") },
        ).awaitAll()
    }

    private suspend fun checkCfTrace(
        client: OkHttpClient, domain: String, blocked: Set<String>, label: String,
    ): UnlockResult = withTimeoutOrNull(TIMEOUT_S * 1000) {
        try {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val noRedirect = client.newBuilder().followRedirects(false).build()
            val body = noRedirect.newCall(
                Request.Builder().url("https://$domain/cdn-cgi/trace")
                    .header("User-Agent", IpInfoStore.PROBE_USER_AGENT)
                    .header("Accept-Language", "en-US,en;q=0.9").build()
            ).execute().use { it.body?.string().orEmpty() }
            val latency = android.os.SystemClock.elapsedRealtime() - t0
            val loc = Regex("loc=([A-Z]{2})").find(body)?.groupValues?.get(1).orEmpty()
            if (loc.isBlank()) UnlockResult(label, false, "", latency)
            else UnlockResult(label, loc !in blocked, loc, latency)
        } catch (_: Exception) { UnlockResult(label, false, "", -1) }
    } ?: UnlockResult(label, false, "", -1)

    private suspend fun checkGemini(client: OkHttpClient): UnlockResult = withTimeoutOrNull(TIMEOUT_S * 1000) {
        try {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val resp = client.newCall(
                Request.Builder().url("https://gemini.google.com/")
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36")
                    .header("Accept-Language", "en-US,en;q=0.9").build()
            ).execute()
            val latency = android.os.SystemClock.elapsedRealtime() - t0
            val finalUrl = resp.request.url.toString()
            val body = resp.body?.string().orEmpty()
            resp.close()
            val blocked = finalUrl.contains("sorry.google.com") ||
                listOf("not supported in your country", "isn't supported in your country",
                    "not available in your country", "unavailable in your country",
                    "not currently supported", "isn't currently supported",
                    "不支持您所在的国家", "无法在您所在的国家")
                    .any { body.contains(it, ignoreCase = true) }
            val regionMatch = Regex(",2,1,200,\"([A-Z]{3})\"").find(body)
                ?: Regex("\\[1,null,null,\\d+,\\d+,\"([A-Z]{3})\"").find(body)
            val region3 = regionMatch?.groupValues?.getOrNull(1)
            val region = when (region3) {
                "CHN" -> "CN"; "USA" -> "US"; "GBR" -> "GB"; "JPN" -> "JP"
                "SGP" -> "SG"; "HKG" -> "HK"; "TWN" -> "TW"; "KOR" -> "KR"
                "DEU" -> "DE"; "FRA" -> "FR"; "AUS" -> "AU"; "CAN" -> "CA"
                else -> region3?.take(2)
            }
            val unlocked = !blocked && (body.contains("\"45631641\":true") || region != null)
            UnlockResult("Gemini", if (blocked) false else unlocked, region.orEmpty(), latency)
        } catch (_: Exception) { UnlockResult("Gemini", false, "", -1) }
    } ?: UnlockResult("Gemini", false, "", -1)

    // ── Streaming unlock detection ───────────────────────────────────────────

    suspend fun checkStreamingUnlock(): List<UnlockResult> = withContext(Dispatchers.IO) {
        val client = httpClient()
        listOf(
            async { checkNetflix(client) },
            async { checkYouTube(client) },
            async { checkDisney(client) },
            async { checkSpotify(client) },
            async { checkTikTok(client) },
        ).awaitAll()
    }

    private suspend fun checkNetflix(client: OkHttpClient): UnlockResult = withTimeoutOrNull(TIMEOUT_S * 1000) {
        try {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val noRedir = client.newBuilder().followRedirects(false).build()
            val r1 = noRedir.newCall(
                Request.Builder().url("https://www.netflix.com/title/70143836")
                    .header("User-Agent", IpInfoStore.PROBE_USER_AGENT).build()
            ).execute()
            val latency = android.os.SystemClock.elapsedRealtime() - t0
            val loc1 = r1.header("Location").orEmpty()
            val code1 = r1.code; r1.close()
            if (code1 == 200 || (code1 in 301..302 && loc1.contains("/title/70143836"))) {
                val region = Regex("netflix\\.com/([a-z]{2})(?:-[a-z]{2})?/title/")
                    .find(loc1)?.groupValues?.get(1)?.uppercase().orEmpty()
                return@withTimeoutOrNull UnlockResult("Netflix", true, region, latency)
            }
            val r2 = noRedir.newCall(
                Request.Builder().url("https://www.netflix.com/title/81280792")
                    .header("User-Agent", IpInfoStore.PROBE_USER_AGENT).build()
            ).execute()
            val loc2 = r2.header("Location").orEmpty()
            val code2 = r2.code; r2.close()
            if (code2 in 301..302 && loc2.contains("/title/81280792"))
                UnlockResult("Netflix", true, "", latency)
            else UnlockResult("Netflix", false, "", latency)
        } catch (_: Exception) { UnlockResult("Netflix", false, "", -1) }
    } ?: UnlockResult("Netflix", false, "", -1)

    private suspend fun checkYouTube(client: OkHttpClient): UnlockResult = withTimeoutOrNull(TIMEOUT_S * 1000) {
        try {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val resp = client.newCall(
                Request.Builder().url("https://www.youtube.com/premium")
                    .header("User-Agent", IpInfoStore.PROBE_USER_AGENT)
                    .header("Accept-Language", "en-US,en;q=0.9").build()
            ).execute()
            val latency = android.os.SystemClock.elapsedRealtime() - t0
            val finalUrl = resp.request.url.toString()
            val src = resp.body?.source()
            val sb = StringBuilder()
            if (src != null) while (!src.exhausted() && sb.length < 150 * 1024) sb.append(src.readUtf8(4096))
            resp.close()
            val body = sb.toString()
            val blocked = finalUrl.contains("sorry.google.com") ||
                body.contains("Premium is not available in your country") ||
                body.contains("unavailable in your country")
            val region = Regex("\"INNERTUBE_CONTEXT_GL\"\\s*:\\s*\"([A-Z]{2})\"")
                .find(body)?.groupValues?.get(1)
                ?: Regex("\"countryCode\"\\s*:\\s*\"([A-Z]{2})\"").find(body)?.groupValues?.get(1)
                    .orEmpty()
            UnlockResult("YouTube", !blocked && resp.code == 200, region, latency)
        } catch (_: Exception) { UnlockResult("YouTube", false, "", -1) }
    } ?: UnlockResult("YouTube", false, "", -1)

    private suspend fun checkDisney(client: OkHttpClient): UnlockResult = withTimeoutOrNull(TIMEOUT_S * 1000) {
        try {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val resp = client.newCall(
                Request.Builder().url("https://www.disneyplus.com/")
                    .header("User-Agent", IpInfoStore.PROBE_USER_AGENT).build()
            ).execute()
            val latency = android.os.SystemClock.elapsedRealtime() - t0
            val finalUrl = resp.request.url.toString()
            val region = resp.header("physical-location") ?: resp.header("region").orEmpty()
            resp.close()
            val unlocked = resp.code == 200 && !finalUrl.contains("unavailable")
            UnlockResult("Disney+", unlocked, region, latency)
        } catch (_: Exception) { UnlockResult("Disney+", false, "", -1) }
    } ?: UnlockResult("Disney+", false, "", -1)

    private suspend fun checkSpotify(client: OkHttpClient): UnlockResult = withTimeoutOrNull(TIMEOUT_S * 1000) {
        try {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val resp = client.newCall(
                Request.Builder().url("https://www.spotify.com/signup")
                    .header("User-Agent", IpInfoStore.PROBE_USER_AGENT).build()
            ).execute()
            val latency = android.os.SystemClock.elapsedRealtime() - t0
            val finalUrl = resp.request.url.toString()
            val body = resp.body?.string().orEmpty().take(48 * 1024)
            resp.close()
            if (finalUrl.contains("why-not-available") || resp.code == 403 || resp.code == 429)
                return@withTimeoutOrNull UnlockResult("Spotify", false, "", latency)
            val region = Regex("spotify\\.com/([a-z]{2})(?:-[a-z]{2})?/").find(finalUrl)?.groupValues?.get(1)?.uppercase()
                ?: Regex("geoCountry\"?\\s*:\\s*\"([A-Z]{2})\"").find(body)?.groupValues?.get(1).orEmpty()
            UnlockResult("Spotify", resp.code < 400, region, latency)
        } catch (_: Exception) { UnlockResult("Spotify", false, "", -1) }
    } ?: UnlockResult("Spotify", false, "", -1)

    private suspend fun checkTikTok(client: OkHttpClient): UnlockResult = withTimeoutOrNull(TIMEOUT_S * 1000) {
        for (host in listOf("perfops1.byteperf.com", "perfops2.byteperf.com")) {
            try {
                val t0 = android.os.SystemClock.elapsedRealtime()
                val resp = client.newBuilder().followRedirects(false).build().newCall(
                    Request.Builder().url("https://$host/500b-bench.jpg")
                        .head().header("User-Agent", IpInfoStore.PROBE_USER_AGENT).build()
                ).execute()
                val latency = android.os.SystemClock.elapsedRealtime() - t0
                val via = resp.header("via").orEmpty()
                resp.close()
                if (resp.code == 200) {
                    val region = Regex("oversea-([A-Z]{2})-", RegexOption.IGNORE_CASE)
                        .find(via)?.groupValues?.get(1)?.uppercase().orEmpty()
                    return@withTimeoutOrNull UnlockResult("TikTok", true, region, latency)
                }
            } catch (_: Exception) { /* try next host */ }
        }
        UnlockResult("TikTok", false, "", -1)
    } ?: UnlockResult("TikTok", false, "", -1)


    // ---- Data classes ----

    data class IpxAlResult(
        val ip: String,
        val country: String,         // location.country  e.g. "CN"
        val countryCode: String,     // same value used as ISO code
        val city: String,            // location.city
        val asn: String,             // "AS17623"
        val org: String,             // org field
        val nativeVerdict: String,   // native.verdict  e.g. "native" / "foreign"
        val ipType: String,          // type.verdict  e.g. "mobile" / "datacenter" / "residential"
        val healthScore: Int,        // health.score 0-100
        val healthGrade: String,     // health.grade  e.g. "极佳"
        val blacklisted: Boolean,    // health.score < 60
        val registeredCountry: String, // native.regCountry
    )

    data class EntryIpResult(
        val ip: String,
        val location: String,   // "CN Shenzhen China Unicom" etc.
    )

    data class UnlockResult(
        val name: String,
        val unlocked: Boolean,
        val region: String,
        val latencyMs: Long,
    )

    // ---- UI ----

    fun show(activity: AppCompatActivity, groupId: Long?) {
        activity.lifecycleScope.launch(Dispatchers.Main) {
            val profileId = DataStore.selectedProxy
            val profile = withContext(Dispatchers.IO) { SagerDatabase.proxyDao.getById(profileId) }
            val serverHost = profile?.requireBean()?.serverAddress.orEmpty()
            buildDialog(activity, serverHost)
        }
    }

    private fun buildDialog(activity: AppCompatActivity, serverHost: String) {
        val ctx = activity

        // Root container for setDetails()
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        // ── Search bar ──────────────────────────────────────────────────────
        val searchEdit = EditText(ctx).apply {
            hint = ctx.getString(R.string.ip_query_search_hint)
            background = null
            setSingleLine(true)
            textSize = 14f
            setPadding(ctx.dp(8), 0, ctx.dp(8), 0)
        }
        val searchGo = androidx.appcompat.widget.AppCompatButton(ctx).apply {
            text = "→"
            isAllCaps = false
            textSize = 16f
            setBackgroundColor(ctx.getColorAttr(androidx.appcompat.R.attr.colorPrimary))
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(0, 0, 0, 0)
            minWidth = ctx.dp(48); minimumWidth = ctx.dp(48)
        }
        val searchRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_surge_ip_panel)?.mutate()
            setPadding(ctx.dp(14), 0, 0, 0)
            addView(TextView(ctx).apply { text = "🔍"; textSize = 16f },
                LinearLayout.LayoutParams(-2, -2))
            addView(searchEdit, LinearLayout.LayoutParams(0, ctx.dp(48), 1f))
            addView(searchGo, LinearLayout.LayoutParams(ctx.dp(56), ctx.dp(48)))
        }
        root.addView(searchRow, LinearLayout.LayoutParams(-1, ctx.dp(48)).apply {
            bottomMargin = ctx.dp(12)
        })

        // ── Tabs ─────────────────────────────────────────────────────────────
        val tabs = GroupPillTabLayout(ctx).apply { manualCentering = true }
        listOf(R.string.ip_query_tab_report, R.string.ip_query_tab_ai, R.string.ip_query_tab_streaming)
            .forEach { strRes ->
                val tab = tabs.newTab()
                GroupTabPill.bindTab(tab, ctx.getString(strRes))
                tabs.addTab(tab, false)
            }
        root.addView(tabs, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ctx.dp(8) })

        // ── Content host ─────────────────────────────────────────────────────
        val reportPane   = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val aiPane       = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val streamPane   = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val panes = listOf(reportPane, aiPane, streamPane)

        val contentHost = FrameLayout(ctx)
        panes.forEach { p ->
            contentHost.addView(p, FrameLayout.LayoutParams(-1, -2))
        }
        root.addView(contentHost, LinearLayout.LayoutParams(-1, -2))

        // ── Sheet ─────────────────────────────────────────────────────────────
        val dialog = io.nekohasekai.sagernet.ui.LargeEditorSheet(
            activity, R.string.ip_query_title, null,
            centerTitle = true, alwaysExpanded = false,
        )
        dialog.input.visibility = View.GONE
        dialog.save.visibility  = View.GONE
        dialog.trash.visibility = View.GONE
        dialog.setDetails(root)

        // ── Reload button: replace trash icon's role ──────────────────────────
        val reloadBtn = dialog.close   // close is at the left; we keep it as dismiss

        var currentTab = 0
        var queryJob: Job? = null

        fun showPane(idx: Int) = panes.forEachIndexed { i, p ->
            p.visibility = if (i == idx) View.VISIBLE else View.GONE
        }

        fun startQuery(host: String) {
            queryJob?.cancel()
            // Show loading placeholder
            reportPane.removeAllViews(); aiPane.removeAllViews(); streamPane.removeAllViews()
            listOf(reportPane, aiPane, streamPane).forEach { pane ->
                pane.addView(TextView(ctx).apply {
                    text = "⏳ 检测中…"
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setPadding(0, ctx.dp(24), 0, ctx.dp(24))
                })
            }
            showPane(currentTab)

            queryJob = activity.lifecycleScope.launch {
                val exit: IpxAlResult?
                val entries: List<EntryIpResult>
                val aiList: List<UnlockResult>
                val strList: List<UnlockResult>
                coroutineScope {
                    val exitD   = async { queryExitIp("") }
                    val entryD  = async { resolveEntryIps(host) }
                    val aiD     = async { checkAiUnlock() }
                    val streamD = async { checkStreamingUnlock() }
                    exit    = exitD.await()
                    entries = entryD.await()
                    aiList  = aiD.await()
                    strList = streamD.await()
                }

                withContext(Dispatchers.Main) {
                    if (!dialog.isShowing) return@withContext
                    renderReportPane(ctx, reportPane, exit, entries)
                    renderUnlockPane(ctx, aiPane, aiList)
                    renderUnlockPane(ctx, streamPane, strList)
                    showPane(currentTab)
                }
            }
        }

        // Tab tap
        tabs.onGroupTap = { pos ->
            currentTab = pos
            showPane(pos)
        }

        // → button
        searchGo.setOnClickListener {
            val q = searchEdit.text.toString().trim()
            startQuery(q.ifBlank { serverHost })
        }

        // Initial tab + auto-query
        tabs.selectTab(tabs.getTabAt(0), false)
        showPane(0)
        startQuery(serverHost.ifBlank { "" })

        dialog.show()
    }

    // ── Render helpers ───────────────────────────────────────────────────────

    private fun renderReportPane(
        ctx: Context, pane: LinearLayout,
        exit: IpxAlResult?, entries: List<EntryIpResult>,
    ) {
        pane.removeAllViews()
        if (exit != null) {
            // Landing IP card
            val flag = IpOwner.countryFlag(exit.countryCode.ifBlank { exit.country })
            val landCard = card(ctx)
            cardRow(ctx, landCard, "$flag ${exit.ip}", "", bold1 = true)
            cardRow(ctx, landCard, ctx.getString(R.string.ip_query_region), "${exit.country} ${exit.city}".trim())
            cardRow(ctx, landCard, ctx.getString(R.string.ip_query_asn), exit.asn)
            cardRow(ctx, landCard, ctx.getString(R.string.ip_query_org), exit.org)
            pane.addView(landCard, lp(ctx, bottomDp = 8))

            // 2×2 small cards
            val grid = GridLayout(ctx).apply { columnCount = 2; useDefaultMargins = false }
            val regFlag = IpOwner.countryFlag(exit.registeredCountry.ifBlank { exit.countryCode })
            smallCard(ctx, grid, ctx.getString(R.string.ip_query_registered),
                "$regFlag ${exit.registeredCountry.ifBlank { exit.country }}".trim(), -1)
            val isNative = exit.nativeVerdict == "native"
            smallCard(ctx, grid, ctx.getString(R.string.ip_query_native),
                if (isNative) ctx.getString(R.string.ip_query_native_yes) else ctx.getString(R.string.ip_query_native_no),
                if (isNative) 0xFF10B981.toInt() else 0xFFF59E0B.toInt())
            smallCard(ctx, grid, ctx.getString(R.string.ip_query_type),
                exit.ipType.ifBlank { "未知" }, -1)
            smallCard(ctx, grid, ctx.getString(R.string.ip_query_blacklist),
                if (!exit.blacklisted) "${exit.healthGrade} (${exit.healthScore})"
                else ctx.getString(R.string.ip_query_blacklist_flagged),
                if (!exit.blacklisted) 0xFF10B981.toInt() else 0xFFEF4444.toInt())
            pane.addView(grid, lp(ctx, bottomDp = 12))
        }

        // Entry IPs
        if (entries.isNotEmpty()) {
            val entryCard = card(ctx)
            cardRow(ctx, entryCard, ctx.getString(R.string.ip_query_entry_ip), "", bold1 = true)
            entries.take(6).forEach { e -> cardRow(ctx, entryCard, e.ip, e.location) }
            pane.addView(entryCard, lp(ctx, bottomDp = 8))
        } else {
            pane.addView(TextView(ctx).apply {
                text = ctx.getString(R.string.ip_query_entry_none)
                textSize = 13f; gravity = Gravity.CENTER
                setPadding(0, ctx.dp(8), 0, ctx.dp(8))
            })
        }
    }

    private fun renderUnlockPane(ctx: Context, pane: LinearLayout, results: List<UnlockResult>) {
        pane.removeAllViews()
        val unlockCard = card(ctx)
        for (r in results) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, ctx.dp(5), 0, ctx.dp(5))
            }
            val dotColor = when {
                r.unlocked  -> 0xFF10B981.toInt()
                r.latencyMs < 0 -> 0xFFAAAAAA.toInt()  // error/timeout
                else        -> 0xFFEF4444.toInt()
            }
            row.addView(TextView(ctx).apply {
                text = "●"; textSize = 13f
                setTextColor(dotColor)
                setPadding(0, 0, ctx.dp(8), 0)
            })
            row.addView(TextView(ctx).apply {
                text = r.name; textSize = 15f
                setTextColor(ctx.getColour(R.color.surge_text_primary))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            val regionTxt = r.region.takeIf { it.isNotBlank() }?.let {
                "${IpOwner.countryFlag(it)} $it"
            }.orEmpty()
            val metaTxt = buildString {
                if (regionTxt.isNotBlank()) append(regionTxt)
                if (r.latencyMs > 0) { if (isNotEmpty()) append("  "); append("${r.latencyMs}ms") }
                if (r.latencyMs < 0) append("超时/错误")
            }
            row.addView(TextView(ctx).apply {
                text = metaTxt; textSize = 12f
                setTextColor(ctx.getColour(R.color.surge_text_secondary))
            })
            unlockCard.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        pane.addView(unlockCard, lp(ctx, bottomDp = 8))
    }

    // ── Card builders ────────────────────────────────────────────────────────

    private fun card(ctx: Context) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = ContextCompat.getDrawable(ctx, R.drawable.bg_surge_ip_panel)
        setPadding(ctx.dp(12), ctx.dp(10), ctx.dp(12), ctx.dp(10))
    }

    private fun cardRow(ctx: Context, container: LinearLayout, label: String, value: String, bold1: Boolean = false) {
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(TextView(ctx).apply {
            text = label; textSize = if (bold1 && value.isEmpty()) 15f else 13f
            if (bold1 && value.isEmpty()) setTypeface(typeface, Typeface.BOLD)
            setTextColor(ctx.getColour(if (bold1 && value.isEmpty()) R.color.surge_text_primary else R.color.surge_text_secondary))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (value.isNotBlank()) {
            row.addView(TextView(ctx).apply {
                text = value; textSize = 13f; gravity = Gravity.END
                setTextColor(ctx.getColour(R.color.surge_text_primary))
            }, LinearLayout.LayoutParams(0, -2, 2f))
        }
        container.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ctx.dp(3) })
    }

    private fun smallCard(ctx: Context, grid: GridLayout, title: String, value: String, valueColor: Int) {
        val c = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_surge_ip_panel)
            setPadding(ctx.dp(10), ctx.dp(8), ctx.dp(10), ctx.dp(8))
        }
        c.addView(TextView(ctx).apply {
            text = title; textSize = 11f
            setTextColor(ctx.getColour(R.color.surge_text_secondary))
        })
        c.addView(TextView(ctx).apply {
            text = value; textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            if (valueColor != -1) setTextColor(valueColor)
            else setTextColor(ctx.getColour(R.color.surge_text_primary))
        })
        val p = GridLayout.LayoutParams().apply {
            width = 0
            columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1, 1f)
            setMargins(ctx.dp(4), ctx.dp(4), ctx.dp(4), ctx.dp(4))
        }
        grid.addView(c, p)
    }

    private fun lp(ctx: Context, bottomDp: Int = 0) =
        LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ctx.dp(bottomDp) }

    private fun Context.dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
}
