package com.mindtechofficialworld.advancemediaplayer

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaPlayer
import android.media.MediaScannerConnection
import android.media.PlaybackParams
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class SavedStreamLink(
    val url: String,
    var title: String,
    var site: String,
    var thumb: String = "",
    var lastMode: String = "audio",
    var savedAt: Long = System.currentTimeMillis() / 1000L
)

data class ResolvedStreamInfo(
    val originalUrl: String,
    var title: String,
    var site: String,
    var thumb: String = "",
    var audioUrl: String? = null,
    var audioFallbackUrl: String? = null,
    val videoStreams: MutableMap<String, String> = mutableMapOf(),
    var useWebEngine: Boolean = false,
    var webEmbedUrl: String? = null,
    var headers: MutableMap<String, String> = mutableMapOf(),
    var resolvedAt: Long = System.currentTimeMillis()
)

class OnlineStreamManager(
    private val activity: Activity,
    private val config: ConfigManager,
    private val player: PlayerController,
    private val dsp: EqualizerDspEngine,
    private val dialogs: DialogsManager
) {
    private val sp = activity.getSharedPreferences("LinkPlayerToolPrefs", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newCachedThreadPool()
    private val cache = ConcurrentHashMap<String, ResolvedStreamInfo>()

    var isOnlineStreamActive = false
        private set

    // Callbacks
    var onOpenAskAi: ((String, String, String, Boolean, Long) -> Unit)? = null
    var onTriggerVoiceCmd: (() -> Unit)? = null

    // Player state
    private var mp: MediaPlayer? = null
    private var webPlayer: WebView? = null
    private var useWeb = false
    private var isPlaying = false
    private var isVideoMode = false
    private var currentQuality = "360p"
    private var curSpeed = 1.0f
    private var curPitch = 1.0f
    private var bgPlay = false
    private var autoPlay = true
    private var repeatOn = false
    private var loopState = "off"
    private var loopA = 0
    private var loopB = 0
    private var currentPosMs = 0
    private var totalDurMs = 0
    private var queue = mutableListOf<SavedStreamLink>()
    private var queueIdx = 0
    private var currentResolved: ResolvedStreamInfo? = null
    private var wakeLock: PowerManager.WakeLock? = null

    // Bookmark recording in online stream
    private var bmRecording = false
    private var bmStartMs = 0L

    // Main screen UI refs
    private var mainDlg: android.app.Dialog? = null
    private var playerDlg: android.app.Dialog? = null
    private var savedListContainer: LinearLayout? = null
    private var searchQuery = ""
    private var miniTitleTv: TextView? = null
    private var miniPlayBtn: Button? = null
    private var miniPlayerBox: LinearLayout? = null

    // Player UI refs
    private var pTitleTv: TextView? = null
    private var pStartTv: TextView? = null
    private var pEndTv: TextView? = null
    private var pSeekBar: SeekBar? = null
    private var pPlayBtn: Button? = null
    private var pSpeedBtn: Button? = null
    private var pLoopBtn: Button? = null
    private var pBgBtn: Button? = null
    private var pModeBtn: Button? = null
    private var pBmBtn: Button? = null
    private var pSurfaceView: SurfaceView? = null
    private var pWebHost: FrameLayout? = null
    private var pAudioCover: TextView? = null
    private var pDebugTv: TextView? = null

    private val progressTicker = object : Runnable {
        override fun run() {
            if (!isOnlineStreamActive) return
            if (!useWeb && mp != null) {
                runCatching {
                    val pos = mp!!.currentPosition
                    val dur = mp!!.duration.coerceAtLeast(1)
                    currentPosMs = pos
                    totalDurMs = dur
                    pSeekBar?.max = totalDurMs
                    pSeekBar?.progress = currentPosMs
                    pStartTv?.text = player.formatTime(currentPosMs)
                    pEndTv?.text = player.formatTime(totalDurMs)
                    if (loopState == "active" && loopB > loopA && currentPosMs >= loopB) {
                        mp!!.seekTo(loopA)
                    }
                }
            } else if (useWeb && webPlayer != null) {
                webPlayer?.evaluateJavascript(
                    "(function(){var v=document.querySelector('video,audio');if(!v)return '';return Math.floor((v.currentTime||0)*1000)+'|'+Math.floor((v.duration||0)*1000)+'|'+(v.paused?0:1);})()"
                ) { raw ->
                    val clean = raw?.trim()?.trim('"') ?: return@evaluateJavascript
                    val parts = clean.split("|")
                    if (parts.size >= 3) {
                        val pos = parts[0].toIntOrNull() ?: currentPosMs
                        val dur = (parts[1].toIntOrNull() ?: totalDurMs).coerceAtLeast(1)
                        val playing = parts[2] == "1"
                        currentPosMs = pos
                        totalDurMs = dur
                        isPlaying = playing
                        pSeekBar?.max = totalDurMs
                        pSeekBar?.progress = currentPosMs.coerceIn(0, totalDurMs)
                        pStartTv?.text = player.formatTime(currentPosMs)
                        pEndTv?.text = player.formatTime(totalDurMs)
                        pPlayBtn?.text = if (playing) "Pause" else "Play"
                        if (loopState == "active" && loopB > loopA && currentPosMs >= loopB) {
                            webPlayer?.evaluateJavascript("var v=document.querySelector('video,audio');if(v)v.currentTime=${loopA / 1000.0};", null)
                        }
                    }
                }
            }
            updateMiniPlayerUi()
            handler.postDelayed(this, 500L)
        }
    }

    // --- Config Getters/Setters ---
    fun getVidQuality(): String = sp.getString("lp_vid_quality", "360p") ?: "360p"
    fun setVidQuality(q: String) = sp.edit().putString("lp_vid_quality", q).apply()
    fun getVidFormat(): String = sp.getString("lp_vid_format", "MP4") ?: "MP4"
    fun setVidFormat(f: String) = sp.edit().putString("lp_vid_format", f).apply()
    fun getAudFormat(): String = sp.getString("lp_aud_format", "MP3") ?: "MP3"
    fun setAudFormat(f: String) = sp.edit().putString("lp_aud_format", f).apply()
    fun isAutoSave(): Boolean = sp.getBoolean("lp_auto_save", true)
    fun setAutoSave(v: Boolean) = sp.edit().putBoolean("lp_auto_save", v).apply()
    fun isDetectLink(): Boolean = sp.getBoolean("lp_detect_link", true)
    fun setDetectLink(v: Boolean) = sp.edit().putBoolean("lp_detect_link", v).apply()
    fun getDetectLinkAction(): String = sp.getString("lp_detect_link_action", "paste") ?: "paste"
    fun setDetectLinkAction(a: String) = sp.edit().putString("lp_detect_link_action", a).apply()
    fun getAutoDelete(): String = sp.getString("lp_auto_delete", "never") ?: "never"
    fun setAutoDelete(a: String) = sp.edit().putString("lp_auto_delete", a).apply()

    // --- Saved Links Store ---
    fun loadSavedLinks(): MutableList<SavedStreamLink> {
        val raw = sp.getString("lp_saved_links_json", "[]") ?: "[]"
        val out = mutableListOf<SavedStreamLink>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    SavedStreamLink(
                        url = o.optString("url"),
                        title = o.optString("title"),
                        site = o.optString("site"),
                        thumb = o.optString("thumb"),
                        lastMode = o.optString("lastMode", "audio"),
                        savedAt = o.optLong("savedAt", 0L)
                    )
                )
            }
        }
        return out
    }

    fun saveLinksList(list: List<SavedStreamLink>) {
        val arr = JSONArray()
        for (item in list) {
            arr.put(JSONObject().apply {
                put("url", item.url)
                put("title", item.title)
                put("site", item.site)
                put("thumb", item.thumb)
                put("lastMode", item.lastMode)
                put("savedAt", item.savedAt)
            })
        }
        sp.edit().putString("lp_saved_links_json", arr.toString()).apply()
    }

    fun upsertSavedLink(item: SavedStreamLink) {
        val list = loadSavedLinks()
        list.removeAll { it.url == item.url }
        list.add(0, item)
        saveLinksList(list)
    }

    fun removeSavedLink(url: String) {
        val list = loadSavedLinks()
        list.removeAll { it.url == url }
        saveLinksList(list)
    }

    fun isLinkSaved(url: String): Boolean = loadSavedLinks().any { it.url == url }

    fun cleanupExpiredLinks(event: String) {
        val policy = getAutoDelete()
        if (policy == "never") return
        if (policy == "on_close" && event == "on_close") {
            saveLinksList(emptyList())
            return
        }
        val maxAgeSec = when (policy) {
            "1h" -> 3600L
            "24h" -> 86400L
            else -> return
        }
        val now = System.currentTimeMillis() / 1000L
        val filtered = loadSavedLinks().filter { it.savedAt > 0 && (now - it.savedAt) < maxAgeSec }
        saveLinksList(filtered)
    }

    // --- Site Detection & Network Resolution ---
    fun detectSite(url: String): String {
        val u = url.lowercase()
        return when {
            u.contains("youtube.com") || u.contains("youtu.be") -> "YouTube"
            u.contains("instagram.com") || u.contains("instagr.am") -> "Instagram"
            u.contains("facebook.com") || u.contains("fb.watch") -> "Facebook"
            u.contains("tiktok.com") -> "TikTok"
            u.contains("twitter.com") || u.contains("x.com") -> "X (Twitter)"
            u.contains("soundcloud.com") -> "SoundCloud"
            u.contains("vimeo.com") -> "Vimeo"
            u.endsWith(".mp3") || u.endsWith(".m4a") || u.endsWith(".wav") || u.endsWith(".ogg") || u.endsWith(".aac") -> "Direct Audio"
            u.endsWith(".mp4") || u.endsWith(".m3u8") || u.endsWith(".webm") -> "Direct Video"
            else -> "Web Link"
        }
    }

    fun extractYouTubeId(url: String): String? {
        val patterns = listOf(
            Regex("youtu\\.be/([a-zA-Z0-9_-]{11})"),
            Regex("[?&]v=([a-zA-Z0-9_-]{11})"),
            Regex("/shorts/([a-zA-Z0-9_-]{11})"),
            Regex("/live/([a-zA-Z0-9_-]{11})"),
            Regex("/embed/([a-zA-Z0-9_-]{11})")
        )
        for (p in patterns) {
            p.find(url)?.groupValues?.getOrNull(1)?.let { return it }
        }
        return null
    }

    private fun httpGet(urlStr: String, headers: Map<String, String> = emptyMap()): String? {
        return runCatching {
            var current = urlStr
            var hops = 0
            while (hops < 6) {
                val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 14000
                    instanceFollowRedirects = false
                    setRequestProperty(
                        "User-Agent",
                        headers["User-Agent"] ?: "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36"
                    )
                    headers.forEach { (k, v) -> if (k != "User-Agent") setRequestProperty(k, v) }
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: break
                    current = URL(URL(current), loc).toString()
                    hops++
                    continue
                }
                if (code in 200..299) {
                    return conn.inputStream.bufferedReader().use { it.readText().take(1_200_000) }
                }
                break
            }
            null
        }.getOrNull()
    }

    private fun httpPostJson(urlStr: String, jsonBody: String): String? {
        return runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 14000
                doOutput = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/json")
            }
            conn.outputStream.use { it.write(jsonBody.toByteArray()) }
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else null
        }.getOrNull()
    }

    private var currentDirectStreamUrl: String? = null

    private fun resolveYouTubeInnertube(ytId: String, info: ResolvedStreamInfo): Boolean {
        val clients = listOf(
            "ANDROID_VR" to "1.60.19",
            "ANDROID" to "20.10.38",
            "IOS" to "20.10.38",
            "TVHTML5_SIMPLY_EMBEDDED_PLAYER" to "2.0"
        )
        for ((cName, cVer) in clients) {
            val clientObj = JSONObject().apply {
                put("clientName", cName)
                put("clientVersion", cVer)
                put("hl", "en")
                put("gl", "US")
            }
            val payload = JSONObject().apply {
                put("videoId", ytId)
                put("context", JSONObject().apply {
                    put("client", clientObj)
                    if (cName == "TVHTML5_SIMPLY_EMBEDDED_PLAYER") {
                        put("thirdParty", JSONObject().put("embedUrl", "https://www.youtube.com/"))
                    }
                })
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }.toString()
            val resp = httpPostJson("https://www.youtube.com/youtubei/v1/player?prettyPrint=false", payload) ?: continue
            val ok = runCatching {
                val root = JSONObject(resp)
                root.optJSONObject("videoDetails")?.optString("title")?.takeIf { it.isNotEmpty() }?.let {
                    if (info.title == "YouTube" || info.title.isBlank()) info.title = it
                }
                val sd = root.optJSONObject("streamingData") ?: return@runCatching false
                val formats = sd.optJSONArray("formats")
                if (formats != null) {
                    for (i in 0 until formats.length()) {
                        val f = formats.getJSONObject(i)
                        val u = f.optString("url")
                        val q = f.optString("qualityLabel")
                        if (u.startsWith("http")) {
                            if (q.contains("720")) info.videoStreams["720p"] = u
                            else if (q.contains("360") || !info.videoStreams.containsKey("360p")) info.videoStreams["360p"] = u
                            if (!info.videoStreams.containsKey("144p")) info.videoStreams["144p"] = u
                            if (info.audioUrl == null) info.audioUrl = u
                        }
                    }
                }
                val adaptive = sd.optJSONArray("adaptiveFormats")
                if (adaptive != null) {
                    for (i in 0 until adaptive.length()) {
                        val f = adaptive.getJSONObject(i)
                        val u = f.optString("url")
                        val mime = f.optString("mimeType")
                        if (u.startsWith("http") && mime.startsWith("audio/") && (info.audioUrl == null || mime.contains("mp4a"))) {
                            info.audioUrl = u
                        }
                    }
                }
                info.videoStreams.isNotEmpty() || info.audioUrl != null
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    private fun resolveViaCobalt(targetUrl: String): Pair<String?, String?> {
        val instances = listOf(
            "https://cobalt-api.meowing.de/",
            "https://cobalt-backend.canine.tools/",
            "https://co.eepy.today/"
        )
        val body = JSONObject().put("url", targetUrl).toString()
        for (inst in instances) {
            val resp = httpPostJson(inst, body) ?: continue
            runCatching {
                val o = JSONObject(resp)
                val u = o.optString("url")
                if (u.startsWith("http")) return u to null
            }
        }
        return null to null
    }

    fun resolveUrl(url: String, forceFresh: Boolean = false, callback: (ResolvedStreamInfo) -> Unit) {
        if (!forceFresh) {
            cache[url]?.let {
                if (System.currentTimeMillis() - it.resolvedAt < 1800_000L) {
                    callback(it)
                    return
                }
            }
        }
        executor.execute {
            val site = detectSite(url)
            val info = ResolvedStreamInfo(originalUrl = url, title = site, site = site)

            when (site) {
                "Direct Audio", "Direct Video" -> {
                    info.title = url.substringAfterLast('/').substringBefore('?').ifEmpty { site }
                    info.audioUrl = url
                    info.videoStreams["144p"] = url
                    info.videoStreams["360p"] = url
                    info.videoStreams["720p"] = url
                    info.useWebEngine = false
                }
                "YouTube" -> {
                    val ytId = extractYouTubeId(url)
                    val oembed = httpGet("https://www.youtube.com/oembed?url=${URLEncoder.encode(url, "UTF-8")}&format=json")
                    if (oembed != null) {
                        runCatching {
                            val o = JSONObject(oembed)
                            info.title = o.optString("title", "YouTube Video")
                            info.thumb = o.optString("thumbnail_url", "")
                        }
                    }
                    if (info.thumb.isEmpty() && ytId != null) {
                        info.thumb = "https://i.ytimg.com/vi/$ytId/hqdefault.jpg"
                    }
                    var gotDirect = false
                    if (ytId != null) {
                        gotDirect = resolveYouTubeInnertube(ytId, info)
                    }
                    if (!gotDirect) {
                        val (cob, cobAud) = resolveViaCobalt(url)
                        if (cob != null) {
                            info.videoStreams["360p"] = cob
                            info.videoStreams["720p"] = cob
                            info.audioUrl = cobAud ?: cob
                            gotDirect = true
                        }
                    }
                    if (gotDirect) {
                        info.useWebEngine = false
                    } else {
                        info.useWebEngine = true
                        info.webEmbedUrl = if (ytId != null) "https://www.youtube.com/embed/$ytId?autoplay=1&playsinline=1&controls=0&modestbranding=1&rel=0" else url
                    }
                }
                "TikTok" -> {
                    val api = httpGet("https://www.tikwm.com/api/?url=${URLEncoder.encode(url, "UTF-8")}&hd=1")
                    var resolved = false
                    if (api != null) {
                        runCatching {
                            val data = JSONObject(api).optJSONObject("data")
                            if (data != null) {
                                info.title = data.optString("title", "TikTok Video").ifEmpty { "TikTok Video" }
                                info.thumb = data.optString("cover", data.optString("origin_cover", ""))
                                val hd = data.optString("hdplay")
                                val sd = data.optString("play", data.optString("wmplay"))
                                val mus = data.optString("music")
                                if (hd.startsWith("http")) info.videoStreams["720p"] = hd
                                if (sd.startsWith("http")) {
                                    info.videoStreams["360p"] = sd
                                    info.videoStreams["144p"] = sd
                                }
                                if (mus.startsWith("http")) info.audioUrl = mus else if (sd.startsWith("http")) info.audioUrl = sd
                                resolved = info.videoStreams.isNotEmpty() || info.audioUrl != null
                            }
                        }
                    }
                    if (!resolved) {
                        val (cob, _) = resolveViaCobalt(url)
                        if (cob != null) {
                            info.videoStreams["360p"] = cob
                            info.audioUrl = cob
                        } else {
                            info.useWebEngine = true
                            info.webEmbedUrl = url
                        }
                    }
                }
                "Instagram" -> {
                    var targetUrl = url
                    if (targetUrl.contains("/share/")) {
                        val shareHtml = httpGet(targetUrl)
                        val canon = shareHtml?.let {
                            Regex("rel=\"canonical\" href=\"([^\"]+)\"").find(it)?.groupValues?.getOrNull(1)
                                ?: Regex("property=\"og:url\" content=\"([^\"]+)\"").find(it)?.groupValues?.getOrNull(1)
                        }
                        if (!canon.isNullOrEmpty()) targetUrl = canon
                    }
                    val scMatch = Regex("/(?:reel|reels|p|tv)/([A-Za-z0-9_-]+)").find(targetUrl)
                    val shortcode = scMatch?.groupValues?.getOrNull(1)
                    info.title = "Instagram Reel/Video"

                    var directMp4: String? = null
                    // 1) Try embed/captioned HTML scrape
                    if (shortcode != null) {
                        val embHtml = httpGet("https://www.instagram.com/p/$shortcode/embed/captioned/")
                        if (embHtml != null) {
                            val rawVid = Regex("\"video_url\":\"([^\"]+)\"").find(embHtml)?.groupValues?.getOrNull(1)
                                ?: Regex("<video[^>]+src=\"([^\"]+)\"").find(embHtml)?.groupValues?.getOrNull(1)
                            if (!rawVid.isNullOrEmpty()) {
                                directMp4 = rawVid.replace("\\u0026", "&").replace("\\/", "/")
                            }
                        }
                    }
                    // 2) Try Discordbot embed mirrors
                    if (directMp4 == null && shortcode != null) {
                        val mirrors = listOf("kkinstagram.com", "vxinstagram.com", "ddinstagram.com", "eeinstagram.com")
                        for (m in mirrors) {
                            val mHtml = httpGet(
                                "https://www.$m/p/$shortcode/",
                                mapOf("User-Agent" to "Mozilla/5.0 (compatible; Discordbot/2.0; +https://discordapp.com)")
                            ) ?: continue
                            val ogVid = Regex("property=\"og:video(?::secure_url)?\" content=\"([^\"]+)\"").find(mHtml)?.groupValues?.getOrNull(1)
                                ?: Regex("<video[^>]+src=\"([^\"]+)\"").find(mHtml)?.groupValues?.getOrNull(1)
                            if (!ogVid.isNullOrEmpty() && ogVid.startsWith("http")) {
                                directMp4 = ogVid.replace("&amp;", "&")
                                break
                            }
                        }
                    }
                    // 3) Try Cobalt
                    if (directMp4 == null) {
                        val (cob, _) = resolveViaCobalt(targetUrl)
                        if (cob != null) directMp4 = cob
                    }

                    if (directMp4 != null) {
                        info.videoStreams["360p"] = directMp4
                        info.videoStreams["720p"] = directMp4
                        info.audioUrl = directMp4
                        info.useWebEngine = false
                    } else {
                        info.useWebEngine = true
                        info.webEmbedUrl = if (shortcode != null) "https://www.instagram.com/p/$shortcode/embed/" else targetUrl
                    }
                }
                "Facebook" -> {
                    val html = httpGet(url)
                    val sd = html?.let { Regex("playable_url\":\"([^\"]+)\"").find(it)?.groupValues?.getOrNull(1)?.replace("\\/", "/") }
                    val hd = html?.let { Regex("playable_url_quality_hd\":\"([^\"]+)\"").find(it)?.groupValues?.getOrNull(1)?.replace("\\/", "/") }
                    if (hd != null) info.videoStreams["720p"] = hd
                    if (sd != null) {
                        info.videoStreams["360p"] = sd
                        info.audioUrl = sd
                    }
                    if (info.videoStreams.isEmpty()) {
                        val (cob, _) = resolveViaCobalt(url)
                        if (cob != null) {
                            info.videoStreams["360p"] = cob
                            info.audioUrl = cob
                        } else {
                            info.useWebEngine = true
                            info.webEmbedUrl = "https://www.facebook.com/plugins/video.php?href=${URLEncoder.encode(url, "UTF-8")}"
                        }
                    }
                }
                else -> {
                    val noembed = httpGet("https://noembed.com/embed?url=${URLEncoder.encode(url, "UTF-8")}")
                    if (noembed != null) {
                        runCatching {
                            val o = JSONObject(noembed)
                            val t = o.optString("title")
                            if (t.isNotEmpty()) info.title = t
                            info.thumb = o.optString("thumbnail_url", "")
                        }
                    }
                    val (cob, _) = resolveViaCobalt(url)
                    if (cob != null) {
                        info.videoStreams["360p"] = cob
                        info.audioUrl = cob
                    } else {
                        info.useWebEngine = true
                        info.webEmbedUrl = url
                    }
                }
            }

            cache[url] = info
            handler.post { callback(info) }
        }
    }

    // --- Main Online Stream Screen ---
    fun openOnlineStream() {
        cleanupExpiredLinks("open")
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(16, 16, 16, 16)
        }

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val btnBack = Button(activity).apply { text = "Back"; isAllCaps = false }
        val densityTop = activity.resources.displayMetrics.density
        val tvTitle = TextView(activity).apply {
            text = "Online Stream"
            setTextColor(Color.WHITE)
            textSize = 15f
            isSingleLine = true
            setPadding((6 * densityTop).toInt(), 0, (4 * densityTop).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val etSearch = EditText(activity).apply {
            hint = "search"
            isSingleLine = true
            textSize = 12f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#90A4AE"))
            contentDescription = "Search saved links"
            setPadding((6 * densityTop).toInt(), (2 * densityTop).toInt(), (6 * densityTop).toInt(), (2 * densityTop).toInt())
            layoutParams = LinearLayout.LayoutParams((86 * densityTop).toInt(), (36 * densityTop).toInt())
        }
        val btnSettings = Button(activity).apply { text = "Settings"; isAllCaps = false; textSize = 11f; minWidth = 0; minimumWidth = 0 }
        header.addView(btnBack); header.addView(tvTitle); header.addView(etSearch); header.addView(btnSettings)
        root.addView(header)

        val linkEdit = EditText(activity).apply {
            hint = "Paste one or more audio/video links here"
            minLines = 2
            maxLines = 5
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        root.addView(linkEdit)

        val actionRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val btnPaste = Button(activity).apply { text = "Paste"; isAllCaps = false; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        val btnClear = Button(activity).apply { text = "Clear"; isAllCaps = false; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        val btnProcess = Button(activity).apply { text = "Process Link"; isAllCaps = false; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        actionRow.addView(btnPaste); actionRow.addView(btnClear); actionRow.addView(btnProcess)
        root.addView(actionRow)

        val scroll = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val listCont = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        savedListContainer = listCont
        scroll.addView(listCont)
        root.addView(scroll)

        // Mini player bar inside Online Stream
        val miniBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#202125"))
            setPadding(12, 8, 12, 8)
            visibility = View.GONE
        }
        miniPlayerBox = miniBox
        val miniTop = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val mTitle = TextView(activity).apply {
            text = "Now Playing"
            setTextColor(Color.WHITE)
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        miniTitleTv = mTitle
        val mClose = Button(activity).apply { text = "Close player"; isAllCaps = false; textSize = 11f }
        miniTop.addView(mTitle); miniTop.addView(mClose)
        val miniBtns = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val mPrev = Button(activity).apply { text = "Previous"; isAllCaps = false; textSize = 11f; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        val mRw = Button(activity).apply { text = "Rewind 10s"; isAllCaps = false; textSize = 11f; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        val mPP = Button(activity).apply { text = "Pause"; isAllCaps = false; textSize = 11f; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        miniPlayBtn = mPP
        val mFw = Button(activity).apply { text = "Forward 10s"; isAllCaps = false; textSize = 11f; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        val mNext = Button(activity).apply { text = "Next"; isAllCaps = false; textSize = 11f; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        miniBtns.addView(mPrev); miniBtns.addView(mRw); miniBtns.addView(mPP); miniBtns.addView(mFw); miniBtns.addView(mNext)
        miniBox.addView(miniTop); miniBox.addView(miniBtns)
        root.addView(miniBox)

        val dlg = android.app.Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen).apply {
            setContentView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        mainDlg = dlg
        dialogs.registerChildDialog(dlg)
        dlg.setOnDismissListener {
            cleanupExpiredLinks("on_close")
            savedListContainer = null
            mainDlg = null
        }

        btnBack.setOnClickListener { dlg.dismiss() }
        btnSettings.setOnClickListener { openSettingsScreen { refreshSavedList() } }
        btnPaste.setOnClickListener {
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = cm?.primaryClip?.getItemAt(0)?.text?.toString() ?: ""
            if (clip.isNotEmpty()) {
                val cur = linkEdit.text.toString()
                linkEdit.setText(if (cur.isEmpty()) clip else "$cur\n$clip")
            }
        }
        btnClear.setOnClickListener { linkEdit.setText("") }
        btnProcess.setOnClickListener {
            val lines = linkEdit.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }.map {
                if (!it.startsWith("http://") && !it.startsWith("https://") && it.contains(".")) "https://$it" else it
            }
            if (lines.isNotEmpty()) openProcessWindow(lines)
        }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {
                searchQuery = s?.toString() ?: ""
                refreshSavedList()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        mTitle.setOnClickListener { openPlayerDialog() }
        mClose.setOnClickListener { closeOnlinePlayer() }
        mPrev.setOnClickListener { playPrev() }
        mRw.setOnClickListener { seekBy(-config.getRewindIntervalMs().toInt()) }
        mPP.setOnClickListener { togglePlayPause() }
        mFw.setOnClickListener { seekBy(config.getForwardIntervalMs().toInt()) }
        mNext.setOnClickListener { playNext() }

        refreshSavedList()
        updateMiniPlayerUi()
        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

        // Clipboard auto-detection
        if (isDetectLink() && linkEdit.text.isNullOrEmpty()) {
            handler.postDelayed({
                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = cm?.primaryClip?.getItemAt(0)?.text?.toString()?.trim() ?: ""
                if (clip.isNotEmpty() && clip.length <= 2000) {
                    val lines = clip.lines().map { it.trim() }.filter { it.isNotEmpty() }
                    val validAll = lines.isNotEmpty() && lines.all {
                        it.startsWith("https://") &&
                            !it.contains("googleapis.com") && !it.contains("api.groq.com") &&
                            !it.contains("openrouter.ai/api") && !it.contains("api.openai.com") && !it.contains("api.x.ai")
                    }
                    if (validAll) {
                        if (getDetectLinkAction() == "process") openProcessWindow(lines)
                        else linkEdit.setText(clip)
                    }
                }
            }, 280L)
        }
    }

    private fun refreshSavedList() {
        val cont = savedListContainer ?: return
        cont.removeAllViews()
        var list = loadSavedLinks()
        if (searchQuery.isNotBlank()) {
            val q = searchQuery.lowercase()
            list = list.filter { it.title.lowercase().contains(q) || it.site.lowercase().contains(q) }.toMutableList()
        }
        if (list.isEmpty()) {
            cont.addView(TextView(activity).apply {
                text = "No saved links"
                setTextColor(Color.GRAY)
                setPadding(16, 24, 16, 24)
            })
            return
        }
        for (item in list) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(4, 6, 4, 6)
            }
            val btnTitle = Button(activity).apply {
                text = "${item.title} (${item.site})"
                isAllCaps = false
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    queue = list.toMutableList()
                    queueIdx = list.indexOfFirst { it.url == item.url }.coerceAtLeast(0)
                    startStream(item.url, item.lastMode == "video", getVidQuality())
                }
            }
            val btnAct = Button(activity).apply {
                text = "Action Menu"
                isAllCaps = false
                textSize = 11f
                setOnClickListener { openSavedItemDialog(item) }
            }
            row.addView(btnTitle); row.addView(btnAct)
            cont.addView(row)
        }
    }

    private fun openProcessWindow(urls: List<String>) {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0D1017"))
            setPadding(20, 20, 20, 20)
        }
        val dlg = AlertDialog.Builder(activity).setView(root).create()
        dialogs.registerChildDialog(dlg)

        val topBar = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val btnBack = Button(activity).apply { text = "Back"; isAllCaps = false; setOnClickListener { dlg.dismiss() } }
        val tvHeading = TextView(activity).apply { text = "Process Link"; setTextColor(Color.WHITE); textSize = 18f; setPadding(14, 0, 0, 0) }
        topBar.addView(btnBack); topBar.addView(tvHeading)
        root.addView(topBar)

        val tvStatus = TextView(activity).apply {
            text = "Loading ${urls.size} link(s)..."
            setTextColor(Color.LTGRAY)
            textSize = 15f
            setPadding(4, 12, 4, 8)
        }
        val listBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(listBox)
        }
        val bot = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val btnAud = Button(activity).apply { text = "Play Audio"; isAllCaps = false; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        val btnVid = Button(activity).apply { text = "Play Video"; isAllCaps = false; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        val btnSave = Button(activity).apply { text = if (urls.size == 1 && isLinkSaved(urls[0])) "Remove Link" else "Save Link"; isAllCaps = false; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        bot.addView(btnAud); bot.addView(btnVid); bot.addView(btnSave)

        root.addView(tvStatus); root.addView(scroll); root.addView(bot)

        val resolvedItems = mutableListOf<ResolvedStreamInfo>()
        var doneCount = 0
        for (u in urls) {
            resolveUrl(u) { info ->
                resolvedItems.add(info)
                doneCount++
                tvStatus.text = if (doneCount < urls.size) "Loaded $doneCount/${urls.size}..." else "Ready (${urls.size})"
                listBox.addView(TextView(activity).apply {
                    text = "${info.title} (${info.site})"
                    setTextColor(Color.WHITE)
                    setPadding(8, 12, 8, 12)
                })
            }
        }

        btnAud.setOnClickListener {
            dlg.dismiss()
            playLinksFromAi(urls, "audio", getVidQuality())
        }
        btnVid.setOnClickListener {
            dlg.dismiss()
            playLinksFromAi(urls, "video", getVidQuality())
        }
        btnSave.setOnClickListener {
            if (urls.size == 1 && isLinkSaved(urls[0])) {
                removeSavedLink(urls[0])
                btnSave.text = "Save Link"
            } else {
                for (u in urls) {
                    val r = resolvedItems.firstOrNull { it.originalUrl == u }
                    upsertSavedLink(SavedStreamLink(u, r?.title ?: detectSite(u), r?.site ?: detectSite(u), r?.thumb ?: ""))
                }
                btnSave.text = "Remove Link"
            }
            refreshSavedList()
        }

        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun openSavedItemDialog(item: SavedStreamLink) {
        val opts = arrayOf("Play Video", "Play Audio", "Download", "Remove Link", "Share Link", "Copy Link", "Ask AI", "Cancel")
        val dlg = AlertDialog.Builder(activity)
            .setTitle(item.title)
            .setItems(opts) { _, w ->
                when (w) {
                    0 -> startStream(item.url, true, getVidQuality())
                    1 -> startStream(item.url, false, getVidQuality())
                    2 -> openDownloadComingSoon()
                    3 -> { removeSavedLink(item.url); refreshSavedList() }
                    4 -> {
                        val i = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, item.url)
                        }
                        activity.startActivity(Intent.createChooser(i, "Share Link"))
                    }
                    5 -> {
                        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("url", item.url))
                        player.safeSpeak("Link copied")
                    }
                    6 -> onOpenAskAi?.invoke(item.title, item.url, item.site, item.lastMode == "video", 0L)
                }
            }
            .create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    private fun openDownloadComingSoon() {
        val dlg = AlertDialog.Builder(activity)
            .setTitle("Download")
            .setMessage("Downloader feature is coming soon!")
            .setPositiveButton("OK", null)
            .create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    private fun openSettingsScreen(onChanged: () -> Unit) {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(24, 24, 24, 24)
        }
        val qualities = listOf("144p", "360p", "720p")
        val vFmts = listOf("MP4", "M4A", "WEBM", "MKV", "3GP")
        val aFmts = listOf("MP3", "WAV", "M4A", "AAC", "OGG", "OPUS", "FLAC")
        val delPolicies = listOf("Never" to "never", "When closing" to "on_close", "1 Hour" to "1h", "24 Hours" to "24h")
        val detActions = listOf("Paste in text box" to "paste", "Open Process window" to "process")

        fun addSpinner(label: String, items: List<String>, curVal: String, onSel: (Int) -> Unit) {
            root.addView(TextView(activity).apply { text = label; setTextColor(Color.WHITE) })
            val spn = Spinner(activity)
            spn.adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, items)
            spn.setSelection(items.indexOf(curVal).coerceAtLeast(0))
            spn.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) = onSel(pos)
                override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
            }
            root.addView(spn)
        }

        addSpinner("Video Quality", qualities, getVidQuality()) { setVidQuality(qualities[it]) }
        addSpinner("Video Format", vFmts, getVidFormat()) { setVidFormat(vFmts[it]) }
        addSpinner("Audio Format", aFmts, getAudFormat()) { setAudFormat(aFmts[it]) }

        val btnAutoSave = Button(activity).apply {
            text = "Auto Save After Play: ${if (isAutoSave()) "ON" else "OFF"}"
            isAllCaps = false
            setOnClickListener {
                val n = !isAutoSave(); setAutoSave(n)
                text = "Auto Save After Play: ${if (n) "ON" else "OFF"}"
            }
        }
        val btnDetect = Button(activity).apply {
            text = "Auto Detect Link: ${if (isDetectLink()) "ON" else "OFF"}"
            isAllCaps = false
            setOnClickListener {
                val n = !isDetectLink(); setDetectLink(n)
                text = "Auto Detect Link: ${if (n) "ON" else "OFF"}"
            }
        }
        root.addView(btnAutoSave)
        root.addView(btnDetect)

        addSpinner("Auto Detect Link Action", detActions.map { it.first }, detActions.firstOrNull { it.second == getDetectLinkAction() }?.first ?: "Paste in text box") {
            setDetectLinkAction(detActions[it].second)
        }
        addSpinner("Auto Delete Saved Links", delPolicies.map { it.first }, delPolicies.firstOrNull { it.second == getAutoDelete() }?.first ?: "Never") {
            setAutoDelete(delPolicies[it].second)
        }

        val btnDelAll = Button(activity).apply {
            text = "Delete All Links"
            isAllCaps = false
            setOnClickListener {
                dialogs.showConfirmDeleteDialog("Delete all saved links?") {
                    saveLinksList(emptyList())
                    onChanged()
                }
            }
        }
        root.addView(btnDelAll)

        val dlg = AlertDialog.Builder(activity)
            .setTitle("Online Stream Settings")
            .setView(ScrollView(activity).apply { addView(root) })
            .setPositiveButton("Close", null)
            .create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    // --- Streaming Playback Engine ---
    fun playLinksFromAi(urls: List<String>, mode: String = "audio", quality: String? = null) {
        if (urls.isEmpty()) return
        queue = urls.map { SavedStreamLink(it, detectSite(it), detectSite(it), "", mode) }.toMutableList()
        queueIdx = 0
        startStream(urls[0], mode == "video", quality ?: getVidQuality())
    }

    fun playBookmarkFromUrl(bm: BookmarkItem) {
        queue = mutableListOf(SavedStreamLink(bm.filePath, bm.name, detectSite(bm.filePath), "", "audio"))
        queueIdx = 0
        if (bm.endMs > bm.startMs) {
            loopA = bm.startMs.toInt()
            loopB = bm.endMs.toInt()
            loopState = "active"
        }
        startStream(bm.filePath, false, getVidQuality(), bm.startMs.toInt())
    }

    fun startStream(url: String, videoMode: Boolean, quality: String = "360p", seekStartMs: Int = 0) {
        if (player.isPlaying) player.stopPauseButtonClicked(true)
        isOnlineStreamActive = true
        isVideoMode = videoMode
        currentQuality = quality
        player.safeSpeak(if (videoMode) "Loading video" else "Loading audio")

        openPlayerDialog()
        val quickTitle = queue.getOrNull(queueIdx)?.title?.takeIf { it.isNotBlank() } ?: currentResolved?.title ?: detectSite(url)
        pTitleTv?.text = quickTitle
        pDebugTv?.text = "Resolving..."
        pDebugTv?.visibility = View.VISIBLE

        resolveUrl(url) { info ->
            currentResolved = info
            pTitleTv?.text = info.title
            if (isAutoSave()) {
                upsertSavedLink(
                    SavedStreamLink(
                        url = info.originalUrl,
                        title = info.title,
                        site = info.site,
                        thumb = info.thumb,
                        lastMode = if (videoMode) "video" else "audio"
                    )
                )
                refreshSavedList()
            }

            if (info.useWebEngine || (info.audioUrl == null && info.videoStreams.isEmpty())) {
                startWebFallbackPlayer(info.webEmbedUrl ?: info.originalUrl, seekStartMs)
            } else {
                val targetUrl = if (videoMode) {
                    info.videoStreams[quality] ?: info.videoStreams["360p"] ?: info.audioUrl
                } else {
                    info.audioUrl ?: info.audioFallbackUrl ?: info.videoStreams["360p"]
                }
                if (targetUrl != null) startNativeStream(targetUrl, info.headers, seekStartMs)
                else startWebFallbackPlayer(info.webEmbedUrl ?: info.originalUrl, seekStartMs)
            }
        }
    }

    private fun startNativeStream(streamUrl: String, headers: Map<String, String>, seekStartMs: Int) {
        useWeb = false
        currentDirectStreamUrl = streamUrl
        pWebHost?.visibility = View.GONE
        pSurfaceView?.visibility = if (isVideoMode) View.VISIBLE else View.GONE
        pAudioCover?.visibility = if (isVideoMode) View.GONE else View.VISIBLE

        runCatching { mp?.release() }
        mp = MediaPlayer().apply {
            setOnPreparedListener {
                pDebugTv?.visibility = View.GONE
                totalDurMs = duration
                if (seekStartMs > 0) seekTo(seekStartMs)
                dsp.applyAudioFxToSession(audioSessionId)
                dsp.attachOnlineStream(audioSessionId, null) { spd, ptc ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        runCatching {
                            playbackParams = PlaybackParams().setSpeed(spd).setPitch(ptc)
                        }
                    }
                }
                start()
                this@OnlineStreamManager.isPlaying = true
                pPlayBtn?.text = "Pause"
                handler.removeCallbacks(progressTicker)
                handler.post(progressTicker)
            }
            setOnCompletionListener {
                if (repeatOn) {
                    seekTo(0); start()
                } else if (autoPlay && queue.size > 1) {
                    playNext()
                } else {
                    this@OnlineStreamManager.isPlaying = false
                    pPlayBtn?.text = "Play"
                }
            }
            setOnErrorListener { _, _, _ ->
                currentResolved?.let { startWebFallbackPlayer(it.webEmbedUrl ?: it.originalUrl, seekStartMs) }
                true
            }
            if (isVideoMode && pSurfaceView != null) {
                runCatching { setDisplay(pSurfaceView!!.holder) }
            }
            setDataSource(activity, android.net.Uri.parse(streamUrl), headers)
            prepareAsync()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun startWebFallbackPlayer(embedUrl: String, seekStartMs: Int) {
        useWeb = true
        runCatching { mp?.release() }; mp = null
        pSurfaceView?.visibility = View.GONE
        pAudioCover?.visibility = if (isVideoMode) View.GONE else View.VISIBLE
        pWebHost?.visibility = View.VISIBLE
        if (!isVideoMode) {
            pWebHost?.layoutParams = FrameLayout.LayoutParams(1, 1)
        } else {
            pWebHost?.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        pDebugTv?.visibility = View.GONE

        fun injectCleanJs(wv: WebView?) {
            val seekSec = seekStartMs / 1000
            val js = """
                (function(){
                  try {
                    window._lpWantPlay = true;
                    window._lpBgPlay = $bgPlay;
                    if (!window._lpBgSpoofed) {
                      window._lpBgSpoofed = true;
                      Object.defineProperty(document,'hidden',{get:function(){return false;},configurable:true});
                      Object.defineProperty(document,'visibilityState',{get:function(){return 'visible';},configurable:true});
                      var stopEv = function(e){ e.stopImmediatePropagation(); };
                      document.addEventListener('visibilitychange', stopEv, true);
                      window.addEventListener('visibilitychange', stopEv, true);
                      window.addEventListener('pagehide', stopEv, true);
                      window.addEventListener('blur', stopEv, true);
                    }
                    if (!document.getElementById('_lpCleanCss')) {
                      var st = document.createElement('style');
                      st.id = '_lpCleanCss';
                      st.innerHTML = 'html,body{margin:0!important;padding:0!important;background:#000!important;overflow:hidden!important;} '
                        + 'ytm-mobile-topbar-renderer,header,.mobile-topbar-header,ytm-slim-video-metadata-section-renderer,'
                        + 'ytm-item-section-renderer,ytm-comment-section-renderer,ytm-single-column-watch-next-results-renderer > :not(.player-container),'
                        + '.watch-below-the-player,#below,ytm-pivot-bar-renderer,.ytp-chrome-top,.ytp-chrome-bottom,.player-controls-content{display:none!important;visibility:hidden!important;} '
                        + '#player-container-id,.player-container,.html5-video-player{position:fixed!important;top:0!important;left:0!important;width:100vw!important;height:100vh!important;background:#000!important;z-index:99999!important;} '
                        + 'video{position:fixed!important;top:0!important;left:0!important;width:100vw!important;height:100vh!important;object-fit:contain!important;background:#000!important;z-index:999999!important;}';
                      (document.head || document.documentElement).appendChild(st);
                    }
                    var v = document.querySelector('video,audio');
                    if (v) {
                      v.playsInline = true;
                      v.setAttribute('playsinline', '');
                      v.muted = false;
                      v.volume = 1.0;
                      v.playbackRate = $curSpeed;
                      if ($seekSec > 0 && v.currentTime < 2) { try { v.currentTime = $seekSec; } catch(e0){} }
                      if (v.paused && window._lpWantPlay) { v.play().catch(function(){}); }
                    }
                  } catch(e){}
                })();
            """.trimIndent()
            wv?.evaluateJavascript(js, null)
        }

        if (webPlayer == null) {
            webPlayer = WebView(activity).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                isFocusable = false
                isFocusableInTouchMode = false
                isClickable = false
                isLongClickable = false
                setBackgroundColor(Color.BLACK)
                setOnTouchListener { _, _ -> true }
                webChromeClient = WebChromeClient()
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        val u = request?.url?.toString() ?: return false
                        // Block navigating out of embed into full YouTube/Instagram/TikTok watch pages
                        if (u.contains("m.youtube.com/watch") || u.contains("www.youtube.com/watch") || u.startsWith("vnd.youtube:") || u.startsWith("intent://")) {
                            return true
                        }
                        if (u.startsWith("http://") || u.startsWith("https://")) return false
                        return true
                    }
                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        injectCleanJs(view)
                        handler.postDelayed({ injectCleanJs(view) }, 1000L)
                        handler.postDelayed({ injectCleanJs(view) }, 3000L)
                        handler.postDelayed({ injectCleanJs(view) }, 5500L)
                    }
                }
            }
        }
        pWebHost?.removeAllViews()
        webPlayer?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        pWebHost?.addView(webPlayer)
        val ytId = extractYouTubeId(embedUrl) ?: currentResolved?.originalUrl?.let { extractYouTubeId(it) }
        if (ytId != null) {
            val startParam = if (seekStartMs > 0) "&start=${seekStartMs / 1000}" else ""
            val html = """
                <!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
                <style>html,body{margin:0;padding:0;width:100%;height:100%;background:#000;overflow:hidden;}
                iframe{position:fixed;inset:0;width:100vw;height:100vh;border:0;pointer-events:none;}</style></head>
                <body><iframe src="https://www.youtube-nocookie.com/embed/$ytId?autoplay=1&playsinline=1&controls=0&modestbranding=1&rel=0&fs=0&disablekb=1&iv_load_policy=3$startParam"
                allow="autoplay; encrypted-media" allowfullscreen></iframe></body></html>
            """.trimIndent()
            webPlayer?.loadDataWithBaseURL("https://www.youtube-nocookie.com", html, "text/html", "UTF-8", null)
        } else {
            val hdrs = if (embedUrl.contains("youtube.com")) mapOf("Referer" to "https://www.youtube-nocookie.com/") else emptyMap()
            webPlayer?.loadUrl(embedUrl, hdrs)
        }
        isPlaying = true
        pPlayBtn?.text = "Pause"
        handler.removeCallbacks(progressTicker)
        handler.post(progressTicker)
    }

    private fun openPlayerDialog() {
        if (playerDlg?.isShowing == true) return
        val d = activity.resources.displayMetrics.density
        val padH = (2 * d).toInt()
        val padV = (4 * d).toInt()
        fun compactBtn(lbl: String, weighted: Boolean = true, tSize: Float = 9.5f): Button = Button(activity).apply {
            text = lbl
            isAllCaps = false
            textSize = tSize
            minWidth = 0
            minimumWidth = 0
            minHeight = (36 * d).toInt()
            minimumHeight = (36 * d).toInt()
            setPadding(padH, padV, padH, padV)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            if (weighted) {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins((1 * d).toInt(), (1 * d).toInt(), (1 * d).toInt(), (1 * d).toInt())
                }
            }
        }

        val root = RelativeLayout(activity).apply {
            setBackgroundColor(Color.BLACK)
            setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
        }
        val topGroup = LinearLayout(activity).apply {
            id = View.generateViewId()
            orientation = LinearLayout.VERTICAL
            layoutParams = RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                addRule(RelativeLayout.ALIGN_PARENT_TOP)
            }
        }
        val r0 = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val btnUp = compactBtn("Navigate up", weighted = false, tSize = 11f)
        val tvT = TextView(activity).apply {
            text = currentResolved?.title ?: "Online Stream"
            setTextColor(Color.WHITE)
            textSize = 14f
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding((8 * d).toInt(), 0, (8 * d).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        pTitleTv = tvT
        val btnMore = compactBtn("More Options", weighted = false, tSize = 11f)
        r0.addView(btnUp); r0.addView(tvT); r0.addView(btnMore)
        topGroup.addView(r0)

        val r1 = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val btnSpd = compactBtn("normal speed", weighted = false, tSize = 11f)
        pSpeedBtn = btnSpd
        val btnMode = compactBtn(if (isVideoMode) "Switch to Audio" else "Switch to Video", weighted = false, tSize = 11f)
        pModeBtn = btnMode
        val btnEq = compactBtn("Equalizer", weighted = false, tSize = 11f)
        val btnLoop = compactBtn("Loop: Off", weighted = false, tSize = 11f)
        pLoopBtn = btnLoop
        val btnBm = compactBtn("Start Bookmark", weighted = false, tSize = 11f)
        pBmBtn = btnBm
        r1.addView(btnSpd); r1.addView(btnMode); r1.addView(btnEq); r1.addView(btnLoop); r1.addView(btnBm)
        topGroup.addView(android.widget.HorizontalScrollView(activity).apply { isHorizontalScrollBarEnabled = false; addView(r1) })

        val r2 = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val btnBg = compactBtn("Background Play: ${if (bgPlay) "ON" else "OFF"}", weighted = false, tSize = 11f)
        pBgBtn = btnBg
        val btnAi = compactBtn("Ask AI", weighted = false, tSize = 11f)
        val btnVoice = compactBtn("Voice Command", weighted = false, tSize = 11f)
        val btnRot = compactBtn("Change Orientation", weighted = false, tSize = 11f)
        r2.addView(btnBg); r2.addView(btnAi); r2.addView(btnVoice); r2.addView(btnRot)
        topGroup.addView(android.widget.HorizontalScrollView(activity).apply { isHorizontalScrollBarEnabled = false; addView(r2) })

        val botGroup = LinearLayout(activity).apply {
            id = View.generateViewId()
            orientation = LinearLayout.VERTICAL
            layoutParams = RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
            }
        }
        val sb = SeekBar(activity)
        pSeekBar = sb
        val timeRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; setPadding((4 * d).toInt(), 0, (4 * d).toInt(), 0) }
        val stTv = TextView(activity).apply { text = "00:00"; setTextColor(Color.WHITE); textSize = 12f; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        val enTv = TextView(activity).apply { text = "00:00"; setTextColor(Color.WHITE); textSize = 12f; gravity = Gravity.END; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        pStartTv = stTv; pEndTv = enTv
        timeRow.addView(stTv); timeRow.addView(enTv)

        val trRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val bPrev = compactBtn("Previous", weighted = false, tSize = 9.5f)
        val bRw = compactBtn("Rewind 10s", weighted = false, tSize = 9.5f)
        val bPP = compactBtn("Pause", weighted = false, tSize = 9.5f)
        pPlayBtn = bPP
        val bFw = compactBtn("Forward 10s", weighted = false, tSize = 9.5f)
        val bNext = compactBtn("Next", weighted = false, tSize = 9.5f)
        trRow.addView(bPrev); trRow.addView(bRw); trRow.addView(bPP); trRow.addView(bFw); trRow.addView(bNext)
        botGroup.addView(sb); botGroup.addView(timeRow)
        botGroup.addView(android.widget.HorizontalScrollView(activity).apply { isHorizontalScrollBarEnabled = false; addView(trRow) })

        val midBox = FrameLayout(activity).apply {
            layoutParams = RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                addRule(RelativeLayout.BELOW, topGroup.id)
                addRule(RelativeLayout.ABOVE, botGroup.id)
            }
        }
        val sv = SurfaceView(activity).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        pSurfaceView = sv
        val wh = FrameLayout(activity).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        pWebHost = wh
        val cover = TextView(activity).apply {
            text = "Playing"
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            textSize = 20f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        pAudioCover = cover
        val dbg = TextView(activity).apply {
            text = ""
            setTextColor(Color.YELLOW)
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        pDebugTv = dbg

        var onlineControlsHidden = false
        val touchOverlay = View(activity).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            isClickable = true
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = "Playing"
        }
        fun toggleControlsVis() {
            onlineControlsHidden = !onlineControlsHidden
            topGroup.visibility = if (onlineControlsHidden) View.GONE else View.VISIBLE
            botGroup.visibility = if (onlineControlsHidden) View.GONE else View.VISIBLE
        }
        run {
            var mDownX = 0f
            var mDownY = 0f
            var mMoved = false
            var mTwoFinger = false
            var m2StartX = 0f
            var m2StartY = 0f
            var m2StartPosMs = 0
            var m2DidSeek = false
            var m2DidSwipe = false
            val tapDetector = android.view.GestureDetector(activity, object : android.view.GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    val am = activity.getSystemService(Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager
                    if (am?.isTouchExplorationEnabled != true) {
                        toggleControlsVis()
                        return true
                    }
                    return false
                }
                override fun onDown(e: MotionEvent): Boolean = true
            })
            touchOverlay.setOnClickListener { toggleControlsVis() }
            touchOverlay.setOnTouchListener { v, ev ->
                val am = activity.getSystemService(Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager
                val srOn = am?.isTouchExplorationEnabled == true
                if (!mTwoFinger && !srOn && tapDetector.onTouchEvent(ev) && ev.actionMasked == MotionEvent.ACTION_UP) {
                    return@setOnTouchListener true
                }
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        mDownX = ev.rawX; mDownY = ev.rawY
                        mMoved = false; mTwoFinger = false; m2DidSeek = false; m2DidSwipe = false
                        false
                    }
                    MotionEvent.ACTION_POINTER_DOWN -> {
                        if (ev.pointerCount >= 2) {
                            mTwoFinger = true
                            m2StartX = (ev.getX(0) + ev.getX(1)) / 2f
                            m2StartY = (ev.getY(0) + ev.getY(1)) / 2f
                            m2StartPosMs = currentPosMs
                            m2DidSeek = false; m2DidSwipe = false
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        }
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (mTwoFinger && ev.pointerCount >= 2) {
                            val cx = (ev.getX(0) + ev.getX(1)) / 2f
                            val cy = (ev.getY(0) + ev.getY(1)) / 2f
                            val dx2 = cx - m2StartX
                            val dy2 = cy - m2StartY
                            if (abs(dx2) > abs(dy2) && abs(dx2) > 12f * d) {
                                m2DidSeek = true
                                val deltaMs = ((dx2 / d) * 180f).toInt()
                                val target = (m2StartPosMs + deltaMs).coerceIn(0, totalDurMs.coerceAtLeast(m2StartPosMs + deltaMs))
                                currentPosMs = target
                                pSeekBar?.progress = target
                                pStartTv?.text = player.formatTime(target)
                            } else if (abs(dy2) > 55f * d && !m2DidSwipe && !m2DidSeek) {
                                m2DidSwipe = true
                                // Up -> Next, Down -> Previous
                                if (dy2 < 0) playNext() else playPrev()
                            }
                            return@setOnTouchListener true
                        }
                        val dx = ev.rawX - mDownX; val dy = ev.rawY - mDownY
                        if (sqrt(dx * dx + dy * dy) / d > 24f) mMoved = true
                        false
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (mTwoFinger) {
                            if (m2DidSeek) {
                                if (!useWeb) runCatching { mp?.seekTo(currentPosMs) }
                                else webPlayer?.evaluateJavascript("var v=document.querySelector('video,audio');if(v)v.currentTime=${currentPosMs / 1000.0};", null)
                            }
                            mTwoFinger = false
                            return@setOnTouchListener true
                        }
                        if (mMoved && ev.actionMasked == MotionEvent.ACTION_UP) {
                            val dx = ev.rawX - mDownX; val dy = ev.rawY - mDownY
                            if (!srOn && abs(dy) > abs(dx) * 1.3f && abs(dy) > 55f * d) {
                                // Screen reader OFF: 1-finger UP -> Next, DOWN -> Previous
                                if (dy < 0) playNext() else playPrev()
                                return@setOnTouchListener true
                            }
                        }
                        false
                    }
                    else -> false
                }
            }
            touchOverlay.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.isScrollable = true
                    info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
                    info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
                }
                override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
                    when (action) {
                        android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.id -> { playNext(); return true }
                        android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD.id -> { playPrev(); return true }
                    }
                    return super.performAccessibilityAction(host, action, args)
                }
            }
        }
        midBox.addView(sv); midBox.addView(wh); midBox.addView(cover); midBox.addView(dbg); midBox.addView(touchOverlay)
        touchOverlay.bringToFront()

        root.addView(topGroup); root.addView(botGroup); root.addView(midBox)

        val dlg = android.app.Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen).apply {
            setContentView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        playerDlg = dlg
        dialogs.registerChildDialog(dlg)
        dlg.setOnDismissListener {
            if (!bgPlay) closeOnlinePlayer()
        }

        btnUp.setOnClickListener { dlg.dismiss() }
        btnMore.setOnClickListener { openMoreMenu() }
        btnSpd.setOnClickListener { openSpeedPitchDialog() }
        btnMode.setOnClickListener {
            val u = currentResolved?.originalUrl ?: return@setOnClickListener
            startStream(u, !isVideoMode, currentQuality, currentPosMs)
        }
        btnEq.setOnClickListener { dsp.showEqualizerDialog("online") }
        btnLoop.setOnClickListener {
            when (loopState) {
                "off" -> { loopA = currentPosMs; loopState = "a_set"; btnLoop.text = "Loop: A" }
                "a_set" -> { loopB = currentPosMs; loopState = "active"; btnLoop.text = "Loop: ON" }
                else -> { loopState = "off"; btnLoop.text = "Loop: Off" }
            }
        }
        btnBm.setOnClickListener { toggleOnlineBookmark() }
        btnBg.setOnClickListener {
            bgPlay = !bgPlay
            btnBg.text = "Background Play: ${if (bgPlay) "ON" else "OFF"}"
            if (bgPlay) {
                val pm = activity.getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LinkPlayer:BgPlayWakeLock")?.apply { acquire(60 * 60 * 1000L) }
            } else {
                runCatching { wakeLock?.release() }; wakeLock = null
            }
        }
        btnAi.setOnClickListener {
            val r = currentResolved
            onOpenAskAi?.invoke(r?.title ?: "Online Stream", r?.originalUrl ?: "", r?.site ?: "", isVideoMode, currentPosMs.toLong())
        }
        btnVoice.setOnClickListener { onTriggerVoiceCmd?.invoke() }
        btnRot.setOnClickListener {
            activity.requestedOrientation = if (activity.requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }

        sb.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
                when (action) {
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> { seekBy(5000); return true }
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> { seekBy(-5000); return true }
                    android.R.id.accessibilityActionSetProgress -> {
                        val p = args?.getFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE)?.toInt()
                        if (p != null) {
                            currentPosMs = p
                            if (!useWeb) runCatching { mp?.seekTo(p) }
                            else webPlayer?.evaluateJavascript("var v=document.querySelector('video,audio');if(v)v.currentTime=${p / 1000.0};", null)
                            return true
                        }
                    }
                }
                return super.performAccessibilityAction(host, action, args)
            }
        }
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) {
                    currentPosMs = p
                    if (!useWeb) runCatching { mp?.seekTo(p) }
                    else webPlayer?.evaluateJavascript("var v=document.querySelector('video,audio');if(v)v.currentTime=${p / 1000.0};", null)
                }
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        bPrev.setOnClickListener { playPrev() }
        bRw.setOnClickListener { seekBy(-config.getRewindIntervalMs().toInt()) }
        run {
            val density = activity.resources.displayMetrics.density
            var oDownX = 0f
            var oDownY = 0f
            var oHold = false
            var oMoved = false
            var oBaseSpd = 1.0f
            var oBasePtc = 1.0f
            var oStartSpd = 2.0f
            var oStartPtc = 1.0f
            var oLastVibSpd = 2.0f
            var oLastVibPtc = 1.0f
            var oHoldRun: Runnable? = null

            bPP.setOnClickListener { togglePlayPause() }
            bPP.setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        oDownX = ev.rawX; oDownY = ev.rawY
                        oHold = false; oMoved = false
                        val hr = Runnable {
                            oHold = true
                            oBaseSpd = curSpeed; oBasePtc = curPitch
                            oStartSpd = config.sp.getFloat("playing_hold_speed", 2.0f)
                            oStartPtc = config.sp.getFloat("playing_hold_pitch", 1.0f)
                            oLastVibSpd = oStartSpd; oLastVibPtc = oStartPtc
                            curSpeed = oStartSpd; curPitch = oStartPtc
                            applySpeedPitch()
                            player.safeVibrate(25L)
                        }
                        oHoldRun = hr
                        handler.postDelayed(hr, 260L)
                        false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = ev.rawX - oDownX; val dy = ev.rawY - oDownY
                        val ratePresets = floatArrayOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)
                        fun pickPreset(base: Float, deltaSteps: Int): Float {
                            var baseIdx = 0
                            var best = Float.MAX_VALUE
                            for (i in ratePresets.indices) {
                                val diff = abs(ratePresets[i] - base)
                                if (diff < best) { best = diff; baseIdx = i }
                            }
                            return ratePresets[(baseIdx + deltaSteps).coerceIn(0, ratePresets.lastIndex)]
                        }
                        if (!oHold && sqrt(dx * dx + dy * dy) / density > 18f) {
                            oMoved = true
                            oHoldRun?.let { handler.removeCallbacks(it) }
                        } else if (oHold) {
                            if (abs(dx) >= abs(dy)) {
                                val targetSpd = pickPreset(oStartSpd, ((dx / density) / 28f).toInt())
                                if (targetSpd != curSpeed) {
                                    curSpeed = targetSpd
                                    config.sp.edit().putFloat("playing_hold_speed", curSpeed).apply()
                                    applySpeedPitch()
                                    player.safeVibrate(25L)
                                }
                            } else {
                                val targetPtc = pickPreset(oStartPtc, ((-dy / density) / 28f).toInt())
                                if (targetPtc != curPitch) {
                                    curPitch = targetPtc
                                    config.sp.edit().putFloat("playing_hold_pitch", curPitch).apply()
                                    applySpeedPitch()
                                    player.safeVibrate(25L)
                                }
                            }
                            return@setOnTouchListener true
                        }
                        false
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        oHoldRun?.let { handler.removeCallbacks(it) }
                        if (oHold) {
                            oHold = false
                            curSpeed = oBaseSpd; curPitch = oBasePtc
                            applySpeedPitch()
                            player.safeVibrate(25L)
                            return@setOnTouchListener true
                        }
                        false
                    }
                    else -> false
                }
            }
        }
        bFw.setOnClickListener { seekBy(config.getForwardIntervalMs().toInt()) }
        bNext.setOnClickListener { playNext() }

        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun openMoreMenu() {
        val r = currentResolved ?: return
        val items = mutableListOf("Choose Quality", "File Details", "Sleep Timer", "Auto Play: ${if (autoPlay) "ON" else "OFF"}", "Repeat: ${if (repeatOn) "ON" else "OFF"}", if (isLinkSaved(r.originalUrl)) "Remove from Saved" else "Save Link", "Download", "Copy Link", "Share")
        val dlg = AlertDialog.Builder(activity)
            .setItems(items.toTypedArray()) { _, w ->
                when (items[w]) {
                    "Choose Quality" -> {
                        val qs = arrayOf("144p", "360p", "720p")
                        AlertDialog.Builder(activity).setTitle("Quality").setItems(qs) { _, qi ->
                            startStream(r.originalUrl, true, qs[qi], currentPosMs)
                        }.show()
                    }
                    "File Details" -> AlertDialog.Builder(activity).setTitle("Details").setMessage("Title: ${r.title}\nSite: ${r.site}\nURL: ${r.originalUrl}").setPositiveButton("OK", null).show()
                    "Sleep Timer" -> {
                        val mins = arrayOf("Off", "5m", "10m", "15m", "30m", "60m")
                        val vals = intArrayOf(0, 5, 10, 15, 30, 60)
                        AlertDialog.Builder(activity).setTitle("Sleep Timer").setItems(mins) { _, mi ->
                            if (vals[mi] > 0) handler.postDelayed({ if (isPlaying) togglePlayPause() }, vals[mi] * 60_000L)
                        }.show()
                    }
                    "Auto Play: ON", "Auto Play: OFF" -> autoPlay = !autoPlay
                    "Repeat: ON", "Repeat: OFF" -> repeatOn = !repeatOn
                    "Save Link" -> { upsertSavedLink(SavedStreamLink(r.originalUrl, r.title, r.site, r.thumb)); refreshSavedList() }
                    "Remove from Saved" -> { removeSavedLink(r.originalUrl); refreshSavedList() }
                    "Download" -> openDownloadComingSoon()
                    "Copy Link" -> {
                        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("url", r.originalUrl))
                    }
                    "Share" -> activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, r.originalUrl) }, "Share"))
                }
            }.create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    private fun openSpeedPitchDialog() {
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }
        val tvS = TextView(activity).apply { text = String.format(Locale.US, "Speed: %.2fx", curSpeed) }
        val sbS = SeekBar(activity).apply {
            max = 275; progress = ((curSpeed - 0.25f) * 100f).toInt().coerceIn(0, 275)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) {
                    curSpeed = 0.25f + p / 100f; tvS.text = String.format(Locale.US, "Speed: %.2fx", curSpeed)
                    if (f) applySpeedPitch()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        val tvP = TextView(activity).apply { text = String.format(Locale.US, "Pitch: %.2fx", curPitch) }
        val sbP = SeekBar(activity).apply {
            max = 150; progress = ((curPitch - 0.50f) * 100f).toInt().coerceIn(0, 150)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) {
                    curPitch = 0.50f + p / 100f; tvP.text = String.format(Locale.US, "Pitch: %.2fx", curPitch)
                    if (f) applySpeedPitch()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        val presets = listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)
        fun makePresetRow(cur: Float, onPick: (Float) -> Unit): android.widget.HorizontalScrollView {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            for (v in presets) {
                val lbl = if (v == 1.0f) "1.0x" else String.format(Locale.US, "%sx", if (v % 1f == 0f) v.toInt().toString() else v.toString().trimEnd('0'))
                row.addView(Button(activity).apply {
                    text = if (abs(cur - v) < 0.01f) "✓ $lbl" else lbl
                    isAllCaps = false; textSize = 11f; minWidth = 0; minimumWidth = 0
                    setOnClickListener { onPick(v) }
                })
            }
            return android.widget.HorizontalScrollView(activity).apply { isHorizontalScrollBarEnabled = false; addView(row) }
        }
        root.addView(tvS); root.addView(sbS)
        root.addView(makePresetRow(curSpeed) { v ->
            curSpeed = v; sbS.progress = ((v - 0.25f) * 100f).toInt().coerceIn(0, 275)
            tvS.text = String.format(Locale.US, "Speed: %.2fx", curSpeed); applySpeedPitch()
        })
        root.addView(tvP); root.addView(sbP)
        root.addView(makePresetRow(curPitch) { v ->
            curPitch = v; sbP.progress = ((v - 0.25f) * 100f).toInt().coerceIn(0, 275)
            tvP.text = String.format(Locale.US, "Pitch: %.2fx", curPitch); applySpeedPitch()
        })
        val dlg = AlertDialog.Builder(activity).setTitle("Speed & Pitch").setView(root)
            .setPositiveButton("Close", null)
            .setNegativeButton("Reset") { _, _ -> curSpeed = 1f; curPitch = 1f; applySpeedPitch() }
            .create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    private fun applySpeedPitch() {
        pSpeedBtn?.text = if (abs(curSpeed - 1.0f) < 0.02f) "normal speed" else String.format(Locale.US, "%.2fx", curSpeed)
        if (!useWeb && mp != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching {
                mp?.playbackParams = PlaybackParams()
                    .setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_DEFAULT)
                    .setSpeed(curSpeed)
                    .setPitch(curPitch)
            }
        } else if (useWeb) {
            webPlayer?.evaluateJavascript("var v=document.querySelector('video,audio');if(v){v.playbackRate=$curSpeed;v.preservesPitch=true;}", null)
        }
    }

    private fun toggleOnlineBookmark() {
        val r = currentResolved ?: return
        if (!bmRecording) {
            bmRecording = true
            bmStartMs = currentPosMs.toLong()
            pBmBtn?.text = "Stop Bookmark"
        } else {
            bmRecording = false
            pBmBtn?.text = "Start Bookmark"
            val endMs = currentPosMs.toLong().coerceAtLeast(bmStartMs + 500L)
            val streamUrl = currentDirectStreamUrl
            if (streamUrl != null && endMs > bmStartMs + 500L) {
                val safeName = r.title.replace(Regex("[^a-zA-Z0-9_\\- ]"), "_").take(32)
                executor.execute {
                    val clipPath = trimOnlineStreamToClip(streamUrl, r.headers, "${safeName}_BM", bmStartMs, endMs)
                    handler.post {
                        config.addBookmark(r.title, r.originalUrl, bmStartMs, endMs, clipPath ?: "")
                    }
                }
            } else {
                config.addBookmark(r.title, r.originalUrl, bmStartMs, endMs, "")
            }
        }
    }

    private fun trimOnlineStreamToClip(
        streamUrl: String,
        headers: Map<String, String>,
        baseName: String,
        startMs: Long,
        endMs: Long
    ): String? {
        return runCatching {
            val clipsDir = File(activity.filesDir, "bookmarks_clips").apply { mkdirs() }
            val outFile = File(clipsDir, "${baseName}_${System.currentTimeMillis()}.mp4")
            val extractor = android.media.MediaExtractor()
            extractor.setDataSource(activity, android.net.Uri.parse(streamUrl), headers)
            val muxer = android.media.MediaMuxer(outFile.absolutePath, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val trackMap = mutableMapOf<Int, Int>()
            var maxBuf = 256 * 1024
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(android.media.MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/") || mime.startsWith("video/")) {
                    extractor.selectTrack(i)
                    trackMap[i] = muxer.addTrack(fmt)
                    if (fmt.containsKey(android.media.MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        maxBuf = max(maxBuf, fmt.getInteger(android.media.MediaFormat.KEY_MAX_INPUT_SIZE))
                    }
                }
            }
            if (trackMap.isEmpty()) {
                muxer.release(); extractor.release(); return null
            }
            muxer.start()
            extractor.seekTo(startMs * 1000L, android.media.MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val buf = java.nio.ByteBuffer.allocate(maxBuf)
            val info = android.media.MediaCodec.BufferInfo()
            while (true) {
                val sampleSize = extractor.readSampleData(buf, 0)
                if (sampleSize < 0) break
                val pts = extractor.sampleTime
                if (pts > endMs * 1000L) break
                val tIdx = extractor.sampleTrackIndex
                val mIdx = trackMap[tIdx]
                if (mIdx != null && pts >= startMs * 1000L) {
                    info.offset = 0
                    info.size = sampleSize
                    info.presentationTimeUs = pts - startMs * 1000L
                    info.flags = extractor.sampleFlags
                    muxer.writeSampleData(mIdx, buf, info)
                }
                extractor.advance()
            }
            muxer.stop(); muxer.release(); extractor.release()
            if (outFile.exists() && outFile.length() > 1024L) outFile.absolutePath else null
        }.getOrNull()
    }

    fun togglePlayPause() {
        if (useWeb) {
            if (isPlaying) {
                webPlayer?.evaluateJavascript("var v=document.querySelector('video,audio');if(v)v.pause();", null)
                isPlaying = false
            } else {
                webPlayer?.evaluateJavascript("var v=document.querySelector('video,audio');if(v)v.play();", null)
                isPlaying = true
            }
        } else {
            mp?.let {
                if (isPlaying) { it.pause(); isPlaying = false }
                else { it.start(); isPlaying = true }
            }
        }
        pPlayBtn?.text = if (isPlaying) "Pause" else "Play"
        updateMiniPlayerUi()
    }

    fun seekBy(deltaMs: Int) {
        val target = (currentPosMs + deltaMs).coerceIn(0, max(1, totalDurMs))
        currentPosMs = target
        if (!useWeb && mp != null) {
            runCatching { mp?.seekTo(target) }
        } else if (useWeb) {
            webPlayer?.evaluateJavascript("var v=document.querySelector('video,audio');if(v)v.currentTime=${target / 1000.0};", null)
        }
    }

    fun playNext() {
        if (queue.isEmpty()) return
        queueIdx = (queueIdx + 1) % queue.size
        val next = queue[queueIdx]
        startStream(next.url, isVideoMode, currentQuality)
    }

    fun playPrev() {
        if (queue.isEmpty()) return
        if (currentPosMs > 3000) {
            runCatching { mp?.seekTo(0) }
            return
        }
        queueIdx = if (queueIdx - 1 < 0) queue.lastIndex else queueIdx - 1
        val prev = queue[queueIdx]
        startStream(prev.url, isVideoMode, currentQuality)
    }

    fun closeOnlinePlayer() {
        isOnlineStreamActive = false
        isPlaying = false
        handler.removeCallbacks(progressTicker)
        runCatching { mp?.stop(); mp?.release() }; mp = null
        runCatching { webPlayer?.destroy() }; webPlayer = null
        runCatching { wakeLock?.release() }; wakeLock = null
        dsp.detachOnlineStream()
        playerDlg?.dismiss()
        playerDlg = null
        updateMiniPlayerUi()
    }

    fun dispatchOnlineStreamMediaKey(keyCode: Int): Boolean {
        if (!isOnlineStreamActive) return false
        return when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> { togglePlayPause(); true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { if (!isPlaying) togglePlayPause(); true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (isPlaying) togglePlayPause(); true }
            KeyEvent.KEYCODE_MEDIA_NEXT -> { playNext(); true }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { playPrev(); true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(10000); true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(-10000); true }
            KeyEvent.KEYCODE_MEDIA_STOP -> { closeOnlinePlayer(); true }
            else -> false
        }
    }

    private fun updateMiniPlayerUi() {
        if (isOnlineStreamActive && currentResolved != null) {
            miniPlayerBox?.visibility = View.VISIBLE
            miniTitleTv?.text = currentResolved!!.title
            miniPlayBtn?.text = if (isPlaying) "Pause" else "Play"
        } else {
            miniPlayerBox?.visibility = View.GONE
        }
    }
}
