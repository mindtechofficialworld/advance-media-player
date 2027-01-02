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
import android.os.Environment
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
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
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
    var resolvedAt: Long = System.currentTimeMillis(),
    var durationMs: Long = 0L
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
    private var lastOnlineGestureAtMs = 0L
    private var onlineScreenLocked = false
    private var pUnlockBtn: Button? = null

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
                    val rawDur = runCatching { mp!!.duration }.getOrDefault(0)
                    val resDur = (currentResolved?.durationMs ?: 0L).toInt()
                    val dur = when {
                        rawDur > 1000 -> rawDur
                        resDur > 1000 -> resDur
                        totalDurMs > 1000 -> totalDurMs
                        else -> max(1, pos)
                    }
                    currentPosMs = pos
                    totalDurMs = dur
                    pSeekBar?.max = max(dur, pos + 1)
                    pSeekBar?.progress = currentPosMs.coerceIn(0, max(dur, pos + 1))
                    pStartTv?.text = player.formatTime(currentPosMs)
                    pEndTv?.text = if (rawDur > 1000 || resDur > 1000 || totalDurMs > 1000) player.formatTime(dur) else "00:00"
                    if (loopState == "active" && loopB > loopA && currentPosMs >= loopB) {
                        mp!!.seekTo(loopA)
                    }
                }
            } else if (useWeb && webPlayer != null) {
                webPlayer?.evaluateJavascript(
                    "(function(){try{var t=0,d=0,p=0;var v=document.querySelector('video,audio');if(v){t=(v.currentTime&&isFinite(v.currentTime))?Math.floor(v.currentTime*1000):0;d=(v.duration&&isFinite(v.duration)&&v.duration>0)?Math.floor(v.duration*1000):0;p=v.paused?0:1;}var ym=document.getElementById('movie_player')||document.querySelector('.html5-video-player');if(ym){if(d<=0&&typeof ym.getDuration==='function'){var md=ym.getDuration();if(md&&isFinite(md)&&md>0)d=Math.floor(md*1000);}if(t<=0&&typeof ym.getCurrentTime==='function'){var mt=ym.getCurrentTime();if(mt&&isFinite(mt))t=Math.floor(mt*1000);}if(!v&&typeof ym.getPlayerState==='function'){p=(ym.getPlayerState()===1)?1:0;}}if(!v&&d<=0)return '';return t+'|'+d+'|'+p;}catch(e){return '';}})()"
                ) { raw ->
                    val clean = raw?.trim()?.trim('"') ?: return@evaluateJavascript
                    val parts = clean.split("|")
                    if (parts.size >= 3) {
                        val pos = parts[0].toIntOrNull() ?: currentPosMs
                        val webDur = parts[1].toIntOrNull() ?: 0
                        val resDur = (currentResolved?.durationMs ?: 0L).toInt()
                        val dur = when {
                            webDur > 1000 -> webDur
                            resDur > 1000 -> resDur
                            totalDurMs > 1000 -> totalDurMs
                            else -> max(1, pos)
                        }
                        val playing = parts[2] == "1"
                        currentPosMs = pos
                        totalDurMs = dur
                        isPlaying = playing
                        pSeekBar?.max = max(dur, pos + 1)
                        pSeekBar?.progress = currentPosMs.coerceIn(0, max(dur, pos + 1))
                        pStartTv?.text = player.formatTime(currentPosMs)
                        pEndTv?.text = if (webDur > 1000 || resDur > 1000 || totalDurMs > 1000) player.formatTime(dur) else "00:00"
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
        val u = url.lowercase().trim()
        val cleanPath = u.substringBefore('?').substringBefore('#')
        return when {
            u.contains("youtube.com") || u.contains("youtu.be") -> "YouTube"
            u.contains("instagram.com") || u.contains("instagr.am") -> "Instagram"
            u.contains("facebook.com") || u.contains("fb.watch") || u.contains("fb.com") -> "Facebook"
            u.contains("tiktok.com") -> "TikTok"
            u.contains("twitter.com") || u.contains("x.com") -> "X (Twitter)"
            u.contains("soundcloud.com") -> "SoundCloud"
            u.contains("vimeo.com") -> "Vimeo"
            cleanPath.endsWith(".mp3") || cleanPath.endsWith(".m4a") || cleanPath.endsWith(".wav") ||
                cleanPath.endsWith(".ogg") || cleanPath.endsWith(".aac") || cleanPath.endsWith(".flac") ||
                cleanPath.endsWith(".opus") -> "Direct Audio"
            cleanPath.endsWith(".mp4") || cleanPath.endsWith(".m3u8") || cleanPath.endsWith(".webm") ||
                cleanPath.endsWith(".mkv") || cleanPath.endsWith(".mov") || cleanPath.endsWith(".mpd") -> "Direct Video"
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

    private val defaultBrowserUA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    var onPlayLocalFile: ((String, String) -> Unit)? = null

    private fun httpGet(urlStr: String, headers: Map<String, String> = emptyMap()): String? {
        return runCatching {
            var current = urlStr
            var hops = 0
            while (hops < 6) {
                var conn: HttpURLConnection? = null
                try {
                    conn = (URL(current).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 8000
                        readTimeout = 14000
                        instanceFollowRedirects = false
                        setRequestProperty("User-Agent", headers["User-Agent"] ?: defaultBrowserUA)
                        setRequestProperty("Accept", headers["Accept"] ?: "text/html,application/xhtml+xml,application/xml;q=0.9,application/json;q=0.8,*/*;q=0.7")
                        setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                        headers.forEach { (k, v) -> if (k != "User-Agent" && k != "Accept") setRequestProperty(k, v) }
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
                } finally {
                    runCatching { conn?.disconnect() }
                }
            }
            null
        }.getOrNull()
    }

    private fun httpPostJson(urlStr: String, jsonBody: String, headers: Map<String, String> = emptyMap()): String? {
        var conn: HttpURLConnection? = null
        return runCatching {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 14000
                doOutput = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", headers["User-Agent"] ?: defaultBrowserUA)
                for ((k, v) in headers) if (k != "User-Agent" && k != "Accept" && k != "Content-Type") setRequestProperty(k, v)
            }
            conn!!.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            if (conn!!.responseCode in 200..299) {
                conn!!.inputStream.bufferedReader().use { it.readText() }
            } else null
        }.getOrNull().also { runCatching { conn?.disconnect() } }
    }

    private var currentDirectStreamUrl: String? = null

    private fun probePlayableUrl(urlStr: String, headers: Map<String, String>): Boolean {
        if (!urlStr.startsWith("http")) return false
        return runCatching {
            var cur = urlStr
            for (hop in 0 until 5) {
                var conn: HttpURLConnection? = null
                try {
                    conn = (URL(cur).openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = false
                        requestMethod = "GET"
                        connectTimeout = 4500
                        readTimeout = 5500
                        setRequestProperty("User-Agent", headers["User-Agent"] ?: defaultBrowserUA)
                        setRequestProperty("Range", "bytes=0-1023")
                        headers.forEach { (k, v) -> if (k != "User-Agent" && k != "Range") setRequestProperty(k, v) }
                    }
                    val c = conn.responseCode
                    if (c in 300..399) {
                        val loc = conn.getHeaderField("Location") ?: return false
                        cur = URL(URL(cur), loc).toString()
                        continue
                    }
                    if (c in 200..299) {
                        val ctype = (conn.contentType ?: "").lowercase(Locale.US)
                        return !ctype.contains("text/html") && !ctype.contains("application/json")
                    }
                    return false
                } finally {
                    runCatching { conn?.disconnect() }
                }
            }
            false
        }.getOrDefault(false)
    }

    private fun followDirectMediaRedirect(urlStr: String, headers: Map<String, String>): String? {
        return runCatching {
            var cur = urlStr
            for (hop in 0 until 6) {
                var conn: HttpURLConnection? = null
                try {
                    conn = (URL(cur).openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = false
                        requestMethod = "GET"
                        connectTimeout = 6000
                        readTimeout = 8000
                        setRequestProperty("User-Agent", headers["User-Agent"] ?: defaultBrowserUA)
                        setRequestProperty("Range", "bytes=0-1023")
                        headers.forEach { (k, v) -> if (k != "User-Agent" && k != "Range") setRequestProperty(k, v) }
                    }
                    val c = conn.responseCode
                    if (c in 300..399) {
                        val loc = conn.getHeaderField("Location")
                        if (loc.isNullOrBlank()) break
                        cur = URL(URL(cur), loc).toString()
                    } else if (c in 200..299) {
                        val ctype = (conn.contentType ?: "").lowercase(Locale.US)
                        val isMedia = ctype.startsWith("video/") || ctype.startsWith("audio/") ||
                            ctype.contains("mpegurl") || ctype.contains("dash+xml") || ctype.contains("octet-stream")
                        return if (isMedia) cur else null
                    } else {
                        break
                    }
                } finally {
                    runCatching { conn?.disconnect() }
                }
            }
            null
        }.getOrNull()
    }

    private fun resolveYouTubeInnertube(ytId: String, info: ResolvedStreamInfo): Boolean {
        val clients = listOf(
            Triple("ANDROID_VR", "1.60.19", "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"),
            Triple("TVHTML5_SIMPLY_EMBEDDED_PLAYER", "2.0", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"),
            Triple("IOS", "19.45.4", "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X)"),
            Triple("ANDROID", "20.10.38", "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip"),
            Triple("MWEB", "2.20241202.07.00", defaultBrowserUA)
        )
        for ((cName, cVer, uaStr) in clients) {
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
            val hdrs = mapOf(
                "User-Agent" to uaStr,
                "Origin" to "https://www.youtube.com",
                "X-YouTube-Client-Name" to when (cName) {
                    "ANDROID_VR" -> "28"
                    "IOS" -> "5"
                    "TVHTML5_SIMPLY_EMBEDDED_PLAYER" -> "85"
                    "MWEB" -> "2"
                    else -> "3"
                },
                "X-YouTube-Client-Version" to cVer
            )
            val resp = httpPostJson("https://www.youtube.com/youtubei/v1/player?prettyPrint=false", payload, hdrs) ?: continue
            val candVid = mutableMapOf<String, String>()
            var candAud: String? = null
            val ok = runCatching {
                val root = JSONObject(resp)
                val pStatus = root.optJSONObject("playabilityStatus")?.optString("status") ?: "OK"
                val vd = root.optJSONObject("videoDetails")
                vd?.optString("title")?.takeIf { it.isNotEmpty() }?.let {
                    if (info.title == "YouTube" || info.title.isBlank()) info.title = it
                }
                vd?.optString("lengthSeconds")?.toLongOrNull()?.takeIf { it > 0L }?.let {
                    if (info.durationMs <= 0L) info.durationMs = it * 1000L
                }
                if (pStatus != "OK") return@runCatching false
                val sd = root.optJSONObject("streamingData") ?: return@runCatching false
                val formats = sd.optJSONArray("formats")
                if (formats != null) {
                    for (i in 0 until formats.length()) {
                        val f = formats.getJSONObject(i)
                        val u = f.optString("url")
                        val q = f.optString("qualityLabel")
                        f.optString("approxDurationMs").toLongOrNull()?.takeIf { it > 0L }?.let {
                            if (info.durationMs <= 0L) info.durationMs = it
                        }
                        if (u.startsWith("http")) {
                            if (q.contains("720")) candVid["720p"] = u
                            else if (q.contains("360") || !candVid.containsKey("360p")) candVid["360p"] = u
                            if (!candVid.containsKey("144p")) candVid["144p"] = u
                            if (candAud == null) candAud = u
                        }
                    }
                }
                val adaptive = sd.optJSONArray("adaptiveFormats")
                if (adaptive != null) {
                    for (i in 0 until adaptive.length()) {
                        val f = adaptive.getJSONObject(i)
                        val u = f.optString("url")
                        val mime = f.optString("mimeType")
                        f.optString("approxDurationMs").toLongOrNull()?.takeIf { it > 0L }?.let {
                            if (info.durationMs <= 0L) info.durationMs = it
                        }
                        if (u.startsWith("http") && mime.startsWith("audio/") && (candAud == null || mime.contains("mp4a"))) {
                            candAud = u
                        }
                    }
                }
                candVid.isNotEmpty() || candAud != null
            }.getOrDefault(false)
            if (ok) {
                val testUrl = candVid["360p"] ?: candVid.values.firstOrNull() ?: candAud
                val mediaHdrs = mutableMapOf("User-Agent" to uaStr, "Referer" to "https://www.youtube.com/")
                if (testUrl != null && probePlayableUrl(testUrl, mediaHdrs)) {
                    info.videoStreams.putAll(candVid)
                    info.audioUrl = candAud ?: candVid["360p"] ?: candVid.values.firstOrNull()
                    info.headers = mediaHdrs
                    return true
                }
            }
        }
        return false
    }

    private fun resolveYouTubePiped(ytId: String, info: ResolvedStreamInfo): Boolean {
        val hosts = listOf(
            "https://pipedapi.kavin.rocks/streams/$ytId",
            "https://api.piped.private.coffee/streams/$ytId",
            "https://pipedapi.adminforge.de/streams/$ytId",
            "https://pipedapi.darkness.services/streams/$ytId",
            "https://pipedapi.ducks.party/streams/$ytId",
            "https://pipedapi.tokhmi.xyz/streams/$ytId"
        )
        for (h in hosts) {
            val resp = httpGet(h) ?: continue
            val candVid = mutableMapOf<String, String>()
            var candAud: String? = null
            val ok = runCatching {
                val root = JSONObject(resp)
                root.optString("title").takeIf { it.isNotEmpty() }?.let {
                    if (info.title == "YouTube" || info.title.isBlank()) info.title = it
                }
                root.optLong("duration", 0L).takeIf { it > 0L }?.let {
                    if (info.durationMs <= 0L) info.durationMs = it * 1000L
                }
                val auds = root.optJSONArray("audioStreams")
                if (auds != null) {
                    for (i in 0 until auds.length()) {
                        val a = auds.getJSONObject(i)
                        val u = a.optString("url")
                        val mime = a.optString("mimeType")
                        if (u.startsWith("http") && (candAud == null || mime.contains("mp4"))) {
                            candAud = u
                        }
                    }
                }
                val vids = root.optJSONArray("videoStreams")
                if (vids != null) {
                    for (i in 0 until vids.length()) {
                        val v = vids.getJSONObject(i)
                        val u = v.optString("url")
                        val q = v.optString("quality")
                        val vOnly = v.optBoolean("videoOnly", true)
                        if (u.startsWith("http") && !vOnly) {
                            if (q.contains("720")) candVid["720p"] = u
                            else if (q.contains("360") || !candVid.containsKey("360p")) candVid["360p"] = u
                            if (!candVid.containsKey("144p")) candVid["144p"] = u
                        }
                    }
                }
                candVid.isNotEmpty() || candAud != null
            }.getOrDefault(false)
            if (ok) {
                val chosenAud = candAud ?: candVid["360p"] ?: candVid.values.firstOrNull()
                val testUrl = candVid["360p"] ?: chosenAud
                val hdrs = mutableMapOf("User-Agent" to defaultBrowserUA)
                if (testUrl != null && probePlayableUrl(testUrl, hdrs)) {
                    info.videoStreams.putAll(candVid)
                    info.audioUrl = chosenAud
                    info.headers = hdrs
                    return true
                }
            }
        }
        return false
    }

    private fun resolveYouTubeInvidious(ytId: String, info: ResolvedStreamInfo): Boolean {
        val hosts = listOf(
            "https://inv.nadeko.net/api/v1/videos/$ytId",
            "https://yewtu.be/api/v1/videos/$ytId",
            "https://iv.melmac.space/api/v1/videos/$ytId",
            "https://invidious.nerdvpn.de/api/v1/videos/$ytId"
        )
        for (h in hosts) {
            val resp = httpGet(h) ?: continue
            val candVid = mutableMapOf<String, String>()
            var candAud: String? = null
            val ok = runCatching {
                val root = JSONObject(resp)
                root.optString("title").takeIf { it.isNotEmpty() }?.let {
                    if (info.title == "YouTube" || info.title.isBlank()) info.title = it
                }
                root.optLong("lengthSeconds", 0L).takeIf { it > 0L }?.let {
                    if (info.durationMs <= 0L) info.durationMs = it * 1000L
                }
                val fmts = root.optJSONArray("formatStreams")
                if (fmts != null) {
                    for (i in 0 until fmts.length()) {
                        val f = fmts.getJSONObject(i)
                        val u = f.optString("url")
                        val q = f.optString("qualityLabel", f.optString("resolution"))
                        if (u.startsWith("http")) {
                            if (q.contains("720")) candVid["720p"] = u
                            else if (q.contains("360") || !candVid.containsKey("360p")) candVid["360p"] = u
                            if (!candVid.containsKey("144p")) candVid["144p"] = u
                            if (candAud == null) candAud = u
                        }
                    }
                }
                val adp = root.optJSONArray("adaptiveFormats")
                if (adp != null) {
                    for (i in 0 until adp.length()) {
                        val a = adp.getJSONObject(i)
                        val u = a.optString("url")
                        val t = a.optString("type")
                        if (u.startsWith("http") && t.startsWith("audio/") && (candAud == null || t.contains("mp4a"))) {
                            candAud = u
                        }
                    }
                }
                candVid.isNotEmpty() || candAud != null
            }.getOrDefault(false)
            if (ok) {
                val testUrl = candVid["360p"] ?: candAud
                val hdrs = mutableMapOf("User-Agent" to defaultBrowserUA)
                if (testUrl != null && probePlayableUrl(testUrl, hdrs)) {
                    info.videoStreams.putAll(candVid)
                    info.audioUrl = candAud ?: candVid["360p"] ?: candVid.values.firstOrNull()
                    info.headers = hdrs
                    return true
                }
            }
        }
        return false
    }

    private fun resolveViaCobalt(targetUrl: String, audioOnly: Boolean = false): Pair<String?, String?> {
        val instances = listOf(
            "https://cobalt-api.meowing.de/",
            "https://cobalt-backend.canine.tools/",
            "https://co.eepy.today/",
            "https://cobalt-api.kwiatekmiki.com/",
            "https://api.cobalt.tools/"
        )
        val body = JSONObject().apply {
            put("url", targetUrl)
            put("downloadMode", if (audioOnly) "audio" else "auto")
            put("videoQuality", "720")
            put("audioFormat", "mp3")
        }.toString()
        for (inst in instances) {
            val resp = httpPostJson(inst, body) ?: continue
            val parsed = runCatching {
                val o = JSONObject(resp)
                val status = o.optString("status")
                if (status == "error") return@runCatching null
                val direct = o.optString("url")
                if (direct.startsWith("http")) {
                    direct to null
                } else {
                    val picker = o.optJSONArray("picker")
                    val audio = o.optString("audio").takeIf { it.startsWith("http") }
                    var pickedVid: String? = null
                    if (picker != null && picker.length() > 0) {
                        for (i in 0 until picker.length()) {
                            val item = picker.optJSONObject(i) ?: continue
                            val itemUrl = item.optString("url")
                            if (itemUrl.startsWith("http") && (pickedVid == null || item.optString("type") == "video")) {
                                pickedVid = itemUrl
                                if (item.optString("type") == "video") break
                            }
                        }
                    }
                    if (pickedVid != null) (pickedVid to (audio ?: pickedVid))
                    else if (audio != null) (audio to audio)
                    else null
                }
            }.getOrNull()
            if (parsed?.first != null && probePlayableUrl(parsed.first!!, mapOf("User-Agent" to defaultBrowserUA))) {
                return parsed
            }
        }
        return null to null
    }

    fun resolveUrl(url: String, forceFresh: Boolean = false, callback: (ResolvedStreamInfo) -> Unit) {
        if (!forceFresh) {
            cache[url]?.let {
                val hasDirect = !it.useWebEngine && (it.audioUrl != null || it.videoStreams.isNotEmpty())
                if (hasDirect && System.currentTimeMillis() - it.resolvedAt < 600_000L) {
                    callback(it)
                    return
                }
            }
        }
        executor.execute {
            val cleanUrl = url.trim().let {
                if (!it.startsWith("http://") && !it.startsWith("https://") && it.contains(".")) "https://$it" else it
            }
            val site = detectSite(cleanUrl)
            val info = ResolvedStreamInfo(originalUrl = cleanUrl, title = site, site = site)

            when (site) {
                "Direct Audio", "Direct Video" -> {
                    info.title = cleanUrl.substringAfterLast('/').substringBefore('?').ifEmpty { site }
                    info.audioUrl = cleanUrl
                    info.videoStreams["144p"] = cleanUrl
                    info.videoStreams["360p"] = cleanUrl
                    info.videoStreams["720p"] = cleanUrl
                    info.headers = mutableMapOf("User-Agent" to defaultBrowserUA)
                    info.useWebEngine = false
                }
                "YouTube" -> {
                    val ytId = extractYouTubeId(cleanUrl)
                    val oembed = httpGet("https://www.youtube.com/oembed?url=${URLEncoder.encode(cleanUrl, "UTF-8")}&format=json")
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
                        gotDirect = resolveYouTubePiped(ytId, info)
                        if (!gotDirect) gotDirect = resolveYouTubeInvidious(ytId, info)
                        if (!gotDirect) gotDirect = resolveYouTubeInnertube(ytId, info)
                    }
                    if (!gotDirect) {
                        val (cob, cobAud) = resolveViaCobalt(cleanUrl, audioOnly = false)
                        val (_, cobOnlyAud) = if (cobAud == null) resolveViaCobalt(cleanUrl, audioOnly = true) else (null to cobAud)
                        if (cob != null) {
                            info.videoStreams["360p"] = cob
                            info.videoStreams["720p"] = cob
                            info.audioUrl = cobOnlyAud ?: cobAud ?: cob
                            info.headers = mutableMapOf("User-Agent" to defaultBrowserUA)
                            gotDirect = true
                        }
                    }
                    if (info.durationMs <= 0L && ytId != null) {
                        val watchHtml = httpGet("https://www.youtube.com/watch?v=$ytId")
                        val sec = watchHtml?.let { Regex("\"lengthSeconds\":\"(\\d+)\"").find(it)?.groupValues?.getOrNull(1)?.toLongOrNull() }
                        if (sec != null && sec > 0L) info.durationMs = sec * 1000L
                    }
                    if (gotDirect) {
                        info.useWebEngine = false
                    } else {
                        info.useWebEngine = true
                        info.webEmbedUrl = if (ytId != null) "https://m.youtube.com/watch?v=$ytId" else cleanUrl
                    }
                }
                "TikTok" -> {
                    val api = httpGet("https://www.tikwm.com/api/?url=${URLEncoder.encode(cleanUrl, "UTF-8")}&hd=1")
                    var resolved = false
                    if (api != null) {
                        runCatching {
                            val data = JSONObject(api).optJSONObject("data")
                            if (data != null) {
                                info.title = data.optString("title", "TikTok Video").ifEmpty { "TikTok Video" }
                                info.thumb = data.optString("cover", data.optString("origin_cover", ""))
                                data.optLong("duration", 0L).takeIf { it > 0L }?.let { info.durationMs = it * 1000L }
                                val hd = data.optString("hdplay")
                                val sd = data.optString("play", data.optString("wmplay"))
                                val mus = data.optString("music")
                                val hdrs = mutableMapOf("User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36")
                                val testCand = hd.takeIf { it.startsWith("http") } ?: sd.takeIf { it.startsWith("http") }
                                if (testCand != null && probePlayableUrl(testCand, hdrs)) {
                                    if (hd.startsWith("http")) info.videoStreams["720p"] = hd
                                    if (sd.startsWith("http")) {
                                        info.videoStreams["360p"] = sd
                                        info.videoStreams["144p"] = sd
                                    }
                                    if (mus.startsWith("http")) info.audioUrl = mus else if (sd.startsWith("http")) info.audioUrl = sd
                                    info.headers = hdrs
                                    resolved = info.videoStreams.isNotEmpty() || info.audioUrl != null
                                }
                            }
                        }
                    }
                    if (!resolved) {
                        val (cob, cobAud) = resolveViaCobalt(cleanUrl)
                        if (cob != null) {
                            info.videoStreams["360p"] = cob
                            info.videoStreams["720p"] = cob
                            info.audioUrl = cobAud ?: cob
                            info.headers = mutableMapOf("User-Agent" to defaultBrowserUA)
                            info.useWebEngine = false
                        } else {
                            info.useWebEngine = true
                            info.webEmbedUrl = cleanUrl
                        }
                    }
                }
                "Instagram" -> {
                    var targetUrl = cleanUrl
                    val deskUA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
                    val botUA = "Mozilla/5.0 (compatible; Discordbot/2.0; +https://discordapp.com)"
                    if (targetUrl.contains("/share/")) {
                        val shareHtml = httpGet(targetUrl, mapOf("User-Agent" to deskUA))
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
                    var chosenUA = deskUA
                    if (shortcode != null) {
                        val embHtml = httpGet("https://www.instagram.com/p/$shortcode/embed/captioned/", mapOf("User-Agent" to deskUA))
                        if (embHtml != null) {
                            val rawDur = Regex("\"video_duration\"\\s*:\\s*([0-9.]+)").find(embHtml)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                            if (rawDur != null && rawDur > 0.5) info.durationMs = (rawDur * 1000.0).toLong()
                            val rawVid = Regex("\"video_url\":\"([^\"]+)\"").find(embHtml)?.groupValues?.getOrNull(1)
                                ?: Regex("\"video_versions\"\\s*:\\s*\\[\\{[^}]*\"url\":\"([^\"]+)\"").find(embHtml)?.groupValues?.getOrNull(1)
                                ?: Regex("\"contentUrl\"\\s*:\\s*\"([^\"]+\\.mp4[^\"]*)\"").find(embHtml)?.groupValues?.getOrNull(1)
                                ?: Regex("<video[^>]+src=\"([^\"]+)\"").find(embHtml)?.groupValues?.getOrNull(1)
                            if (!rawVid.isNullOrEmpty()) {
                                val cand = rawVid.replace("\\u0026", "&").replace("\\/", "/").replace("&amp;", "&")
                                if (probePlayableUrl(cand, mapOf("User-Agent" to deskUA))) directMp4 = cand
                            }
                        }
                    }
                    if (directMp4 == null && shortcode != null) {
                        val mirrors = listOf("kkinstagram.com", "vxinstagram.com", "ddinstagram.com", "eeinstagram.com")
                        for (m in mirrors) {
                            val mHtml = httpGet("https://www.$m/p/$shortcode/", mapOf("User-Agent" to botUA)) ?: continue
                            val ogVid = Regex("property=\"og:video(?::secure_url)?\" content=\"([^\"]+)\"").find(mHtml)?.groupValues?.getOrNull(1)
                                ?: Regex("<video[^>]+src=\"([^\"]+)\"").find(mHtml)?.groupValues?.getOrNull(1)
                            if (!ogVid.isNullOrEmpty() && ogVid.startsWith("http")) {
                                val cand = ogVid.replace("&amp;", "&")
                                val redir = followDirectMediaRedirect(cand, mapOf("User-Agent" to botUA))
                                val finalUrl = redir ?: cand
                                val testUa = if (redir != null) deskUA else botUA
                                if (probePlayableUrl(finalUrl, mapOf("User-Agent" to testUa))) {
                                    directMp4 = finalUrl
                                    chosenUA = testUa
                                    break
                                }
                            }
                        }
                    }
                    if (directMp4 == null) {
                        val (cob, _) = resolveViaCobalt(targetUrl)
                        if (cob != null) {
                            directMp4 = cob
                            chosenUA = defaultBrowserUA
                        }
                    }

                    if (directMp4 != null) {
                        info.videoStreams["360p"] = directMp4
                        info.videoStreams["720p"] = directMp4
                        info.audioUrl = directMp4
                        info.headers = mutableMapOf("User-Agent" to chosenUA)
                        info.useWebEngine = false
                    } else {
                        info.useWebEngine = true
                        info.webEmbedUrl = if (shortcode != null) "https://www.instagram.com/p/$shortcode/embed/" else targetUrl
                    }
                }
                "Facebook" -> {
                    val deskUA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"
                    val html = httpGet(cleanUrl, mapOf("User-Agent" to deskUA))
                    fun cleanFbUrl(raw: String?): String? = raw?.replace("\\u0026", "&")?.replace("\\/", "/")?.replace("&amp;", "&")?.takeIf { it.startsWith("http") }
                    val durMsFb = html?.let { Regex("\"playable_duration_in_ms\"\\s*:\\s*(\\d+)").find(it)?.groupValues?.getOrNull(1)?.toLongOrNull() }
                    if (durMsFb != null && durMsFb > 0L) info.durationMs = durMsFb
                    val hd = html?.let {
                        cleanFbUrl(
                            Regex("\"browser_native_hd_url\":\"([^\"]+)\"").find(it)?.groupValues?.getOrNull(1)
                                ?: Regex("\"playable_url_quality_hd\":\"([^\"]+)\"").find(it)?.groupValues?.getOrNull(1)
                        )
                    }
                    val sd = html?.let {
                        cleanFbUrl(
                            Regex("\"browser_native_sd_url\":\"([^\"]+)\"").find(it)?.groupValues?.getOrNull(1)
                                ?: Regex("\"playable_url\":\"([^\"]+)\"").find(it)?.groupValues?.getOrNull(1)
                                ?: Regex("property=\"og:video(?::secure_url)?\" content=\"([^\"]+)\"").find(it)?.groupValues?.getOrNull(1)
                        )
                    }
                    val fbHdrs = mutableMapOf("User-Agent" to deskUA)
                    if (hd != null && probePlayableUrl(hd, fbHdrs)) info.videoStreams["720p"] = hd
                    if (sd != null && probePlayableUrl(sd, fbHdrs)) {
                        info.videoStreams["360p"] = sd
                        info.audioUrl = sd
                    } else if (info.videoStreams["720p"] != null) {
                        info.videoStreams["360p"] = info.videoStreams["720p"]!!
                        info.audioUrl = info.videoStreams["720p"]
                    }
                    if (info.videoStreams.isEmpty()) {
                        val (cob, cobAud) = resolveViaCobalt(cleanUrl)
                        if (cob != null) {
                            info.videoStreams["360p"] = cob
                            info.videoStreams["720p"] = cob
                            info.audioUrl = cobAud ?: cob
                            info.headers = mutableMapOf("User-Agent" to defaultBrowserUA)
                            info.useWebEngine = false
                        } else {
                            info.useWebEngine = true
                            info.webEmbedUrl = "https://www.facebook.com/plugins/video.php?href=${URLEncoder.encode(cleanUrl, "UTF-8")}"
                        }
                    } else {
                        info.headers = fbHdrs
                        info.useWebEngine = false
                    }
                }
                "X (Twitter)" -> {
                    var resolved = false
                    val apiUrl = cleanUrl
                        .replace("https://x.com/", "https://api.vxtwitter.com/")
                        .replace("https://twitter.com/", "https://api.vxtwitter.com/")
                        .replace("https://mobile.twitter.com/", "https://api.vxtwitter.com/")
                        .substringBefore('?')
                    val apiResp = httpGet(apiUrl)
                    if (apiResp != null) {
                        runCatching {
                            val o = JSONObject(apiResp)
                            o.optString("text").takeIf { it.isNotBlank() }?.let { info.title = it.take(60) }
                            val arr = o.optJSONArray("media_extended")
                            if (arr != null) {
                                for (i in 0 until arr.length()) {
                                    val m = arr.optJSONObject(i) ?: continue
                                    val u = m.optString("url")
                                    if (u.startsWith("http") && (m.optString("type") == "video" || u.contains(".mp4"))) {
                                        info.videoStreams["360p"] = u
                                        info.videoStreams["720p"] = u
                                        info.audioUrl = u
                                        info.headers = mutableMapOf("User-Agent" to defaultBrowserUA)
                                        info.useWebEngine = false
                                        resolved = true
                                        break
                                    }
                                }
                            }
                        }
                    }
                    if (!resolved) {
                        val (cob, cobAud) = resolveViaCobalt(cleanUrl)
                        if (cob != null) {
                            info.videoStreams["360p"] = cob
                            info.videoStreams["720p"] = cob
                            info.audioUrl = cobAud ?: cob
                            info.headers = mutableMapOf("User-Agent" to defaultBrowserUA)
                            info.useWebEngine = false
                        } else {
                            info.useWebEngine = true
                            info.webEmbedUrl = cleanUrl
                        }
                    }
                }
                else -> {
                    val driveMatch = Regex("drive\\.google\\.com/(?:file/d/|open\\?id=|uc\\?[^#]*id=)([a-zA-Z0-9_-]+)").find(cleanUrl)
                    val dlUrl = if (driveMatch != null) {
                        "https://drive.google.com/uc?export=download&confirm=t&id=${driveMatch.groupValues[1]}"
                    } else cleanUrl
                    val directStream = followDirectMediaRedirect(dlUrl, emptyMap())
                    if (directStream != null) {
                        info.title = cleanUrl.substringAfterLast('/').substringBefore('?').ifEmpty { "Direct Stream" }
                        info.videoStreams["360p"] = directStream
                        info.videoStreams["720p"] = directStream
                        info.audioUrl = directStream
                        info.headers = mutableMapOf("User-Agent" to defaultBrowserUA)
                        info.useWebEngine = false
                    } else {
                        val noembed = httpGet("https://noembed.com/embed?url=${URLEncoder.encode(cleanUrl, "UTF-8")}")
                        if (noembed != null) {
                            runCatching {
                                val o = JSONObject(noembed)
                                val t = o.optString("title")
                                if (t.isNotEmpty()) info.title = t
                                info.thumb = o.optString("thumbnail_url", "")
                            }
                        }
                        val (cob, cobAud) = resolveViaCobalt(cleanUrl)
                        if (cob != null) {
                            info.videoStreams["360p"] = cob
                            info.videoStreams["720p"] = cob
                            info.audioUrl = cobAud ?: cob
                            info.headers = mutableMapOf("User-Agent" to defaultBrowserUA)
                            info.useWebEngine = false
                        } else {
                            val pageHtml = httpGet(cleanUrl)
                            val ogMedia = pageHtml?.let {
                                Regex("property=\"og:video(?::secure_url)?\" content=\"([^\"]+)\"").find(it)?.groupValues?.getOrNull(1)
                                    ?: Regex("property=\"og:audio\" content=\"([^\"]+)\"").find(it)?.groupValues?.getOrNull(1)
                                    ?: Regex("<(?:video|audio|source)[^>]+src=\"([^\"]+)\"").find(it)?.groupValues?.getOrNull(1)
                            }?.replace("&amp;", "&")
                            if (info.title == site && pageHtml != null) {
                                Regex("<title[^>]*>([^<]+)</title>", RegexOption.IGNORE_CASE).find(pageHtml)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let {
                                    info.title = it
                                }
                            }
                            if (!ogMedia.isNullOrEmpty() && ogMedia.startsWith("http") && probePlayableUrl(ogMedia, mapOf("User-Agent" to defaultBrowserUA))) {
                                info.videoStreams["360p"] = ogMedia
                                info.videoStreams["720p"] = ogMedia
                                info.audioUrl = ogMedia
                                info.headers = mutableMapOf("User-Agent" to defaultBrowserUA)
                                info.useWebEngine = false
                            } else {
                                info.useWebEngine = true
                                info.webEmbedUrl = cleanUrl
                            }
                        }
                    }
                }
            }

            if (!info.useWebEngine && (info.audioUrl != null || info.videoStreams.isNotEmpty())) {
                cache[url] = info
                cache[cleanUrl] = info
            } else {
                cache.remove(url)
            }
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
        val btnBack = Button(activity).apply { text = "Navigate up"; isAllCaps = false }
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
        val btnBack = Button(activity).apply { text = "Navigate up"; isAllCaps = false; setOnClickListener { dlg.dismiss() } }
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
                    2 -> openDownloaderScreen(item.url)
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

    private fun getDownloadsDir(): File {
        val pub = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val dir = File(pub, "AdvanceMediaPlayer")
        if ((dir.exists() || dir.mkdirs()) && dir.canWrite()) return dir
        val fallback = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        if (fallback != null && (fallback.exists() || fallback.mkdirs())) return fallback
        pub.mkdirs()
        return pub
    }

    private fun fmtBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }

    private fun shareDownloadedFile(file: File) {
        runCatching {
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
            val mime = if (config.getMediaTypeByExt(file.name) == "audio") "audio/*" else "video/*"
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(intent, "Share ${file.name}"))
        }
    }

    fun openDownloaderScreen(prefillUrl: String = "") {
        val d = activity.resources.displayMetrics.density
        val pad = (12 * d).toInt()
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0D1017"))
            setPadding(pad, pad, pad, pad)
        }
        val dlg = android.app.Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen).apply {
            setContentView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        dialogs.registerChildDialog(dlg)

        val topBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (8 * d).toInt())
        }
        val btnBack = Button(activity).apply {
            text = "Navigate up"
            isAllCaps = false
            isSoundEffectsEnabled = false
            setOnClickListener { config.playClickSound(null); dlg.dismiss() }
        }
        val tvHeading = TextView(activity).apply {
            text = "Downloader"
            setTextColor(Color.WHITE)
            textSize = 18f
            setPadding((10 * d).toInt(), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBar.addView(btnBack)
        topBar.addView(tvHeading)
        root.addView(topBar)

        val urlEt = EditText(activity).apply {
            hint = "Paste YouTube, Instagram, Facebook, TikTok, X, or direct link"
            setText(prefillUrl)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#90A4AE"))
            minLines = 2
            maxLines = 4
        }
        root.addView(urlEt)

        val btnRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val btnPaste = Button(activity).apply {
            text = "Paste"
            isAllCaps = false
            isSoundEffectsEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnClear = Button(activity).apply {
            text = "Clear"
            isAllCaps = false
            isSoundEffectsEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnFetch = Button(activity).apply {
            text = "Fetch Info"
            isAllCaps = false
            isSoundEffectsEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        btnRow.addView(btnPaste); btnRow.addView(btnClear); btnRow.addView(btnFetch)
        root.addView(btnRow)

        val optRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (6 * d).toInt(), 0, (4 * d).toInt())
        }
        val modeSpinner = Spinner(activity).apply {
            val modes = listOf("Video (MP4)", "Audio (MP3/M4A)")
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, modes)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val qualSpinner = Spinner(activity).apply {
            val quals = listOf("720p", "360p", "144p")
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, quals)
            setSelection(quals.indexOf(getVidQuality()).coerceAtLeast(0))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        optRow.addView(modeSpinner)
        optRow.addView(qualSpinner)
        root.addView(optRow)

        val infoTv = TextView(activity).apply {
            text = "Paste a social media video or audio link and tap Download."
            setTextColor(Color.parseColor("#80CBC4"))
            textSize = 13f
            setPadding(4, (6 * d).toInt(), 4, (6 * d).toInt())
        }
        root.addView(infoTv)

        val dlActionRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val btnDownload = Button(activity).apply {
            text = "Download Now"
            isAllCaps = false
            textSize = 15f
            isSoundEffectsEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnCancel = Button(activity).apply {
            text = "Cancel"
            isAllCaps = false
            textSize = 15f
            isSoundEffectsEnabled = false
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        dlActionRow.addView(btnDownload)
        dlActionRow.addView(btnCancel)
        root.addView(dlActionRow)

        val progressTv = TextView(activity).apply {
            text = ""
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding(4, (6 * d).toInt(), 4, (4 * d).toInt())
            visibility = View.GONE
        }
        root.addView(progressTv)

        val histHeader = TextView(activity).apply {
            text = "Downloaded Files (Downloads/AdvanceMediaPlayer)"
            setTextColor(Color.parseColor("#80CBC4"))
            textSize = 14f
            setPadding(4, (12 * d).toInt(), 4, (6 * d).toInt())
        }
        root.addView(histHeader)

        val histList = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val histScroll = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(histList)
        }
        root.addView(histScroll)

        var lastInfo: ResolvedStreamInfo? = null
        var cancelFlag: AtomicBoolean? = null

        fun refreshHistory() {
            histList.removeAllViews()
            val dir = getDownloadsDir()
            val files = dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") }
                ?.sortedByDescending { it.lastModified() } ?: emptyList()
            if (files.isEmpty()) {
                histList.addView(TextView(activity).apply {
                    text = "No downloads yet."
                    setTextColor(Color.GRAY)
                    setPadding(8, 16, 8, 16)
                })
                return
            }
            val sdf = SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault())
            for (f in files) {
                val card = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(Color.parseColor("#181C24"))
                    setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = (6 * d).toInt()
                    }
                }
                val titleTv = TextView(activity).apply {
                    text = "${f.name}\n${fmtBytes(f.length())} • ${sdf.format(Date(f.lastModified()))}"
                    setTextColor(Color.WHITE)
                    textSize = 13f
                }
                val rowBtns = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                val bPlay = Button(activity).apply {
                    text = "Play"
                    isAllCaps = false
                    textSize = 12f
                    isSoundEffectsEnabled = false
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener {
                        config.playClickSound(null)
                        dlg.dismiss()
                        onPlayLocalFile?.invoke(f.name, f.absolutePath)
                    }
                }
                val bShare = Button(activity).apply {
                    text = "Share"
                    isAllCaps = false
                    textSize = 12f
                    isSoundEffectsEnabled = false
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener {
                        config.playClickSound(null)
                        shareDownloadedFile(f)
                    }
                }
                val bDel = Button(activity).apply {
                    text = "Delete"
                    isAllCaps = false
                    textSize = 12f
                    isSoundEffectsEnabled = false
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener {
                        config.playClickSound(null)
                        dialogs.showConfirmDeleteDialog("Delete ${f.name}?") {
                            runCatching { f.delete() }
                            config.clearFolderScanCache()
                            refreshHistory()
                        }
                    }
                }
                rowBtns.addView(bPlay); rowBtns.addView(bShare); rowBtns.addView(bDel)
                card.addView(titleTv); card.addView(rowBtns)
                histList.addView(card)
            }
        }

        fun fetchInfoAndOptionallyStart(urlRaw: String, startImmediately: Boolean) {
            val trimmed = urlRaw.trim()
            if (trimmed.isEmpty()) {
                infoTv.text = "Please paste a link first."
                return
            }
            val clean = if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://") && trimmed.contains(".")) "https://$trimmed" else trimmed
            infoTv.text = "Fetching link info (${detectSite(clean)})..."
            btnFetch.isEnabled = false
            btnDownload.isEnabled = false
            val wantVideo = modeSpinner.selectedItemPosition == 0
            val wantQual = qualSpinner.selectedItem?.toString() ?: "720p"

            executor.execute {
                val site = detectSite(clean)
                // Also try Cobalt audio-only directly if user chose Audio mode on social media
                val extraCobalt = if (!wantVideo && site != "Direct Audio" && site != "Direct Video") {
                    resolveViaCobalt(clean, audioOnly = true).first
                } else null
                handler.post {
                    resolveUrl(clean, forceFresh = true) { info ->
                        btnFetch.isEnabled = true
                        btnDownload.isEnabled = true
                        if (extraCobalt != null && info.audioUrl == null) {
                            info.audioUrl = extraCobalt
                            info.useWebEngine = false
                        }
                        lastInfo = info
                        val durStr = if (info.durationMs > 0L) " • ${player.formatTime(info.durationMs.toInt())}" else ""
                        val avail = if (!info.useWebEngine && (info.audioUrl != null || info.videoStreams.isNotEmpty())) {
                            "Direct stream ready"
                        } else {
                            "No direct download URL returned for this link"
                        }
                        infoTv.text = "${info.title} (${info.site})$durStr\n$avail"
                        if (startImmediately) {
                            val chosenUrl = if (wantVideo) {
                                info.videoStreams[wantQual] ?: info.videoStreams["720p"] ?: info.videoStreams["360p"] ?: info.audioUrl
                            } else {
                                extraCobalt ?: info.audioUrl ?: info.videoStreams["360p"] ?: info.videoStreams.values.firstOrNull()
                            }
                            if (chosenUrl.isNullOrBlank() || info.useWebEngine) {
                                progressTv.visibility = View.VISIBLE
                                progressTv.text = "Direct file link unavailable right now. Try playing it in Online Stream."
                                return@resolveUrl
                            }
                            val flag = AtomicBoolean(false)
                            cancelFlag = flag
                            btnCancel.visibility = View.VISIBLE
                            btnDownload.isEnabled = false
                            progressTv.visibility = View.VISIBLE
                            progressTv.text = "Starting download..."

                            executor.execute {
                                val safeBase = info.title.replace(Regex("[^a-zA-Z0-9_\\- ]"), "_").trim().take(48).ifEmpty { info.site.replace(" ", "_") }
                                val ext = if (!wantVideo) {
                                    when {
                                        chosenUrl.lowercase(Locale.US).contains(".mp3") -> "mp3"
                                        chosenUrl.lowercase(Locale.US).contains(".m4a") -> "m4a"
                                        chosenUrl.lowercase(Locale.US).contains(".ogg") -> "ogg"
                                        chosenUrl.lowercase(Locale.US).contains(".webm") -> "webm"
                                        else -> "m4a"
                                    }
                                } else {
                                    when {
                                        chosenUrl.lowercase(Locale.US).contains(".webm") -> "webm"
                                        chosenUrl.lowercase(Locale.US).contains(".mkv") -> "mkv"
                                        else -> "mp4"
                                    }
                                }
                                val dir = getDownloadsDir()
                                val finalFile = File(dir, "${safeBase}_${System.currentTimeMillis()}.$ext")
                                val partFile = File(dir, "${finalFile.name}.part")
                                var dlOk = false
                                var errMsg = "Download failed"
                                var conn: HttpURLConnection? = null
                                try {
                                    var cur = chosenUrl
                                    for (hop in 0 until 6) {
                                        conn = (URL(cur).openConnection() as HttpURLConnection).apply {
                                            instanceFollowRedirects = false
                                            connectTimeout = 10000
                                            readTimeout = 20000
                                            setRequestProperty("User-Agent", info.headers["User-Agent"] ?: defaultBrowserUA)
                                            for ((k, v) in info.headers) if (k != "User-Agent") setRequestProperty(k, v)
                                        }
                                        val code = conn.responseCode
                                        if (code in 300..399) {
                                            val loc = conn.getHeaderField("Location")
                                            conn.disconnect()
                                            if (loc.isNullOrBlank()) throw IllegalStateException("Broken redirect")
                                            cur = URL(URL(cur), loc).toString()
                                            continue
                                        }
                                        if (code !in 200..299) throw IllegalStateException("HTTP $code")
                                        val ctype = (conn.contentType ?: "").lowercase(Locale.US)
                                        if (ctype.contains("text/html") || ctype.contains("application/json")) {
                                            throw IllegalStateException("Server returned web page instead of media")
                                        }
                                        val total = conn.contentLengthLong
                                        var got = 0L
                                        var lastUi = 0L
                                        conn.inputStream.use { inp ->
                                            partFile.outputStream().use { out ->
                                                val buf = ByteArray(32 * 1024)
                                                while (true) {
                                                    if (flag.get()) throw IllegalStateException("Canceled")
                                                    val n = inp.read(buf)
                                                    if (n <= 0) break
                                                    out.write(buf, 0, n)
                                                    got += n
                                                    val now = System.currentTimeMillis()
                                                    if (now - lastUi >= 250L) {
                                                        lastUi = now
                                                        val msg = if (total > 0L) {
                                                            val pct = ((got * 100L) / total).coerceIn(0L, 100L)
                                                            "Downloading $pct% (${fmtBytes(got)} / ${fmtBytes(total)})"
                                                        } else {
                                                            "Downloading ${fmtBytes(got)}..."
                                                        }
                                                        handler.post { progressTv.text = msg }
                                                    }
                                                }
                                            }
                                        }
                                        if (partFile.length() > 1024L && partFile.renameTo(finalFile)) {
                                            dlOk = true
                                            MediaScannerConnection.scanFile(activity, arrayOf(finalFile.absolutePath), null, null)
                                            config.clearFolderScanCache()
                                        } else {
                                            errMsg = "Downloaded file was empty"
                                        }
                                        break
                                    }
                                } catch (e: Exception) {
                                    errMsg = e.message ?: "Download failed"
                                    runCatching { partFile.delete() }
                                } finally {
                                    runCatching { conn?.disconnect() }
                                }
                                handler.post {
                                    btnCancel.visibility = View.GONE
                                    btnDownload.isEnabled = true
                                    if (dlOk) {
                                        progressTv.text = "Saved: ${finalFile.name} (${fmtBytes(finalFile.length())})"
                                        player.safeSpeak("Download complete")
                                        refreshHistory()
                                    } else {
                                        progressTv.text = errMsg
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        btnPaste.setOnClickListener {
            config.playClickSound(null)
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = cm?.primaryClip?.getItemAt(0)?.text?.toString()?.trim() ?: ""
            if (clip.isNotEmpty()) urlEt.setText(clip)
        }
        btnClear.setOnClickListener {
            config.playClickSound(null)
            urlEt.setText("")
            lastInfo = null
            infoTv.text = "Paste a social media video or audio link and tap Download."
        }
        btnFetch.setOnClickListener {
            config.playClickSound(null)
            fetchInfoAndOptionallyStart(urlEt.text.toString(), false)
        }
        btnDownload.setOnClickListener {
            config.playClickSound(null)
            fetchInfoAndOptionallyStart(urlEt.text.toString(), true)
        }
        btnCancel.setOnClickListener {
            config.playClickSound(null)
            cancelFlag?.set(true)
            progressTv.text = "Canceling..."
        }

        refreshHistory()
        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        if (prefillUrl.isNotBlank()) {
            fetchInfoAndOptionallyStart(prefillUrl, false)
        }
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

    fun startStream(url: String, videoMode: Boolean, quality: String = "360p", seekStartMs: Int = 0, forceFresh: Boolean = false) {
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

        resolveUrl(url, forceFresh = forceFresh) { info ->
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
                    info.videoStreams[quality] ?: info.videoStreams["720p"] ?: info.videoStreams["360p"] ?: info.audioUrl
                } else {
                    info.audioUrl ?: info.audioFallbackUrl ?: info.videoStreams["360p"] ?: info.videoStreams.values.firstOrNull()
                }
                if (targetUrl != null) startNativeStream(targetUrl, info.headers, seekStartMs, allowFreshRetry = !forceFresh)
                else startWebFallbackPlayer(info.webEmbedUrl ?: info.originalUrl, seekStartMs)
            }
        }
    }

    private var surfaceCallbackAdded = false

    private fun startNativeStream(streamUrl: String, headers: Map<String, String>, seekStartMs: Int, allowFreshRetry: Boolean = true) {
        useWeb = false
        currentDirectStreamUrl = streamUrl
        pWebHost?.visibility = View.GONE
        pSurfaceView?.visibility = if (isVideoMode) View.VISIBLE else View.GONE
        pAudioCover?.visibility = if (isVideoMode) View.GONE else View.VISIBLE
        pAudioCover?.setBackgroundColor(Color.BLACK)
        pDebugTv?.text = "Connecting..."
        pDebugTv?.visibility = View.VISIBLE

        if (!surfaceCallbackAdded && pSurfaceView != null) {
            surfaceCallbackAdded = true
            pSurfaceView?.holder?.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    if (!useWeb && isVideoMode) runCatching { mp?.setDisplay(holder) }
                }
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    if (!useWeb && isVideoMode) runCatching { mp?.setDisplay(holder) }
                }
                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    runCatching { mp?.setDisplay(null) }
                }
            })
        }

        val effHeaders = HashMap<String, String>(headers)
        if (!effHeaders.containsKey("User-Agent")) effHeaders["User-Agent"] = defaultBrowserUA

        fun handleNativeFail(reason: String) {
            val orig = currentResolved
            if (orig == null) {
                pDebugTv?.text = "Playback error: $reason"
                pDebugTv?.visibility = View.VISIBLE
                return
            }
            if (allowFreshRetry) {
                cache.remove(orig.originalUrl)
                pDebugTv?.text = "Retrying stream..."
                pDebugTv?.visibility = View.VISIBLE
                startStream(orig.originalUrl, isVideoMode, currentQuality, seekStartMs, forceFresh = true)
            } else {
                pDebugTv?.text = "Switching to web player..."
                pDebugTv?.visibility = View.VISIBLE
                startWebFallbackPlayer(orig.webEmbedUrl ?: orig.originalUrl, seekStartMs)
            }
        }

        runCatching { mp?.release() }
        val newMp = MediaPlayer()
        mp = newMp
        newMp.apply {
            setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            setOnInfoListener { _, what, _ ->
                if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                    pDebugTv?.text = "Buffering..."
                    pDebugTv?.visibility = View.VISIBLE
                } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END || what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    pDebugTv?.visibility = View.GONE
                }
                false
            }
            setOnPreparedListener {
                if (mp !== this) return@setOnPreparedListener
                pDebugTv?.visibility = View.GONE
                val resDur = (currentResolved?.durationMs ?: 0L).toInt()
                totalDurMs = if (duration > 1000) duration else resDur
                if (seekStartMs > 0) runCatching { seekTo(seekStartMs) }
                dsp.getOnlineBaseSpeed = { curSpeed }
                dsp.getOnlineBasePitch = { curPitch }
                dsp.attachOnlineStream(
                    sessionId = audioSessionId,
                    volumeCb = { l, r ->
                        val m = player.getEffectiveDuckingMultiplier()
                        runCatching { setVolume((l * m).coerceIn(0f, 1f), (r * m).coerceIn(0f, 1f)) }
                    },
                    rateCb = { spd, ptc ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            val wasPlaying = runCatching { isPlaying }.getOrDefault(this@OnlineStreamManager.isPlaying)
                            val ok = runCatching {
                                playbackParams = PlaybackParams()
                                    .setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_DEFAULT)
                                    .setSpeed(spd.coerceIn(0.25f, 3.0f))
                                    .setPitch(ptc.coerceIn(0.25f, 3.0f))
                            }.isSuccess
                            if (!ok) {
                                runCatching {
                                    playbackParams = PlaybackParams()
                                        .setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_DEFAULT)
                                        .setSpeed(spd.coerceIn(0.5f, 2.0f))
                                        .setPitch(ptc.coerceIn(0.5f, 2.0f))
                                }
                            }
                            if (!wasPlaying && runCatching { isPlaying }.getOrDefault(false)) {
                                runCatching { pause() }
                            }
                        }
                    },
                    auxCb = { effId, level ->
                        runCatching {
                            attachAuxEffect(effId)
                            setAuxEffectSendLevel(level)
                        }
                    },
                    webEqCb = null
                )
                if (isVideoMode && pSurfaceView?.holder?.surface?.isValid == true) {
                    runCatching { setDisplay(pSurfaceView!!.holder) }
                }
                start()
                this@OnlineStreamManager.isPlaying = true
                pPlayBtn?.text = "Pause"
                dsp.applyAudioFxToSession(audioSessionId)
                applySpeedPitch()
                dsp.notifyOnlineVolumeChanged()
                handler.postDelayed({
                    if (!useWeb && mp === this && this@OnlineStreamManager.isPlaying) {
                        runCatching { dsp.applyAudioFxToSession(audioSessionId) }
                    }
                }, 250L)
                handler.removeCallbacks(progressTicker)
                handler.post(progressTicker)
            }
            setOnCompletionListener {
                if (mp !== this) return@setOnCompletionListener
                if (repeatOn) {
                    seekTo(0); start()
                } else if (autoPlay && queue.size > 1) {
                    playNext()
                } else {
                    this@OnlineStreamManager.isPlaying = false
                    pPlayBtn?.text = "Play"
                }
            }
            setOnErrorListener { _, what, extra ->
                if (mp !== this) return@setOnErrorListener true
                handleNativeFail("err $what/$extra")
                true
            }
            if (isVideoMode && pSurfaceView?.holder?.surface?.isValid == true) {
                runCatching { setDisplay(pSurfaceView!!.holder) }
            }
            val prepOk = runCatching {
                setDataSource(activity, android.net.Uri.parse(streamUrl), effHeaders)
                prepareAsync()
            }
            if (prepOk.isFailure) {
                handleNativeFail(prepOk.exceptionOrNull()?.message ?: "source error")
            }
        }
    }

    private fun applyWebEqJs(enabled: Boolean, bands: IntArray, volGain: Float) {
        if (!useWeb || webPlayer == null) return
        val bandsStr = bands.joinToString(",")
        val (effSpd, effPtc) = dsp.computeEffectiveRate()
        val keepPitch = abs(effPtc - 1.0f) < 0.02f
        val effRate = if (keepPitch) effSpd.coerceIn(0.25f, 3.0f) else (effSpd * effPtc).coerceIn(0.25f, 3.0f)
        val js = """
            (function(){
              try {
                var list = document.querySelectorAll('video,audio');
                for (var idx=0;idx<list.length;idx++) {
                  var v = list[idx];
                  v.playbackRate = $effRate;
                  v.preservesPitch = $keepPitch;
                  if ('webkitPreservesPitch' in v) v.webkitPreservesPitch = $keepPitch;
                  if ('mozPreservesPitch' in v) v.mozPreservesPitch = $keepPitch;
                  if (idx > 0) continue;
                  var uSrc = '';
                  try { uSrc = v.currentSrc || v.src || ''; } catch(eS){}
                  var canWebAudio = (location.hostname.indexOf('youtube') !== -1) ||
                    (uSrc.indexOf(location.origin) === 0) ||
                    (uSrc.indexOf('blob:') === 0) ||
                    (v.crossOrigin === 'anonymous');
                  if (canWebAudio && !window._ampEqInit && (window.AudioContext || window.webkitAudioContext)) {
                    try {
                      var AC = window.AudioContext || window.webkitAudioContext;
                      var ctx = new AC();
                      var src = ctx.createMediaElementSource(v);
                      var freqs = [60, 230, 910, 3600, 14000];
                      var filters = freqs.map(function(f){
                        var b = ctx.createBiquadFilter();
                        b.type = 'peaking'; b.frequency.value = f; b.Q.value = 1.0; b.gain.value = 0;
                        return b;
                      });
                      var gNode = ctx.createGain();
                      gNode.gain.value = 1.0;
                      src.connect(filters[0]);
                      for (var i=0;i<filters.length-1;i++) filters[i].connect(filters[i+1]);
                      filters[filters.length-1].connect(gNode);
                      gNode.connect(ctx.destination);
                      window._ampEqCtx = ctx;
                      window._ampEqFilters = filters;
                      window._ampEqGain = gNode;
                      window._ampEqInit = true;
                    } catch(eCtx){}
                  }
                  if (window._ampEqInit && window._ampEqFilters) {
                    if (window._ampEqCtx && window._ampEqCtx.state === 'suspended') {
                      window._ampEqCtx.resume().catch(function(){});
                    }
                    var bArr = [$bandsStr];
                    for (var j=0;j<window._ampEqFilters.length;j++) {
                      var db = $enabled ? ((bArr[j] || 0) / 100.0) : 0;
                      window._ampEqFilters[j].gain.value = db;
                    }
                    if (window._ampEqGain) window._ampEqGain.gain.value = $enabled ? Math.min(2.2, 1.0 + $volGain * 0.5) : 1.0;
                  }
                }
              } catch(e){}
            })();
        """.trimIndent()
        handler.post { webPlayer?.evaluateJavascript(js, null) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun startWebFallbackPlayer(embedUrl: String, seekStartMs: Int) {
        useWeb = true
        runCatching { mp?.release() }; mp = null
        dsp.getOnlineBaseSpeed = { curSpeed }
        dsp.getOnlineBasePitch = { curPitch }
        dsp.attachOnlineStream(
            sessionId = 0,
            volumeCb = { _, _ -> },
            rateCb = { _, _ -> applySpeedPitch() },
            auxCb = null,
            webEqCb = { enabled, bands, gain -> applyWebEqJs(enabled, bands, gain) }
        )
        pSurfaceView?.visibility = View.GONE
        pWebHost?.visibility = View.VISIBLE
        pWebHost?.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        pAudioCover?.setBackgroundColor(Color.BLACK)
        pAudioCover?.visibility = if (isVideoMode) View.GONE else View.VISIBLE
        pDebugTv?.visibility = View.GONE

        val ytId = extractYouTubeId(embedUrl) ?: currentResolved?.originalUrl?.let { extractYouTubeId(it) }
        fun injectCleanJs(wv: WebView?) {
            val seekSec = seekStartMs / 1000
            val effRate = if (abs(curPitch - 1.0f) < 0.02f) curSpeed.coerceIn(0.25f, 3.0f) else (curSpeed * curPitch).coerceIn(0.25f, 3.0f)
            val keepPitch = abs(curPitch - 1.0f) < 0.02f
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
                        + '.watch-below-the-player,#below,ytm-pivot-bar-renderer,.ytp-chrome-top,.ytp-chrome-bottom,.ytp-pause-overlay,.player-controls-content,ytm-app-promo-banner-renderer{display:none!important;visibility:hidden!important;} '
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
                      v.playbackRate = $effRate;
                      v.preservesPitch = $keepPitch;
                      if ('webkitPreservesPitch' in v) v.webkitPreservesPitch = $keepPitch;
                      if ($seekSec > 0 && v.currentTime < 2) { try { v.currentTime = $seekSec; } catch(e0){} }
                      if (v.paused && window._lpWantPlay) { v.play().catch(function(){}); }
                    } else {
                      var playBtn = document.querySelector('.ytp-large-play-button,.player-control-play-pause-icon,button[aria-label*="Play" i]');
                      if (playBtn) playBtn.click();
                    }
                  } catch(e){}
                  return 'OK';
                })();
            """.trimIndent()
            wv?.evaluateJavascript(js, null)
            applyWebEqJs(dsp.state.enabled, dsp.state.bands, dsp.state.custom["vol"] ?: 0f)
        }

        if (webPlayer == null) {
            webPlayer = WebView(activity).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.allowContentAccess = true
                settings.allowFileAccess = true
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                settings.userAgentString = defaultBrowserUA
                runCatching { CookieManager.getInstance().setAcceptThirdPartyCookies(this, true) }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun getAccessibilityNodeProvider(host: View): android.view.accessibility.AccessibilityNodeProvider? = null
                }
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
                        if (u.startsWith("vnd.youtube:") || u.startsWith("intent://") || u.startsWith("market://")) {
                            return true
                        }
                        if (u.startsWith("http://") || u.startsWith("https://")) return false
                        return true
                    }
                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: android.webkit.WebResourceError?
                    ) {
                        if (request?.isForMainFrame == true) {
                            handler.post {
                                pDebugTv?.text = "Stream load error: ${error?.description ?: "network error"}"
                                pDebugTv?.visibility = View.VISIBLE
                            }
                        }
                    }
                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        injectCleanJs(view)
                        handler.postDelayed({ injectCleanJs(view) }, 800L)
                        handler.postDelayed({ injectCleanJs(view) }, 2200L)
                        handler.postDelayed({ injectCleanJs(view) }, 4500L)
                    }
                }
            }
        }
        pWebHost?.removeAllViews()
        webPlayer?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        pWebHost?.addView(webPlayer)
        if (ytId != null) {
            val tParam = if (seekStartMs > 0) "&t=${seekStartMs / 1000}" else ""
            webPlayer?.loadUrl("https://m.youtube.com/watch?v=$ytId$tParam")
        } else {
            webPlayer?.loadUrl(embedUrl)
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

        var onlineGestureExec: ((String) -> Boolean)? = null
        val root = object : RelativeLayout(activity) {
            private var r2Active = false
            private var r2Handled = false
            private var r2StartX = 0f
            private var r2StartY = 0f
            private var r2LastX = 0f
            private var r2LastY = 0f

            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                if (onlineScreenLocked) {
                    r2Active = false
                    r2Handled = false
                    pUnlockBtn?.let { ub ->
                        if (ub.visibility == View.VISIBLE) {
                            val loc = IntArray(2)
                            ub.getLocationOnScreen(loc)
                            if (ev.rawX >= loc[0] && ev.rawX <= loc[0] + ub.width &&
                                ev.rawY >= loc[1] && ev.rawY <= loc[1] + ub.height
                            ) {
                                return super.dispatchTouchEvent(ev)
                            }
                        }
                    }
                    return true
                }
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        r2Active = false
                        r2Handled = false
                    }
                    MotionEvent.ACTION_POINTER_DOWN -> {
                        if (ev.pointerCount >= 2) {
                            r2Active = true
                            r2Handled = false
                            r2StartX = (ev.getX(0) + ev.getX(1)) / 2f
                            r2StartY = (ev.getY(0) + ev.getY(1)) / 2f
                            r2LastX = r2StartX
                            r2LastY = r2StartY
                        }
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (r2Active && ev.pointerCount >= 2) {
                            r2LastX = (ev.getX(0) + ev.getX(1)) / 2f
                            r2LastY = (ev.getY(0) + ev.getY(1)) / 2f
                        }
                    }
                    MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (r2Active && !r2Handled) {
                            if (ev.pointerCount >= 2) {
                                r2LastX = (ev.getX(0) + ev.getX(1)) / 2f
                                r2LastY = (ev.getY(0) + ev.getY(1)) / 2f
                            }
                            val dx2 = r2LastX - r2StartX
                            val dy2 = r2LastY - r2StartY
                            val thr = 22f * d
                            val gKey = when {
                                abs(dy2) >= thr && abs(dy2) >= abs(dx2) -> if (dy2 < 0) "swipe_up" else "swipe_down"
                                abs(dx2) >= thr && abs(dx2) > abs(dy2) -> if (dx2 < 0) "swipe_left" else "swipe_right"
                                else -> null
                            }
                            if (gKey != null && config.isGestureControlsEnabled() && config.getGestureAction(gKey) != "none") {
                                r2Handled = true
                                onlineGestureExec?.invoke(gKey)
                                if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                                    r2Active = false
                                }
                                val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                                super.dispatchTouchEvent(cancel)
                                cancel.recycle()
                                return true
                            }
                        }
                        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                            r2Active = false
                        }
                    }
                }
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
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
        val btnBg = compactBtn("Lock Screen", weighted = false, tSize = 11f)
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
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            isFocusable = false
            isClickable = false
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
        val touchOverlay = TextView(activity).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            gravity = Gravity.CENTER
            text = ""
            setTextColor(Color.WHITE)
            isClickable = true
            isFocusable = true
            isLongClickable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = "Playing"
        }
        val btnUnlock = Button(activity).apply {
            text = "Unlock Screen (Hold)"
            contentDescription = "Unlock Screen. Long press to unlock."
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#CC1A1A2E"))
            elevation = 12f
            isLongClickable = true
            visibility = View.GONE
            setPadding((20 * d).toInt(), (12 * d).toInt(), (20 * d).toInt(), (12 * d).toInt())
            layoutParams = RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                addRule(RelativeLayout.CENTER_IN_PARENT)
            }
        }
        pUnlockBtn = btnUnlock
        fun applyOnlineFullscreen(hideBars: Boolean) {
            val win = playerDlg?.window ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val ctrl = win.insetsController ?: return
                if (hideBars) {
                    ctrl.hide(android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.navigationBars())
                    ctrl.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                } else {
                    ctrl.show(android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.navigationBars())
                }
            } else {
                @Suppress("DEPRECATION")
                win.decorView.systemUiVisibility = if (hideBars) {
                    (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        or View.SYSTEM_UI_FLAG_FULLSCREEN
                        or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
                } else {
                    View.SYSTEM_UI_FLAG_VISIBLE
                }
            }
        }
        fun setOnlineScreenLocked(locked: Boolean) {
            onlineScreenLocked = locked
            if (locked) {
                onlineControlsHidden = true
                topGroup.visibility = View.GONE
                botGroup.visibility = View.GONE
                touchOverlay.isClickable = false
                touchOverlay.isFocusable = false
                touchOverlay.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                applyOnlineFullscreen(true)
                btnUnlock.visibility = View.VISIBLE
                btnUnlock.bringToFront()
                btnUnlock.post {
                    btnUnlock.requestFocus()
                    btnUnlock.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
                }
                player.safeVibrate(30L)
            } else {
                btnUnlock.visibility = View.GONE
                touchOverlay.isClickable = true
                touchOverlay.isFocusable = true
                touchOverlay.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                onlineControlsHidden = false
                topGroup.visibility = View.VISIBLE
                botGroup.visibility = View.VISIBLE
                applyOnlineFullscreen(false)
                player.safeVibrate(30L)
            }
        }
        fun toggleOnlineBgPlay() {
            bgPlay = !bgPlay
            if (bgPlay) {
                val pm = activity.getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LinkPlayer:BgPlayWakeLock")?.apply { acquire(60 * 60 * 1000L) }
            } else {
                runCatching { wakeLock?.release() }; wakeLock = null
            }
            btnBg.announceForAccessibility(if (bgPlay) "Background Play ON" else "Background Play OFF")
        }
        fun toggleControlsVis() {
            if (onlineScreenLocked) return
            onlineControlsHidden = !onlineControlsHidden
            topGroup.visibility = if (onlineControlsHidden) View.GONE else View.VISIBLE
            botGroup.visibility = if (onlineControlsHidden) View.GONE else View.VISIBLE
            applyOnlineFullscreen(onlineControlsHidden)
        }
        fun executeOnlineGesture(gestureKey: String): Boolean {
            if (onlineScreenLocked || !config.isGestureControlsEnabled()) return false
            val action = config.getGestureAction(gestureKey)
            if (action == "none") return false
            val now = System.currentTimeMillis()
            if (now - lastOnlineGestureAtMs < 220L) return true
            val handled = when (action) {
                "play_pause" -> { togglePlayPause(); true }
                "next" -> { playNext(); true }
                "previous" -> { playPrev(); true }
                "forward" -> { seekBy(config.getForwardIntervalMs().toInt()); true }
                "rewind" -> { seekBy(-config.getRewindIntervalMs().toInt()); true }
                "vol_up" -> { (activity.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager).adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_RAISE, android.media.AudioManager.FLAG_SHOW_UI); true }
                "vol_down" -> { (activity.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager).adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_LOWER, android.media.AudioManager.FLAG_SHOW_UI); true }
                "lock_screen" -> { setOnlineScreenLocked(true); true }
                "hide_controls" -> { toggleControlsVis(); true }
                "bg_play" -> { toggleOnlineBgPlay(); true }
                "auto_play" -> { autoPlay = !autoPlay; true }
                "repeat" -> { repeatOn = !repeatOn; true }
                "ab_loop" -> { btnLoop.performClick(); true }
                "equalizer" -> { dsp.showEqualizerDialog("online"); true }
                "orientation" -> { btnRot.performClick(); true }
                "speed_dialog" -> { openSpeedPitchDialog(); true }
                "speed_up" -> { curSpeed = (curSpeed + 0.25f).coerceIn(0.25f, 3.0f); applySpeedPitch(); true }
                "speed_down" -> { curSpeed = (curSpeed - 0.25f).coerceIn(0.25f, 3.0f); applySpeedPitch(); true }
                "pitch_up" -> { curPitch = (curPitch + 0.25f).coerceIn(0.25f, 3.0f); applySpeedPitch(); true }
                "pitch_down" -> { curPitch = (curPitch - 0.25f).coerceIn(0.25f, 3.0f); applySpeedPitch(); true }
                "bookmark_toggle" -> { toggleOnlineBookmark(); true }
                "playback_queue" -> { showOnlinePlaybackQueueDialog(); true }
                "add_note" -> { currentResolved?.let { dialogs.showAddNoteDialog(it.originalUrl, currentPosMs.toLong()) }; true }
                "view_notes" -> {
                    currentResolved?.let {
                        dialogs.showNotesForTrackDialog(it.originalUrl, currentPosMs.toLong()) { ms ->
                            val target = ms.toInt()
                            currentPosMs = target
                            if (!useWeb) runCatching { mp?.seekTo(target) }
                            else webPlayer?.evaluateJavascript("var v=document.querySelector('video,audio');if(v)v.currentTime=${target / 1000.0};", null)
                        }
                    }
                    true
                }
                "more_options" -> { openMoreMenu(); true }
                "ask_ai" -> { btnAi.performClick(); true }
                "voice_command" -> { btnVoice.performClick(); true }
                "switch_mode" -> { btnMode.performClick(); true }
                "close_player" -> { playerDlg?.dismiss(); true }
                else -> false
            }
            if (handled) lastOnlineGestureAtMs = now
            return handled
        }
        onlineGestureExec = ::executeOnlineGesture
        run {
            val ratePresets = floatArrayOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)
            fun pickClosestIdx(value: Float): Int {
                var idx = 3
                var best = Float.MAX_VALUE
                for (i in ratePresets.indices) {
                    val diff = abs(ratePresets[i] - value)
                    if (diff < best) { best = diff; idx = i }
                }
                return idx
            }
            var mDownX = 0f
            var mDownY = 0f
            var mAnchorX = 0f
            var mAnchorY = 0f
            var mLastRawX = 0f
            var mLastRawY = 0f
            var mDownAt = 0L
            var mMoved = false
            var mHold = false
            var mScrub = false
            var mScrubStartMs = 0
            var mBaseSpd = 1.0f
            var mBasePtc = 1.0f
            var mHoldSpd = 2.0f
            var mHoldPtc = 1.0f
            var mHoldRun: Runnable? = null
            var mTwoFinger = false
            var m2StartX = 0f
            var m2StartY = 0f
            var m2LastX = 0f
            var m2LastY = 0f
            var m2Handled = false
            var mLastTapAt = 0L
            var mLastTapX = 0f
            val mPts = mutableListOf<Pair<Float, Float>>()

            fun detectOnlineCompound(): String? {
                if (mPts.size < 2) return null
                val legMin = 22f * d
                val legs = mutableListOf<Pair<String, Float>>()
                var curDir: String? = null
                var legDist = 0f
                for (i in 1 until mPts.size) {
                    val dx = mPts[i].first - mPts[i - 1].first
                    val dy = mPts[i].second - mPts[i - 1].second
                    val dist = sqrt(dx * dx + dy * dy)
                    if (dist >= 4f) {
                        val dir = when {
                            abs(dy) >= abs(dx) * 1.05f -> if (dy > 0) "down" else "up"
                            abs(dx) >= abs(dy) * 1.05f -> if (dx > 0) "right" else "left"
                            else -> null
                        }
                        if (dir != null) {
                            if (curDir == null) { curDir = dir; legDist = dist }
                            else if (curDir == dir) { legDist += dist }
                            else {
                                if (legDist >= legMin) legs.add(curDir to legDist)
                                curDir = dir; legDist = dist
                            }
                        }
                    }
                }
                if (curDir != null && legDist >= legMin) legs.add(curDir to legDist)
                if (legs.size >= 2) {
                    return when ("${legs[legs.size - 2].first}_${legs[legs.size - 1].first}") {
                        "up_down" -> "swipe_up_down"; "down_up" -> "swipe_down_up"
                        "left_right" -> "swipe_left_right"; "right_left" -> "swipe_right_left"
                        "down_right" -> "swipe_down_right"; "down_left" -> "swipe_down_left"
                        "up_right" -> "swipe_up_right"; "up_left" -> "swipe_up_left"
                        "right_down" -> "swipe_right_down"; "left_down" -> "swipe_left_down"
                        "right_up" -> "swipe_right_up"; "left_up" -> "swipe_left_up"
                        else -> null
                    }
                }
                return null
            }

            touchOverlay.setOnClickListener { toggleControlsVis() }
            touchOverlay.setOnTouchListener { v, ev ->
                if (onlineScreenLocked) return@setOnTouchListener true
                val am = activity.getSystemService(Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager
                val srOn = am?.isTouchExplorationEnabled == true
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        (v.parent?.parent as? ViewGroup)?.requestDisallowInterceptTouchEvent(true)
                        mDownX = ev.rawX; mDownY = ev.rawY
                        mLastRawX = mDownX; mLastRawY = mDownY
                        mAnchorX = mDownX; mAnchorY = mDownY
                        mDownAt = System.currentTimeMillis()
                        mMoved = false; mHold = false; mScrub = false; mTwoFinger = false; m2Handled = false
                        mScrubStartMs = currentPosMs
                        mPts.clear(); mPts.add(mDownX to mDownY)
                        val hr = Runnable {
                            if (onlineScreenLocked || mTwoFinger || mMoved || mScrub) return@Runnable
                            mHold = true
                            mAnchorX = mLastRawX; mAnchorY = mLastRawY
                            mBaseSpd = curSpeed; mBasePtc = curPitch
                            mHoldSpd = config.sp.getFloat("playing_hold_speed", 2.0f)
                            mHoldPtc = config.sp.getFloat("playing_hold_pitch", 1.0f)
                            curSpeed = mHoldSpd; curPitch = mHoldPtc
                            applySpeedPitch()
                            touchOverlay.contentDescription = String.format(Locale.US, "Speed %.2gx Pitch %.2gx", mHoldSpd, mHoldPtc)
                            player.safeVibrate(25L)
                        }
                        mHoldRun = hr
                        handler.postDelayed(hr, 260L)
                        true
                    }
                    MotionEvent.ACTION_POINTER_DOWN -> {
                        if (ev.pointerCount >= 2) {
                            mTwoFinger = true
                            m2Handled = false
                            mHoldRun?.let { handler.removeCallbacks(it) }
                            if (mHold) {
                                mHold = false
                                curSpeed = mBaseSpd; curPitch = mBasePtc
                                applySpeedPitch()
                                touchOverlay.contentDescription = "Playing"
                                player.safeVibrate(25L)
                            }
                            m2StartX = (ev.getX(0) + ev.getX(1)) / 2f
                            m2StartY = (ev.getY(0) + ev.getY(1)) / 2f
                            m2LastX = m2StartX; m2LastY = m2StartY
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        }
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (mTwoFinger && ev.pointerCount >= 2) {
                            m2LastX = (ev.getX(0) + ev.getX(1)) / 2f
                            m2LastY = (ev.getY(0) + ev.getY(1)) / 2f
                            return@setOnTouchListener true
                        }
                        val cx = ev.rawX; val cy = ev.rawY
                        mLastRawX = cx; mLastRawY = cy
                        mPts.lastOrNull()?.let { (lx, ly) ->
                            if (abs(cx - lx) + abs(cy - ly) >= 3f) mPts.add(cx to cy)
                        }
                        val totalDx = cx - mDownX; val totalDy = cy - mDownY
                        if (!mHold && sqrt(totalDx * totalDx + totalDy * totalDy) > 26f * d) {
                            mMoved = true
                            mHoldRun?.let { handler.removeCallbacks(it) }
                            val slideMode = config.getSlideSeekMode()
                            if (slideMode != "off" && abs(totalDx) > abs(totalDy) * 1.35f) {
                                mScrub = true
                                if (slideMode == "unlimited") {
                                    val deltaMs = ((totalDx / d) * 140f).toInt()
                                    val target = (mScrubStartMs + deltaMs).coerceIn(0, totalDurMs.coerceAtLeast(mScrubStartMs + deltaMs))
                                    currentPosMs = target
                                    pSeekBar?.progress = target
                                    pStartTv?.text = player.formatTime(target)
                                }
                            }
                        } else if (mHold) {
                            val dx = cx - mAnchorX; val dy = cy - mAnchorY
                            val moveStep = 22f * d
                            if (abs(dx) >= moveStep && abs(dx) >= abs(dy)) {
                                val steps = (dx / moveStep).toInt().coerceIn(-4, 4)
                                if (steps != 0) {
                                    mAnchorX += steps * moveStep; mAnchorY = cy
                                    val curIdx = pickClosestIdx(mHoldSpd)
                                    val nextIdx = (curIdx + steps).coerceIn(0, ratePresets.lastIndex)
                                    val nextSpd = ratePresets[nextIdx]
                                    if (nextSpd != mHoldSpd) {
                                        mHoldSpd = nextSpd
                                        curSpeed = mHoldSpd; curPitch = mHoldPtc
                                        config.sp.edit().putFloat("playing_hold_speed", mHoldSpd).apply()
                                        applySpeedPitch()
                                        touchOverlay.contentDescription = String.format(Locale.US, "Speed %.2gx Pitch %.2gx", mHoldSpd, mHoldPtc)
                                        player.safeVibrate(25L)
                                    }
                                }
                            } else if (abs(dy) >= moveStep && abs(dy) > abs(dx)) {
                                val steps = (-dy / moveStep).toInt().coerceIn(-4, 4)
                                if (steps != 0) {
                                    mAnchorY -= steps * moveStep; mAnchorX = cx
                                    val curIdx = pickClosestIdx(mHoldPtc)
                                    val nextIdx = (curIdx + steps).coerceIn(0, ratePresets.lastIndex)
                                    val nextPtc = ratePresets[nextIdx]
                                    if (nextPtc != mHoldPtc) {
                                        mHoldPtc = nextPtc
                                        curSpeed = mHoldSpd; curPitch = mHoldPtc
                                        config.sp.edit().putFloat("playing_hold_pitch", mHoldPtc).apply()
                                        applySpeedPitch()
                                        touchOverlay.contentDescription = String.format(Locale.US, "Speed %.2gx Pitch %.2gx", mHoldSpd, mHoldPtc)
                                        player.safeVibrate(25L)
                                    }
                                }
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_POINTER_UP -> {
                        if (mTwoFinger && !m2Handled) {
                            if (ev.pointerCount >= 2) {
                                m2LastX = (ev.getX(0) + ev.getX(1)) / 2f
                                m2LastY = (ev.getY(0) + ev.getY(1)) / 2f
                            }
                            val dx2 = m2LastX - m2StartX
                            val dy2 = m2LastY - m2StartY
                            val thr = 22f * d
                            if (abs(dy2) >= thr && abs(dy2) >= abs(dx2)) {
                                m2Handled = true
                                executeOnlineGesture(if (dy2 < 0) "swipe_up" else "swipe_down")
                            } else if (abs(dx2) >= thr && abs(dx2) > abs(dy2)) {
                                m2Handled = true
                                executeOnlineGesture(if (dx2 < 0) "swipe_left" else "swipe_right")
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        mHoldRun?.let { handler.removeCallbacks(it) }
                        if (mTwoFinger) {
                            if (!m2Handled) {
                                val dx2 = m2LastX - m2StartX
                                val dy2 = m2LastY - m2StartY
                                val thr = 22f * d
                                if (abs(dy2) >= thr && abs(dy2) >= abs(dx2)) {
                                    executeOnlineGesture(if (dy2 < 0) "swipe_up" else "swipe_down")
                                } else if (abs(dx2) >= thr && abs(dx2) > abs(dy2)) {
                                    executeOnlineGesture(if (dx2 < 0) "swipe_left" else "swipe_right")
                                }
                            }
                            mTwoFinger = false
                            if (mHold) {
                                mHold = false
                                curSpeed = mBaseSpd; curPitch = mBasePtc
                                applySpeedPitch()
                                touchOverlay.contentDescription = "Playing"
                            }
                            return@setOnTouchListener true
                        }
                        if (mHold) {
                            mHold = false
                            curSpeed = mBaseSpd; curPitch = mBasePtc
                            applySpeedPitch()
                            touchOverlay.contentDescription = "Playing"
                            player.safeVibrate(25L)
                            return@setOnTouchListener true
                        }
                        if (ev.actionMasked == MotionEvent.ACTION_UP) {
                            mPts.add(ev.rawX to ev.rawY)
                            val cmp = detectOnlineCompound()
                            if (cmp != null && executeOnlineGesture(cmp)) {
                                mScrub = false
                                return@setOnTouchListener true
                            }
                            val dx = ev.rawX - mDownX; val dy = ev.rawY - mDownY
                            if (abs(dy) > abs(dx) * 1.15f && abs(dy) > 22f * d) {
                                if (executeOnlineGesture(if (dy < 0) "swipe_up" else "swipe_down")) {
                                    mScrub = false
                                    return@setOnTouchListener true
                                }
                            }
                            if (abs(dx) > abs(dy) * 1.15f && abs(dx) > 22f * d) {
                                if (executeOnlineGesture(if (dx < 0) "swipe_left" else "swipe_right")) {
                                    mScrub = false
                                    return@setOnTouchListener true
                                }
                            }
                            if (mScrub) {
                                val slideMode = config.getSlideSeekMode()
                                if (slideMode == "rewind_forward") {
                                    if (dx > 0) seekBy(config.getForwardIntervalMs().toInt())
                                    else seekBy(-config.getRewindIntervalMs().toInt())
                                } else if (slideMode == "unlimited") {
                                    if (!useWeb) runCatching { mp?.seekTo(currentPosMs) }
                                    else webPlayer?.evaluateJavascript("var v=document.querySelector('video,audio');if(v)v.currentTime=${currentPosMs / 1000.0};", null)
                                }
                                mScrub = false
                                return@setOnTouchListener true
                            }
                            if (!srOn && !mMoved && config.isGestureControlsEnabled()) {
                                val now = System.currentTimeMillis()
                                if (now - mLastTapAt < 320L && abs(ev.rawX - mLastTapX) < 60f * d) {
                                    mLastTapAt = 0L
                                    val w = max(1, v.width)
                                    if (ev.rawX < w * 0.33f && config.isDoubleTapSeekEnabled()) seekBy(-5000)
                                    else if (ev.rawX > w * 0.67f && config.isDoubleTapSeekEnabled()) seekBy(5000)
                                    else if (config.isDoubleTapPlayPauseEnabled()) togglePlayPause()
                                    return@setOnTouchListener true
                                } else {
                                    mLastTapAt = now; mLastTapX = ev.rawX
                                }
                            }
                            if (!mMoved) toggleControlsVis()
                        }
                        mScrub = false
                        true
                    }
                    else -> false
                }
            }
            touchOverlay.accessibilityDelegate = null
            root.accessibilityDelegate = null
        }
        midBox.addView(sv); midBox.addView(wh); midBox.addView(cover); midBox.addView(dbg); midBox.addView(touchOverlay)
        touchOverlay.bringToFront()

        root.addView(topGroup); root.addView(botGroup); root.addView(midBox); root.addView(btnUnlock)

        val dlg = android.app.Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen).apply {
            setContentView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        playerDlg = dlg
        dialogs.registerChildDialog(dlg)
        dlg.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (onlineScreenLocked) {
                    if (keyCode == KeyEvent.KEYCODE_BACK) {
                        btnUnlock.announceForAccessibility("Screen is locked. Long press Unlock Screen longer to unlock.")
                        player.safeVibrate(25L)
                        return@setOnKeyListener true
                    }
                }
                when (keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                    KeyEvent.KEYCODE_MEDIA_PLAY,
                    KeyEvent.KEYCODE_MEDIA_PAUSE,
                    KeyEvent.KEYCODE_MEDIA_NEXT,
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                    KeyEvent.KEYCODE_MEDIA_REWIND,
                    KeyEvent.KEYCODE_HEADSETHOOK -> {
                        if (dispatchOnlineStreamMediaKey(keyCode)) return@setOnKeyListener true
                    }
                }
            }
            false
        }
        dlg.setOnDismissListener {
            onlineScreenLocked = false
            pUnlockBtn = null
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
        btnBg.setOnClickListener { setOnlineScreenLocked(true) }
        run {
            var uDownX = 0f; var uDownY = 0f
            var uUnlocked = false
            var uRun: Runnable? = null
            btnUnlock.setOnClickListener {
                if (uUnlocked) { uUnlocked = false; return@setOnClickListener }
                btnUnlock.announceForAccessibility("Hold Unlock Screen longer to unlock")
                player.safeVibrate(15L)
            }
            btnUnlock.setOnLongClickListener {
                val am = activity.getSystemService(Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager
                if (am?.isTouchExplorationEnabled != true) return@setOnLongClickListener false
                uRun?.let { handler.removeCallbacks(it) }
                uUnlocked = true
                player.safeVibrate(35L)
                setOnlineScreenLocked(false)
                true
            }
            btnUnlock.setOnTouchListener { _, ev ->
                val am = activity.getSystemService(Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager
                if (am?.isTouchExplorationEnabled == true) return@setOnTouchListener false
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        uDownX = ev.rawX; uDownY = ev.rawY; uUnlocked = false
                        player.safeVibrate(18L)
                        uRun?.let { handler.removeCallbacks(it) }
                        val r = Runnable { uUnlocked = true; player.safeVibrate(35L); setOnlineScreenLocked(false) }
                        uRun = r; handler.postDelayed(r, 1600L); false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (sqrt((ev.rawX - uDownX) * (ev.rawX - uDownX) + (ev.rawY - uDownY) * (ev.rawY - uDownY)) > 28f * d) {
                            uRun?.let { handler.removeCallbacks(it) }
                        }; false
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        uRun?.let { handler.removeCallbacks(it) }
                        if (uUnlocked) { uUnlocked = false; true } else false
                    }
                    else -> false
                }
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
        bPP.isLongClickable = true
        bPP.setOnClickListener { if (!onlineScreenLocked) togglePlayPause() }
        bPP.setOnLongClickListener {
            if (onlineScreenLocked) return@setOnLongClickListener true
            toggleOnlineBgPlay()
            player.safeVibrate(35L)
            true
        }
        bFw.setOnClickListener { seekBy(config.getForwardIntervalMs().toInt()) }
        bNext.setOnClickListener { playNext() }

        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun showOnlinePlaybackQueueDialog() {
        val d = activity.resources.displayMetrics.density
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding((14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt())
        }
        lateinit var dlg: android.app.Dialog
        val topRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val btnClose = Button(activity).apply { text = "Navigate up"; isAllCaps = false; setOnClickListener { dlg.dismiss() } }
        val tvTitle = TextView(activity).apply {
            text = "Playback Queue (${queue.size})"
            setTextColor(Color.WHITE); textSize = 16f; setPadding((10 * d).toInt(), 0, (10 * d).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnAddSaved = Button(activity).apply { text = "Add Saved"; isAllCaps = false }
        topRow.addView(btnClose); topRow.addView(tvTitle); topRow.addView(btnAddSaved)
        root.addView(topRow)

        val listView = android.widget.ListView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            dividerHeight = 2
        }
        root.addView(listView)
        lateinit var adapter: android.widget.BaseAdapter
        fun syncQueueUi() {
            tvTitle.text = "Playback Queue (${queue.size})"
            adapter.notifyDataSetChanged()
        }
        fun showActions(idx: Int) {
            if (idx !in queue.indices) return
            val qItem = queue[idx]
            val opts = mutableListOf("Play Now")
            if (idx > 0) opts.add("Move Up")
            if (idx < queue.lastIndex) opts.add("Move Down")
            if (idx > 0) opts.add("Move to Top")
            if (idx < queue.lastIndex) opts.add("Move to Bottom")
            opts.add("Remove from Queue")
            val actDlg = AlertDialog.Builder(activity)
                .setTitle(qItem.title.ifBlank { qItem.url })
                .setItems(opts.toTypedArray()) { _, which ->
                    val curUrl = queue.getOrNull(queueIdx)?.url
                    when (opts[which]) {
                        "Play Now" -> {
                            queueIdx = idx
                            startStream(qItem.url, isVideoMode, currentQuality)
                            dlg.dismiss()
                        }
                        "Move Up" -> if (idx > 0) {
                            val item = queue.removeAt(idx); queue.add(idx - 1, item)
                            if (curUrl != null) queueIdx = queue.indexOfFirst { it.url == curUrl }.coerceAtLeast(0)
                            syncQueueUi()
                        }
                        "Move Down" -> if (idx < queue.lastIndex) {
                            val item = queue.removeAt(idx); queue.add(idx + 1, item)
                            if (curUrl != null) queueIdx = queue.indexOfFirst { it.url == curUrl }.coerceAtLeast(0)
                            syncQueueUi()
                        }
                        "Move to Top" -> if (idx > 0) {
                            val item = queue.removeAt(idx); queue.add(0, item)
                            if (curUrl != null) queueIdx = queue.indexOfFirst { it.url == curUrl }.coerceAtLeast(0)
                            syncQueueUi()
                        }
                        "Move to Bottom" -> if (idx < queue.lastIndex) {
                            val item = queue.removeAt(idx); queue.add(item)
                            if (curUrl != null) queueIdx = queue.indexOfFirst { it.url == curUrl }.coerceAtLeast(0)
                            syncQueueUi()
                        }
                        "Remove from Queue" -> {
                            queue.removeAt(idx)
                            queueIdx = if (curUrl != null) queue.indexOfFirst { it.url == curUrl }.coerceAtLeast(0) else 0
                            syncQueueUi()
                        }
                    }
                }.create()
            dialogs.registerChildDialog(actDlg)
            actDlg.show()
        }
        adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = queue.size
            override fun getItem(p: Int) = queue[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
                val item = queue[p]
                val isCur = (p == queueIdx)
                val row = (cv as? LinearLayout) ?: LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding((8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt())
                    setBackgroundColor(Color.parseColor("#181A20"))
                    val tv = TextView(activity).apply {
                        id = android.R.id.text1; setTextColor(Color.WHITE); textSize = 14f
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    val btnAct = Button(activity).apply {
                        id = android.R.id.button1; text = "Move / Actions"; isAllCaps = false; textSize = 11f
                        minWidth = 0; minimumWidth = 0; isFocusable = false
                    }
                    addView(tv); addView(btnAct)
                }
                row.findViewById<TextView>(android.R.id.text1).apply {
                    text = "${if (isCur) "[Playing] " else "${p + 1}. "}${item.title.ifBlank { item.url }}"
                    setTextColor(if (isCur) Color.parseColor("#80CBC4") else Color.WHITE)
                }
                row.findViewById<Button>(android.R.id.button1).setOnClickListener { showActions(p) }
                return row
            }
        }
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, pos, _ ->
            if (pos in queue.indices) {
                queueIdx = pos
                startStream(queue[pos].url, isVideoMode, currentQuality)
                dlg.dismiss()
            }
        }
        listView.setOnItemLongClickListener { _, _, pos, _ -> showActions(pos); true }
        btnAddSaved.setOnClickListener {
            val saved = loadSavedLinks()
            if (saved.isEmpty()) { player.safeSpeak("No saved links"); return@setOnClickListener }
            val sLabels = saved.map { it.title.ifBlank { it.url } }.toTypedArray()
            val sDlg = AlertDialog.Builder(activity).setTitle("Add Saved Link to Queue")
                .setItems(sLabels) { _, si ->
                    val sItem = saved[si]
                    if (queue.none { it.url == sItem.url }) {
                        queue.add(sItem)
                        syncQueueUi()
                    }
                }.create()
            dialogs.registerChildDialog(sDlg); sDlg.show()
        }
        dlg = android.app.Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen).apply {
            setContentView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        dialogs.registerChildDialog(dlg); dlg.show()
    }

    private fun openMoreMenu() {
        val r = currentResolved ?: return
        val items = mutableListOf(
            "Background Play: ${if (bgPlay) "ON" else "OFF"}",
            "Playback Queue (${queue.size})",
            "Add Note / Chapter",
            "View Notes / Chapters",
            "Choose Quality",
            "File Details",
            "Sleep Timer",
            "Auto Play: ${if (autoPlay) "ON" else "OFF"}",
            "Repeat: ${if (repeatOn) "ON" else "OFF"}",
            if (isLinkSaved(r.originalUrl)) "Remove from Saved" else "Save Link",
            "Download",
            "Copy Link",
            "Share"
        )
        val dlg = AlertDialog.Builder(activity)
            .setItems(items.toTypedArray()) { _, w ->
                val chosen = items[w]
                when {
                    chosen.startsWith("Background Play:") -> {
                        bgPlay = !bgPlay
                        if (bgPlay) {
                            val pm = activity.getSystemService(Context.POWER_SERVICE) as? PowerManager
                            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LinkPlayer:BgPlayWakeLock")?.apply { acquire(60 * 60 * 1000L) }
                        } else {
                            runCatching { wakeLock?.release() }; wakeLock = null
                        }
                        player.safeSpeak(if (bgPlay) "Background Play ON" else "Background Play OFF")
                    }
                    chosen.startsWith("Playback Queue") -> showOnlinePlaybackQueueDialog()
                    chosen == "Add Note / Chapter" -> dialogs.showAddNoteDialog(r.originalUrl, currentPosMs.toLong())
                    chosen == "View Notes / Chapters" -> dialogs.showNotesForTrackDialog(r.originalUrl, currentPosMs.toLong()) { ms ->
                        val target = ms.toInt()
                        currentPosMs = target
                        if (!useWeb) runCatching { mp?.seekTo(target) }
                        else webPlayer?.evaluateJavascript("var v=document.querySelector('video,audio');if(v)v.currentTime=${target / 1000.0};", null)
                    }
                    chosen == "Choose Quality" -> {
                        val qs = arrayOf("144p", "360p", "720p")
                        AlertDialog.Builder(activity).setTitle("Quality").setItems(qs) { _, qi ->
                            startStream(r.originalUrl, true, qs[qi], currentPosMs)
                        }.show()
                    }
                    chosen == "File Details" -> AlertDialog.Builder(activity).setTitle("Details").setMessage("Title: ${r.title}\nSite: ${r.site}\nURL: ${r.originalUrl}").setPositiveButton("OK", null).show()
                    chosen == "Sleep Timer" -> {
                        val mins = arrayOf("Off", "5m", "10m", "15m", "30m", "60m")
                        val vals = intArrayOf(0, 5, 10, 15, 30, 60)
                        AlertDialog.Builder(activity).setTitle("Sleep Timer").setItems(mins) { _, mi ->
                            if (vals[mi] > 0) handler.postDelayed({ if (isPlaying) togglePlayPause() }, vals[mi] * 60_000L)
                        }.show()
                    }
                    chosen == "Auto Play: ON" || chosen == "Auto Play: OFF" -> autoPlay = !autoPlay
                    chosen == "Repeat: ON" || chosen == "Repeat: OFF" -> repeatOn = !repeatOn
                    chosen == "Save Link" -> { upsertSavedLink(SavedStreamLink(r.originalUrl, r.title, r.site, r.thumb)); refreshSavedList() }
                    chosen == "Remove from Saved" -> { removeSavedLink(r.originalUrl); refreshSavedList() }
                    chosen == "Download" -> openDownloaderScreen(r.originalUrl)
                    chosen == "Copy Link" -> {
                        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("url", r.originalUrl))
                    }
                    chosen == "Share" -> activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, r.originalUrl) }, "Share"))
                }
            }.create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    private fun openSpeedPitchDialog() {
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }
        val presets = listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)
        fun fmtPreset(v: Float): String = if (v == 1.0f) "1.0x" else String.format(Locale.US, "%sx", if (v % 1f == 0f) v.toInt().toString() else v.toString().trimEnd('0'))
        val spdButtons = mutableListOf<Pair<Float, Button>>()
        val ptcButtons = mutableListOf<Pair<Float, Button>>()
        fun refreshButtons() {
            for ((v, b) in spdButtons) {
                val lbl = fmtPreset(v)
                b.text = if (abs(curSpeed - v) < 0.01f) "$lbl selected" else lbl
            }
            for ((v, b) in ptcButtons) {
                val lbl = fmtPreset(v)
                b.text = if (abs(curPitch - v) < 0.01f) "$lbl selected" else lbl
            }
        }
        val tvS = TextView(activity).apply { text = String.format(Locale.US, "Speed: %.2fx", curSpeed) }
        val sbS = SeekBar(activity).apply {
            max = 275; progress = ((curSpeed - 0.25f) * 100f).toInt().coerceIn(0, 275)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) {
                    curSpeed = 0.25f + p / 100f; tvS.text = String.format(Locale.US, "Speed: %.2fx", curSpeed)
                    if (f) {
                        applySpeedPitch()
                        refreshButtons()
                    }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        val tvP = TextView(activity).apply { text = String.format(Locale.US, "Pitch: %.2fx", curPitch) }
        val sbP = SeekBar(activity).apply {
            max = 275; progress = ((curPitch - 0.25f) * 100f).toInt().coerceIn(0, 275)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) {
                    curPitch = 0.25f + p / 100f; tvP.text = String.format(Locale.US, "Pitch: %.2fx", curPitch)
                    if (f) {
                        applySpeedPitch()
                        refreshButtons()
                    }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        fun makePresetRow(cur: Float, outList: MutableList<Pair<Float, Button>>, onPick: (Float) -> Unit): android.widget.HorizontalScrollView {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            for (v in presets) {
                val lbl = fmtPreset(v)
                val btn = Button(activity).apply {
                    text = if (abs(cur - v) < 0.01f) "$lbl selected" else lbl
                    isAllCaps = false; textSize = 11f; minWidth = 0; minimumWidth = 0
                    setOnClickListener {
                        onPick(v)
                        refreshButtons()
                    }
                }
                outList.add(v to btn)
                row.addView(btn)
            }
            return android.widget.HorizontalScrollView(activity).apply { isHorizontalScrollBarEnabled = false; addView(row) }
        }
        root.addView(tvS); root.addView(sbS)
        root.addView(makePresetRow(curSpeed, spdButtons) { v ->
            curSpeed = v; sbS.progress = ((v - 0.25f) * 100f).toInt().coerceIn(0, 275)
            tvS.text = String.format(Locale.US, "Speed: %.2fx", curSpeed); applySpeedPitch()
        })
        root.addView(tvP); root.addView(sbP)
        root.addView(makePresetRow(curPitch, ptcButtons) { v ->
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
        val (effSpd, effPtc) = dsp.computeRateForOnline(curSpeed, curPitch)
        val safeSpd = effSpd.coerceIn(0.25f, 3.0f)
        val safePtc = effPtc.coerceIn(0.25f, 3.0f)
        pSpeedBtn?.text = if (abs(curSpeed - 1.0f) < 0.02f) "normal speed" else String.format(Locale.US, "%.2fx", curSpeed)
        if (!useWeb && mp != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val wasPlaying = runCatching { mp?.isPlaying == true }.getOrDefault(isPlaying)
            val applied = runCatching {
                mp?.playbackParams = PlaybackParams()
                    .setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_DEFAULT)
                    .setSpeed(safeSpd)
                    .setPitch(safePtc)
            }.isSuccess
            if (!applied) {
                runCatching {
                    mp?.playbackParams = PlaybackParams()
                        .setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_DEFAULT)
                        .setSpeed(safeSpd.coerceIn(0.5f, 2.0f))
                        .setPitch(safePtc.coerceIn(0.5f, 2.0f))
                }
            }
            if (!wasPlaying && runCatching { mp?.isPlaying == true }.getOrDefault(false)) {
                runCatching { mp?.pause() }
            }
            runCatching {
                mp?.audioSessionId?.let { sid ->
                    dsp.updateRateLoudnessMakeup(sid, safeSpd, safePtc)
                    dsp.applyAudioFxToSession(sid)
                    handler.postDelayed({
                        if (!useWeb && mp != null && isOnlineStreamActive) {
                            runCatching { dsp.applyAudioFxToSession(mp!!.audioSessionId) }
                        }
                    }, 60L)
                }
            }
        } else if (useWeb) {
            val keepPitch = abs(safePtc - 1.0f) < 0.02f
            val webRate = if (keepPitch) safeSpd else (safeSpd * safePtc).coerceIn(0.25f, 3.0f)
            val js = """
                (function(){
                  try {
                    var list = document.querySelectorAll('video,audio');
                    for (var i=0;i<list.length;i++) {
                      var v = list[i];
                      v.preservesPitch = $keepPitch;
                      if ('webkitPreservesPitch' in v) v.webkitPreservesPitch = $keepPitch;
                      if ('mozPreservesPitch' in v) v.mozPreservesPitch = $keepPitch;
                      try { v.playbackRate = $webRate; } catch(e1) {
                        try { v.playbackRate = Math.min(2.0, Math.max(0.5, $webRate)); } catch(e2){}
                      }
                    }
                  } catch(e){}
                })();
            """.trimIndent()
            webPlayer?.evaluateJavascript(js, null)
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
                applySpeedPitch()
                dsp.applyAudioFxToSession(0)
                handler.postDelayed({ if (useWeb && isPlaying) applySpeedPitch() }, 180L)
            }
        } else {
            mp?.let {
                if (isPlaying) { it.pause(); isPlaying = false }
                else {
                    it.start(); isPlaying = true
                    applySpeedPitch()
                    dsp.applyAudioFxToSession(runCatching { it.audioSessionId }.getOrDefault(0))
                    dsp.notifyOnlineVolumeChanged()
                }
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
        onlineScreenLocked = false
        pUnlockBtn = null
        isPlaying = false
        curSpeed = 1.0f
        curPitch = 1.0f
        lastOnlineGestureAtMs = 0L
        pSpeedBtn?.text = "normal speed"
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
