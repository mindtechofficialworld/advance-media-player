package com.mindtechofficialworld.advancemediaplayer

import android.app.AlertDialog
import android.app.Dialog
import android.app.DownloadManager
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs

data class OnlineStreamItem(
    val url: String,
    var title: String,
    var site: String,
    var lastMode: String = "video",
    var savedAt: Long = System.currentTimeMillis(),
    var directVideoUrl: String? = null,
    var directAudioUrl: String? = null
)

class OnlineStreamManager(
    private val activity: MainActivity,
    private val dsp: EqualizerDspEngine,
    private val onOpenAskAi: (title: String, url: String, site: String, isVideo: Boolean, posMs: Int) -> Unit
) {
    private val sp = activity.getSharedPreferences("OnlineStreamPrefs", Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = activity.resources.displayMetrics.density
    private fun dp(n: Int) = (n * density + 0.5f).toInt()
    private fun col(h: String) = Color.parseColor(h)

    private val videoQualities = listOf("144p", "240p", "360p", "480p", "720p", "1080p", "1440p", "2160p")
    private val videoFormats = listOf("MP4", "MKV", "WEBM")
    private val audioFormats = listOf("MP3", "WAV", "OGG", "OPUS")
    private val speeds = floatArrayOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)

    private val cobaltEndpoints = listOf("https://cobalt-api.meowing.de/", "https://cobalt-backend.canine.tools/")
    private val invidiousInstances = listOf("https://invidious.nerdvpn.de", "https://inv.nadeko.net")
    private val pipedInstances = listOf("https://pipedapi.kavin.rocks", "https://pipedapi.r4fo.com")

    var isOnlineStreamActive = false
    private var activeMp: MediaPlayer? = null
    private var activeWebView: WebView? = null
    private var playerDlg: Dialog? = null
    private var currentQueue = mutableListOf<OnlineStreamItem>()
    private var currentIdx = 0
    private var currentMode = "video"
    private var currentQuality = "720p"
    private var currentSpeed = 1.0f
    private var currentPitch = 1.0f
    private var isRepeat = false
    private var isAutoPlay = true
    private var isBgPlay = false
    private var isPlaying = false
    private var progressTickRunnable: Runnable? = null

    fun getVideoQuality(): String = sp.getString("video_quality", "720p") ?: "720p"
    fun setVideoQuality(v: String) { sp.edit().putString("video_quality", v).apply() }
    fun getVideoFormat(): String = sp.getString("video_format", "MP4") ?: "MP4"
    fun setVideoFormat(v: String) { sp.edit().putString("video_format", v).apply() }
    fun getAudioFormat(): String = sp.getString("audio_format", "MP3") ?: "MP3"
    fun setAudioFormat(v: String) { sp.edit().putString("audio_format", v).apply() }
    fun isAutoSave(): Boolean = sp.getBoolean("auto_save", true)
    fun setAutoSave(v: Boolean) { sp.edit().putBoolean("auto_save", v).apply() }
    fun isDetectLink(): Boolean = sp.getBoolean("detect_link", true)
    fun setDetectLink(v: Boolean) { sp.edit().putBoolean("detect_link", v).apply() }

    fun loadSavedLinks(): MutableList<OnlineStreamItem> {
        val out = mutableListOf<OnlineStreamItem>()
        val raw = sp.getString("saved_links_json", "") ?: ""
        if (raw.isNotEmpty()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val u = o.optString("url", "")
                    if (u.isNotEmpty()) {
                        out.add(
                            OnlineStreamItem(
                                url = u,
                                title = o.optString("title", u),
                                site = o.optString("site", detectSite(u)),
                                lastMode = o.optString("lastMode", "video"),
                                savedAt = o.optLong("savedAt", System.currentTimeMillis())
                            )
                        )
                    }
                }
            } catch (_: Exception) {}
        }
        return out
    }

    fun saveLinks(list: List<OnlineStreamItem>) {
        val arr = JSONArray()
        for (it in list) {
            val o = JSONObject()
            o.put("url", it.url)
            o.put("title", it.title)
            o.put("site", it.site)
            o.put("lastMode", it.lastMode)
            o.put("savedAt", it.savedAt)
            arr.put(o)
        }
        sp.edit().putString("saved_links_json", arr.toString()).apply()
    }

    fun addOrUpdateSaved(item: OnlineStreamItem) {
        if (!isAutoSave()) return
        val list = loadSavedLinks()
        val idx = list.indexOfFirst { it.url == item.url }
        if (idx >= 0) list.removeAt(idx)
        list.add(0, item)
        while (list.size > 100) list.removeAt(list.size - 1)
        saveLinks(list)
    }

    fun detectSite(url: String): String {
        val low = url.lowercase()
        return when {
            low.contains("youtube.com") || low.contains("youtu.be") -> "YouTube"
            low.contains("tiktok.com") -> "TikTok"
            low.contains("instagram.com") -> "Instagram"
            low.contains("facebook.com") || low.contains("fb.watch") -> "Facebook"
            low.contains("twitter.com") || low.contains("x.com") -> "X"
            low.contains("soundcloud.com") -> "SoundCloud"
            low.contains("vimeo.com") -> "Vimeo"
            else -> "Web"
        }
    }

    fun isDirectMediaUrl(u: String): Boolean {
        val low = u.lowercase().substringBefore("?").substringBefore("#")
        return listOf(".mp4", ".mp3", ".wav", ".mkv", ".webm", ".ogg", ".opus", ".m4a", ".aac").any { low.endsWith(it) }
    }

    fun extractYouTubeId(url: String): String? {
        val patterns = listOf(
            Regex("[?&]v=([\\w-]{11})"),
            Regex("youtu\\.be/([\\w-]{11})"),
            Regex("/shorts/([\\w-]{11})"),
            Regex("/embed/([\\w-]{11})"),
            Regex("/live/([\\w-]{11})")
        )
        for (p in patterns) {
            p.find(url)?.groupValues?.getOrNull(1)?.let { return it }
        }
        return null
    }

    private fun httpGet(urlStr: String, timeoutMs: Int = 7000): Pair<Int, String> {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
            }
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            conn.disconnect()
            code to body
        } catch (e: Exception) {
            0 to (e.message ?: "")
        }
    }

    private fun httpPostJson(urlStr: String, jsonBody: String, timeoutMs: Int = 8000): Pair<Int, String> {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                doOutput = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            OutputStreamWriter(conn.outputStream, "UTF-8").use { it.write(jsonBody); it.flush() }
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            conn.disconnect()
            code to body
        } catch (e: Exception) {
            0 to (e.message ?: "")
        }
    }

    fun resolveLinkAsync(rawUrl: String, mode: String, quality: String, onDone: (OnlineStreamItem) -> Unit) {
        Thread {
            val site = detectSite(rawUrl)
            var title = rawUrl
            var directVid: String? = null
            var directAud: String? = null

            if (isDirectMediaUrl(rawUrl)) {
                title = rawUrl.substringBefore("?").substringAfterLast("/").ifEmpty { "Online Media" }
                directVid = rawUrl
                directAud = rawUrl
            } else {
                try {
                    val enc = URLEncoder.encode(rawUrl, "UTF-8")
                    val (c, txt) = httpGet("https://noembed.com/embed?url=$enc", 5000)
                    if (c == 200) {
                        val t = JSONObject(txt).optString("title", "")
                        if (t.isNotEmpty() && t != "null") title = t
                    }
                } catch (_: Exception) {}

                if (site == "TikTok") {
                    try {
                        val enc = URLEncoder.encode(rawUrl, "UTF-8")
                        val (c, txt) = httpGet("https://www.tikwm.com/api/?url=$enc&hd=1", 8000)
                        if (c == 200) {
                            val jo = JSONObject(txt)
                            if (jo.optInt("code", -1) == 0) {
                                val data = jo.optJSONObject("data")
                                if (data != null) {
                                    val t = data.optString("title", "")
                                    if (t.isNotEmpty()) title = t
                                    directVid = data.optString("hdplay", "").ifEmpty { data.optString("play", "") }.ifEmpty { null }
                                    directAud = data.optString("music", "").ifEmpty { null }
                                }
                            }
                        }
                    } catch (_: Exception) {}
                }

                if ((mode == "audio" && directAud == null) || (mode != "audio" && directVid == null)) {
                    val qNum = Regex("(\\d+)").find(quality)?.groupValues?.get(1) ?: "720"
                    val payload = JSONObject().apply {
                        put("url", rawUrl)
                        put("filenameStyle", "basic")
                        put("localProcessing", "disabled")
                        if (mode == "audio") {
                            put("downloadMode", "audio")
                            put("audioFormat", getAudioFormat().lowercase())
                            put("audioBitrate", "128")
                        } else {
                            put("downloadMode", "auto")
                            put("videoQuality", qNum)
                            put("youtubeVideoCodec", "h264")
                            put("youtubeVideoContainer", getVideoFormat().lowercase())
                        }
                    }.toString()
                    for (ep in cobaltEndpoints) {
                        val (c, txt) = httpPostJson(ep, payload, 7000)
                        if (c in 200..299) {
                            try {
                                val jo = JSONObject(txt)
                                val st = jo.optString("status", "")
                                val u = if (st == "tunnel" || st == "redirect" || st == "stream") {
                                    jo.optString("url", "")
                                } else if (st == "picker") {
                                    jo.optJSONArray("picker")?.optJSONObject(0)?.optString("url", "") ?: ""
                                } else ""
                                if (u.isNotEmpty()) {
                                    if (mode == "audio") directAud = u else directVid = u
                                    break
                                }
                            } catch (_: Exception) {}
                        }
                    }
                }

                val ytId = extractYouTubeId(rawUrl)
                if (ytId != null && ((mode == "audio" && directAud == null) || (mode != "audio" && directVid == null))) {
                    val targetRes = Regex("(\\d+)").find(quality)?.groupValues?.get(1)?.toIntOrNull() ?: 720
                    for (base in invidiousInstances) {
                        val (c, txt) = httpGet("$base/api/v1/videos/$ytId", 7000)
                        if (c == 200) {
                            try {
                                val jo = JSONObject(txt)
                                val t = jo.optString("title", "")
                                if (t.isNotEmpty()) title = t
                                if (directAud == null) {
                                    val arr = jo.optJSONArray("adaptiveFormats")
                                    if (arr != null) {
                                        for (i in 0 until arr.length()) {
                                            val it = arr.optJSONObject(i) ?: continue
                                            if (it.optString("type", "").lowercase().contains("audio/")) {
                                                val u = it.optString("url", "")
                                                if (u.isNotEmpty()) { directAud = u; break }
                                            }
                                        }
                                    }
                                }
                                if (directVid == null) {
                                    val arr = jo.optJSONArray("formatStreams")
                                    var bestU: String? = null; var bestR = -1; var fb: String? = null
                                    if (arr != null) {
                                        for (i in 0 until arr.length()) {
                                            val it = arr.optJSONObject(i) ?: continue
                                            val u = it.optString("url", "")
                                            val r = Regex("(\\d+)").find(it.optString("qualityLabel", "360p"))?.groupValues?.get(1)?.toIntOrNull() ?: 360
                                            if (u.isNotEmpty()) {
                                                if (r <= targetRes && r > bestR) { bestR = r; bestU = u }
                                                if (fb == null) fb = u
                                            }
                                        }
                                    }
                                    directVid = bestU ?: fb
                                }
                                if (directVid != null || directAud != null) break
                            } catch (_: Exception) {}
                        }
                    }
                    if (directVid == null && directAud == null) {
                        for (base in pipedInstances) {
                            val (c, txt) = httpGet("$base/streams/$ytId", 7000)
                            if (c == 200) {
                                try {
                                    val jo = JSONObject(txt)
                                    val t = jo.optString("title", "")
                                    if (t.isNotEmpty()) title = t
                                    val aArr = jo.optJSONArray("audioStreams")
                                    if (aArr != null && aArr.length() > 0) {
                                        directAud = aArr.optJSONObject(0)?.optString("url", "")?.ifEmpty { null }
                                    }
                                    val vArr = jo.optJSONArray("videoStreams")
                                    if (vArr != null) {
                                        for (i in 0 until vArr.length()) {
                                            val it = vArr.optJSONObject(i) ?: continue
                                            if (!it.optBoolean("videoOnly", true)) {
                                                val u = it.optString("url", "")
                                                if (u.isNotEmpty()) { directVid = u; break }
                                            }
                                        }
                                    }
                                    if (directVid != null || directAud != null) break
                                } catch (_: Exception) {}
                            }
                        }
                    }
                }
            }

            val item = OnlineStreamItem(
                url = rawUrl,
                title = title,
                site = site,
                lastMode = mode,
                directVideoUrl = directVid,
                directAudioUrl = directAud
            )
            addOrUpdateSaved(item)
            mainHandler.post { onDone(item) }
        }.start()
    }

    fun startDownloadFromAi(origUrl: String, mediaType: String, quality: String, format: String, customTitle: String) {
        val mType = if (mediaType.lowercase() == "audio") "audio" else "video"
        val ext = format.lowercase().ifEmpty { if (mType == "audio") "mp3" else "mp4" }
        resolveLinkAsync(origUrl, mType, quality.ifEmpty { if (mType == "audio") "128" else "720p" }) { item ->
            val dlUrl = if (mType == "audio") (item.directAudioUrl ?: item.directVideoUrl) else (item.directVideoUrl ?: item.directAudioUrl)
            if (dlUrl.isNullOrEmpty()) {
                Toast.makeText(activity, "Could not resolve download link", Toast.LENGTH_SHORT).show()
                return@resolveLinkAsync
            }
            enqueueNativeDownload(dlUrl, customTitle.ifEmpty { item.title }, ext, mType, quality)
        }
    }

    private fun enqueueNativeDownload(url: String, title: String, ext: String, mediaType: String, qLbl: String) {
        try {
            val safe = title.replace(Regex("[\\\\/:*?\"<>|\\r\\n]"), "_").trim().take(70).ifEmpty { "Media_${System.currentTimeMillis()}" }
            val fullName = "$safe.$ext"
            val dm = activity.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val req = DownloadManager.Request(Uri.parse(url)).apply {
                setTitle(fullName)
                setDescription("Downloading $qLbl")
                addRequestHeader("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                if (mediaType == "audio") {
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_MUSIC, "PressPlayer Audio/$fullName")
                } else {
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_DCIM, "PressPlayer Video/$fullName")
                }
            }
            dm.enqueue(req)
            Toast.makeText(activity, "Download started: $fullName", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(activity, "Download error: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    fun playLinksFromAi(urls: List<String>, mode: String, quality: String) {
        if (urls.isEmpty()) return
        val items = urls.map { OnlineStreamItem(it, it, detectSite(it), mode) }
        openOnlinePlayer(items, 0, mode, quality.ifEmpty { getVideoQuality() })
    }

    fun openOnlineStream() {
        val dlg = Dialog(activity)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(col("#0E1116"))
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }

        fun mkBtn(txt: String, bg: String = "#2A3441", fn: () -> Unit): Button = Button(activity).apply {
            setAllCaps(false); text = txt; contentDescription = txt
            setTextColor(Color.WHITE); textSize = 14f; setBackgroundColor(col(bg))
            setOnClickListener { fn() }
        }

        val bar = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val searchBox = EditText(activity).apply {
            hint = "Search saved links"; setSingleLine(true)
            setTextColor(Color.WHITE); setHintTextColor(col("#90A4AE"))
            visibility = View.GONE
        }
        bar.addView(mkBtn("Back", "#37474F") { dlg.dismiss() })
        bar.addView(TextView(activity).apply {
            text = "Online Stream"; setTextColor(Color.WHITE); textSize = 18f; gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(mkBtn("Search", "#37474F") {
            if (searchBox.visibility == View.VISIBLE) { searchBox.setText(""); searchBox.visibility = View.GONE }
            else { searchBox.visibility = View.VISIBLE; searchBox.requestFocus() }
        })
        bar.addView(mkBtn("Settings", "#37474F") { openSettingsScreen() })
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))
        root.addView(searchBox, LinearLayout.LayoutParams(-1, -2))

        val linkEdit = EditText(activity).apply {
            hint = "Paste one or more audio/video links here"
            setTextColor(Color.WHITE); setHintTextColor(col("#90A4AE"))
            minLines = 2; maxLines = 5
        }
        if (isDetectLink()) {
            try {
                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = cm.primaryClip?.getItemAt(0)?.text?.toString()?.trim() ?: ""
                if (clip.startsWith("http://") || clip.startsWith("https://")) {
                    linkEdit.setText(clip)
                }
            } catch (_: Exception) {}
        }
        root.addView(linkEdit, LinearLayout.LayoutParams(-1, -2))

        val listBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        lateinit var refreshSaved: (String) -> Unit

        val actionRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        actionRow.addView(mkBtn("Play Video", "#1565C0") {
            val urls = extractUrls(linkEdit.text.toString())
            if (urls.isEmpty()) Toast.makeText(activity, "Paste a valid link first", Toast.LENGTH_SHORT).show()
            else {
                val q = urls.map { OnlineStreamItem(it, it, detectSite(it), "video") }
                openOnlinePlayer(q, 0, "video", getVideoQuality())
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        actionRow.addView(mkBtn("Play Audio", "#0B8043") {
            val urls = extractUrls(linkEdit.text.toString())
            if (urls.isEmpty()) Toast.makeText(activity, "Paste a valid link first", Toast.LENGTH_SHORT).show()
            else {
                val q = urls.map { OnlineStreamItem(it, it, detectSite(it), "audio") }
                openOnlinePlayer(q, 0, "audio", getVideoQuality())
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        actionRow.addView(mkBtn("Download", "#37474F") {
            val urls = extractUrls(linkEdit.text.toString())
            if (urls.isEmpty()) Toast.makeText(activity, "Paste a valid link first", Toast.LENGTH_SHORT).show()
            else {
                for (u in urls) startDownloadFromAi(u, "video", getVideoQuality(), getVideoFormat(), "")
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        actionRow.addView(mkBtn("Clear", "#424242") { linkEdit.setText("") })
        root.addView(actionRow, LinearLayout.LayoutParams(-1, -2))

        root.addView(TextView(activity).apply {
            text = "Saved Links"; setTextColor(Color.WHITE); textSize = 16f
            setPadding(dp(4), dp(8), dp(4), dp(4))
        }, LinearLayout.LayoutParams(-1, -2))

        val sv = ScrollView(activity).apply { addView(listBox) }
        root.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))

        refreshSaved = { q ->
            listBox.removeAllViews()
            val saved = loadSavedLinks().filter {
                q.isEmpty() || it.title.lowercase().contains(q.lowercase()) || it.url.lowercase().contains(q.lowercase())
            }
            if (saved.isEmpty()) {
                listBox.addView(TextView(activity).apply {
                    text = "No saved links yet."; setTextColor(col("#90A4AE")); setPadding(dp(8), dp(8), dp(8), dp(8))
                })
            } else {
                saved.forEachIndexed { idx, it ->
                    val b = mkBtn("[${it.site}] ${it.title}", "#1E242D") {
                        openOnlinePlayer(saved, idx, it.lastMode, getVideoQuality())
                    }
                    b.setOnLongClickListener {
                        AlertDialog.Builder(activity)
                            .setTitle(it.title)
                            .setItems(arrayOf("Play Video", "Play Audio", "Download Video", "Download Audio", "Copy Link", "Remove")) { _, which ->
                                when (which) {
                                    0 -> openOnlinePlayer(saved, idx, "video", getVideoQuality())
                                    1 -> openOnlinePlayer(saved, idx, "audio", getVideoQuality())
                                    2 -> startDownloadFromAi(it.url, "video", getVideoQuality(), getVideoFormat(), it.title)
                                    3 -> startDownloadFromAi(it.url, "audio", "128", getAudioFormat(), it.title)
                                    4 -> {
                                        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(android.content.ClipData.newPlainText("Link", it.url))
                                        Toast.makeText(activity, "Link copied", Toast.LENGTH_SHORT).show()
                                    }
                                    5 -> {
                                        val all = loadSavedLinks(); all.removeAll { x -> x.url == it.url }; saveLinks(all)
                                        refreshSaved(searchBox.text.toString())
                                    }
                                }
                            }.show()
                        true
                    }
                    listBox.addView(b, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(3), 0, dp(3)) })
                }
            }
        }

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { refreshSaved(s?.toString() ?: "") }
        })

        refreshSaved("")
        dlg.setContentView(root)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(col("#0E1116")))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        }
        dlg.show()
    }

    private fun extractUrls(raw: String): List<String> {
        val regex = Regex("https?://[^\\s\"'<>]+")
        return regex.findAll(raw).map { it.value.trim() }.distinct().toList()
    }

    private fun openSettingsScreen() {
        val dlg = Dialog(activity)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(col("#0E1116")); setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val bar = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bar.addView(Button(activity).apply {
            setAllCaps(false); text = "Back"; setTextColor(Color.WHITE); setBackgroundColor(col("#37474F"))
            setOnClickListener { dlg.dismiss() }
        })
        bar.addView(TextView(activity).apply {
            text = "Settings"; setTextColor(Color.WHITE); textSize = 19f; gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))

        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        fun addSpin(label: String, opts: List<String>, cur: String, onSel: (String) -> Unit) {
            box.addView(TextView(activity).apply {
                text = label; setTextColor(Color.WHITE); textSize = 15f; setPadding(0, dp(10), 0, dp(4))
            })
            val spn = Spinner(activity)
            val adp = ArrayAdapter(activity, android.R.layout.simple_spinner_item, opts)
            adp.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            spn.adapter = adp
            spn.setSelection(maxOf(0, opts.indexOf(cur)))
            spn.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { onSel(opts[pos]) }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
            box.addView(spn, LinearLayout.LayoutParams(-1, -2))
        }
        addSpin("Choose video quality to play", videoQualities, getVideoQuality()) { setVideoQuality(it) }
        addSpin("Video format", videoFormats, getVideoFormat()) { setVideoFormat(it) }
        addSpin("Audio format", audioFormats, getAudioFormat()) { setAudioFormat(it) }

        val autoSaveBtn = Button(activity).apply { setAllCaps(false); setTextColor(Color.WHITE) }
        fun paintAutoSave() {
            val on = isAutoSave()
            autoSaveBtn.text = "Auto Save Links: ${if (on) "ON" else "OFF"}"
            autoSaveBtn.setBackgroundColor(col(if (on) "#0B8043" else "#2A3441"))
        }
        autoSaveBtn.setOnClickListener { setAutoSave(!isAutoSave()); paintAutoSave() }
        paintAutoSave()
        box.addView(autoSaveBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        val detectBtn = Button(activity).apply { setAllCaps(false); setTextColor(Color.WHITE) }
        fun paintDetect() {
            val on = isDetectLink()
            detectBtn.text = "Detect Clipboard Link: ${if (on) "ON" else "OFF"}"
            detectBtn.setBackgroundColor(col(if (on) "#0B8043" else "#2A3441"))
        }
        detectBtn.setOnClickListener { setDetectLink(!isDetectLink()); paintDetect() }
        paintDetect()
        box.addView(detectBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        box.addView(Button(activity).apply {
            setAllCaps(false); text = "Clear All Saved Links"; setTextColor(Color.WHITE); setBackgroundColor(col("#B71C1C"))
            setOnClickListener { saveLinks(emptyList()); Toast.makeText(activity, "Saved links cleared", Toast.LENGTH_SHORT).show() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        root.addView(ScrollView(activity).apply { addView(box) }, LinearLayout.LayoutParams(-1, 0, 1f))
        dlg.setContentView(root)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(col("#0E1116")))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        }
        dlg.show()
    }

    fun openOnlinePlayer(queue: List<OnlineStreamItem>, startIdx: Int, mode: String, quality: String) {
        stopOnlinePlayback()
        currentQueue = queue.toMutableList()
        currentIdx = startIdx.coerceIn(0, maxOf(0, currentQueue.size - 1))
        currentMode = mode
        currentQuality = quality
        isOnlineStreamActive = true

        val d = Dialog(activity)
        playerDlg = d
        val root = RelativeLayout(activity).apply { setBackgroundColor(Color.BLACK) }

        fun mkSmallBtn(txt: String, fn: () -> Unit): Button = Button(activity).apply {
            setAllCaps(false); text = txt; contentDescription = txt
            setTextColor(Color.WHITE); textSize = 11f; setSingleLine(true)
            setBackgroundColor(col("#424242"))
            minHeight = dp(34); minimumHeight = dp(34)
            setPadding(dp(4), dp(2), dp(4), dp(2))
            setOnClickListener { fn() }
        }

        val topGroup = LinearLayout(activity).apply {
            id = View.generateViewId(); orientation = LinearLayout.VERTICAL
            setBackgroundColor(col("#12161C")); setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val titleTv = TextView(activity).apply {
            text = currentQueue.getOrNull(currentIdx)?.title ?: "Online Stream"
            setTextColor(Color.WHITE); textSize = 17f; setSingleLine(true); gravity = Gravity.CENTER
        }
        val topRow1 = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        topRow1.addView(mkSmallBtn("Navigate up") { d.dismiss() })
        topRow1.addView(titleTv, LinearLayout.LayoutParams(0, -2, 1f))
        topRow1.addView(mkSmallBtn("More Options") {
            AlertDialog.Builder(activity)
                .setTitle("More Options")
                .setItems(arrayOf(
                    "Auto Play: ${if (isAutoPlay) "ON" else "OFF"}",
                    "Repeat: ${if (isRepeat) "ON" else "OFF"}",
                    "Download Video",
                    "Download Audio",
                    "Copy Link"
                )) { _, w ->
                    val it = currentQueue.getOrNull(currentIdx) ?: return@setItems
                    when (w) {
                        0 -> isAutoPlay = !isAutoPlay
                        1 -> isRepeat = !isRepeat
                        2 -> startDownloadFromAi(it.url, "video", currentQuality, getVideoFormat(), it.title)
                        3 -> startDownloadFromAi(it.url, "audio", "128", getAudioFormat(), it.title)
                        4 -> {
                            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("Link", it.url))
                        }
                    }
                }.show()
        })
        topGroup.addView(topRow1, LinearLayout.LayoutParams(-1, -2))

        val ctrlStrip = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        lateinit var speedBtn: Button
        lateinit var modeBtn: Button
        lateinit var bgBtn: Button
        lateinit var playPauseBtn: Button
        lateinit var seekBar: SeekBar
        lateinit var startTv: TextView
        lateinit var endTv: TextView
        val surfaceView = SurfaceView(activity)
        val webView = WebView(activity).apply {
            visibility = View.GONE
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            webChromeClient = WebChromeClient()
            webViewClient = WebViewClient()
        }
        activeWebView = webView

        lateinit var startCurrentItem: () -> Unit

        speedBtn = mkSmallBtn("normal speed") {
            val ci = speeds.indexOfFirst { abs(it - currentSpeed) < 0.01 }.let { if (it < 0) 3 else it }
            currentSpeed = speeds[(ci + 1) % speeds.size]
            speedBtn.text = if (abs(currentSpeed - 1.0f) < 0.01f) "normal speed" else "${currentSpeed}x"
            try { activeMp?.playbackParams = PlaybackParams().setSpeed(currentSpeed).setPitch(currentPitch) } catch (_: Exception) {}
        }
        modeBtn = mkSmallBtn(if (currentMode == "audio") "Audio" else "Video") {
            currentMode = if (currentMode == "audio") "video" else "audio"
            modeBtn.text = if (currentMode == "audio") "Audio" else "Video"
            startCurrentItem()
        }
        bgBtn = mkSmallBtn("BG: OFF") {
            isBgPlay = !isBgPlay
            bgBtn.text = if (isBgPlay) "BG: ON" else "BG: OFF"
        }
        ctrlStrip.addView(speedBtn, LinearLayout.LayoutParams(0, dp(34), 1f))
        ctrlStrip.addView(mkSmallBtn("Equalizer") {
            dsp.attachOnlineStream(
                activeMp,
                try { activeMp?.audioSessionId ?: 0 } catch (_: Exception) { 0 },
                isPlaying,
                { s, p -> currentSpeed = s; currentPitch = p; try { activeMp?.playbackParams = PlaybackParams().setSpeed(s).setPitch(p) } catch (_: Exception) {} },
                { l, r -> try { activeMp?.setVolume(l, r) } catch (_: Exception) {} }
            )
            dsp.showDialog("online")
        }, LinearLayout.LayoutParams(0, dp(34), 1f))
        ctrlStrip.addView(modeBtn, LinearLayout.LayoutParams(0, dp(34), 1f))
        ctrlStrip.addView(bgBtn, LinearLayout.LayoutParams(0, dp(34), 1f))
        ctrlStrip.addView(mkSmallBtn("Ask AI") {
            val it = currentQueue.getOrNull(currentIdx) ?: return@mkSmallBtn
            val posMs = try { activeMp?.currentPosition ?: 0 } catch (_: Exception) { 0 }
            onOpenAskAi(it.title, it.url, it.site, currentMode == "video", posMs)
        }, LinearLayout.LayoutParams(0, dp(34), 1f))
        ctrlStrip.addView(mkSmallBtn("Rotate") {
            activity.requestedOrientation =
                if (activity.requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE)
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }, LinearLayout.LayoutParams(0, dp(34), 1f))
        topGroup.addView(ctrlStrip, LinearLayout.LayoutParams(-1, -2))

        val bottomGroup = LinearLayout(activity).apply {
            id = View.generateViewId(); orientation = LinearLayout.VERTICAL
            setBackgroundColor(col("#12161C")); setPadding(dp(6), dp(4), dp(6), dp(6))
        }
        seekBar = SeekBar(activity).apply {
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) { try { activeMp?.seekTo(p) } catch (_: Exception) {} }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        bottomGroup.addView(seekBar, LinearLayout.LayoutParams(-1, -2))
        startTv = TextView(activity).apply { text = "00:00"; setTextColor(Color.WHITE) }
        endTv = TextView(activity).apply { text = "00:00"; setTextColor(Color.WHITE); gravity = Gravity.END }
        bottomGroup.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(startTv, LinearLayout.LayoutParams(0, -2, 1f))
            addView(endTv, LinearLayout.LayoutParams(0, -2, 1f))
        }, LinearLayout.LayoutParams(-1, -2))

        playPauseBtn = mkSmallBtn("Pause") {
            try {
                activeMp?.let { mp ->
                    if (mp.isPlaying) { mp.pause(); isPlaying = false; playPauseBtn.text = "Play" }
                    else { mp.start(); isPlaying = true; playPauseBtn.text = "Pause" }
                }
            } catch (_: Exception) {}
        }
        val transportRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        transportRow.addView(mkSmallBtn("Previous") {
            if (currentQueue.isNotEmpty()) { currentIdx = (currentIdx - 1 + currentQueue.size) % currentQueue.size; startCurrentItem() }
        }, LinearLayout.LayoutParams(0, dp(34), 1f))
        transportRow.addView(mkSmallBtn("Rewind") {
            try { activeMp?.let { it.seekTo(maxOf(0, it.currentPosition - 10000)) } } catch (_: Exception) {}
        }, LinearLayout.LayoutParams(0, dp(34), 1f))
        transportRow.addView(playPauseBtn, LinearLayout.LayoutParams(0, dp(34), 1f))
        transportRow.addView(mkSmallBtn("Forward") {
            try { activeMp?.let { it.seekTo(minOf(it.duration, it.currentPosition + 10000)) } } catch (_: Exception) {}
        }, LinearLayout.LayoutParams(0, dp(34), 1f))
        transportRow.addView(mkSmallBtn("Next") {
            if (currentQueue.isNotEmpty()) { currentIdx = (currentIdx + 1) % currentQueue.size; startCurrentItem() }
        }, LinearLayout.LayoutParams(0, dp(34), 1f))
        bottomGroup.addView(transportRow, LinearLayout.LayoutParams(-1, -2))

        val mediaContainer = FrameLayout(activity).apply {
            setBackgroundColor(Color.BLACK)
            addView(surfaceView, FrameLayout.LayoutParams(-1, -1))
            addView(webView, FrameLayout.LayoutParams(-1, -1))
        }
        root.addView(topGroup, RelativeLayout.LayoutParams(-1, -2).apply { addRule(RelativeLayout.ALIGN_PARENT_TOP) })
        root.addView(bottomGroup, RelativeLayout.LayoutParams(-1, -2).apply { addRule(RelativeLayout.ALIGN_PARENT_BOTTOM) })
        root.addView(mediaContainer, RelativeLayout.LayoutParams(-1, -1).apply {
            addRule(RelativeLayout.BELOW, topGroup.id)
            addRule(RelativeLayout.ABOVE, bottomGroup.id)
        })

        var surfaceHolderRef: SurfaceHolder? = null
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceHolderRef = holder
                if (currentMode == "video") try { activeMp?.setDisplay(holder) } catch (_: Exception) {}
            }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hgt: Int) {}
            override fun surfaceDestroyed(h: SurfaceHolder) { surfaceHolderRef = null }
        })

        fun fmt(ms: Int): String {
            val s = maxOf(0, ms / 1000)
            return String.format("%02d:%02d", s / 60, s % 60)
        }

        startCurrentItem = {
            val rawItem = currentQueue.getOrNull(currentIdx)
            if (rawItem != null) {
                titleTv.text = "Loading: ${rawItem.title}"
                try { activeMp?.stop(); activeMp?.release() } catch (_: Exception) {}
                activeMp = null
                resolveLinkAsync(rawItem.url, currentMode, currentQuality) { resolved ->
                    if (!isOnlineStreamActive) return@resolveLinkAsync
                    currentQueue[currentIdx] = resolved
                    titleTv.text = resolved.title
                    val streamUrl = if (currentMode == "audio") (resolved.directAudioUrl ?: resolved.directVideoUrl)
                    else (resolved.directVideoUrl ?: resolved.directAudioUrl)
                    if (!streamUrl.isNullOrEmpty()) {
                        webView.visibility = View.GONE
                        surfaceView.visibility = if (currentMode == "video") View.VISIBLE else View.GONE
                        try {
                            val mp = MediaPlayer().apply {
                                setAudioAttributes(
                                    AudioAttributes.Builder()
                                        .setUsage(AudioAttributes.USAGE_MEDIA)
                                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                        .build()
                                )
                                setDataSource(streamUrl)
                                if (currentMode == "video" && surfaceHolderRef != null) setDisplay(surfaceHolderRef)
                                setOnPreparedListener { m ->
                                    m.start()
                                    this@OnlineStreamManager.isPlaying = true
                                    playPauseBtn.text = "Pause"
                                    seekBar.max = maxOf(1, m.duration)
                                    endTv.text = fmt(m.duration)
                                    try { m.playbackParams = PlaybackParams().setSpeed(currentSpeed).setPitch(currentPitch) } catch (_: Exception) {}
                                }
                                setOnCompletionListener {
                                    this@OnlineStreamManager.isPlaying = false
                                    if (isRepeat) { it.seekTo(0); it.start(); this@OnlineStreamManager.isPlaying = true }
                                    else if (isAutoPlay && currentQueue.size > 1) {
                                        currentIdx = (currentIdx + 1) % currentQueue.size
                                        startCurrentItem()
                                    } else {
                                        playPauseBtn.text = "Play"
                                    }
                                }
                                setOnErrorListener { _, _, _ ->
                                    surfaceView.visibility = View.GONE
                                    webView.visibility = View.VISIBLE
                                    webView.loadUrl(resolved.url)
                                    true
                                }
                                prepareAsync()
                            }
                            activeMp = mp
                        } catch (_: Exception) {
                            surfaceView.visibility = View.GONE
                            webView.visibility = View.VISIBLE
                            webView.loadUrl(resolved.url)
                        }
                    } else {
                        surfaceView.visibility = View.GONE
                        webView.visibility = View.VISIBLE
                        webView.loadUrl(resolved.url)
                    }
                }
            }
        }

        progressTickRunnable = object : Runnable {
            override fun run() {
                if (!isOnlineStreamActive) return
                try {
                    activeMp?.let { m ->
                        if (m.isPlaying) {
                            val p = m.currentPosition
                            seekBar.progress = p
                            startTv.text = fmt(p)
                        }
                    }
                } catch (_: Exception) {}
                mainHandler.postDelayed(this, 500)
            }
        }
        mainHandler.postDelayed(progressTickRunnable!!, 500)

        d.setOnDismissListener {
            if (!isBgPlay) stopOnlinePlayback()
        }
        d.setContentView(root)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.BLACK))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        }
        d.show()
        startCurrentItem()
    }

    fun stopOnlinePlayback() {
        isOnlineStreamActive = false
        isPlaying = false
        progressTickRunnable?.let { mainHandler.removeCallbacks(it) }
        progressTickRunnable = null
        try { activeMp?.stop(); activeMp?.release() } catch (_: Exception) {}
        activeMp = null
        try { activeWebView?.destroy() } catch (_: Exception) {}
        activeWebView = null
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
}
