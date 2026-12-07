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

    // ipx.al API
    private const val IPX_AL_URL = "https://ipx.al/api?ip="

    // 三网入口 IP 解析（首选 tcping.cn，兜底 antping）
    private const val TCPING_CN_URL = "https://www.tcping.cn/api/pingByAddress?host="
    private const val ANTPING_URL   = "https://antping.com/api/v1/ping?host="

    private fun httpClient(): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .callTimeout(TIMEOUT_S, TimeUnit.SECONDS)
            .connectTimeout(TIMEOUT_S, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_S, TimeUnit.SECONDS)
            .followRedirects(true)
        // 若 VPN 已连接，走 mixedPort 代理
        val isConnected = runCatching { DataStore.serviceState.connected }.getOrDefault(false)
        val mixedPort = if (isConnected) runCatching { DataStore.mixedPort }.getOrDefault(0) else 0
        if (mixedPort in 1..65535) {
            builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", mixedPort)))
        }
        return builder.build()
    }

    // ipx.al 落地 IP 查询
    suspend fun queryExitIp(ip: String): IpxAlResult? = withContext(Dispatchers.IO) {
        try {
            val url = if (ip.isBlank()) "https://ipx.al/api" else "$IPX_AL_URL$ip"
            val req = Request.Builder().url(url)
                .header("User-Agent", IpInfoStore.PROBE_USER_AGENT)
                .header("Accept", "application/json").build()
            val body = httpClient().newCall(req).execute().use { it.body?.string() } ?: return@withContext null
            val obj = JsonParser.parseString(body).asJsonObject
            IpxAlResult(
                ip              = obj["ip"]?.asString.orEmpty(),
                country         = obj["country"]?.asString.orEmpty(),
                countryCode     = obj["country_code"]?.asString.orEmpty(),
                region          = obj["region"]?.asString.orEmpty(),
                city            = obj["city"]?.asString.orEmpty(),
                asn             = obj["asn"]?.asString?.let { "AS$it" }.orEmpty(),
                org             = obj["org"]?.asString.orEmpty(),
                native          = obj["proxy"]?.asJsonObject?.get("type")?.asString?.contains("hosting", true) == false,
                blacklist       = obj["proxy"]?.asJsonObject?.get("proxy")?.asBoolean == true ||
                                  obj["abuse"]?.asJsonObject?.get("score")?.asInt?.let { it > 20 } == true,
                registeredCountry = obj["country_code"]?.asString.orEmpty(),
            )
        } catch (_: Exception) { null }
    }

    // 入口 IP 解析（域名 → IP 列表）
    // 若 server 本身是 IP，直接用 ipx.al 查；否则尝试三网 tcping.cn，兜底 antping
    suspend fun resolveEntryIps(host: String): List<EntryIpResult> = withContext(Dispatchers.IO) {
        if (IpInfoStore.isIpLiteral(host)) {
            val r = queryExitIp(host) ?: return@withContext emptyList()
            return@withContext listOf(EntryIpResult(r.ip, buildGeoLabel(r), ""))
        }
        resolveViaTcpingCn(host).ifEmpty { resolveViaAntping(host) }
    }

    private fun buildGeoLabel(r: IpxAlResult): String {
        val parts = listOf(r.country, r.region, r.city).filter(String::isNotBlank)
        val isp = r.org.ifBlank { r.asn }
        return (parts.joinToString("") + if (isp.isNotBlank()) " $isp" else "").trim()
    }

    private suspend fun resolveViaTcpingCn(host: String): List<EntryIpResult> = withContext(Dispatchers.IO) {
        try {
            val url = "$TCPING_CN_URL$host"
            val req = Request.Builder().url(url)
                .header("User-Agent", IpInfoStore.PROBE_USER_AGENT)
                .header("Accept", "application/json").build()
            // 入口 IP 解析走直连，不走代理
            val directClient = OkHttpClient.Builder().callTimeout(TIMEOUT_S, TimeUnit.SECONDS).build()
            val body = directClient.newCall(req).execute().use { it.body?.string() } ?: return@withContext emptyList()
            val arr = runCatching { JsonParser.parseString(body).asJsonObject.getAsJsonArray("data") }.getOrNull()
                ?: return@withContext emptyList()
            arr.mapNotNull { el ->
                runCatching {
                    val o = el.asJsonObject
                    val ip = o["ip"]?.asString ?: return@mapNotNull null
                    val location = o["location"]?.asString.orEmpty()
                    val isp = o["isp"]?.asString.orEmpty()
                    EntryIpResult(ip, "$location $isp".trim(), o["node"]?.asString.orEmpty())
                }.getOrNull()
            }
        } catch (_: Exception) { emptyList() }
    }

    private suspend fun resolveViaAntping(host: String): List<EntryIpResult> = withContext(Dispatchers.IO) {
        try {
            val url = "$ANTPING_URL$host"
            val req = Request.Builder().url(url)
                .header("User-Agent", IpInfoStore.PROBE_USER_AGENT)
                .header("Accept", "application/json").build()
            val directClient = OkHttpClient.Builder().callTimeout(TIMEOUT_S, TimeUnit.SECONDS).build()
            val body = directClient.newCall(req).execute().use { it.body?.string() } ?: return@withContext emptyList()
            val arr = runCatching { JsonParser.parseString(body).asJsonObject.getAsJsonArray("data") }.getOrNull()
                ?: return@withContext emptyList()
            arr.mapNotNull { el ->
                runCatching {
                    val o = el.asJsonObject
                    val ip = o["ip"]?.asString ?: return@mapNotNull null
                    val country = o["country"]?.asString.orEmpty()
                    val city = o["city"]?.asString.orEmpty()
                    val isp = o["isp"]?.asString.orEmpty()
                    EntryIpResult(ip, "$country$city $isp".trim(), o["name"]?.asString.orEmpty())
                }.getOrNull()
            }
        } catch (_: Exception) { emptyList() }
    }

    // AI 解锁检测（Gemini + ChatGPT + Claude）
    suspend fun checkAiUnlock(): List<UnlockResult> = withContext(Dispatchers.IO) {
        val client = httpClient()
        listOf(
            async { checkGemini(client) },
            async { checkChatGPT(client) },
            async { checkClaude(client) },
        ).awaitAll()
    }

    // 流媒体解锁检测（Netflix + YouTube + Disney+ + Spotify + TikTok）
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

    private suspend fun checkGemini(client: OkHttpClient): UnlockResult = withTimeoutOrNull(TIMEOUT_S * 1000) {
        try {
            val req = Request.Builder().url("https://gemini.google.com/")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36")
                .header("Accept-Language", "en-US,en;q=0.9").build()
            val resp = client.newCall(req).execute()
            val body = resp.body?.string().orEmpty()
            val finalUrl = resp.request.url.toString()
            val unlocked = resp.code == 200 &&
                !finalUrl.contains("sorry.google.com") &&
                !finalUrl.contains("unavailable") &&
                !body.lowercase().contains("not supported in your country") &&
                !body.lowercase().contains("not available in your country")
            val regionMatch = Regex(""",2,1,200,"([A-Z]{3})"""").find(body)?.groupValues?.get(1)
            UnlockResult("Gemini", unlocked, regionMatch.orEmpty(), 0)
        } catch (_: Exception) { UnlockResult("Gemini", false, "", -1) }
    } ?: UnlockResult("Gemini", false, "", -1)

    private suspend fun checkChatGPT(client: OkHttpClient): UnlockResult = withTimeoutOrNull(TIMEOUT_S * 1000) {
        try {
            val req = Request.Builder().url("https://chatgpt.com/cdn-cgi/trace")
                .header("User-Agent", IpInfoStore.PROBE_USER_AGENT)
                .header("Accept-Language", "en-US,en;q=0.9").build()
            val body = client.newCall(req).execute().body?.string().orEmpty()
            val loc = Regex("loc=([A-Z]{2})").find(body)?.groupValues?.get(1).orEmpty()
            val blocked = setOf("CN", "HK", "MO", "RU", "IR", "KP", "SY", "CU", "VE", "BY", "AF", "SS", "YE", "ZW", "MM", "SD", "SO", "CF")
            UnlockResult("ChatGPT", loc.isNotBlank() && loc !in blocked, loc, 0)
        } catch (_: Exception) { UnlockResult("ChatGPT", false, "", -1) }
    } ?: UnlockResult("ChatGPT", false, "", -1)

    private suspend fun checkClaude(client: OkHttpClient): UnlockResult = withTimeoutOrNull(TIMEOUT_S * 1000) {
        try {
            val req = Request.Builder().url("https://api.anthropic.com/cdn-cgi/trace")
                .header("User-Agent", IpInfoStore.PROBE_USER_AGENT)
                .header("Accept-Language", "en-US,en;q=0.9").build()
            val body = client.newCall(req).execute().body?.string().orEmpty()
            val loc = Regex("loc=([A-Z]{2})").find(body)?.groupValues?.get(1).orEmpty()
            val blocked = setOf("CN", "HK", "MO", "RU", "IR", "KP", "SY", "CU", "BY", "VN", "TR", "AF", "SS", "YE", "ZW", "MM", "SD", "SO", "CF", "VE")
            UnlockResult("Claude", loc.isNotBlank() && loc !in blocked, loc, 0)
        } catch (_: Exception) { UnlockResult("Claude", false, "", -1) }
    } ?: UnlockResult("Claude", false, "", -1)

    private suspend fun checkNetflix(client: OkHttpClient): UnlockResult = withTimeoutOrNull(TIMEOUT_S * 1000) {
        try {
            val noRedirectClient = client.newBuilder().followRedirects(false).build()
            val req = Request.Builder().url("https://www.netflix.com/title/70143836")
                .header("User-Agent", IpInfoStore.PROBE_USER_AGENT).build()
            val resp = noRedirectClient.newCall(req).execute()
            val location = resp.header("location").orEmpty()
            val unlocked = resp.code in listOf(200, 301, 302) &&
                (resp.code == 200 || location.contains("/title/70143836"))
            val region = Regex("netflix\\.com/([a-z]{2})(?:-[a-z]{2})?/title/")
                .find(location)?.groupValues?.get(1)?.uppercase().orEmpty()
            UnlockResult("Netflix", unlocked, region, 0)
        } catch (_: Exception) { UnlockResult("Netflix", false, "", -1) }
    } ?: UnlockResult("Netflix", false, "", -1)

    private suspend fun checkYouTube(client: OkHttpClient): UnlockResult = withTimeoutOrNull(TIMEOUT_S * 1000) {
        try {
            val req = Request.Builder().url("https://www.youtube.com/premium")
                .header("User-Agent", IpInfoStore.PROBE_USER_AGENT)
                .header("Accept-Language", "en-US,en;q=0.9").build()
            val resp = client.newCall(req).execute()
            val body = resp.body?.string().orEmpty().take(150 * 1024)
            val finalUrl = resp.request.url.toString()
            val blocked = finalUrl.contains("sorry.google.com") ||
                body.contains("Premium is not available in your country") ||
                body.contains("unavailable in your country")
            val region = Regex("\"INNERTUBE_CONTEXT_GL\"\\s*:\\s*\"([A-Z]{2})\"")
                .find(body)?.groupValues?.get(1).orEmpty()
            UnlockResult("YouTube", !blocked && resp.code == 200, region, 0)
        } catch (_: Exception) { UnlockResult("YouTube", false, "", -1) }
    } ?: UnlockResult("YouTube", false, "", -1)

    private suspend fun checkDisney(client: OkHttpClient): UnlockResult = withTimeoutOrNull(TIMEOUT_S * 1000) {
        try {
            val req = Request.Builder().url("https://www.disneyplus.com/")
                .header("User-Agent", IpInfoStore.PROBE_USER_AGENT).build()
            val resp = client.newCall(req).execute()
            val finalUrl = resp.request.url.toString()
            val unlocked = resp.code == 200 && !finalUrl.contains("unavailable")
            val region = resp.header("physical-location") ?: resp.header("region").orEmpty()
            UnlockResult("Disney+", unlocked, region, 0)
        } catch (_: Exception) { UnlockResult("Disney+", false, "", -1) }
    } ?: UnlockResult("Disney+", false, "", -1)

    private suspend fun checkSpotify(client: OkHttpClient): UnlockResult = withTimeoutOrNull(TIMEOUT_S * 1000) {
        try {
            val req = Request.Builder().url("https://www.spotify.com/signup")
                .header("User-Agent", IpInfoStore.PROBE_USER_AGENT).build()
            val resp = client.newCall(req).execute()
            val finalUrl = resp.request.url.toString()
            val body = resp.body?.string().orEmpty().take(48 * 1024)
            val blocked = finalUrl.contains("why-not-available") || resp.code == 403 || resp.code == 429
            val region = Regex("spotify\\.com/([a-z]{2})(?:-[a-z]{2})?/").find(finalUrl)?.groupValues?.get(1)?.uppercase()
                ?: Regex("geoCountry\"?\\s*:\\s*\"([A-Z]{2})\"").find(body)?.groupValues?.get(1).orEmpty()
            UnlockResult("Spotify", !blocked && resp.code < 400, region, 0)
        } catch (_: Exception) { UnlockResult("Spotify", false, "", -1) }
    } ?: UnlockResult("Spotify", false, "", -1)

    private suspend fun checkTikTok(client: OkHttpClient): UnlockResult = withTimeoutOrNull(TIMEOUT_S * 1000) {
        try {
            val req = Request.Builder().url("https://perfops1.byteperf.com/500b-bench.jpg")
                .head().header("User-Agent", IpInfoStore.PROBE_USER_AGENT).build()
            val resp = client.newCall(req).execute()
            val unlocked = resp.code == 200
            val via = resp.header("via").orEmpty()
            val region = Regex("oversea-([A-Z]{2})-", RegexOption.IGNORE_CASE)
                .find(via)?.groupValues?.get(1)?.uppercase().orEmpty()
            UnlockResult("TikTok", unlocked, region, 0)
        } catch (_: Exception) { UnlockResult("TikTok", false, "", -1) }
    } ?: UnlockResult("TikTok", false, "", -1)

    // ---- 数据模型 ----

    data class IpxAlResult(
        val ip: String,
        val country: String,
        val countryCode: String,
        val region: String,
        val city: String,
        val asn: String,
        val org: String,
        val native: Boolean,
        val blacklist: Boolean,
        val registeredCountry: String,
    )

    data class EntryIpResult(val ip: String, val location: String, val node: String)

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

        // 根容器
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }

        // 搜索框（长胶囊）
        val searchRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_surge_ip_panel)?.mutate()
            setPadding(ctx.dp2px(14), 0, 0, 0)
        }
        val searchIcon = TextView(ctx).apply {
            text = "🔍"
            textSize = 16f
        }
        val searchEdit = EditText(ctx).apply {
            hint = ctx.getString(R.string.ip_query_search_hint)
            background = null
            setSingleLine(true)
            textSize = 14f
            setPadding(ctx.dp2px(8), 0, ctx.dp2px(8), 0)
        }
        val searchGo = AppCompatButton(ctx).apply {
            text = "→"
            isAllCaps = false
            textSize = 16f
            setBackgroundColor(ctx.getColorAttr(androidx.appcompat.R.attr.colorPrimary))
            setTextColor(0xFFFFFFFF.toInt())
        }
        searchRow.addView(searchIcon, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        searchRow.addView(searchEdit, LinearLayout.LayoutParams(0, ctx.dp2px(48), 1f))
        searchRow.addView(searchGo, LinearLayout.LayoutParams(ctx.dp2px(48), ctx.dp2px(48)))
        root.addView(searchRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, ctx.dp2px(48)).apply {
            bottomMargin = ctx.dp2px(12)
        })

        // Tab（报告 / AI / 流媒体）
        val tabs = GroupPillTabLayout(ctx).apply {
            manualCentering = true
        }
        for (label in listOf(
            ctx.getString(R.string.ip_query_tab_report),
            ctx.getString(R.string.ip_query_tab_ai),
            ctx.getString(R.string.ip_query_tab_streaming)
        )) {
            val tab = tabs.newTab()
            GroupTabPill.bindTab(tab, label)
            tabs.addTab(tab, false)
        }
        root.addView(tabs, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = ctx.dp2px(12)
        })

        // 内容区
        val contentHost = FrameLayout(ctx)
        root.addView(contentHost, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // 三个面板
        val reportPane = buildReportPane(ctx)
        val aiPane = buildUnlockPane(ctx, isAi = true)
        val streamPane = buildUnlockPane(ctx, isAi = false)

        for (pane in listOf(reportPane, aiPane, streamPane)) {
            pane.visibility = View.GONE
            contentHost.addView(pane, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }

        // 大窗口
        val dialog = LargeEditorSheet(
            activity,
            R.string.ip_query_title,
            null,
            centerTitle = true,
            alwaysExpanded = false,
        )
        // 隐藏不需要的编辑器控件
        dialog.input.visibility = View.GONE
        dialog.save.visibility = View.GONE
        dialog.trash.visibility = View.GONE
        dialog.setDetails(root)

        var currentTab = 0
        var queryJob: Job? = null

        fun showPane(index: Int) {
            listOf(reportPane, aiPane, streamPane).forEachIndexed { i, pane ->
                pane.visibility = if (i == index) View.VISIBLE else View.GONE
            }
        }

        fun startQuery(host: String) {
            queryJob?.cancel()
            queryJob = activity.lifecycleScope.launch {
                val exitIpDeferred = async { queryExitIp("") }   // 落地 IP（空=查当前出口）
                val entryIpsDeferred = async { resolveEntryIps(host) }
                val aiDeferred = async { checkAiUnlock() }
                val streamDeferred = async { checkStreamingUnlock() }

                val exit = exitIpDeferred.await()
                val entries = entryIpsDeferred.await()
                val aiList = aiDeferred.await()
                val streamList = streamDeferred.await()

                withContext(Dispatchers.Main) {
                    if (!dialog.isShowing) return@withContext
                    updateReportPane(ctx, reportPane, exit, entries, host)
                    updateUnlockPane(ctx, aiPane, aiList)
                    updateUnlockPane(ctx, streamPane, streamList)
                }
            }
        }

        tabs.onGroupTap = { position ->
            if (currentTab != position) {
                currentTab = position
                showPane(position)
            }
        }

        searchGo.setOnClickListener {
            val query = searchEdit.text.toString().trim()
            startQuery(query.ifBlank { serverHost })
        }

        // 初始显示第一个 tab
        tabs.selectTab(tabs.getTabAt(0), false)
        showPane(0)

        // 自动查询当前节点
        if (serverHost.isNotBlank()) startQuery(serverHost)

        dialog.show()
    }

    private fun buildReportPane(ctx: Context): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, ctx.dp2px(8), 0, 0)
            tag = "report"
        }
    }

    private fun buildUnlockPane(ctx: Context, isAi: Boolean): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, ctx.dp2px(8), 0, 0)
            tag = if (isAi) "ai" else "streaming"
        }
    }

    private fun updateReportPane(
        ctx: Context,
        pane: LinearLayout,
        exit: IpxAlResult?,
        entries: List<EntryIpResult>,
        serverHost: String,
    ) {
        pane.removeAllViews()

        // 落地 IP 大卡片
        if (exit != null) {
            val card = infoCard(ctx)
            val flag = IpOwner.countryFlag(exit.countryCode)
            addCardRow(ctx, card, "$flag ${exit.ip}", "")
            addCardRow(ctx, card, ctx.getString(R.string.ip_query_region),
                "${exit.country} ${exit.region} ${exit.city}".trim())
            addCardRow(ctx, card, ctx.getString(R.string.ip_query_asn), exit.asn)
            addCardRow(ctx, card, ctx.getString(R.string.ip_query_org), exit.org)
            pane.addView(card, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = ctx.dp2px(8)
            })

            // 四个小卡片：注册地 / 原生性 / 类型 / 黑名单
            val grid = GridLayout(ctx).apply {
                columnCount = 2
                useDefaultMargins = false
            }
            addSmallCard(ctx, grid, ctx.getString(R.string.ip_query_registered),
                "${IpOwner.countryFlag(exit.registeredCountry)} ${exit.country}".trim(),
                android.graphics.Color.WHITE)
            addSmallCard(ctx, grid, ctx.getString(R.string.ip_query_native),
                if (exit.native) ctx.getString(R.string.ip_query_native_yes)
                else ctx.getString(R.string.ip_query_native_no),
                if (exit.native) 0xFF10B981.toInt() else 0xFFF59E0B.toInt())
            addSmallCard(ctx, grid, ctx.getString(R.string.ip_query_type),
                if (exit.native) ctx.getString(R.string.ip_query_type_residential)
                else ctx.getString(R.string.ip_query_type_datacenter),
                if (exit.native) 0xFF10B981.toInt() else 0xFFF59E0B.toInt())
            addSmallCard(ctx, grid, ctx.getString(R.string.ip_query_blacklist),
                if (!exit.blacklist) ctx.getString(R.string.ip_query_blacklist_clean)
                else ctx.getString(R.string.ip_query_blacklist_flagged),
                if (!exit.blacklist) 0xFF10B981.toInt() else 0xFFEF4444.toInt())
            pane.addView(grid, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = ctx.dp2px(12)
            })
        }

        // 入口 IP 列表
        if (entries.isNotEmpty()) {
            val entryCard = infoCard(ctx)
            for (e in entries.take(8)) {
                addCardRow(ctx, entryCard, e.ip, e.location)
            }
            pane.addView(entryCard, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = ctx.dp2px(8)
            })
        } else if (serverHost.isNotBlank()) {
            val tv = TextView(ctx).apply {
                text = ctx.getString(R.string.ip_query_entry_none)
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(0, ctx.dp2px(8), 0, ctx.dp2px(8))
            }
            pane.addView(tv)
        }
    }

    private fun updateUnlockPane(ctx: Context, pane: LinearLayout, results: List<UnlockResult>) {
        pane.removeAllViews()
        for (r in results) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ctx.dp2px(4), ctx.dp2px(6), ctx.dp2px(4), ctx.dp2px(6))
            }
            val dot = TextView(ctx).apply {
                text = "●"
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (r.unlocked) 0xFF10B981.toInt() else 0xFFEF4444.toInt())
                setPadding(0, 0, ctx.dp2px(8), 0)
            }
            val name = TextView(ctx).apply {
                text = r.name
                textSize = 15f
                setTextColor(ctx.getColour(R.color.surge_text_primary))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val regionText = if (r.region.isNotBlank()) "${IpOwner.countryFlag(r.region)} ${r.region}" else ""
            val meta = TextView(ctx).apply {
                text = buildString {
                    if (regionText.isNotBlank()) append(regionText)
                    if (r.latencyMs > 0) { if (isNotEmpty()) append("  "); append("${r.latencyMs}ms") }
                }
                textSize = 12f
                setTextColor(ctx.getColour(R.color.surge_text_secondary))
            }
            row.addView(dot)
            row.addView(name)
            row.addView(meta)
            pane.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun infoCard(ctx: Context): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_surge_ip_panel)
            setPadding(ctx.dp2px(12), ctx.dp2px(10), ctx.dp2px(12), ctx.dp2px(10))
        }
    }

    private fun addCardRow(ctx: Context, container: LinearLayout, label: String, value: String) {
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val lv = TextView(ctx).apply {
            text = label
            textSize = 13f
            setTextColor(ctx.getColour(R.color.surge_text_secondary))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val rv = TextView(ctx).apply {
            text = value
            textSize = 13f
            setTextColor(ctx.getColour(R.color.surge_text_primary))
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2f)
        }
        row.addView(lv)
        row.addView(rv)
        container.addView(row, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = ctx.dp2px(4)
        })
    }

    private fun addSmallCard(ctx: Context, grid: GridLayout, title: String, value: String, valueColor: Int) {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_surge_ip_panel)
            setPadding(ctx.dp2px(10), ctx.dp2px(8), ctx.dp2px(10), ctx.dp2px(8))
        }
        card.addView(TextView(ctx).apply {
            text = title
            textSize = 11f
            setTextColor(ctx.getColour(R.color.surge_text_secondary))
        })
        card.addView(TextView(ctx).apply {
            text = value
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(valueColor)
        })
        val params = GridLayout.LayoutParams().apply {
            width = 0
            columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1, 1f)
            setMargins(ctx.dp2px(4), ctx.dp2px(4), ctx.dp2px(4), ctx.dp2px(4))
        }
        grid.addView(card, params)
    }

    private fun Context.dp2px(dp: Int): Int =
        (dp * resources.displayMetrics.density + 0.5f).toInt()
}
