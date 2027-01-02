package com.mindtechofficialworld.advancemediaplayer

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import android.graphics.Color
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.text.Editable
import android.text.TextWatcher
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

data class AiProviderDef(
    val id: String,
    val name: String,
    val kind: String, // "gemini" | "openai"
    val baseUrl: String,
    val hint: String,
    val defaultModels: List<String>
)

data class AiChatMessage(
    val role: String, // "user" | "assistant"
    var text: String,
    val providerInfo: String = "",
    val attachments: List<String> = emptyList(),
    val canRetry: Boolean = false,
    val retryPrompt: String = "",
    val retryFiles: List<File> = emptyList(),
    val retryBitmap: Bitmap? = null,
    val isPlaceholder: Boolean = false
)

data class PendingMediaChoice(
    val displayName: String,
    val filePath: String
)

class AiAssistantManager(
    private val activity: Activity,
    private val config: ConfigManager,
    private val player: PlayerController,
    private val dsp: EqualizerDspEngine,
    private val dialogs: DialogsManager,
    private val onlineStream: OnlineStreamManager
) {
    val sp = activity.getSharedPreferences("AiAssistantToolPrefs", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newCachedThreadPool()
    private val audioManager = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    // Bridges to MainActivity
    var onOpenTab: ((String) -> Unit)? = null
    var onOpenSettingsSection: ((String) -> Unit)? = null
    var onOpenFolderByName: ((String) -> Boolean)? = null
    var onPlayMediaByName: ((String, String) -> String)? = null
    var onPlayPendingChoice: ((Int) -> String)? = null
    var onClosePlayer: (() -> Unit)? = null
    var onPlayLastTrack: (() -> String)? = null
    var onToggleFavorite: (() -> String)? = null
    var onClickFocused: (() -> Boolean)? = null
    var onClickButtonByName: ((String) -> Boolean)? = null
    var onOpenBookmarks: (() -> Unit)? = null
    var onOpenPlaylists: (() -> Unit)? = null
    var onOpenFavorites: (() -> Unit)? = null
    var onUpdateBgLivePref: ((Boolean) -> Unit)? = null
    var onGetFileInfo: ((String) -> String)? = null
    var onListFolderFiles: ((String, String) -> String)? = null
    var onCreatePlaylistByName: ((String) -> String)? = null
    var onSetSeekInterval: ((String, Int, String) -> String)? = null

    val pendingMediaChoices = mutableListOf<PendingMediaChoice>()

    // Providers
    val providers = listOf(
        AiProviderDef(
            "gemini", "Google Gemini", "gemini",
            "https://generativelanguage.googleapis.com/v1beta",
            "Free key: aistudio.google.com/apikey",
            listOf("gemini-3.5-flash-lite", "gemini-helium", "gemini-4-hydrogen", "gemini-4-neon", "gemini-3.1-flash-lite", "gemini-4-carbon")
        ),
        AiProviderDef(
            "groq", "Groq", "openai",
            "https://api.groq.com/openai/v1",
            "Free key: console.groq.com/keys",
            listOf("llama-3.1-8b-instant", "llama-3.3-70b-versatile", "meta-llama/llama-4-scout-17b-16e-instruct", "qwen/qwen3-32b", "gemma2-9b-it")
        ),
        AiProviderDef(
            "openrouter", "OpenRouter", "openai",
            "https://openrouter.ai/api/v1",
            "Free key: openrouter.ai/keys. Free models end with :free",
            listOf("meta-llama/llama-3.3-70b-instruct:free", "google/gemma-3-27b-it:free", "deepseek/deepseek-r1-0528:free", "qwen/qwen3-235b-a22b:free")
        ),
        AiProviderDef(
            "openai", "OpenAI (ChatGPT)", "openai",
            "https://api.openai.com/v1",
            "Usually paid: platform.openai.com/api-keys",
            listOf("gpt-4o-mini", "gpt-4.1-mini", "gpt-4o")
        ),
        AiProviderDef(
            "xai", "xAI Grok", "openai",
            "https://api.x.ai/v1",
            "Paid only: console.x.ai",
            listOf("grok-3-mini", "grok-3")
        )
    )

    private val starterPromptsPool = listOf(
        "What can you do for me?",
        "Play my favorite songs",
        "Play my most played track",
        "Set a sleep timer for 30 minutes",
        "Summarize the current track",
        "Explain how Equalizer presets work",
        "Forward 2 minutes in current track",
        "Turn on background play",
        "List my folders and file counts",
        "Open Online Stream",
        "Open Bookmarks",
        "Open Audio tab",
        "Open Video tab",
        "Set playback speed to 1.5x",
        "Set playback speed to normal",
        "How many songs are in my library?",
        "Tell me a quick motivational quote",
        "Help me organize my playlists",
        "Turn off sleep timer",
        "Check my AI API status"
    )

    private val chatMessages = mutableListOf<AiChatMessage>()
    private val pendingAttachments = mutableListOf<File>()
    private val uploadedFileCache = mutableMapOf<String, Pair<String, Long>>() // path -> (uri, ts)
    private val providerCooldownUntil = mutableMapOf<String, Long>()
    private val deadModels = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var cachedFoldersSummary: String = ""
    @Volatile private var cachedFoldersSummaryAtMs: Long = 0L
    @Volatile private var cachedAttachFolders: List<MediaFolderItem> = emptyList()
    @Volatile private var cachedAttachFiles: List<File> = emptyList()
    @Volatile private var cachedAttachAtMs: Long = 0L
    private var activeStatusTv: TextView? = null

    // UI Refs
    private var aiDlg: android.app.Dialog? = null
    private var chatContainer: LinearLayout? = null
    private var chatScroll: ScrollView? = null
    private var inputEt: EditText? = null
    private var sendBtn: Button? = null
    private var stopBtn: Button? = null
    private var isBusy = false
    @Volatile
    private var activeGenToken = 0L
    @Volatile
    private var activeConn: HttpURLConnection? = null
    private var activeWaitIdx = -1
    private var activeRetryPrompt = ""
    private var activeRetryFiles: List<File> = emptyList()
    private var activeRetryBitmap: Bitmap? = null
    private var activeRetryMode = "home"
    private var activeRetryFilePath: String? = null
    private var activeRetryPosMs = 0L
    private var activeRetryIsVideo = false
    private var activeRetryOnlineTitle = ""
    private var activeRetryOnlineUrl = ""
    private var activeRetryOnlineSite = ""

    // Live Mode & Dictation State
    @Volatile
    var isLiveModeActive = false
        private set
    @Volatile
    private var liveGen = 0
    @Volatile
    private var liveMicMuted = false
    @Volatile
    private var liveIsSpeaking = false
    private var liveDlg: android.app.Dialog? = null
    private var liveStatusTv: TextView? = null
    private var liveSpeechRecognizer: SpeechRecognizer? = null
    private var oneShotRecognizer: SpeechRecognizer? = null
    private var dictationRecognizer: SpeechRecognizer? = null
    private var dictationListening = false
    private var bargeThread: Thread? = null

    // TTS
    private var ttsObj: TextToSpeech? = null
    private var ttsReady = false
    private var currentTtsProfile = "cmd"

    // Commands cache
    private var cachedCommandsMap: Map<String, List<String>>? = null

    init {
        initTts("SYSTEM_DEFAULT")
    }

    private fun initTts(enginePkg: String) {
        runCatching { ttsObj?.stop(); ttsObj?.shutdown() }
        val listener = TextToSpeech.OnInitListener { status ->
            ttsReady = (status == TextToSpeech.SUCCESS)
        }
        ttsObj = if (enginePkg == "SYSTEM_DEFAULT" || enginePkg.isEmpty()) {
            TextToSpeech(activity, listener)
        } else {
            TextToSpeech(activity, listener, enginePkg)
        }
    }

    fun speak(text: String, profile: String = "cmd", onDone: (() -> Unit)? = null) {
        val clean = cleanForSpeech(text, sp.getBoolean("tts_read_emoji", false))
        if (clean.isBlank()) {
            onDone?.invoke()
            return
        }
        currentTtsProfile = profile
        if (!ttsReady || ttsObj == null) {
            onDone?.invoke()
            return
        }
        val spd = sp.getInt("tts_prof_${profile}_speed", 100) / 100f
        val ptc = sp.getInt("tts_prof_${profile}_pitch", 100) / 100f
        val ch = sp.getString("tts_prof_${profile}_channel", "media") ?: "media"
        val streamType = when (ch) {
            "ringtone" -> AudioManager.STREAM_RING
            "accessibility" -> 10
            "alarm" -> AudioManager.STREAM_ALARM
            else -> AudioManager.STREAM_MUSIC
        }

        ttsObj?.setSpeechRate(spd.coerceIn(0.5f, 2.0f))
        ttsObj?.setPitch(ptc.coerceIn(0.5f, 2.0f))

        val langCode = sp.getString("lang_code", "auto") ?: "auto"
        if (langCode != "auto") {
            runCatching { ttsObj?.language = Locale.forLanguageTag(langCode) }
        }

        if (config.isAudioDuckingEnabled()) {
            player.notifySpeechDucking(4500L)
        }

        val chunks = splitSpeechChunks(clean, 600)
        val params = Bundle().apply {
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, streamType)
        }
        chunks.forEachIndexed { idx, chunk ->
            val mode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            ttsObj?.speak(chunk, mode, params, "amp_tts_$idx")
        }

        val poll = object : Runnable {
            override fun run() {
                if (ttsObj?.isSpeaking == true) {
                    if (config.isAudioDuckingEnabled()) player.notifySpeechDucking(2500L)
                    handler.postDelayed(this, if (profile == "live") 130L else 260L)
                } else {
                    player.clearSpeechDucking()
                    onDone?.invoke()
                }
            }
        }
        handler.postDelayed(poll, 240L)
    }

    fun stopSpeaking() {
        runCatching { ttsObj?.stop() }
        liveIsSpeaking = false
        player.clearSpeechDucking()
    }

    private fun cleanForSpeech(raw: String, readEmoji: Boolean): String {
        var s = raw
            .replace(Regex("\\[\\[PLAYER_CMD\\]\\].*?\\[\\[/PLAYER_CMD\\]\\]", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("\\[\\[MEDIA_CMD\\]\\].*?\\[\\[/MEDIA_CMD\\]\\]", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("[*_`#>]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (!readEmoji) {
            s = s.replace(Regex("[\\uD83C-\\uDBFF\\uDC00-\\uDFFF]+"), "").trim()
        }
        return s
    }

    private fun splitSpeechChunks(text: String, maxChars: Int): List<String> {
        if (text.length <= maxChars) return listOf(text)
        val out = mutableListOf<String>()
        var idx = 0
        while (idx < text.length) {
            val end = (idx + maxChars).coerceAtMost(text.length)
            out.add(text.substring(idx, end))
            idx = end
        }
        return out
    }

    // --- Commands.txt & Local Personal Command Engine ---
    fun getCommandsMap(): Map<String, List<String>> {
        cachedCommandsMap?.let { return it }
        val map = mutableMapOf<String, MutableList<String>>()
        runCatching {
            activity.assets.open("commands.txt").bufferedReader().useLines { lines ->
                lines.forEach { raw ->
                    val line = raw.trim()
                    if (line.isNotEmpty() && !line.startsWith("#")) {
                        val pipe = line.indexOf('|')
                        if (pipe > 0) {
                            val key = line.substring(0, pipe).trim()
                            val phrases = line.substring(pipe + 1).split(",")
                                .map { it.trim().lowercase() }
                                .filter { it.isNotEmpty() }
                            if (phrases.isNotEmpty()) map[key] = phrases.toMutableList()
                        }
                    }
                }
            }
        }
        if (map.isEmpty()) {
            map["play"] = mutableListOf("play", "resume", "प्ले", "चलाओ")
            map["pause"] = mutableListOf("pause", "stop", "पॉज़", "रोको")
            map["next"] = mutableListOf("next", "अगला")
            map["previous"] = mutableListOf("previous", "prev", "पिछला")
            map["rewind"] = mutableListOf("rewind", "पीछे")
            map["forward"] = mutableListOf("forward", "आगे")
            map["end_live"] = mutableListOf("live end", "end live", "stop live", "लाइव बंद")
            map["delete_refuse"] = mutableListOf("delete", "डिलीट", "मिटाओ")
        }
        cachedCommandsMap = map
        return map
    }

    private fun normalizeHindiDigits(s: String): String {
        val map = mapOf('०' to '0', '१' to '1', '२' to '2', '३' to '3', '४' to '4', '५' to '5', '६' to '6', '७' to '7', '८' to '8', '९' to '9')
        val sb = StringBuilder()
        for (c in s) sb.append(map[c] ?: c)
        return sb.toString()
    }

    fun parseDurationSec(rawInput: String): Int {
        val s = normalizeHindiDigits(rawInput.lowercase())
        if (s.contains("आधा घंट") || s.contains("आधे घंट") || s.contains("half hour")) return 1800
        if (s.contains("डेढ़ घंट") || s.contains("dedh ghant")) return 5400
        if (s.contains("ढाई घंट") || s.contains("dhai ghant")) return 9000

        val wordNums = mapOf(
            "एक" to 1, "दो" to 2, "तीन" to 3, "चार" to 4, "पांच" to 5, "पाँच" to 5,
            "छह" to 6, "सात" to 7, "आठ" to 8, "नौ" to 9, "दस" to 10,
            "पंद्रह" to 15, "बीस" to 20, "तीस" to 30, "पैंतालीस" to 45, "साठ" to 60,
            "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
            "ten" to 10, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty five" to 45, "sixty" to 60,
            "ek" to 1, "do" to 2, "teen" to 3, "char" to 4, "paanch" to 5, "das" to 10, "bees" to 20, "tees" to 30
        )
        var text = s
        for ((w, n) in wordNums) {
            text = text.replace(w, " $n ")
        }

        var totalSec = 0
        val hrRegex = Regex("(\\d+)\\s*(?:hours?|hrs?|h|घंटा|घंटे|घंटों|ghanta|ghante)")
        val minRegex = Regex("(\\d+)\\s*(?:minutes?|mins?|m|मिनट|मिनेट|minat)")
        val secRegex = Regex("(\\d+)\\s*(?:seconds?|secs?|s|सेकंड|सेकण्ड|sekand)")

        hrRegex.findAll(text).forEach { totalSec += (it.groupValues[1].toIntOrNull() ?: 0) * 3600 }
        minRegex.findAll(text).forEach { totalSec += (it.groupValues[1].toIntOrNull() ?: 0) * 60 }
        secRegex.findAll(text).forEach { totalSec += (it.groupValues[1].toIntOrNull() ?: 0) }
        return totalSec
    }

    fun tryAnswerApiCreditQuestion(q: String): String? {
        val low = q.lowercase()
        val asksCredit = low.contains("credit") || low.contains("token") || low.contains("api usage") ||
            low.contains("api status") || low.contains("क्रेडिट") || low.contains("टोकन")
        if (!asksCredit) return null
        val sb = StringBuilder("API Usage Status:\n")
        var anyKey = false
        for (p in providers) {
            val k = sp.getString("key_${p.id}", "") ?: ""
            if (k.isNotEmpty()) {
                anyKey = true
                val reqs = sp.getInt("ai_total_req_${p.id}", 0)
                val toks = sp.getLong("ai_total_tok_${p.id}", 0L)
                sb.append("${p.name}: $reqs requests, $toks tokens\n")
            }
        }
        return if (anyKey) sb.toString().trim() else "No API keys configured."
    }

    private fun applyDspChangeFromAi() {
        dsp.state.enabled = true
        dsp.saveDspState()
        val sid = if (onlineStream.isOnlineStreamActive) 0 else (player.mediaPlayer?.audioSessionId ?: 0)
        dsp.applyAudioFxToSession(sid)
        dsp.applyRateToActiveTarget()
        if (!onlineStream.isOnlineStreamActive && player.isPlaying && player.currentSoundFilePath != null) {
            val needEngine = dsp.computeReverbPlan() != null
            if (needEngine != dsp.isEngineMode) {
                dsp.syncEngineState(player.currentSoundFilePath, player.currentPosition.toLong(), true)
            }
        }
    }

    fun tryExecuteLocalPersonalCommand(rawInput: String, allowButtonMatch: Boolean = true): String? {
        val cmdMap = getCommandsMap()
        val low = normalizeHindiDigits(rawInput.lowercase().trim())
        if (low.isEmpty()) return null

        fun matches(key: String): Boolean {
            val phrases = cmdMap[key] ?: return false
            return phrases.any { low.contains(it) }
        }

        // Strict delete refusal (always enforced regardless of mode)
        val wantsDeleteVerb = matches("delete_refuse") ||
            Regex("\\b(delete|erase|unlink|wipe|destroy|remove)\\b|डिलीट|मिटा|हटा दो|खत्म कर").containsMatchIn(low)
        val isBenignNonFileDelete = low.contains("bookmark") || low.contains("effect") ||
            low.contains("preset") || low.contains("favorite") || low.contains("favourite") ||
            low.contains("history") || low.contains("sleep timer") || low.contains("इफेक्ट") || low.contains("बुकमार्क")
        if (wantsDeleteVerb && !isBenignNonFileDelete) {
            return "I cannot delete any file or folder."
        }

        // Respect Personal Assistant toggle for non-safety actions
        if (!sp.getBoolean("personal_assistant", true)) return null

        // Capability guard or open-ended explanatory questions -> let cloud AI answer naturally
        if (low.contains("सकते हो") || low.contains("can you ") || low.contains("kya tum ") ||
            low.contains("explain") || low.contains("summarize") || low.contains("transcribe") ||
            low.contains("samjhao") || low.contains("describe")) {
            return null
        }

        // Multi-clause chained instructions -> route to LLM multi-command planner unless simple
        val isMultiClause = low.contains(" and ") || low.contains(" then ") || low.contains(" aur ") ||
            low.contains(" और ") || low.contains(" फिर ") || low.contains(" भी ")
        if (isMultiClause) return null

        // Pending media choice disambiguation
        if (pendingMediaChoices.isNotEmpty()) {
            if (low == "no" || low == "nope" || low.contains("cancel") || low.contains("कैंसल") || low.contains("रद्द") || low.contains("नहीं") || low.contains("होइन") || low.contains("मत")) {
                pendingMediaChoices.clear()
                return "Cancelled selection."
            }
            val idxWords = mapOf(
                "1" to 1, "one" to 1, "first" to 1, "एक" to 1, "पहला" to 1, "हाँ" to 1, "हा" to 1, "हां" to 1, "हांजी" to 1, "yes" to 1, "ok" to 1, "okay" to 1, "जी" to 1, "हो" to 1,
                "2" to 2, "two" to 2, "second" to 2, "दो" to 2, "दूसरा" to 2,
                "3" to 3, "three" to 3, "third" to 3, "तीन" to 3, "तीसरा" to 3,
                "4" to 4, "four" to 4, "चार" to 4, "5" to 5, "five" to 5, "पांच" to 5
            )
            for ((w, i) in idxWords) {
                if (low == w || low.contains("$w नंबर") || low.contains("number $w")) {
                    return onPlayPendingChoice?.invoke(i) ?: "Playing choice $i"
                }
            }
            if (pendingMediaChoices.size == 1) {
                val affirm = listOf("हाँ", "हां", "हांजी", "हो", "बजा", "चला", "लगा", "प्ले", "yes", "yeah", "yep", "sure", "ok", "okay", "play it", "play kar", "chala do", "baja", "thik")
                if (affirm.any { low.contains(it) }) {
                    return onPlayPendingChoice?.invoke(1) ?: "Playing..."
                }
            }
        }

        // End live mode
        if (matches("end_live")) {
            stopLiveMode(false)
            return "Live Mode OFF"
        }

        val isSettingsTarget = low.contains("setting") || low.contains("सेटिंग")
        val sec = parseDurationSec(low)

        // Sleep timer
        if (matches("sleep_timer")) {
            val isOff = low.contains("off") || low.contains("बंद") || low.contains("cancel") || low.contains("band")
            if (isOff) {
                if (isSettingsTarget) player.setGlobalSleepTimer(0) else player.cancelCurrentTrackSleepTimer()
                return "Sleep timer turned off."
            }
            if (sec > 0) {
                player.setCustomSleepTimerSeconds(sec, isSettingsTarget)
                return "Sleep timer set for ${sec} seconds."
            }
        }

        // Rewind / Forward
        if (matches("rewind")) {
            if (isSettingsTarget && sec > 0) {
                val mins = maxOf(1, sec / 60)
                if (sec >= 60) config.saveRewindConfig(mins, "minutes") else config.saveRewindConfig(sec, "seconds")
                player.updateSeekButtonsLabels()
                return "Settings rewind interval updated."
            }
            if (sec > 0) {
                if (onlineStream.isOnlineStreamActive) onlineStream.seekBy(-sec * 1000) else player.seekToPosition(player.currentPosition - sec * 1000)
                return "Rewound $sec seconds."
            }
            if (onlineStream.isOnlineStreamActive) onlineStream.seekBy(-config.getRewindIntervalMs().toInt()) else player.rewind10Seconds()
            return "Rewound."
        }
        if (matches("forward")) {
            if (isSettingsTarget && sec > 0) {
                val mins = maxOf(1, sec / 60)
                if (sec >= 60) config.saveForwardConfig(mins, "minutes") else config.saveForwardConfig(sec, "seconds")
                player.updateSeekButtonsLabels()
                return "Settings forward interval updated."
            }
            if (sec > 0) {
                if (onlineStream.isOnlineStreamActive) onlineStream.seekBy(sec * 1000) else player.seekToPosition(player.currentPosition + sec * 1000)
                return "Forwarded $sec seconds."
            }
            if (onlineStream.isOnlineStreamActive) onlineStream.seekBy(config.getForwardIntervalMs().toInt()) else player.fastForward10Seconds()
            return "Forwarded."
        }

        // Close player
        if (matches("close_player")) {
            if (onlineStream.isOnlineStreamActive) onlineStream.closeOnlinePlayer() else onClosePlayer?.invoke()
            return "Player closed."
        }

        // Bookmarks / Favorites / Playlists shortcuts (keep AI dialog open underneath!)
        val wantsOpen = low.contains("open") || low.contains("khol") || low.contains("खोल") || low.contains("dikha") || low.contains("दिखा") || low.contains("show") || low.contains("जाओ")
        if (wantsOpen && (low.contains("bookmark") || low.contains("बुकमार्क"))) {
            onOpenBookmarks?.invoke()
            return "Opened Bookmarks."
        }
        if (wantsOpen && (low.contains("favorite") || low.contains("favourite") || low.contains("फेवरेट"))) {
            onOpenFavorites?.invoke()
            return "Opened Favorites."
        }
        if (wantsOpen && (low.contains("playlist") || low.contains("प्लेलिस्ट"))) {
            onOpenPlaylists?.invoke()
            return "Opened Playlists."
        }

        // Create playlist
        if ((low.contains("create") || low.contains("make") || low.contains("new") || low.contains("बना") || low.contains("bana")) &&
            (low.contains("playlist") || low.contains("प्लेलिस्ट"))) {
            val plName = rawInput.replace(Regex("(?i)(create|make|new|a|playlist|name|called|named|नई|प्लेलिस्ट|बनाओ|बना दो|का|नाम)"), " ")
                .replace(Regex("\\s+"), " ").trim()
            if (plName.isNotEmpty()) {
                return onCreatePlaylistByName?.invoke(plName) ?: "Created playlist $plName."
            }
        }

        // Open Settings screen or specific section
        if (matches("open_settings") || (wantsOpen && isSettingsTarget)) {
            val section = when {
                low.contains("equalizer") || low.contains("इक्वलाइ") -> "equalizer"
                low.contains("gesture") || low.contains("जेस्चर") -> "gestures"
                low.contains("library") || low.contains("लाइब्रेरी") -> "library"
                low.contains("navigation") || low.contains("नेविगेशन") -> "navigation"
                low.contains("update") || low.contains("अपडेट") -> "updates"
                low.contains("backup") || low.contains("restore") || low.contains("बैकअप") -> "backup"
                low.contains("permission") || low.contains("परमिशन") -> "permissions"
                low.contains("about") -> "about"
                low.contains("ai") || low.contains("एआई") -> "ai"
                else -> "playback"
            }
            aiDlg?.dismiss()
            onOpenSettingsSection?.invoke(section)
            return "Opened $section settings."
        }

        // Open Folder by name
        if (wantsOpen && (low.contains("folder") || low.contains("फोल्डर"))) {
            val allFolders = config.scanAllDeviceMediaFolders("all", false)
            val matchedFolder = allFolders.firstOrNull { low.contains(it.name.lowercase(Locale.US)) }
            if (matchedFolder != null && onOpenFolderByName?.invoke(matchedFolder.name) == true) {
                aiDlg?.dismiss()
                return "Opened folder ${matchedFolder.name}."
            }
        }

        // Open Tab
        if (matches("open_tab")) {
            val tab = when {
                low.contains("audio") || low.contains("ऑडियो") -> "audio"
                low.contains("video") || low.contains("वीडियो") -> "video"
                low.contains("setting") || low.contains("सेटिंग") -> "settings"
                low.contains("favorite") || low.contains("favourite") || low.contains("फेवरेट") -> "favorites"
                low.contains("bookmark") || low.contains("बुकमार्क") -> "bookmarks"
                low.contains("playlist") || low.contains("प्लेलिस्ट") -> "playlists"
                low.contains("online") || low.contains("ऑनलाइन") -> "online_stream"
                else -> "home"
            }
            aiDlg?.dismiss()
            onOpenTab?.invoke(tab)
            return "Opened $tab."
        }

        // Check file info / details / current track
        val wantsFileCheck = low.contains("file info") || low.contains("file details") ||
            low.contains("check file") || low.contains("check video") || low.contains("check audio") ||
            low.contains("video details") || low.contains("audio details") || low.contains("file size") ||
            low.contains("फाइल का नाम") || low.contains("वीडियो का नाम") || low.contains("फाइल डिटेल") ||
            low.contains("kitne mb") || low.contains("कितने एमबी") ||
            ((low.contains("check") || low.contains("batao") || low.contains("बताओ")) &&
                (low.contains("name") || low.contains("naam") || low.contains("नाम") || low.contains("size") || low.contains("साइज")))
        if (wantsFileCheck) {
            val queryClean = rawInput.replace(Regex("(?i)(check|file|video|audio|info|details|name|size|of|the|this|my|ka|ki|ke|batao|karo|फाइल|वीडियो|ऑडियो|का|की|के|नाम|साइज|चेक|बताओ|करो|डिटेल)"), " ")
                .replace(Regex("\\s+"), " ").trim()
            val info = onGetFileInfo?.invoke(queryClean)
            if (!info.isNullOrBlank()) return info
        }

        if (matches("play_last_track")) return onPlayLastTrack?.invoke() ?: "Playing last track."
        if (matches("current_file")) {
            val p = player.currentSoundFilePath
            return if (p != null) {
                val f = File(p)
                val mb = String.format(Locale.US, "%.2f MB", f.length() / (1024.0 * 1024.0))
                "Currently ${if (player.isPlaying) "playing" else "paused"}: ${f.name} ($mb, ${player.formatTime(player.currentPosition)} / ${player.formatTime(player.totalDuration)})"
            } else "No track is active."
        }
        if (matches("next")) { if (onlineStream.isOnlineStreamActive) onlineStream.playNext() else player.playNextTrack(); return "Next track." }
        if (matches("previous")) { if (onlineStream.isOnlineStreamActive) onlineStream.playPrev() else player.playPreviousTrack(); return "Previous track." }
        if (matches("pause")) {
            if (onlineStream.isOnlineStreamActive) onlineStream.togglePlayPause()
            else if (player.isPlaying) player.stopPauseButtonClicked(true)
            return "Paused."
        }
        if (matches("bg_play")) {
            val on = player.togglePlayerBackgroundPlay()
            return "Background Play ${if (on) "ON" else "OFF"}"
        }
        if (matches("auto_play")) {
            val on = player.toggleSessionAutoPlay()
            return "Auto Play ${if (on) "ON" else "OFF"}"
        }
        if (matches("repeat")) {
            val on = player.toggleRepeatMode()
            return "Repeat ${if (on) "ON" else "OFF"}"
        }
        if (matches("shuffle")) {
            val on = player.toggleShuffleMode()
            return "Shuffle ${if (on) "ON" else "OFF"}"
        }
        val wantsPlayKeyword = low.contains("play") || low.contains("chala") || low.contains("baja") ||
            low.contains("suna") || low.contains("चला") || low.contains("बजा") || low.contains("सुना")
        val hasFavOrMostKeyword = low.contains("most played") || low.contains("favorite song") ||
            low.contains("favourite song") || low.contains("favorite track") || low.contains("favourite track") ||
            low.contains("favorite audio") || low.contains("favourite audio") || low.contains("favorite video") ||
            low.contains("favourite video") || low.contains("favorite music") || low.contains("sabse jyada") ||
            low.contains("सबसे ज्यादा") || low.contains("सब से ज्यादा") ||
            ((low.contains("फेवरेट") || low.contains("favorite") || low.contains("favourite")) &&
                (wantsPlayKeyword || low.contains("song") || low.contains("track") || low.contains("music") ||
                    low.contains("audio") || low.contains("video") || low.contains("गाना") || low.contains("ऑडियो") || low.contains("वीडियो")))

        if (hasFavOrMostKeyword && !wantsOpen) {
            val mType = when {
                (low.contains("video") || low.contains("वीडियो")) && !low.contains("audio") && !low.contains("song") && !low.contains("गाना") -> "video"
                (low.contains("audio") || low.contains("ऑडियो")) && !low.contains("video") && !low.contains("वीडियो") -> "audio"
                else -> "all"
            }
            val ranked = config.getRankedMostPlayedTracks(mType)
            val target = ranked.firstOrNull()
            if (target != null) {
                player.playbackQueueItems.clear()
                ranked.forEach { p -> player.playbackQueueItems.add(TrackQueueItem(File(p).name, p, "most_played")) }
                player.playSound(target, 0)
                return "Playing most played: ${File(target).name}."
            }
            return "No audio or video file found to play."
        }
        if (matches("favorite") && !hasFavOrMostKeyword) return onToggleFavorite?.invoke() ?: "Favorite toggled."
        if (matches("orientation")) { player.toggleVideoOrientation(); return "Orientation changed." }
        if (matches("equalizer") && wantsOpen) { dsp.showEqualizerDialog(if (onlineStream.isOnlineStreamActive) "online" else "player"); return "Opened Equalizer." }
        if (matches("reset_equalizer")) { dsp.resetAll(); return "Equalizer reset." }
        if (matches("ab_loop")) { player.toggleLoopMode(); return "Loop toggled." }
        if (matches("click_focused")) {
            if (onClickFocused?.invoke() == true) return "Clicked focused item."
        }

        // Quick Setting toggles (Ducking, Background Play, Fade, Keep Screen On, Mute Video, Gestures, Mini Player)
        val hasToggleVerb = low.contains(" on") || low.contains(" off") || low.contains("enable") || low.contains("disable") ||
            low.contains("turn on") || low.contains("turn off") || low.contains("band") || low.contains("chalu") ||
            low.contains("बंद") || low.contains("चालू") || low.contains("ऑन") || low.contains("ऑफ")
        if (hasToggleVerb) {
            val turnOn = !(low.contains("off") || low.contains("disable") || low.contains("band") || low.contains("बंद") || low.contains("ऑफ"))
            when {
                low.contains("ducking") || low.contains("डकिंग") -> {
                    config.setAudioDuckingEnabled(turnOn)
                    player.updateDuckingState()
                    return "Audio Ducking ${if (turnOn) "ON" else "OFF"}."
                }
                low.contains("background") || low.contains("bg play") || low.contains("बैकग्राउंड") -> {
                    config.sp.edit().putBoolean("bg_play_enabled", turnOn).apply()
                    return "Background Play ${if (turnOn) "ON" else "OFF"}."
                }
                low.contains("fade") || low.contains("फेड") -> {
                    config.setFadeInOutEnabled(turnOn)
                    return "Fade In/Out ${if (turnOn) "ON" else "OFF"}."
                }
                low.contains("keep screen") || low.contains("स्क्रीन ऑन") -> {
                    config.setVideoKeepScreenOnEnabled(turnOn)
                    return "Keep Screen On ${if (turnOn) "ON" else "OFF"}."
                }
                low.contains("mute") || low.contains("म्यूट") -> {
                    config.setVideoMuteOnStartEnabled(turnOn)
                    return "Mute Video on Start ${if (turnOn) "ON" else "OFF"}."
                }
                low.contains("gesture") || low.contains("जेस्चर") -> {
                    config.sp.edit().putBoolean("gesture_controls_enabled", turnOn).apply()
                    return "Gesture Controls ${if (turnOn) "ON" else "OFF"}."
                }
                low.contains("mini player") || low.contains("मिनी प्लेयर") -> {
                    config.sp.edit().putBoolean("mini_player_enabled", turnOn).apply()
                    return "Mini Player ${if (turnOn) "ON" else "OFF"}."
                }
            }
        }

        // Quick Speed / Pitch command
        if ((low.contains("speed") || low.contains("स्पीड")) && (low.contains("normal") || low.contains("नॉर्मल") || low.contains("reset") || Regex("\\d+(\\.\\d+)?").containsMatchIn(low))) {
            val spd = if (low.contains("normal") || low.contains("नॉर्मल") || low.contains("reset")) 1.0f
            else Regex("(\\d+(?:\\.\\d+)?)").find(low)?.groupValues?.getOrNull(1)?.toFloatOrNull()?.coerceIn(0.25f, 3.0f) ?: 1.0f
            player.applyPlaybackSpeed(spd)
            return "Playback speed set to ${String.format(Locale.US, "%.2fx", spd)}."
        }
        if ((low.contains("pitch") || low.contains("पिच")) && (low.contains("normal") || low.contains("नॉर्मल") || low.contains("reset") || Regex("\\d+(\\.\\d+)?").containsMatchIn(low))) {
            val ptc = if (low.contains("normal") || low.contains("नॉर्मल") || low.contains("reset")) 1.0f
            else Regex("(\\d+(?:\\.\\d+)?)").find(low)?.groupValues?.getOrNull(1)?.toFloatOrNull()?.coerceIn(0.25f, 3.0f) ?: 1.0f
            player.playbackPitch = ptc
            dsp.applyRateToActiveTarget()
            player.updateSpeedAndPitchButtonText()
            return "Pitch set to ${String.format(Locale.US, "%.2fx", ptc)}."
        }

        // Quick EQ preset / Audio Effect / Voice preset application
        val wantsFxCmd = low.contains("effect") || low.contains("equalizer") || low.contains("eq") ||
            low.contains("voice") || low.contains("लगाओ") || low.contains("लगा दो") || low.contains("lagao") ||
            low.contains("apply") || low.contains("इफेक्ट") || low.contains("आवाज")
        if (wantsFxCmd) {
            val matchedFx = dsp.audioEffects.firstOrNull { low.contains(it.label.lowercase(Locale.US)) || low.contains(it.id.lowercase(Locale.US).replace("_", " ")) }
            if (matchedFx != null) {
                if (!dsp.state.effects.contains(matchedFx.id)) dsp.state.effects.add(matchedFx.id)
                applyDspChangeFromAi()
                return "Applied ${matchedFx.label} effect."
            }
            val matchedEq = dsp.eqPresets.firstOrNull { it.name.lowercase(Locale.US) != "normal" && low.contains(it.name.lowercase(Locale.US)) }
            if (matchedEq != null) {
                dsp.state.eqPreset = matchedEq.name
                dsp.state.bands = matchedEq.bands.copyOf()
                applyDspChangeFromAi()
                return "Equalizer preset set to ${matchedEq.name}."
            }
            val matchedVc = dsp.voicePresets.firstOrNull { it.id != "normal" && low.contains(it.label.lowercase(Locale.US)) }
            if (matchedVc != null) {
                dsp.state.voiceId = matchedVc.id
                applyDspChangeFromAi()
                return "Voice preset set to ${matchedVc.label}."
            }
        }

        // Smart folder count, list, ordinal track query & playback (English + Hindi/Hinglish)
        if (low.contains("list my folders") || low.contains("how many songs") || low.contains("how many videos") || low.contains("kitni video") || low.contains("kitne gane") || low.contains("कितनी वीडियो") || low.contains("कितने गाने") || low.contains("folder") || low.contains("फोल्डर")) {
            val allFolders = config.scanAllDeviceMediaFolders("all", false)
            if (low.contains("list my folders") || (low.contains("how many songs") && !low.contains("folder"))) {
                val total = allFolders.sumOf { it.count }
                val summary = allFolders.take(12).joinToString(", ") { "${it.name} (${it.count})" }
                return "Total $total media files across ${allFolders.size} folders: $summary"
            }
            val matchedFolder = allFolders.firstOrNull { low.contains(it.name.lowercase(Locale.US)) }
            if (matchedFolder != null) {
                val files = File(matchedFolder.path).listFiles()?.filter { it.isFile && config.getMediaTypeByExt(it.name) != null }?.sortedBy { it.name.lowercase(Locale.US) } ?: emptyList()
                val wantCount = low.contains("how many") || low.contains("count") || low.contains("kitni") || low.contains("kitne") || low.contains("कितनी") || low.contains("कितने")
                if (wantCount) {
                    val vCnt = files.count { config.getMediaTypeByExt(it.name) == "video" }
                    val aCnt = files.count { config.getMediaTypeByExt(it.name) == "audio" }
                    return "${matchedFolder.name} has ${files.size} media files ($vCnt videos, $aCnt audio)."
                }
                val ordinalIdx = when {
                    low.contains("first") || low.contains("1st") || low.contains("pehli") || low.contains("pehla") || low.contains("पहली") || low.contains("पहला") -> 0
                    low.contains("second") || low.contains("2nd") || low.contains("dusri") || low.contains("dusra") || low.contains("दूसरी") || low.contains("दूसरा") -> 1
                    low.contains("third") || low.contains("3rd") || low.contains("tisri") || low.contains("तीसरी") -> 2
                    low.contains("last") || low.contains("aakhri") || low.contains("आखिरी") -> (files.size - 1).coerceAtLeast(0)
                    else -> Regex("\\b(\\d+)\\s*(?:st|nd|rd|th|number|no|नंबर)?\\b").find(low)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { it - 1 }
                }
                if (ordinalIdx != null && ordinalIdx in files.indices) {
                    val f = files[ordinalIdx]
                    val wantPlay = low.contains("play") || low.contains("chala") || low.contains("baja") || low.contains("चला") || low.contains("बजा")
                    if (wantPlay) {
                        player.playbackQueueItems.clear()
                        files.forEach { player.playbackQueueItems.add(TrackQueueItem(it.name, it.absolutePath, "folder")) }
                        player.playSound(f.absolutePath, 0)
                        return "Playing #${ordinalIdx + 1} from ${matchedFolder.name}: ${f.name}."
                    }
                    return "Track #${ordinalIdx + 1} in ${matchedFolder.name} is ${f.name}."
                }
                val listRes = onListFolderFiles?.invoke(matchedFolder.name, "all")
                if (!listRes.isNullOrBlank()) return listRes
            }
        }

        // Play media by name (guarded against questions/settings/rename/move)
        val isNonPlayIntent = low.contains("?") || low.contains("rename") || low.contains("move") ||
            low.contains("setting") || low.contains("equalizer") || low.contains("ducking") ||
            low.contains("folder") || low.contains("check") || low.contains("name") ||
            low.contains("size") || low.contains("kitn") || low.contains("kya") || low.contains("kaun")
        if (!isNonPlayIntent && matches("play")) {
            val cleaned = low
                .replace(Regex("(play|चलाओ|चला दो|बजाओ|सुनाओ|प्ले करो|प्ले|song|गाना|वीडियो|video|audio|ऑडियो|please|भाई)"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (cleaned.length >= 2) {
                return onPlayMediaByName?.invoke(cleaned, "all")
            }
            if (!player.isPlaying && player.currentSoundFilePath != null) {
                player.stopPauseButtonClicked(true)
                return "Playing."
            }
        }

        if (allowButtonMatch && onClickButtonByName?.invoke(low) == true) {
            return "Clicked button."
        }
        return null
    }

    // --- Cloud LLM Calls ---
    private fun getActiveApiKey(pid: String): String {
        if (sp.getBoolean("key_disabled_$pid", false)) return ""
        return sp.getString("key_$pid", "") ?: ""
    }

    private fun isNonChatModel(id: String): Boolean {
        val low = id.lowercase(Locale.US)
        val blocked = listOf(
            "imagen", "veo", "image", "video", "music", "lyria", "song", "audio",
            "voice", "tts", "orpheus", "whisper", "transcribe", "speech", "realtime",
            "nano", "banana", "omni", "embedding", "embed", "rerank", "moderation",
            "guard", "safeguard", "prompt-guard", "playai", "dall-e", "sora", "aqa",
            "robotics", "computer-use", "compound", "1.0", "1.5",
            "gemini-2.5", "gemini-2.0", "gemini-1.", "gemini-4-argon"
        )
        return blocked.any { low.contains(it) }
    }

    private fun getAvailableModelsForProvider(prov: AiProviderDef): List<String> {
        val cached = sp.getString("cached_models_${prov.id}", "") ?: ""
        val parsed = cached.split(",").map { it.trim() }.filter { it.isNotEmpty() && !isNonChatModel(it) }
        val merged = (parsed + prov.defaultModels).filter { !isNonChatModel(it) }.distinct()
        return if (merged.isNotEmpty()) merged else prov.defaultModels
    }

    private fun fetchLiveModelsForProvider(prov: AiProviderDef): List<String> {
        val key = getActiveApiKey(prov.id)
        if (key.isEmpty()) return prov.defaultModels
        return runCatching {
            val url = if (prov.kind == "gemini") {
                URL("${prov.baseUrl}/models?key=$key")
            } else {
                URL("${prov.baseUrl}/models")
            }
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 12_000
                if (prov.kind != "gemini") {
                    setRequestProperty("Authorization", "Bearer $key")
                    if (prov.id == "openrouter") setRequestProperty("X-Title", "AI Assistant")
                }
            }
            if (conn.responseCode !in 200..299) return@runCatching prov.defaultModels
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(text)
            val list = mutableListOf<String>()
            if (prov.kind == "gemini") {
                val arr = json.optJSONArray("models") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("name").removePrefix("models/")
                    val methods = obj.optJSONArray("supportedGenerationMethods")?.toString() ?: ""
                    if (!methods.contains("generateContent")) continue
                    if (isNonChatModel(id)) continue
                    list.add(id)
                }
                list.sortByDescending {
                    val l = it.lowercase(Locale.US)
                    when {
                        l == "gemini-3.5-flash-lite" -> 145
                        l == "gemini-helium" -> 140
                        l == "gemini-4-hydrogen" -> 135
                        l.contains("helium") -> 132
                        l.contains("hydrogen") -> 130
                        l.contains("3.5-flash-lite") || l.contains("3.1-flash-lite") -> 128
                        l.contains("neon") -> 125
                        l.contains("gemini-3") -> 120
                        l.contains("carbon") -> 110
                        l.contains("gemma") -> 40
                        else -> 50
                    }
                }
            } else {
                val arr = json.optJSONArray("data") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id")
                    if (id.isEmpty() || isNonChatModel(id)) continue
                    if (prov.id == "openrouter") {
                        val pricing = obj.optJSONObject("pricing")
                        val isFree = id.lowercase(Locale.US).endsWith(":free") ||
                            (pricing?.optString("prompt") == "0" && pricing.optString("completion") == "0")
                        if (!isFree) continue
                    }
                    list.add(id)
                }
                list.sortByDescending {
                    val l = it.lowercase(Locale.US)
                    when {
                        l.contains("llama-3.1-8b") -> 115
                        l.contains("llama-3.3-70b") -> 110
                        l.contains("llama-4") -> 100
                        l.contains("qwen") -> 90
                        l.contains("deepseek") -> 85
                        else -> 50
                    }
                }
            }
            if (list.isNotEmpty()) {
                val finalList = list.distinct().take(40)
                sp.edit().putString("cached_models_${prov.id}", finalList.joinToString(",")).apply()
                finalList
            } else prov.defaultModels
        }.getOrDefault(prov.defaultModels)
    }

    private fun callLlmSync(
        prompt: String,
        systemPrompt: String,
        history: List<AiChatMessage>,
        attachFiles: List<File> = emptyList(),
        extraBitmap: Bitmap? = null,
        reqToken: Long = activeGenToken,
        onUploadComplete: (() -> Unit)? = null,
        onModelTrying: ((String, String) -> Unit)? = null
    ): Triple<Boolean, String, String> {
        val enabled = providers.filter { getActiveApiKey(it.id).isNotEmpty() }
        if (enabled.isEmpty()) {
            return Triple(false, "No API key configured. Open Settings -> API Keys to add a free Gemini or Groq key.", "")
        }

        val hasMedia = attachFiles.isNotEmpty() || extraBitmap != null
        val eligibleProviders = if (hasMedia) enabled.filter { it.kind == "gemini" } else enabled
        if (hasMedia && eligibleProviders.isEmpty()) {
            return Triple(false, "Audio/video analysis requires a Google Gemini API key. Open AI Settings -> API Settings to add one.", "")
        }

        val pLow = prompt.lowercase(Locale.US)
        val isComplex = hasMedia || prompt.length > 105 ||
            Regex("\\b(explain|compare|analyze|summarize|architecture|algorithm|code|program|script|translate|essay|detailed|difference|step by step)\\b|कैसे काम|विस्तार|प्रोग्राम|कोड|समझाओ|विश्लेषण|अंतर|व्याख्या|कसरी काम|विस्तृत").containsMatchIn(pLow)
        fun isFastModel(m: String): Boolean {
            val lm = m.lowercase(Locale.US)
            return lm.contains("lite") || lm.contains("mini") || lm.contains("helium") ||
                lm.contains("8b") || lm.contains("9b") || lm.contains("fast") || lm.contains("instant")
        }
        fun isCapableModel(m: String): Boolean {
            val lm = m.lowercase(Locale.US)
            return lm.contains("carbon") || lm.contains("hydrogen") || lm.contains("neon") ||
                lm.contains("pro") || lm.contains("70b") || lm.contains("235b") ||
                lm.contains("r1") || lm.contains("gpt-4.1") || lm == "gpt-4o" || lm == "grok-3"
        }

        val lastSel = sp.getString("last_selection", "AUTO") ?: "AUTO"
        val attempts = mutableListOf<Pair<AiProviderDef, String>>()
        val nowMs = System.currentTimeMillis()
        fun isDead(pid: String, mod: String): Boolean {
            if (deadModels.contains("$pid|$mod")) return true
            val deadTs = sp.getLong("dead_${pid}_$mod", 0L)
            return deadTs > 0L && (nowMs - deadTs) < 86_400_000L
        }
        if (lastSel != "AUTO" && lastSel.contains("|")) {
            val pid = lastSel.substringBefore("|")
            val mod = lastSel.substringAfter("|")
            val p = eligibleProviders.firstOrNull { it.id == pid }
            val cooled = (providerCooldownUntil[pid] ?: 0L) > nowMs
            if (p != null && !cooled) {
                if (!isNonChatModel(mod) && !isDead(p.id, mod)) attempts.add(p to mod)
                if (!hasMedia) {
                    for (m in getAvailableModelsForProvider(p)) {
                        if (m != mod && !isNonChatModel(m) && !isDead(p.id, m)) attempts.add(p to m)
                    }
                }
            }
        }
        val sorted = eligibleProviders.sortedByDescending { p ->
            val cd = providerCooldownUntil[p.id] ?: 0L
            val lastFastTs = sp.getLong("fast_ts_${p.id}", 0L)
            when {
                nowMs < cd -> -100
                !isComplex && !hasMedia && p.id == "groq" && lastFastTs > 0L -> 28
                !isComplex && !hasMedia && p.id == "gemini" -> 25
                !isComplex && !hasMedia && p.id == "groq" -> 22
                isComplex && !hasMedia && p.id == "gemini" -> 26
                isComplex && !hasMedia && p.id == "openrouter" -> 20
                p.id == "gemini" -> 22
                p.id == "groq" -> 16
                else -> 10
            }
        }
        for (p in sorted) {
            val fastMod = sp.getString("fast_model_${p.id}", null)
                ?.takeIf { !isNonChatModel(it) && !isDead(p.id, it) }
            val pref = sp.getString("pref_${p.id}", null)
                ?.takeIf { !isNonChatModel(it) && !isDead(p.id, it) }
            val avail = getAvailableModelsForProvider(p).filter { !isDead(p.id, it) }
            val fastCandidates = avail.filter { isFastModel(it) }
            val capCandidates = avail.filter { isCapableModel(it) }
            val baseCands = when {
                hasMedia -> (listOfNotNull(fastMod, pref) + avail.filter { !it.contains("carbon", true) && !it.contains("pro", true) } + avail).distinct()
                !isComplex -> (listOfNotNull(fastMod) + fastCandidates + listOfNotNull(pref) + avail.take(3)).distinct()
                else -> (listOfNotNull(pref) + capCandidates + listOfNotNull(fastMod) + avail.take(4)).distinct()
            }
            for (m in baseCands) {
                if (!isNonChatModel(m) && !isDead(p.id, m) && attempts.none { it.first.id == p.id && it.second == m }) {
                    attempts.add(p to m)
                }
            }
        }

        val cappedAttempts = attempts.take(6)
        val errors = mutableListOf<String>()
        val failedUploadKeys = mutableSetOf<String>()
        for ((prov, model) in cappedAttempts) {
            if (reqToken != activeGenToken) return Triple(false, "Stopped", "")
            val key = getActiveApiKey(prov.id)
            if (hasMedia && failedUploadKeys.contains(key)) continue
            onModelTrying?.invoke(prov.name, model)
            val res = if (prov.kind == "gemini") {
                callGemini(prov, model, key, prompt, systemPrompt, history, attachFiles, extraBitmap, reqToken, onUploadComplete)
            } else {
                callOpenAiCompat(prov, model, key, prompt, systemPrompt, history, reqToken)
            }
            if (reqToken != activeGenToken) return Triple(false, "Stopped", "")
            if (res.first) {
                sp.edit()
                    .putString("fast_model_${prov.id}", model)
                    .putLong("fast_ts_${prov.id}", System.currentTimeMillis())
                    .apply()
                if (lastSel == "AUTO") {
                    val curPref = sp.getString("pref_${prov.id}", null)
                    if (curPref == null || isNonChatModel(curPref) || isDead(prov.id, curPref)) {
                        sp.edit().putString("pref_${prov.id}", model).apply()
                    }
                }
                return Triple(true, res.second, "${prov.name} ($model)")
            }
            if (res.second == "HTTP 404") {
                deadModels.add("${prov.id}|$model")
                sp.edit().putLong("dead_${prov.id}_$model", System.currentTimeMillis()).apply()
            }
            if (res.second.startsWith("UPLOAD_FAIL:")) {
                failedUploadKeys.add(key)
                errors.add(res.second.removePrefix("UPLOAD_FAIL:").trim())
            } else {
                errors.add("${prov.name} ($model): ${res.second}")
            }
        }
        return Triple(false, "All configured AI providers failed:\n${errors.take(3).joinToString("\n")}", "")
    }

    private fun uploadMediaToGeminiFast(
        apiKey: String,
        file: File,
        mime: String,
        reqToken: Long,
        onUploadFinished: (() -> Unit)? = null
    ): String? {
        if (reqToken != activeGenToken) return null
        val now = System.currentTimeMillis()
        uploadedFileCache[file.absolutePath]?.let { (uri, ts) ->
            if (now - ts < 3600_000L) {
                onUploadFinished?.invoke()
                return uri
            }
        }
        return runCatching {
            val totalBytes = file.length().coerceAtLeast(1L)
            handler.post {
                if (reqToken == activeGenToken) {
                    uploadProgressTv?.text = "Uploading 0%"
                    uploadProgressTv?.visibility = View.VISIBLE
                }
            }
            val initUrl = URL("https://generativelanguage.googleapis.com/upload/v1beta/files?key=$apiKey")
            val initConn = (initUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 20_000
                doOutput = true
                setRequestProperty("X-Goog-Upload-Protocol", "resumable")
                setRequestProperty("X-Goog-Upload-Command", "start")
                setRequestProperty("X-Goog-Upload-Header-Content-Length", totalBytes.toString())
                setRequestProperty("X-Goog-Upload-Header-Content-Type", mime)
                setRequestProperty("Content-Type", "application/json")
            }
            activeConn = initConn
            val meta = JSONObject().put("file", JSONObject().put("display_name", "media")).toString()
            initConn.outputStream.use { it.write(meta.toByteArray()) }
            if (reqToken != activeGenToken || initConn.responseCode !in 200..299) return null
            val uploadUrl = initConn.getHeaderField("X-Goog-Upload-URL") ?: return null

            val upConn = (URL(uploadUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 180_000
                doOutput = true
                setFixedLengthStreamingMode(totalBytes)
                setRequestProperty("Content-Length", totalBytes.toString())
                setRequestProperty("X-Goog-Upload-Offset", "0")
                setRequestProperty("X-Goog-Upload-Command", "upload, finalize")
            }
            activeConn = upConn
            val buf = ByteArray(1_048_576) // 1 MB buffer for fastest streaming upload
            var sent = 0L
            var lastPct = -1
            var lastPostAt = 0L
            java.io.BufferedInputStream(file.inputStream(), 1_048_576).use { ins ->
                java.io.BufferedOutputStream(upConn.outputStream, 1_048_576).use { outs ->
                    while (true) {
                        if (reqToken != activeGenToken) return null
                        val n = ins.read(buf)
                        if (n <= 0) break
                        outs.write(buf, 0, n)
                        sent += n
                        val pct = ((sent * 100L) / totalBytes).toInt().coerceIn(0, 100)
                        val nowMs = System.currentTimeMillis()
                        if (pct != lastPct && (pct - lastPct >= 2 || nowMs - lastPostAt >= 120L || pct == 100)) {
                            lastPct = pct
                            lastPostAt = nowMs
                            handler.post {
                                if (reqToken == activeGenToken) {
                                    uploadProgressTv?.text = "Uploading $pct%"
                                }
                            }
                        }
                    }
                    outs.flush()
                }
            }
            if (reqToken != activeGenToken) return null
            val code = upConn.responseCode
            val resp = (if (code in 200..299) upConn.inputStream else upConn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299 || reqToken != activeGenToken) return null
            handler.post {
                if (reqToken == activeGenToken) {
                    uploadProgressTv?.text = ""
                    uploadProgressTv?.visibility = View.GONE
                }
            }
            onUploadFinished?.invoke()
            val fileObj = JSONObject(resp).optJSONObject("file") ?: return null
            val fileUri = fileObj.optString("uri")
            val fileName = fileObj.optString("name")
            var state = fileObj.optString("state", "ACTIVE")
            var tries = 0
            while (state == "PROCESSING" && tries < 150 && reqToken == activeGenToken) {
                Thread.sleep(200L)
                tries++
                val chk = URL("https://generativelanguage.googleapis.com/v1beta/$fileName?key=$apiKey").openConnection() as HttpURLConnection
                activeConn = chk
                chk.connectTimeout = 10_000
                chk.readTimeout = 10_000
                val chkText = chk.inputStream.bufferedReader().use { it.readText() }
                state = JSONObject(chkText).optString("state", "ACTIVE")
                if (state == "FAILED") return null
            }
            if (reqToken != activeGenToken || state == "FAILED") return null
            if (fileUri.isNotEmpty()) {
                uploadedFileCache[file.absolutePath] = fileUri to System.currentTimeMillis()
                fileUri
            } else null
        }.getOrNull()
    }

    private fun callGemini(
        prov: AiProviderDef,
        model: String,
        apiKey: String,
        prompt: String,
        systemPrompt: String,
        history: List<AiChatMessage>,
        attachFiles: List<File>,
        extraBitmap: Bitmap?,
        reqToken: Long,
        onUploadComplete: (() -> Unit)?
    ): Pair<Boolean, String> {
        return runCatching {
            val contents = JSONArray()
            for (m in history.takeLast(8)) {
                if (m.isPlaceholder || m.text.isBlank()) continue
                contents.put(JSONObject().apply {
                    put("role", if (m.role == "assistant") "model" else "user")
                    put("parts", JSONArray().put(JSONObject().put("text", m.text)))
                })
            }

            val userParts = JSONArray()
            extraBitmap?.let { bmp ->
                val baos = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 82, baos)
                val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                userParts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", b64)))
            }
            var uploadSignalSent = false
            val inlineLimit = 4_500_000L
            for ((idx, f) in attachFiles.withIndex()) {
                if (reqToken != activeGenToken) return false to "Stopped"
                if (!f.exists()) return false to "UPLOAD_FAIL: File missing (${f.name})"
                val mime = guessMime(f.name)
                if (f.length() <= inlineLimit) {
                    val b64 = Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
                    userParts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", mime).put("data", b64)))
                } else {
                    val isLastLarge = idx == attachFiles.indexOfLast { it.exists() && it.length() > inlineLimit }
                    val fileUri = uploadMediaToGeminiFast(apiKey, f, mime, reqToken) {
                        if (isLastLarge && !uploadSignalSent) {
                            uploadSignalSent = true
                            onUploadComplete?.invoke()
                        }
                    }
                    if (reqToken != activeGenToken) return false to "Stopped"
                    if (fileUri != null) {
                        userParts.put(JSONObject().put("file_data", JSONObject().put("mime_type", mime).put("file_uri", fileUri)))
                    } else {
                        return false to "UPLOAD_FAIL: Could not upload ${f.name}. Check internet and Gemini key."
                    }
                }
            }
            if (reqToken != activeGenToken) return false to "Stopped"
            handler.post {
                if (reqToken == activeGenToken) {
                    uploadProgressTv?.text = ""
                    uploadProgressTv?.visibility = View.GONE
                }
            }
            if (attachFiles.isNotEmpty() && !uploadSignalSent) {
                uploadSignalSent = true
                onUploadComplete?.invoke()
            }

            val hasMedia = attachFiles.isNotEmpty() || extraBitmap != null
            val isGemma = model.contains("gemma", ignoreCase = true)
            val effectivePrompt = if (prompt.isBlank() && hasMedia) "Analyze and describe this attached media clearly." else prompt
            userParts.put(JSONObject().put("text", if (isGemma) "$systemPrompt\n\n$effectivePrompt" else effectivePrompt))
            contents.put(JSONObject().put("role", "user").put("parts", userParts))

            fun sendGenerateReq(includeThinking: Boolean): Pair<Int, String> {
                val url = URL("${prov.baseUrl}/models/$model:generateContent?key=$apiKey")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 7_000
                    readTimeout = if (hasMedia) 65_000 else 16_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Connection", "keep-alive")
                }
                activeConn = conn

                val body = JSONObject().apply {
                    if (!isGemma) {
                        put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
                    }
                    if (includeThinking && !isGemma) {
                        when {
                            model.contains("gemini-4", true) || model.contains("helium", true) || model.contains("gemini-3", true) || model.contains("hydrogen", true) || model.contains("neon", true) -> {
                                val lvl = if (!hasMedia) "MINIMAL" else "LOW"
                                put("generationConfig", JSONObject().apply {
                                    put("thinkingConfig", JSONObject().put("thinkingLevel", lvl))
                                })
                            }
                            model.contains("2.5") -> {
                                val budget = if (model.contains("pro", ignoreCase = true)) 128 else 0
                                put("generationConfig", JSONObject().apply {
                                    put("thinkingConfig", JSONObject().put("thinkingBudget", budget))
                                })
                            }
                        }
                    }
                    put("contents", contents)
                }
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
                if (reqToken != activeGenToken) return -1 to "Stopped"
                val code = conn.responseCode
                val respText = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() } ?: ""
                return code to respText
            }

            val wantsThinkingCfg = !isGemma && (model.contains("gemini-4", true) || model.contains("helium", true) || model.contains("gemini-3", true) || model.contains("2.5"))
            var (code, respText) = sendGenerateReq(wantsThinkingCfg)
            if (reqToken != activeGenToken || code == -1) return false to "Stopped"
            if (code == 400 && wantsThinkingCfg) {
                val retryRes = sendGenerateReq(false)
                code = retryRes.first
                respText = retryRes.second
                if (reqToken != activeGenToken || code == -1) return false to "Stopped"
            }
            if (code !in 200..299) {
                if (code == 401 || code == 403 || code == 429 || code >= 500) {
                    providerCooldownUntil[prov.id] = System.currentTimeMillis() + if (code == 401 || code == 403) 600_000L else 60_000L
                }
                return false to "HTTP $code"
            }
            val json = JSONObject(respText)
            recordUsage(prov.id, json.optJSONObject("usageMetadata")?.optLong("totalTokenCount", 0L) ?: 0L)
            val cand = json.optJSONArray("candidates")?.optJSONObject(0)
            val parts = cand?.optJSONObject("content")?.optJSONArray("parts")
            val sb = StringBuilder()
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val pObj = parts.getJSONObject(i)
                    if (!pObj.optBoolean("thought", false)) {
                        sb.append(pObj.optString("text", ""))
                    }
                }
            }
            val out = sb.toString().trim()
            if (out.isNotEmpty()) true to out else false to "Empty response"
        }.getOrElse { false to (it.message ?: "Error") }
    }

    private fun callOpenAiCompat(
        prov: AiProviderDef,
        model: String,
        apiKey: String,
        prompt: String,
        systemPrompt: String,
        history: List<AiChatMessage>,
        reqToken: Long
    ): Pair<Boolean, String> {
        return runCatching {
            if (reqToken != activeGenToken) return false to "Stopped"
            val url = URL("${prov.baseUrl}/chat/completions")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 7_000
                readTimeout = 18_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Connection", "keep-alive")
                setRequestProperty("Authorization", "Bearer $apiKey")
                if (prov.id == "openrouter") setRequestProperty("X-Title", "AI Assistant")
            }
            activeConn = conn
            val msgs = JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", systemPrompt))
                for (m in history.takeLast(8)) {
                    if (m.isPlaceholder || m.text.isBlank()) continue
                    put(JSONObject().put("role", m.role).put("content", m.text))
                }
                put(JSONObject().put("role", "user").put("content", prompt))
            }
            val body = JSONObject().put("model", model).put("messages", msgs)
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            if (reqToken != activeGenToken) return false to "Stopped"
            val code = conn.responseCode
            val respText = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            if (reqToken != activeGenToken) return false to "Stopped"
            if (code !in 200..299) {
                providerCooldownUntil[prov.id] = System.currentTimeMillis() + 90_000L
                return false to "HTTP $code"
            }
            val json = JSONObject(respText)
            recordUsage(prov.id, json.optJSONObject("usage")?.optLong("total_tokens", 0L) ?: 0L)
            var out = json.optJSONArray("choices")?.optJSONObject(0)
                ?.optJSONObject("message")?.optString("content", "") ?: ""
            out = out.replace(Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL), "").trim()
            if (out.isNotEmpty()) true to out else false to "Empty response"
        }.getOrElse { false to (it.message ?: "Error") }
    }

    private fun recordUsage(pid: String, tokens: Long) {
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val savedDay = sp.getString("ai_day_$pid", "")
        val todayReq = if (savedDay == today) sp.getInt("ai_today_req_$pid", 0) + 1 else 1
        sp.edit()
            .putString("ai_day_$pid", today)
            .putInt("ai_today_req_$pid", todayReq)
            .putInt("ai_total_req_$pid", sp.getInt("ai_total_req_$pid", 0) + 1)
            .putLong("ai_total_tok_$pid", sp.getLong("ai_total_tok_$pid", 0L) + tokens)
            .putLong("ai_last_tok_$pid", tokens)
            .apply()
    }

    private fun guessMime(name: String): String {
        val low = name.lowercase()
        return when {
            low.endsWith(".mp3") -> "audio/mpeg"
            low.endsWith(".m4a") -> "audio/mp4"
            low.endsWith(".wav") -> "audio/wav"
            low.endsWith(".ogg") -> "audio/ogg"
            low.endsWith(".mp4") -> "video/mp4"
            low.endsWith(".mkv") -> "video/x-matroska"
            else -> "application/octet-stream"
        }
    }

    private fun handleEmbeddedCommands(reply: String): String {
        var clean = reply
        // [[MEDIA_CMD]]
        val mRegex = Regex("\\[\\[MEDIA_CMD\\]\\](.*?)\\[\\[/MEDIA_CMD\\]\\]", RegexOption.DOT_MATCHES_ALL)
        mRegex.findAll(reply).forEach { m ->
            runCatching {
                val obj = JSONObject(m.groupValues[1].trim())
                val tasks = obj.optJSONArray("tasks") ?: JSONArray()
                for (i in 0 until tasks.length()) {
                    val t = tasks.getJSONObject(i)
                    val action = t.optString("action")
                    if (action == "play" || action == "play_queue") {
                        val urls = mutableListOf<String>()
                        t.optString("url").takeIf { it.isNotEmpty() }?.let { urls.add(it) }
                        t.optJSONArray("urls")?.let { arr ->
                            for (j in 0 until arr.length()) urls.add(arr.getString(j))
                        }
                        if (urls.isNotEmpty()) {
                            handler.post {
                                onlineStream.playLinksFromAi(urls, t.optString("type", "audio"), t.optString("quality", "360p"))
                            }
                        }
                    } else if (action == "download") {
                        val url = t.optString("url")
                        val title = t.optString("title", "media_${System.currentTimeMillis()}").replace(Regex("[^a-zA-Z0-9_\\- ]"), "_")
                        val type = t.optString("type", "audio")
                        if (url.startsWith("http")) {
                            val dm = activity.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                            val req = DownloadManager.Request(Uri.parse(url)).apply {
                                setTitle(title)
                                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                                val dir = if (type == "video") Environment.DIRECTORY_DCIM else Environment.DIRECTORY_MUSIC
                                setDestinationInExternalPublicDir(dir, "$title.${if (type == "video") "mp4" else "mp3"}")
                            }
                            dm?.enqueue(req)
                        }
                    }
                }
            }
        }
        clean = clean.replace(mRegex, "")

        // [[PLAYER_CMD]]
        val pRegex = Regex("\\[\\[PLAYER_CMD\\]\\](.*?)\\[\\[/PLAYER_CMD\\]\\]", RegexOption.DOT_MATCHES_ALL)
        val pendingCmds = mutableListOf<Pair<String, JSONObject>>()
        pRegex.findAll(reply).forEach { m ->
            val rawJson = m.groupValues[1].trim()
            runCatching {
                if (rawJson.startsWith("[")) {
                    val arr = JSONArray(rawJson)
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val cmd = obj.optString("command")
                        if (cmd.isNotEmpty()) pendingCmds.add(cmd to obj)
                    }
                } else {
                    val obj = JSONObject(rawJson)
                    val arr = obj.optJSONArray("commands") ?: obj.optJSONArray("actions")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val item = arr.optJSONObject(i) ?: continue
                            val cmd = item.optString("command")
                            if (cmd.isNotEmpty()) pendingCmds.add(cmd to item)
                        }
                    } else {
                        val cmd = obj.optString("command")
                        if (cmd.isNotEmpty()) pendingCmds.add(cmd to obj)
                    }
                }
            }
        }
        if (pendingCmds.isNotEmpty()) {
            handler.post {
                for ((cmd, obj) in pendingCmds) {
                    executePlayerCmdJson(cmd, obj)
                }
            }
        }
        clean = clean.replace(pRegex, "")
        return clean.trim()
    }

    private fun executePlayerCmdJson(cmd: String, obj: JSONObject) {
        val c = cmd.lowercase(Locale.US).trim()
        when (c) {
            "delete", "delete_file", "delete_folder", "remove_file", "remove_folder", "erase", "unlink" -> {
                player.safeSpeak("I cannot delete any file or folder.")
            }
            "play" -> {
                if (onlineStream.isOnlineStreamActive) onlineStream.togglePlayPause()
                else if (!player.isPlaying) player.stopPauseButtonClicked(true)
            }
            "pause" -> {
                if (onlineStream.isOnlineStreamActive) onlineStream.togglePlayPause()
                else if (player.isPlaying) player.stopPauseButtonClicked(true)
            }
            "next" -> if (onlineStream.isOnlineStreamActive) onlineStream.playNext() else player.playNextTrack()
            "previous" -> if (onlineStream.isOnlineStreamActive) onlineStream.playPrev() else player.playPreviousTrack()
            "rewind" -> {
                val secs = obj.optInt("seconds", 10)
                if (onlineStream.isOnlineStreamActive) onlineStream.seekBy(-secs * 1000)
                else player.seekToPosition(player.currentPosition - secs * 1000)
            }
            "forward" -> {
                val secs = obj.optInt("seconds", 10)
                if (onlineStream.isOnlineStreamActive) onlineStream.seekBy(secs * 1000)
                else player.seekToPosition(player.currentPosition + secs * 1000)
            }
            "set_seek_interval" -> {
                val kind = obj.optString("kind", "forward")
                val value = obj.optInt("value", 10).coerceAtLeast(1)
                val unit = obj.optString("unit", "seconds")
                onSetSeekInterval?.invoke(kind, value, unit)
            }
            "set_speed", "speed" -> player.applyPlaybackSpeed(obj.optDouble("value", 1.0).toFloat().coerceIn(0.25f, 3.0f))
            "set_pitch", "pitch" -> {
                player.playbackPitch = obj.optDouble("value", 1.0).toFloat().coerceIn(0.25f, 3.0f)
                dsp.applyRateToActiveTarget()
                player.updateSpeedAndPitchButtonText()
            }
            "repeat" -> player.toggleRepeatMode()
            "shuffle" -> player.toggleShuffleMode()
            "favorite" -> onToggleFavorite?.invoke()
            "bookmark_start", "bookmark_stop", "bookmark" -> player.toggleBookmarkRecording()
            "open_equalizer" -> {
                val mode = if (onlineStream.isOnlineStreamActive) "online" else "player"
                dsp.showEqualizerDialog(mode)
            }
            "reset_equalizer" -> dsp.resetAll()
            "set_equalizer" -> {
                val preset = obj.optString("preset", obj.optString("value")).trim()
                val pNorm = preset.lowercase(Locale.US).replace("_", " ").replace("-", " ")
                val match = dsp.eqPresets.firstOrNull {
                    it.name.equals(preset, true) || it.name.lowercase(Locale.US).contains(pNorm)
                }
                if (match != null) {
                    dsp.state.eqPreset = match.name
                    dsp.state.bands = match.bands.copyOf()
                    applyDspChangeFromAi()
                }
            }
            "set_audio_effect" -> {
                val fx = obj.optString("effect", obj.optString("value")).trim()
                val fxNorm = fx.lowercase(Locale.US).replace("_", " ").replace("-", " ")
                val match = dsp.audioEffects.firstOrNull {
                    it.label.equals(fx, true) || it.id.equals(fx, true) ||
                        it.label.lowercase(Locale.US).replace("_", " ") == fxNorm ||
                        it.label.lowercase(Locale.US).contains(fxNorm)
                }
                if (match != null) {
                    if (!dsp.state.effects.contains(match.id)) dsp.state.effects.add(match.id)
                    applyDspChangeFromAi()
                }
            }
            "remove_audio_effect" -> {
                val fx = obj.optString("effect", obj.optString("value")).trim()
                val fxNorm = fx.lowercase(Locale.US).replace("_", " ").replace("-", " ")
                if (fxNorm == "all") {
                    dsp.state.effects.clear()
                } else {
                    val match = dsp.audioEffects.firstOrNull {
                        it.label.equals(fx, true) || it.id.equals(fx, true) ||
                            it.label.lowercase(Locale.US).contains(fxNorm)
                    }
                    if (match != null) dsp.state.effects.remove(match.id)
                }
                applyDspChangeFromAi()
            }
            "set_voice_changer" -> {
                val vc = obj.optString("voice", obj.optString("value")).trim()
                val vcNorm = vc.lowercase(Locale.US).replace("_", " ").replace("-", " ")
                val match = dsp.voicePresets.firstOrNull {
                    it.label.equals(vc, true) || it.id.equals(vc, true) ||
                        it.label.lowercase(Locale.US).contains(vcNorm)
                }
                if (match != null) {
                    dsp.state.voiceId = match.id
                    applyDspChangeFromAi()
                }
            }
            "set_dsp_slider" -> {
                val key = obj.optString("slider").lowercase(Locale.US).trim()
                val v = obj.optDouble("value", 0.0).toFloat()
                if (key.isNotEmpty()) {
                    dsp.state.custom[key] = v
                    applyDspChangeFromAi()
                }
            }
            "rename_file" -> {
                val q = obj.optString("query").trim()
                val newNameRaw = obj.optString("new_name").trim()
                if (newNameRaw.isNotEmpty()) {
                    val target = if (q.isEmpty() && player.currentSoundFilePath != null) File(player.currentSoundFilePath!!)
                    else findBestMediaFileByQuery(q)
                    if (target != null && target.exists()) {
                        val ext = target.extension
                        val finalName = if (ext.isNotEmpty() && !newNameRaw.endsWith(".$ext", true)) "$newNameRaw.$ext" else newNameRaw
                        val dest = File(target.parentFile, finalName)
                        if (!dest.exists() && target.renameTo(dest)) {
                            if (player.currentSoundFilePath == target.absolutePath) player.currentSoundFilePath = dest.absolutePath
                            player.safeSpeak("Renamed to $finalName")
                        }
                    }
                }
            }
            "move_file" -> {
                val q = obj.optString("query").trim()
                val folderQ = obj.optString("folder").trim()
                val target = if (q.isEmpty() && player.currentSoundFilePath != null) File(player.currentSoundFilePath!!)
                else findBestMediaFileByQuery(q)
                val destFolder = config.scanAllDeviceMediaFolders("all", false)
                    .firstOrNull { it.name.contains(folderQ, true) }
                if (target != null && target.exists() && destFolder != null) {
                    val dest = File(destFolder.path, target.name)
                    if (!dest.exists()) {
                        runCatching {
                            target.copyTo(dest, overwrite = false)
                            target.delete()
                            player.safeSpeak("Moved to ${destFolder.name}")
                        }
                    }
                }
            }
            "toggle_setting" -> {
                val key = obj.optString("setting").lowercase(Locale.US)
                val on = obj.optBoolean("value", true)
                when {
                    key.contains("duck") -> {
                        config.setAudioDuckingEnabled(on)
                        player.updateDuckingState()
                    }
                    key.contains("bg") || key.contains("background") -> config.sp.edit().putBoolean("bg_play_enabled", on).apply()
                    key.contains("auto_play") || key.contains("autoplay") -> config.setAutoPlayEnabled(on)
                    key.contains("fade") -> config.setFadeInOutEnabled(on)
                    key.contains("keep_screen") || key.contains("screen_on") -> config.setVideoKeepScreenOnEnabled(on)
                    key.contains("mute") -> config.setVideoMuteOnStartEnabled(on)
                    key.contains("double_tap_seek") -> config.sp.edit().putBoolean("double_tap_seek_enabled", on).apply()
                    key.contains("double_tap_play") -> config.sp.edit().putBoolean("double_tap_play_pause_enabled", on).apply()
                    key.contains("gesture") -> config.sp.edit().putBoolean("gesture_controls_enabled", on).apply()
                    key.contains("mini_player") -> config.sp.edit().putBoolean("mini_player_enabled", on).apply()
                    key.contains("remember_pos") -> config.sp.edit().putBoolean("remember_position_enabled", on).apply()
                    key.contains("skip_silence") -> config.sp.edit().putBoolean("auto_skip_silence_enabled", on).apply()
                    key.contains("repeat") -> if (player.isRepeatActivated != on) player.toggleRepeatMode()
                    key.contains("shuffle") -> if (player.isShuffleActivated != on) player.toggleShuffleMode()
                }
            }
            "close_player" -> if (onlineStream.isOnlineStreamActive) onlineStream.closeOnlinePlayer() else onClosePlayer?.invoke()
            "end_live" -> stopLiveMode(false)
            "play_most_played", "play_favorite_song" -> {
                val mType = obj.optString("media_type", "all").ifEmpty { "all" }
                val ranked = config.getRankedMostPlayedTracks(mType)
                val target = ranked.firstOrNull()
                if (target != null) {
                    player.playbackQueueItems.clear()
                    ranked.forEach { p -> player.playbackQueueItems.add(TrackQueueItem(File(p).name, p, "most_played")) }
                    player.playSound(target, 0)
                }
            }
            "play_media_by_name", "play_file" -> {
                onPlayMediaByName?.invoke(obj.optString("query"), obj.optString("media_type", "all"))
            }
            "open_folder" -> {
                val fName = obj.optString("folder", obj.optString("query"))
                if (fName.isNotEmpty() && onOpenFolderByName?.invoke(fName) == true) {
                    aiDlg?.dismiss()
                }
            }
            "open_bookmarks" -> { onOpenBookmarks?.invoke() }
            "open_favorites" -> { onOpenFavorites?.invoke() }
            "open_playlists" -> { onOpenPlaylists?.invoke() }
            "create_playlist" -> {
                val name = obj.optString("name", obj.optString("query")).trim()
                if (name.isNotEmpty()) onCreatePlaylistByName?.invoke(name)
            }
            "open_tab" -> {
                aiDlg?.dismiss()
                onOpenTab?.invoke(obj.optString("tab", "home"))
            }
            "open_settings" -> {
                aiDlg?.dismiss()
                onOpenSettingsSection?.invoke(obj.optString("section", "playback"))
            }
        }
    }

    private fun findBestMediaFileByQuery(query: String): File? {
        if (query.isBlank()) return null
        val q = query.lowercase(Locale.US)
        val all = player.scanFolderMedia("__ALL_MEDIA__")
        return all.firstOrNull { it.displayName.lowercase(Locale.US).contains(q) }?.let { File(it.filePath) }
    }

    // --- UI Entry Points ---
    fun openHomeAi() {
        buildAiWindow("home")
    }

    fun openPlayerAskAi(filePath: String?, currentPositionMs: Long, isVideo: Boolean) {
        buildAiWindow("player", filePath = filePath, posMs = currentPositionMs, isVideo = isVideo)
    }

    fun openOnlineStreamAskAi(title: String, url: String, site: String, isVideo: Boolean, currentPositionMs: Long) {
        buildAiWindow("online", onlineTitle = title, onlineUrl = url, onlineSite = site, posMs = currentPositionMs, isVideo = isVideo)
    }

    private var disclaimerTv: TextView? = null
    private var newChatBtn: Button? = null
    private var modelTopBtn: Button? = null
    private var attachPreviewRow: LinearLayout? = null
    private var uploadProgressTv: TextView? = null
    private var currentAiMode: String = "home"

    private fun getModelShortLabel(): String {
        val curSel = sp.getString("last_selection", "AUTO") ?: "AUTO"
        if (curSel == "AUTO") return "Auto"
        return curSel.substringAfter("|").take(14)
    }

    private fun openModelSelectorDialog() {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#2B2B2B"))
            setPadding(24, 24, 24, 24)
        }
        val dlg = AlertDialog.Builder(activity).setView(root).create()
        dialogs.registerChildDialog(dlg)

        val top = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val btnClose = Button(activity).apply { text = "Navigate up"; isAllCaps = false; setOnClickListener { dlg.dismiss() } }
        val paOn = sp.getBoolean("personal_assistant", true)
        val btnPa = Button(activity).apply {
            text = "PERSONAL ASSISTANT: ${if (paOn) "ON" else "OFF"}"
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = 12 }
            setOnClickListener {
                val next = !sp.getBoolean("personal_assistant", true)
                sp.edit().putBoolean("personal_assistant", next).apply()
                text = "PERSONAL ASSISTANT: ${if (next) "ON" else "OFF"}"
            }
        }
        top.addView(btnClose); top.addView(btnPa)
        root.addView(top)

        val listBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 16, 0, 0) }
        fun populateModels() {
            listBox.removeAllViews()
            val curSel = sp.getString("last_selection", "AUTO") ?: "AUTO"
            val opts = mutableListOf("AUTO - BEST AI FOR EACH MESSAGE" to "AUTO")
            for (p in providers) {
                if (getActiveApiKey(p.id).isNotEmpty()) {
                    for (m in getAvailableModelsForProvider(p)) {
                        opts.add("${p.name.uppercase(Locale.US)} - ${m.uppercase(Locale.US)}" to "${p.id}|$m")
                    }
                }
            }
            for ((lbl, valKey) in opts) {
                listBox.addView(Button(activity).apply {
                    text = if (valKey == curSel) "SELECTED: $lbl" else lbl
                    isAllCaps = false
                    setOnClickListener {
                        sp.edit().putString("last_selection", valKey).apply()
                        modelTopBtn?.text = getModelShortLabel()
                        dlg.dismiss()
                    }
                })
            }
        }
        populateModels()
        root.addView(ScrollView(activity).apply { addView(listBox) })
        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun openPlayerAskAiHelp() {
        val lines = listOf(
            "How to use Ask AI from the Player screen:",
            "1. Quick Prompts: For videos, tap 'Describe current scene' to get a description of the exact current frame, 'Summarize the video' for a full summary, or 'Describe entire video' for a start-to-end description. For audio files, tap 'Summarize audio' or 'Transcribe entire audio'.",
            "2. Ask Custom Questions: Type or speak any question in the bottom text box (for example, ask what happens or what is spoken between 01:10 and 02:30, or ask for a summary or transcription of any specific part).",
            "3. Microphone & Model Selector: Use the Voice Dictation button to speak your question and the Model button at the bottom to pick Auto or Google Gemini (Gemini API key is required for audio and video analysis).",
            "4. Reading & Copying Answers: Under every AI answer you can Copy, Share, or tap Play to listen using your selected TTS engine.",
            "5. Navigation: Tap Back at the top-left to return directly to your media player.",
            "AI can make mistakes. Please double-check responses."
        )
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(24, 24, 24, 24)
        }
        for (l in lines) {
            box.addView(TextView(activity).apply {
                text = l
                setTextColor(Color.WHITE)
                textSize = 15f
                isFocusable = true
                setPadding(0, 8, 0, 8)
            })
        }
        val dlg = AlertDialog.Builder(activity)
            .setTitle("Ask AI Help")
            .setView(ScrollView(activity).apply { addView(box) })
            .setPositiveButton("OK", null)
            .create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    private var quickPromptRow: LinearLayout? = null
    private var topRightBtn: Button? = null
    private var titleTopTv: TextView? = null

    private fun shareChatAsTxt() {
        if (chatMessages.isEmpty()) return
        val sb = StringBuilder()
        for (m in chatMessages) {
            sb.append(if (m.role == "user") "You: " else "AI (${m.providerInfo}): ")
            sb.append(m.text).append("\n\n")
        }
        runCatching {
            val f = File(activity.cacheDir, "ai_chat_${System.currentTimeMillis()}.txt")
            f.writeText(sb.toString())
            val uri = androidx.core.content.FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", f)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(intent, "Share Chat"))
        }
    }

    private fun buildAiWindow(
        mode: String,
        filePath: String? = null,
        posMs: Long = 0L,
        isVideo: Boolean = false,
        onlineTitle: String = "",
        onlineUrl: String = "",
        onlineSite: String = ""
    ) {
        currentAiMode = mode
        if (mode != "home") chatMessages.clear()
        executor.execute {
            if (cachedFoldersSummary.isEmpty() || (System.currentTimeMillis() - cachedFoldersSummaryAtMs) > 90_000L) {
                val summary = runCatching {
                    config.scanAllDeviceMediaFolders("all", false).take(15).joinToString(", ") { "${it.name}(${it.count})" }
                }.getOrDefault("")
                if (summary.isNotEmpty()) {
                    cachedFoldersSummary = summary
                    cachedFoldersSummaryAtMs = System.currentTimeMillis()
                }
            }
            for (p in providers) {
                if (getActiveApiKey(p.id).isNotEmpty()) {
                    val lastSync = sp.getLong("models_sync_${p.id}", 0L)
                    if (lastSync == 0L || (System.currentTimeMillis() - lastSync) > 86_400_000L) {
                        fetchLiveModelsForProvider(p)
                        sp.edit().putLong("models_sync_${p.id}", System.currentTimeMillis()).apply()
                    }
                }
            }
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(16, 16, 16, 16)
        }

        val topBar = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val btnBack = Button(activity).apply { text = "Navigate up"; isAllCaps = false; minWidth = 0; minimumWidth = 0 }
        val tvTitle = TextView(activity).apply {
            text = when (mode) {
                "player", "online" -> "Ask AI"
                else -> "AI Assistant"
            }
            setTextColor(Color.WHITE)
            textSize = 17f
            setPadding(12, 0, 12, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleTopTv = tvTitle
        val btnNewChat = Button(activity).apply {
            text = "New chat"
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            visibility = if (mode == "home" && chatMessages.isNotEmpty()) View.VISIBLE else View.GONE
        }
        newChatBtn = btnNewChat
        val btnModelTop = Button(activity).apply {
            text = getModelShortLabel()
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            visibility = if (mode == "home") View.VISIBLE else View.GONE
            setOnClickListener { openModelSelectorDialog() }
        }
        modelTopBtn = btnModelTop
        val btnTopRight = Button(activity).apply {
            text = if (mode == "home") (if (chatMessages.isNotEmpty()) "More Options" else "Settings") else "Help"
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            textSize = 11f
            setPadding(12, 8, 12, 8)
        }
        topRightBtn = btnTopRight
        if (mode == "home" && chatMessages.isNotEmpty()) tvTitle.visibility = View.GONE
        topBar.addView(btnBack)
        topBar.addView(tvTitle)
        if (mode == "home") {
            topBar.addView(btnNewChat)
            topBar.addView(btnModelTop)
        }
        topBar.addView(btnTopRight)
        root.addView(topBar)

        // Quick prompts for player / online mode
        quickPromptRow = null
        if (mode == "player" || mode == "online") {
            val qRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            val prompts = when {
                mode == "online" -> listOf("Summarize this link", "Key points & details", "Explain in simple words")
                isVideo -> listOf("Describe current scene", "Summarize the video", "Describe entire video")
                else -> listOf("Summarize audio", "Transcribe entire audio")
            }
            for (pTxt in prompts) {
                qRow.addView(Button(activity).apply {
                    text = pTxt
                    textSize = 11f
                    isAllCaps = false
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener {
                        inputEt?.setText(pTxt)
                        sendCurrentMessage(mode, filePath, posMs, isVideo, onlineTitle, onlineUrl, onlineSite)
                    }
                })
            }
            quickPromptRow = qRow
            root.addView(qRow)
        }

        val scroll = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        chatScroll = scroll
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(8, 8, 8, 8) }
        chatContainer = box
        scroll.addView(box)
        root.addView(scroll)

        val density = activity.resources.displayMetrics.density
        val tvUpProg = TextView(activity).apply {
            text = ""
            setTextColor(Color.parseColor("#80CBC4"))
            textSize = 12f
            setPadding(12, 4, 12, 4)
            visibility = View.GONE
        }
        uploadProgressTv = tvUpProg
        root.addView(tvUpProg)

        val tvDisc = TextView(activity).apply {
            text = "AI can make mistakes. So double check it."
            setTextColor(Color.GRAY)
            textSize = 11f
            gravity = Gravity.CENTER
            setPadding(8, 4, 8, 4)
            visibility = if (!isBusy && chatMessages.any { it.role == "assistant" && !it.isPlaceholder }) View.VISIBLE else View.GONE
        }
        disclaimerTv = tvDisc
        root.addView(tvDisc)

        val previewRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(4, 4, 4, 4)
            visibility = View.GONE
        }
        attachPreviewRow = previewRow
        root.addView(previewRow)

        val padH = (2 * density).toInt()
        val padV = (4 * density).toInt()
        val btnMargin = (2 * density).toInt()
        val sideBtnW = (44 * density).toInt()
        val barBtnH = (44 * density).toInt()
        val botBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (4 * density).toInt(), 0, 0)
        }
        val btnLeftAction = Button(activity).apply {
            text = if (mode == "home") "Attach" else "Model"
            contentDescription = if (mode == "home") "Add Attachment" else "Model"
            isAllCaps = false
            textSize = 8.5f
            maxLines = 2
            minWidth = 0
            minimumWidth = 0
            minHeight = barBtnH
            minimumHeight = barBtnH
            setPadding(padH, padV, padH, padV)
            layoutParams = LinearLayout.LayoutParams(sideBtnW, barBtnH).apply {
                setMargins(0, 0, btnMargin, 0)
            }
        }
        val etInput = EditText(activity).apply {
            hint = "Ask me anything"
            textSize = 14f
            maxLines = 3
            minHeight = barBtnH
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
            setPadding((8 * density).toInt(), (6 * density).toInt(), (8 * density).toInt(), (6 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        inputEt = etInput
        val btnMic = Button(activity).apply {
            text = "Mic"
            contentDescription = "Voice Dictation"
            isAllCaps = false
            textSize = 8.5f
            maxLines = 2
            minWidth = 0
            minimumWidth = 0
            minHeight = barBtnH
            minimumHeight = barBtnH
            setPadding(padH, padV, padH, padV)
            layoutParams = LinearLayout.LayoutParams(sideBtnW, barBtnH).apply {
                setMargins(btnMargin, 0, 0, 0)
            }
        }
        val btnSend = Button(activity).apply {
            text = "Send"
            contentDescription = "Send"
            isAllCaps = false
            textSize = 8.5f
            maxLines = 1
            minWidth = 0
            minimumWidth = 0
            minHeight = barBtnH
            minimumHeight = barBtnH
            setPadding(padH, padV, padH, padV)
            visibility = if (pendingAttachments.isNotEmpty() && !isBusy) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(sideBtnW, barBtnH).apply {
                setMargins(btnMargin, 0, 0, 0)
            }
        }
        sendBtn = btnSend
        val btnStop = Button(activity).apply {
            text = "Stop"
            contentDescription = "Stop Generating"
            isAllCaps = false
            textSize = 8.5f
            maxLines = 1
            minWidth = 0
            minimumWidth = 0
            minHeight = barBtnH
            minimumHeight = barBtnH
            setPadding(padH, padV, padH, padV)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(sideBtnW, barBtnH).apply {
                setMargins(btnMargin, 0, 0, 0)
            }
        }
        stopBtn = btnStop
        val btnLive = Button(activity).apply {
            text = "Live"
            contentDescription = "Live Mode"
            isAllCaps = false
            textSize = 8.5f
            maxLines = 1
            minWidth = 0
            minimumWidth = 0
            minHeight = barBtnH
            minimumHeight = barBtnH
            setPadding(padH, padV, padH, padV)
            visibility = if (mode == "home") View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(sideBtnW, barBtnH).apply {
                setMargins(btnMargin, 0, 0, 0)
            }
        }

        botBar.addView(btnLeftAction)
        botBar.addView(etInput)
        botBar.addView(btnSend)
        botBar.addView(btnStop)
        botBar.addView(btnMic)
        if (mode == "home") botBar.addView(btnLive)
        root.addView(botBar)

        val dlg = android.app.Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen).apply {
            setContentView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        aiDlg = dlg
        dialogs.registerChildDialog(dlg)

        etInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {
                if (!isBusy) {
                    val has = !s.isNullOrBlank() || pendingAttachments.isNotEmpty()
                    btnSend.visibility = if (has) View.VISIBLE else View.GONE
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        fun handleAiBack() {
            cancelActiveGeneration(false)
            if (mode == "home" && chatMessages.isNotEmpty()) {
                chatMessages.clear()
                pendingAttachments.clear()
                refreshAttachmentPreview()
                renderChat()
            } else {
                dlg.dismiss()
            }
        }
        btnBack.setOnClickListener { handleAiBack() }
        dlg.setOnDismissListener {
            cancelActiveGeneration(false)
            runCatching { dictationRecognizer?.destroy() }
            dictationRecognizer = null
            dictationListening = false
        }
        dlg.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP) {
                handleAiBack()
                true
            } else false
        }
        btnNewChat.setOnClickListener {
            AlertDialog.Builder(activity)
                .setTitle("New chat")
                .setMessage("Do you want to really start new chat?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Switch to new chat") { _, _ ->
                    cancelActiveGeneration(false)
                    chatMessages.clear()
                    pendingAttachments.clear()
                    refreshAttachmentPreview()
                    renderChat()
                }
                .show()
        }
        btnTopRight.setOnClickListener {
            if (mode == "home") {
                if (chatMessages.isNotEmpty()) {
                    val opts = arrayOf("Share Chat", "Settings", "Help")
                    AlertDialog.Builder(activity).setTitle("More Options").setItems(opts) { _, w ->
                        when (w) {
                            0 -> shareChatAsTxt()
                            1 -> openAiSettingsDialog()
                            2 -> openAiHelpScreen()
                        }
                    }.show()
                } else {
                    openAiSettingsDialog()
                }
            } else {
                openPlayerAskAiHelp()
            }
        }
        btnLeftAction.setOnClickListener {
            if (mode == "home") openAudioVideoAttachmentPicker() else openModelSelectorDialog()
        }
        btnMic.setOnClickListener {
            startVoiceDictation(
                onStateChanged = { listening ->
                    btnMic.text = if (listening) "Listening" else "Mic"
                    btnMic.contentDescription = if (listening) "Stop Voice Dictation" else "Voice Dictation"
                }
            ) { spoken ->
                val curTxt = etInput.text?.toString() ?: ""
                etInput.append(if (curTxt.isBlank()) spoken else " $spoken")
                etInput.setSelection(etInput.text?.length ?: 0)
            }
        }
        btnSend.setOnClickListener { sendCurrentMessage(mode, filePath, posMs, isVideo, onlineTitle, onlineUrl, onlineSite) }
        btnStop.setOnClickListener { cancelActiveGeneration(true) }
        btnLive.setOnClickListener { startLiveMode(true) }

        renderChat()
        dlg.show()
        dlg.window?.apply {
            addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.BLACK))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    private fun cancelActiveGeneration(markStopped: Boolean) {
        activeGenToken++
        val connToClose = activeConn
        activeConn = null
        if (connToClose != null) {
            executor.execute { runCatching { connToClose.disconnect() } }
        }
        isBusy = false
        uploadProgressTv?.text = ""
        uploadProgressTv?.visibility = View.GONE
        stopBtn?.visibility = View.GONE
        val hasMore = !(inputEt?.text.isNullOrBlank()) || pendingAttachments.isNotEmpty()
        sendBtn?.visibility = if (hasMore) View.VISIBLE else View.GONE
        val idx = activeWaitIdx
        activeWaitIdx = -1
        if (markStopped && idx in chatMessages.indices) {
            val cur = chatMessages[idx]
            if (cur.role == "assistant" && cur.isPlaceholder) {
                chatMessages[idx] = AiChatMessage(
                    role = "assistant",
                    text = "Response generation stopped.",
                    providerInfo = "Stopped",
                    canRetry = activeRetryPrompt.isNotEmpty() || activeRetryFiles.isNotEmpty() || activeRetryBitmap != null,
                    retryPrompt = activeRetryPrompt,
                    retryFiles = activeRetryFiles,
                    retryBitmap = activeRetryBitmap,
                    isPlaceholder = false
                )
                renderChat()
            }
        }
    }

    private fun renderChat() {
        val box = chatContainer ?: return
        box.removeAllViews()
        val hasMsgs = chatMessages.isNotEmpty()
        val hasRealAssistantReply = chatMessages.any { it.role == "assistant" && !it.isPlaceholder }
        disclaimerTv?.visibility = if (hasRealAssistantReply && !isBusy) View.VISIBLE else View.GONE
        newChatBtn?.visibility = if (currentAiMode == "home" && hasMsgs) View.VISIBLE else View.GONE
        titleTopTv?.visibility = if (currentAiMode == "home" && hasMsgs) View.GONE else View.VISIBLE
        quickPromptRow?.visibility = if (hasMsgs) View.GONE else View.VISIBLE
        if (currentAiMode == "home") topRightBtn?.text = if (hasMsgs) "More Options" else "Settings"

        if (!hasMsgs) {
            if (currentAiMode == "home") {
                box.addView(TextView(activity).apply {
                    text = "Welcome. How can I help you?"
                    setTextColor(Color.WHITE)
                    textSize = 18f
                    gravity = Gravity.CENTER
                    setPadding(16, 36, 16, 24)
                })
                val picks = starterPromptsPool.shuffled().take(3)
                for (p in picks) {
                    box.addView(Button(activity).apply {
                        text = p
                        isAllCaps = false
                        setOnClickListener {
                            inputEt?.setText(p)
                            sendCurrentMessage("home", null, 0L, false, "", "", "")
                        }
                    })
                }
            } else {
                box.addView(TextView(activity).apply {
                    text = "Tap a quick prompt above or ask anything below."
                    setTextColor(Color.LTGRAY)
                    textSize = 15f
                    gravity = Gravity.CENTER
                    setPadding(16, 36, 16, 24)
                })
            }
            return
        }
        for ((idx, msg) in chatMessages.withIndex()) {
            if (msg.isPlaceholder && msg.providerInfo.isEmpty() && msg.text.isEmpty()) continue
            val isUser = msg.role == "user"
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(if (isUser) Color.parseColor("#1B3B6F") else Color.parseColor("#1E1E1E"))
                setPadding(16, 12, 16, 12)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    setMargins(0, 6, 0, 6)
                }
            }
            if (isUser) {
                val lbl = if (msg.attachments.isNotEmpty() && currentAiMode == "home") {
                    "You (${msg.attachments.joinToString(", ")})"
                } else "You"
                card.addView(TextView(activity).apply { text = lbl; setTextColor(Color.LTGRAY); textSize = 11f })
                if (msg.text.isNotEmpty()) {
                    card.addView(TextView(activity).apply { text = msg.text; setTextColor(Color.WHITE); textSize = 14f })
                }
            } else {
                if (msg.providerInfo.isNotEmpty()) {
                    val pTv = TextView(activity).apply {
                        text = msg.providerInfo
                        setTextColor(Color.parseColor("#80CBC4"))
                        textSize = 11f
                        setPadding(0, 0, 0, 4)
                    }
                    if (msg.isPlaceholder) activeStatusTv = pTv
                    card.addView(pTv)
                }
                if (msg.text.isNotEmpty()) {
                    val codeRegex = Regex("```([a-zA-Z0-9_+-]*)\\n?([\\s\\S]*?)```")
                    var lastEnd = 0
                    fun addParagraphViews(textBlock: String) {
                        val paras = textBlock.split(Regex("\\n\\s*\\n")).map { it.trim() }.filter { it.isNotEmpty() }
                        for (p in paras) {
                            card.addView(TextView(activity).apply {
                                text = p
                                setTextColor(Color.WHITE)
                                textSize = 14f
                                isFocusable = true
                                setPadding(0, 4, 0, 8)
                            })
                        }
                    }
                    for (m in codeRegex.findAll(msg.text)) {
                        val before = msg.text.substring(lastEnd, m.range.first).trim()
                        if (before.isNotEmpty()) {
                            addParagraphViews(before)
                        }
                        val langRaw = m.groupValues[1].trim().ifEmpty { "CODE" }
                        val langUpper = langRaw.uppercase(Locale.US)
                        val langLower = langRaw.lowercase(Locale.US)
                        val codeTxt = m.groupValues[2].trim()
                        val previewLines = codeTxt.lines().take(3).joinToString("\n")
                        val codeBox = LinearLayout(activity).apply {
                            orientation = LinearLayout.VERTICAL
                            setBackgroundColor(Color.parseColor("#111318"))
                            setPadding(12, 10, 12, 10)
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 6, 0, 6) }
                        }
                        codeBox.addView(Button(activity).apply {
                            text = "COPY $langUpper"; textSize = 11f; isAllCaps = false; minWidth = 0; minimumWidth = 0
                            setOnClickListener {
                                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText(langLower, codeTxt))
                            }
                        })
                        codeBox.addView(TextView(activity).apply {
                            text = "$langLower - tap to open full text\n$previewLines"
                            setTextColor(Color.parseColor("#A5D6A7"))
                            textSize = 13f
                            typeface = android.graphics.Typeface.MONOSPACE
                            isFocusable = true
                            setPadding(4, 8, 4, 4)
                            setOnClickListener {
                                val fullRoot = LinearLayout(activity).apply {
                                    orientation = LinearLayout.VERTICAL
                                    setBackgroundColor(Color.parseColor("#111318"))
                                    setPadding(20, 20, 20, 20)
                                }
                                val fTop = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                                val fullDlg = android.app.Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
                                fTop.addView(Button(activity).apply { text = "Navigate up"; isAllCaps = false; setOnClickListener { fullDlg.dismiss() } })
                                fTop.addView(TextView(activity).apply { text = langUpper; setTextColor(Color.WHITE); textSize = 16f; setPadding(12, 0, 12, 0); layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
                                fTop.addView(Button(activity).apply {
                                    text = "COPY $langUpper"; isAllCaps = false
                                    setOnClickListener {
                                        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        cm?.setPrimaryClip(ClipData.newPlainText(langLower, codeTxt))
                                    }
                                })
                                fullRoot.addView(fTop)
                                fullRoot.addView(ScrollView(activity).apply {
                                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                                    addView(TextView(activity).apply {
                                        text = codeTxt; setTextColor(Color.parseColor("#A5D6A7")); textSize = 13f
                                        typeface = android.graphics.Typeface.MONOSPACE; setTextIsSelectable(true); setPadding(4, 12, 4, 12)
                                    })
                                })
                                fullDlg.setContentView(fullRoot, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                                dialogs.registerChildDialog(fullDlg)
                                fullDlg.show()
                            }
                        })
                        card.addView(codeBox)
                        lastEnd = m.range.last + 1
                    }
                    val tail = msg.text.substring(lastEnd).trim()
                    if (tail.isNotEmpty()) {
                        addParagraphViews(tail)
                    }
                }
                if (!msg.isPlaceholder) {
                    if (msg.canRetry || msg.providerInfo.startsWith("Error") || msg.providerInfo == "Stopped") {
                        card.addView(Button(activity).apply {
                            text = "Try Again"
                            textSize = 11.5f
                            isAllCaps = false
                            setOnClickListener {
                                val rPrompt = msg.retryPrompt
                                val rFiles = msg.retryFiles
                                val rBmp = msg.retryBitmap
                                if (idx in chatMessages.indices) {
                                    chatMessages.removeAt(idx)
                                }
                                if (rPrompt.isNotEmpty() || rFiles.isNotEmpty() || rBmp != null) {
                                    runGenerationTask(rPrompt, rFiles, rBmp)
                                } else {
                                    renderChat()
                                }
                            }
                        })
                    }
                    if (msg.text.isNotEmpty() && !msg.canRetry && msg.providerInfo != "Stopped" && !msg.providerInfo.startsWith("Error")) {
                        val row1 = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 6, 0, 2) }
                        row1.addView(Button(activity).apply {
                            text = "Copy Message"; textSize = 10.5f; isAllCaps = false; minWidth = 0; minimumWidth = 0
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            setOnClickListener {
                                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("ai_reply", msg.text))
                            }
                        })
                        row1.addView(Button(activity).apply {
                            text = "Good Response"; textSize = 10.5f; isAllCaps = false; minWidth = 0; minimumWidth = 0
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            setOnClickListener { text = "Good ✓" }
                        })
                        row1.addView(Button(activity).apply {
                            text = "Bad Response"; textSize = 10.5f; isAllCaps = false; minWidth = 0; minimumWidth = 0
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            setOnClickListener { text = "Bad ✓" }
                        })
                        val row2 = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 2, 0, 4) }
                        row2.addView(Button(activity).apply {
                            text = "Share Response"; textSize = 11f; isAllCaps = false; minWidth = 0; minimumWidth = 0
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            setOnClickListener {
                                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, msg.text)
                                }
                                activity.startActivity(Intent.createChooser(sendIntent, "Share Response"))
                            }
                        })
                        row2.addView(Button(activity).apply {
                            text = "Play"; textSize = 11f; isAllCaps = false; minWidth = 0; minimumWidth = 0
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            setOnClickListener {
                                if (text == "Pause") {
                                    stopSpeaking()
                                    text = "Play"
                                } else {
                                    text = "Pause"
                                    speak(msg.text, "msg") { handler.post { text = "Play" } }
                                }
                            }
                        })
                        card.addView(row1)
                        card.addView(row2)
                    }
                }
            }
            box.addView(card)
        }
        chatScroll?.post { chatScroll?.scrollTo(0, box.bottom) }
    }

    private fun runGenerationTask(
        fullPrompt: String,
        filesCopy: List<File>,
        frameBmp: Bitmap?
    ) {
        if (isBusy) cancelActiveGeneration(false)
        val enabledProvs = providers.filter { getActiveApiKey(it.id).isNotEmpty() }
        val activeSel = sp.getString("last_selection", "AUTO") ?: "AUTO"
        val firstActiveProvObj = if (filesCopy.isNotEmpty()) {
            enabledProvs.firstOrNull { it.id == "gemini" } ?: enabledProvs.firstOrNull()
        } else {
            enabledProvs.firstOrNull()
        }
        val activeModelLbl = if (activeSel != "AUTO" && activeSel.contains("|")) {
            activeSel.substringAfter("|")
        } else {
            firstActiveProvObj?.let { sp.getString("pref_${it.id}", null) ?: getAvailableModelsForProvider(it).firstOrNull() } ?: "Auto"
        }
        val activeProvName = if (filesCopy.isNotEmpty() && enabledProvs.any { it.id == "gemini" }) {
            providers.firstOrNull { it.id == "gemini" }?.name ?: firstActiveProvObj?.name ?: "AI"
        } else if (activeSel != "AUTO" && activeSel.contains("|")) {
            providers.firstOrNull { it.id == activeSel.substringBefore("|") }?.name ?: firstActiveProvObj?.name ?: "AI"
        } else {
            firstActiveProvObj?.name ?: "AI"
        }
        val hasGeminiKey = enabledProvs.any { it.id == "gemini" }
        val willUploadLarge = hasGeminiKey && filesCopy.any { it.exists() && it.length() > 4_500_000L }

        isBusy = true
        sendBtn?.visibility = View.GONE
        stopBtn?.visibility = View.VISIBLE
        disclaimerTv?.visibility = View.GONE

        val reqToken = ++activeGenToken
        val waitIdx = chatMessages.size
        activeWaitIdx = waitIdx
        activeRetryPrompt = fullPrompt
        activeRetryFiles = filesCopy
        activeRetryBitmap = frameBmp

        var liveProvName = activeProvName
        var liveModelLbl = activeModelLbl
        chatMessages.add(
            AiChatMessage(
                role = "assistant",
                text = "",
                providerInfo = if (willUploadLarge) "" else "Processing $activeProvName ($activeModelLbl)...",
                isPlaceholder = true
            )
        )
        if (willUploadLarge) {
            uploadProgressTv?.text = "Uploading 0%"
            uploadProgressTv?.visibility = View.VISIBLE
        }
        renderChat()

        val historySnapshot = chatMessages.dropLast(2).filter { !it.isPlaceholder && it.text.isNotBlank() }
        val startedAtMs = System.currentTimeMillis()
        var uploadNotified = !willUploadLarge

        executor.execute {
            val sysPrompt = buildSystemPrompt(fullPrompt)
            val (ok, rawReply, provInfo) = callLlmSync(
                fullPrompt,
                sysPrompt,
                historySnapshot,
                filesCopy,
                frameBmp,
                reqToken,
                onUploadComplete = {
                    handler.post {
                        if (reqToken != activeGenToken || uploadNotified) return@post
                        uploadNotified = true
                        uploadProgressTv?.text = ""
                        uploadProgressTv?.visibility = View.GONE
                        if (waitIdx in chatMessages.indices && chatMessages[waitIdx].isPlaceholder) {
                            val txt = "Processing $liveProvName ($liveModelLbl)..."
                            chatMessages[waitIdx] = chatMessages[waitIdx].copy(providerInfo = txt)
                            if (activeStatusTv != null) {
                                activeStatusTv?.text = txt
                            } else {
                                renderChat()
                            }
                        }
                    }
                },
                onModelTrying = { pName, mName ->
                    handler.post {
                        if (reqToken != activeGenToken) return@post
                        liveProvName = pName
                        liveModelLbl = mName
                        if (!uploadNotified) return@post
                        if (waitIdx in chatMessages.indices && chatMessages[waitIdx].isPlaceholder) {
                            val txt = "Processing $pName ($mName)..."
                            chatMessages[waitIdx] = chatMessages[waitIdx].copy(providerInfo = txt)
                            if (activeStatusTv != null) {
                                activeStatusTv?.text = txt
                            } else {
                                renderChat()
                            }
                        }
                    }
                }
            )
            handler.post {
                activeConn = null
                if (reqToken != activeGenToken) return@post
                isBusy = false
                activeWaitIdx = -1
                uploadProgressTv?.text = ""
                uploadProgressTv?.visibility = View.GONE
                stopBtn?.visibility = View.GONE
                val hasMore = !(inputEt?.text.isNullOrBlank()) || pendingAttachments.isNotEmpty()
                sendBtn?.visibility = if (hasMore) View.VISIBLE else View.GONE

                val displayReply = if (ok) handleEmbeddedCommands(rawReply) else rawReply
                val elapsedSec = String.format(Locale.US, "%.1fs", (System.currentTimeMillis() - startedAtMs) / 1000.0)
                val header = if (ok) "Answer by $provInfo ($elapsedSec)" else "Error ($elapsedSec)"
                val doneMsg = AiChatMessage(
                    role = "assistant",
                    text = displayReply,
                    providerInfo = header,
                    canRetry = !ok,
                    retryPrompt = if (!ok) fullPrompt else "",
                    retryFiles = if (!ok) filesCopy else emptyList(),
                    retryBitmap = if (!ok) frameBmp else null,
                    isPlaceholder = false
                )
                if (waitIdx in chatMessages.indices) {
                    chatMessages[waitIdx] = doneMsg
                } else {
                    chatMessages.add(doneMsg)
                }
                renderChat()
                if (ok && sp.getBoolean("tts_auto", false)) speak(displayReply, "msg")
            }
        }
    }

    private fun sendCurrentMessage(
        mode: String,
        filePath: String?,
        posMs: Long,
        isVideo: Boolean,
        onlineTitle: String,
        onlineUrl: String,
        onlineSite: String
    ) {
        val typed = inputEt?.text?.toString()?.trim() ?: ""
        if (typed.isEmpty() && pendingAttachments.isEmpty()) return
        inputEt?.setText("")

        val filesCopy = pendingAttachments.toList()
        pendingAttachments.clear()
        refreshAttachmentPreview()

        chatMessages.add(AiChatMessage("user", typed, attachments = filesCopy.map { it.name }))
        renderChat()

        tryAnswerApiCreditQuestion(typed)?.let { ans ->
            chatMessages.add(AiChatMessage("assistant", ans, "Answer by Personal Assistant (Local)"))
            renderChat()
            if (sp.getBoolean("tts_auto", false)) speak(ans, "msg")
            return
        }

        if (filesCopy.isEmpty()) {
            tryExecuteLocalPersonalCommand(typed, true)?.let { localReply ->
                chatMessages.add(AiChatMessage("assistant", localReply, "Answer by Personal Assistant (Offline)"))
                renderChat()
                if (sp.getBoolean("tts_auto", false)) speak(localReply, "msg")
                return
            }
        }

        var frameBmp: Bitmap? = null
        val tLow = typed.lowercase()
        if (mode == "player" && isVideo && filePath != null &&
            (tLow.contains("scene") || tLow.contains("frame") || tLow.contains("screen") || tLow.contains("kya dikh") || tLow.contains("क्या दिख"))) {
            runCatching {
                val mmr = MediaMetadataRetriever()
                mmr.setDataSource(filePath)
                frameBmp = mmr.getFrameAtTime(posMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                mmr.release()
            }
        }

        val ctxNote = when (mode) {
            "player" -> "[Context: Current ${if (isVideo) "video" else "audio"} file is ${filePath ?: "none"}, position ${player.formatTime(posMs.toInt())}.]\n"
            "online" -> "[Context: Online Stream titled '$onlineTitle' from $onlineSite, link: $onlineUrl, position ${player.formatTime(posMs.toInt())}.]\n"
            else -> ""
        }
        runGenerationTask("$ctxNote$typed", filesCopy, frameBmp)
    }

    private fun buildSystemPrompt(userQuery: String = ""): String {
        val customInstr = (sp.getString("ai_custom_instruction", "") ?: "").trim()
        val tone = sp.getString("ai_tone", "Default") ?: "Default"
        val emoji = sp.getString("ai_emoji", "Default") ?: "Default"
        val lang = sp.getString("ai_lang_label", "AUTO") ?: "AUTO"

        val curFile = player.currentSoundFilePath?.let { File(it) }
        val curInfo = if (curFile != null && curFile.exists()) {
            val mb = String.format(Locale.US, "%.2f MB", curFile.length() / (1024.0 * 1024.0))
            "Track='${curFile.name}', folder='${curFile.parentFile?.name ?: ""}', size=$mb, state=${if (player.isPlaying) "playing" else "paused"}, pos=${player.formatTime(player.currentPosition)}/${player.formatTime(player.totalDuration)}, speed=${player.playbackSpeed}x, pitch=${player.playbackPitch}x"
        } else {
            "Track=none"
        }
        val nowMs = System.currentTimeMillis()
        if (cachedFoldersSummary.isEmpty() || (nowMs - cachedFoldersSummaryAtMs) > 90_000L) {
            executor.execute {
                val summary = runCatching {
                    config.scanAllDeviceMediaFolders("all", false).take(15).joinToString(", ") { "${it.name}(${it.count})" }
                }.getOrDefault("")
                if (summary.isNotEmpty()) {
                    cachedFoldersSummary = summary
                    cachedFoldersSummaryAtMs = System.currentTimeMillis()
                }
            }
        }
        val foldersSummary = cachedFoldersSummary
        val fileSamples = runCatching {
            val allMedia = player.scanFolderMedia("__ALL_MEDIA__")
            val qTokens = userQuery.lowercase(Locale.US)
                .split(Regex("[^\\p{L}\\p{N}]+"))
                .filter { it.length >= 2 }
            val matched = if (qTokens.isNotEmpty()) {
                allMedia.filter { item ->
                    val dn = item.displayName.lowercase(Locale.US)
                    qTokens.any { dn.contains(it) }
                }.take(15)
            } else emptyList()
            val picks = (matched + allMedia.take(12)).distinctBy { it.filePath }.take(18)
            picks.joinToString(", ") { it.displayName }
        }.getOrDefault("")

        val activeFx = dsp.state.effects.joinToString(",").ifEmpty { "none" }
        val fxList = dsp.audioEffects.joinToString(", ") { it.label }
        val eqList = dsp.eqPresets.joinToString(", ") { it.name }
        val vcList = dsp.voicePresets.joinToString(", ") { it.label }

        val customPriorityBlock = if (customInstr.isNotEmpty()) {
            "HIGHEST PRIORITY USER CUSTOM INSTRUCTIONS (ALWAYS OBEY ABOVE ALL DEFAULTS, INCLUDING LANGUAGE, TONE, OR STYLE OVERRIDES):\n$customInstr\n\n"
        } else ""
        val langDirective = if (lang.equals("AUTO", true)) {
            "LANGUAGE RULE (STRICT): Match and reply in the EXACT same language and script as the user's latest message (Nepali Devnagari -> Nepali Devnagari, Hindi Devnagari -> Hindi Devnagari, Roman Nepali/Hinglish -> Roman script, English -> English), unless overridden by Custom Instructions above."
        } else {
            "LANGUAGE RULE: Always respond in $lang unless overridden by Custom Instructions above."
        }

        return """
            ${customPriorityBlock}You are a smart, friendly, accessible AI Assistant built into Advance Media Player.
            Today's date is ${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())}.
            Understand natural, casual, broken, or mixed Hindi, Hinglish, Urdu, Nepali, and English requests effortlessly.
            $langDirective (Tone: $tone, Emoji: $emoji).

            LIVE APP STATE:
            - $curInfo | OnlineStream=${onlineStream.isOnlineStreamActive}
            - DSP EQ=${dsp.state.eqPreset}, Voice=${dsp.state.voiceId}, ActiveEffects=[$activeFx], AudioDucking=${config.isAudioDuckingEnabled()}, BgPlay=${config.sp.getBoolean("bg_play_enabled", false)}, AutoPlay=${config.isAutoPlayEnabled()}
            - Device folders: $foldersSummary
            - Library Access: You have FULL local media library read access via commands. Never claim you cannot inspect or find device files.
            - Matching/Library Files Sample: $fileSamples
            - Available EQ Presets: $eqList
            - Available Audio Effects: $fxList
            - Available Voice Changers: $vcList

            CONTROL COMMANDS (append ONE `[[PLAYER_CMD]]...[[/PLAYER_CMD]]` JSON object or JSON array when executing 1 or multiple actions):
            Commands: play, pause, next, previous, rewind (seconds), forward (seconds), set_seek_interval (kind: forward|rewind, value, unit: seconds|minutes), set_speed (value: 0.25-3.0), set_pitch (value: 0.25-3.0), repeat, shuffle, favorite, play_most_played (media_type: all|audio|video), bookmark_start, bookmark_stop, open_equalizer, reset_equalizer, set_equalizer (preset), set_audio_effect (effect), remove_audio_effect (effect or "all"), set_voice_changer (voice), set_dsp_slider (slider: vol|bass|treble|reverb|room|echo|delay|feedback|tune|width|pan|tempo, value), play_file (query, media_type: all|audio|video), rename_file (query, new_name), move_file (query, folder), open_folder (folder), open_tab (tab: home|audio|video|settings|folders|bookmarks|favorites|playlists|online_stream), open_settings (section: playback|equalizer|gestures|library|navigation|backup|updates|about|ai|permissions), open_bookmarks, open_playlists, open_favorites, create_playlist (name), toggle_setting (setting: audio_ducking|bg_play|auto_play|fade|keep_screen|mute|gesture|double_tap_seek|double_tap_play|mini_player|remember_pos|skip_silence|repeat|shuffle, value: true|false), close_player, end_live.
            NOTE: When user asks to play their favorite song/songs or most played audio/video, ALWAYS use `play_most_played` (NOT `favorite` toggle).
            Example multi-command: [[PLAYER_CMD]][{"command":"set_audio_effect","effect":"Large Hall"},{"command":"toggle_setting","setting":"audio_ducking","value":false}][[/PLAYER_CMD]]

            STRICT SAFETY RULE: You MUST NEVER delete, erase, or remove any file or folder from storage. Politely refuse all deletion requests and NEVER emit any delete command.
            Be direct, natural, and concise.
        """.trimIndent()
    }

    private fun refreshAttachmentPreview() {
        val row = attachPreviewRow ?: return
        row.removeAllViews()
        if (!isBusy) {
            val has = !(inputEt?.text.isNullOrBlank()) || pendingAttachments.isNotEmpty()
            sendBtn?.visibility = if (has) View.VISIBLE else View.GONE
        }
        if (pendingAttachments.isEmpty()) {
            row.visibility = View.GONE
            return
        }
        row.visibility = View.VISIBLE
        row.orientation = LinearLayout.VERTICAL
        for (f in pendingAttachments.toList()) {
            val kind = if (config.getMediaTypeByExt(f.name) == "video") "Video" else "Audio"
            val itemRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(4, 2, 4, 2)
            }
            itemRow.addView(TextView(activity).apply {
                text = "[$kind] ${f.name}"
                setTextColor(Color.WHITE)
                textSize = 12f
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            itemRow.addView(Button(activity).apply {
                text = "Remove"
                isAllCaps = false
                textSize = 11f
                minWidth = 0
                minimumWidth = 0
                setOnClickListener {
                    pendingAttachments.remove(f)
                    refreshAttachmentPreview()
                }
            })
            row.addView(itemRow)
        }
    }

    private fun openAudioVideoAttachmentPicker() {
        val folders = mutableListOf<MediaFolderItem>()
        val allFiles = mutableListOf<File>()
        val nowMs = System.currentTimeMillis()
        var isLoading = cachedAttachFiles.isEmpty()
        if (!isLoading) {
            folders.addAll(cachedAttachFolders)
            allFiles.addAll(cachedAttachFiles)
        }
        val maxBytes = 1024L * 1024L * 1024L // 1 GB max per file
        var filterType = "all" // "all" | "audio" | "video"
        var sortMode = "newest"
        var selectedFolderPath = ""
        var searchQ = ""

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#2B2B2B"))
            setPadding(16, 16, 16, 16)
        }
        val dlg = AlertDialog.Builder(activity).setView(root).create()
        dialogs.registerChildDialog(dlg)

        val topBar = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val btnBack = Button(activity).apply { text = "Navigate up"; isAllCaps = false; minWidth = 0; minimumWidth = 0; setOnClickListener { dlg.dismiss() } }
        val tvTitle = TextView(activity).apply { text = "Add Attachment"; setTextColor(Color.WHITE); textSize = 16f; setPadding(10, 0, 10, 0) }
        val etSearch = EditText(activity).apply {
            hint = "search..."
            isSingleLine = true
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBar.addView(btnBack); topBar.addView(tvTitle); topBar.addView(etSearch)
        root.addView(topBar)

        val typeRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val btnAll = Button(activity).apply { isAllCaps = false; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        val btnAud = Button(activity).apply { isAllCaps = false; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        val btnVid = Button(activity).apply { isAllCaps = false; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        typeRow.addView(btnAll); typeRow.addView(btnAud); typeRow.addView(btnVid)
        root.addView(typeRow)

        val subRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val btnSort = Button(activity).apply { text = "SORT BY"; isAllCaps = false; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        val btnFolder = Button(activity).apply { text = "FOLDER: ALL"; isAllCaps = false; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        subRow.addView(btnSort); subRow.addView(btnFolder)
        root.addView(subRow)

        val statusTv = TextView(activity).apply {
            text = "Loading media files..."
            setTextColor(Color.LTGRAY)
            setPadding(16, 24, 16, 24)
            visibility = if (isLoading) View.VISIBLE else View.GONE
        }
        val attachListView = android.widget.ListView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            dividerHeight = 2
            visibility = if (isLoading) View.GONE else View.VISIBLE
        }
        root.addView(statusTv)
        root.addView(attachListView)

        val botBar = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val tvSel = TextView(activity).apply {
            text = "Selected: ${pendingAttachments.size} / 3"
            setTextColor(Color.WHITE)
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnDone = Button(activity).apply {
            text = "Attach Selected Files"
            isAllCaps = false
            setOnClickListener {
                if (player.isPlaying) player.stopPauseButtonClicked(true)
                refreshAttachmentPreview()
                sendBtn?.visibility = if (pendingAttachments.isNotEmpty() || !inputEt?.text.isNullOrBlank()) View.VISIBLE else View.GONE
                dlg.dismiss()
            }
        }
        botBar.addView(tvSel); botBar.addView(btnDone)
        root.addView(botBar)

        val displayedFiles = mutableListOf<File>()
        fun updateHeaderCounts() {
            btnAll.text = if (filterType == "all") "ALL (SELECTED)" else "ALL"
            btnAud.text = if (filterType == "audio") "AUDIO (SELECTED)" else "AUDIO"
            btnVid.text = if (filterType == "video") "VIDEO (SELECTED)" else "VIDEO"
            tvSel.text = "Selected: ${pendingAttachments.size} / 3"
            btnDone.text = "Attach Selected Files"
            btnDone.visibility = if (pendingAttachments.isNotEmpty()) View.VISIBLE else View.GONE
        }

        val listAdapter = object : android.widget.BaseAdapter() {
            override fun getCount() = displayedFiles.size
            override fun getItem(p: Int) = displayedFiles[p]
            override fun getItemId(p: Int) = displayedFiles[p].absolutePath.hashCode().toLong()
            override fun hasStableIds() = true
            override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
                val f = displayedFiles[p]
                val row = (cv as? LinearLayout) ?: LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, 6, 0, 6)
                    val selectBtn = Button(activity).apply {
                        id = android.R.id.button1
                        isAllCaps = false
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    val playBtn = Button(activity).apply {
                        id = android.R.id.button2
                        isAllCaps = false
                        minWidth = 0
                        minimumWidth = 0
                    }
                    addView(selectBtn)
                    addView(playBtn)
                }
                val selectBtn = row.findViewById<Button>(android.R.id.button1)
                val playBtn = row.findViewById<Button>(android.R.id.button2)
                val isSel = pendingAttachments.any { it.absolutePath == f.absolutePath }
                val kind = if (config.getMediaTypeByExt(f.name) == "video") "VIDEO" else "AUDIO"
                val mb = String.format(Locale.US, "%.1f MB", f.length() / (1024f * 1024f))
                selectBtn.text = "${if (isSel) "[SELECTED] " else ""}[$kind] ${f.name} ($mb)"
                val isThisPlaying = player.currentSoundFilePath == f.absolutePath && player.isPlaying
                playBtn.text = if (isThisPlaying) "PAUSE" else "PLAY"

                selectBtn.setOnClickListener { b ->
                    val currentlySel = pendingAttachments.any { it.absolutePath == f.absolutePath }
                    if (currentlySel) {
                        pendingAttachments.removeAll { it.absolutePath == f.absolutePath }
                        (b as Button).text = "[$kind] ${f.name} ($mb)"
                        b.announceForAccessibility("Removed ${f.name}")
                    } else {
                        if (f.length() > maxBytes) {
                            b.announceForAccessibility("File exceeds 1 GB limit")
                            return@setOnClickListener
                        }
                        if (pendingAttachments.size >= 3) {
                            b.announceForAccessibility("Maximum 3 attachments allowed")
                            return@setOnClickListener
                        }
                        pendingAttachments.add(f)
                        (b as Button).text = "[SELECTED] [$kind] ${f.name} ($mb)"
                        b.announceForAccessibility("Selected ${f.name}")
                    }
                    updateHeaderCounts()
                }
                playBtn.setOnClickListener { b ->
                    if (player.currentSoundFilePath == f.absolutePath && player.isPrepared) {
                        player.stopPauseButtonClicked(true)
                    } else {
                        player.playSound(f.absolutePath, 0)
                    }
                    val playingNow = player.currentSoundFilePath == f.absolutePath && player.isPlaying
                    (b as Button).text = if (playingNow) "PAUSE" else "PLAY"
                }
                return row
            }
        }
        attachListView.adapter = listAdapter

        fun refresh() {
            updateHeaderCounts()
            if (isLoading) {
                statusTv.text = "Loading media files..."
                statusTv.visibility = View.VISIBLE
                attachListView.visibility = View.GONE
                return
            }
            var list = allFiles.filter { f ->
                val extType = config.getMediaTypeByExt(f.name)
                (filterType == "all" || extType == filterType) &&
                    (selectedFolderPath.isEmpty() || f.parent == selectedFolderPath) &&
                    (searchQ.isBlank() || f.name.contains(searchQ, true))
            }
            list = when (sortMode) {
                "oldest" -> list.sortedBy { it.lastModified() }
                "a_to_z" -> list.sortedBy { it.name.lowercase() }
                "z_to_a" -> list.sortedByDescending { it.name.lowercase() }
                else -> list.sortedByDescending { it.lastModified() }
            }
            displayedFiles.clear()
            displayedFiles.addAll(list)
            if (displayedFiles.isEmpty()) {
                statusTv.text = "No media files found"
                statusTv.visibility = View.VISIBLE
                attachListView.visibility = View.GONE
            } else {
                statusTv.visibility = View.GONE
                attachListView.visibility = View.VISIBLE
            }
            listAdapter.notifyDataSetChanged()
        }

        btnAll.setOnClickListener { filterType = "all"; refresh() }
        btnAud.setOnClickListener { filterType = "audio"; refresh() }
        btnVid.setOnClickListener { filterType = "video"; refresh() }
        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) { searchQ = s?.toString() ?: ""; refresh() }
            override fun afterTextChanged(s: Editable?) {}
        })
        btnSort.setOnClickListener {
            val sOpts = arrayOf("Newest First", "Oldest First", "Name (A to Z)", "Name (Z to A)")
            val sKeys = arrayOf("newest", "oldest", "a_to_z", "z_to_a")
            AlertDialog.Builder(activity).setTitle("Sort By").setItems(sOpts) { _, w -> sortMode = sKeys[w]; refresh() }.show()
        }
        btnFolder.setOnClickListener {
            val fRoot = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#2B2B2B")); setPadding(20, 20, 20, 20) }
            val fDlg = AlertDialog.Builder(activity).setView(fRoot).create()
            dialogs.registerChildDialog(fDlg)
            val fTop = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            fTop.addView(Button(activity).apply { text = "CLOSE"; isAllCaps = false; setOnClickListener { fDlg.dismiss() } })
            fTop.addView(TextView(activity).apply { text = "Select Folder"; setTextColor(Color.WHITE); textSize = 17f; setPadding(14, 0, 0, 0) })
            fRoot.addView(fTop)
            val fBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            fBox.addView(Button(activity).apply {
                text = if (selectedFolderPath.isEmpty()) "SELECTED: ALL" else "ALL"
                isAllCaps = false
                setOnClickListener { selectedFolderPath = ""; btnFolder.text = "FOLDER: ALL"; fDlg.dismiss(); refresh() }
            })
            for (fld in folders) {
                val cnt = allFiles.count { it.parent == fld.path }
                if (cnt > 0) {
                    fBox.addView(Button(activity).apply {
                        text = if (selectedFolderPath == fld.path) "SELECTED: ${fld.name.uppercase(Locale.US)} ($cnt)" else "${fld.name.uppercase(Locale.US)} ($cnt)"
                        isAllCaps = false
                        setOnClickListener { selectedFolderPath = fld.path; btnFolder.text = "FOLDER: ${fld.name}"; fDlg.dismiss(); refresh() }
                    })
                }
            }
            fRoot.addView(ScrollView(activity).apply { addView(fBox) })
            fDlg.show()
            fDlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        refresh()
        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        if (isLoading || (nowMs - cachedAttachAtMs) > 45_000L) {
            executor.execute {
                val scannedFolders = config.scanAllDeviceMediaFolders("all", false)
                val scannedFiles = mutableListOf<File>()
                for (fld in scannedFolders) {
                    File(fld.path).listFiles()?.forEach { f ->
                        if (f.isFile && config.getMediaTypeByExt(f.name) != null) scannedFiles.add(f)
                    }
                }
                cachedAttachFolders = scannedFolders
                cachedAttachFiles = scannedFiles
                cachedAttachAtMs = System.currentTimeMillis()
                handler.post {
                    val countChanged = scannedFiles.size != allFiles.size
                    folders.clear(); folders.addAll(scannedFolders)
                    allFiles.clear(); allFiles.addAll(scannedFiles)
                    val wasLoading = isLoading
                    isLoading = false
                    if (dlg.isShowing && (wasLoading || countChanged)) refresh()
                }
            }
        }
    }

    // --- Fullscreen AI Settings UI (matching screenshots 085702-085847) ---
    private fun openAiSettingsDialog() {
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#2B2B2B")); setPadding(20, 20, 20, 20) }
        val dlg = AlertDialog.Builder(activity).setView(root).create()
        dialogs.registerChildDialog(dlg)

        val top = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(Button(activity).apply { text = "Navigate up"; isAllCaps = false; setOnClickListener { dlg.dismiss() } })
        top.addView(TextView(activity).apply { text = "Settings"; setTextColor(Color.WHITE); textSize = 18f; setPadding(14, 0, 0, 0) })
        root.addView(top)

        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 16, 0, 0) }
        val btnLang = Button(activity).apply { isAllCaps = false }
        fun refreshLangBtn() {
            val l = sp.getString("ai_lang_label", "AUTO") ?: "AUTO"
            btnLang.text = "LANGUAGE: ${l.uppercase(Locale.US)}"
        }
        refreshLangBtn()

        box.addView(Button(activity).apply { text = "API SETTINGS"; isAllCaps = false; setOnClickListener { openApiKeysDialog() } })
        box.addView(Button(activity).apply { text = "CUSTOMISE AI"; isAllCaps = false; setOnClickListener { openCustomiseAiScreen() } })
        box.addView(Button(activity).apply { text = "VOICE SETTINGS"; isAllCaps = false; setOnClickListener { openTtsSettingsDialog() } })
        btnLang.setOnClickListener { openLanguageSelectorScreen { refreshLangBtn() } }
        box.addView(btnLang)
        box.addView(Button(activity).apply { text = "HELP"; isAllCaps = false; setOnClickListener { openAiHelpScreen() } })
        root.addView(ScrollView(activity).apply { addView(box) })

        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun openCustomiseAiScreen() {
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#2B2B2B")); setPadding(20, 20, 20, 20) }
        val dlg = AlertDialog.Builder(activity).setView(root).create()
        dialogs.registerChildDialog(dlg)
        val top = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(Button(activity).apply { text = "Navigate up"; isAllCaps = false; setOnClickListener { dlg.dismiss() } })
        top.addView(TextView(activity).apply { text = "Customise AI"; setTextColor(Color.WHITE); textSize = 18f; setPadding(14, 0, 0, 0) })
        root.addView(top)

        root.addView(TextView(activity).apply { text = "Emoji usage"; setTextColor(Color.LTGRAY); setPadding(4, 16, 4, 4) })
        val emojiOpts = listOf("Default", "Less", "More")
        val spEmoji = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, emojiOpts)
            setSelection(emojiOpts.indexOf(sp.getString("ai_emoji", "Default")).coerceAtLeast(0))
        }
        root.addView(spEmoji)

        root.addView(TextView(activity).apply { text = "Tone"; setTextColor(Color.LTGRAY); setPadding(4, 16, 4, 4) })
        val toneOpts = listOf("Default", "Friendly", "Aggressive", "Formal", "Casual")
        val spTone = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, toneOpts)
            setSelection(toneOpts.indexOf(sp.getString("ai_tone", "Default")).coerceAtLeast(0))
        }
        root.addView(spTone)

        val btnCustom = Button(activity).apply {
            text = "CUSTOM INSTRUCTION"
            isAllCaps = false
            setOnClickListener {
                val cRoot = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#2B2B2B")); setPadding(20, 20, 20, 20) }
                val cDlg = AlertDialog.Builder(activity).setView(cRoot).create()
                dialogs.registerChildDialog(cDlg)
                val cTop = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                cTop.addView(Button(activity).apply { text = "Navigate up"; isAllCaps = false; setOnClickListener { cDlg.dismiss() } })
                cTop.addView(TextView(activity).apply { text = "Custom instruction"; setTextColor(Color.WHITE); textSize = 18f; setPadding(14, 0, 0, 0) })
                cRoot.addView(cTop)
                val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 12, 0, 12) }
                val et = EditText(activity).apply {
                    hint = "Write custom instruction or details about yourself"
                    setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val tvSaved = TextView(activity).apply {
                    text = sp.getString("ai_custom_instruction", "") ?: ""
                    setTextColor(Color.WHITE); textSize = 14f; setPadding(4, 8, 4, 8)
                }
                row.addView(et)
                row.addView(Button(activity).apply {
                    text = "SAVE"; isAllCaps = false
                    setOnClickListener {
                        val txt = et.text.toString().trim()
                        sp.edit().putString("ai_custom_instruction", txt).apply()
                        tvSaved.text = txt
                        et.setText("")
                    }
                })
                cRoot.addView(row)
                cRoot.addView(TextView(activity).apply { text = "Your instruction"; setTextColor(Color.WHITE); textSize = 16f; setPadding(4, 12, 4, 4) })
                cRoot.addView(tvSaved)
                cDlg.show()
                cDlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
        }
        root.addView(btnCustom)

        dlg.setOnDismissListener {
            sp.edit()
                .putString("ai_emoji", emojiOpts[spEmoji.selectedItemPosition])
                .putString("ai_tone", toneOpts[spTone.selectedItemPosition])
                .apply()
        }
        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun openLanguageSelectorScreen(onUpdated: () -> Unit) {
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#2B2B2B")); setPadding(20, 20, 20, 20) }
        val dlg = AlertDialog.Builder(activity).setView(root).create()
        dialogs.registerChildDialog(dlg)
        val top = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(Button(activity).apply { text = "Navigate up"; isAllCaps = false; setOnClickListener { dlg.dismiss() } })
        top.addView(TextView(activity).apply { text = "Language"; setTextColor(Color.WHITE); textSize = 18f; setPadding(14, 0, 0, 0) })
        root.addView(top)

        val etSearch = EditText(activity).apply { hint = "Search language"; setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY) }
        root.addView(etSearch)
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(activity).apply { addView(box) })

        val langs = listOf(
            "AUTO (DETECT FROM YOUR MESSAGE)" to "auto",
            "ENGLISH" to "en-US",
            "HINDI" to "hi-IN",
            "URDU" to "ur-PK",
            "NEPALI" to "ne-NP",
            "ARABIC" to "ar-SA",
            "BENGALI" to "bn-IN",
            "PUNJABI" to "pa-IN",
            "GUJARATI" to "gu-IN",
            "MARATHI" to "mr-IN",
            "TAMIL" to "ta-IN",
            "TELUGU" to "te-IN",
            "KANNADA" to "kn-IN",
            "MALAYALAM" to "ml-IN",
            "ODIA" to "or-IN",
            "ASSAMESE" to "as-IN",
            "SINDHI" to "sd-IN",
            "FARSI / PERSIAN" to "fa-IR",
            "TURKISH" to "tr-TR",
            "SPANISH" to "es-ES",
            "FRENCH" to "fr-FR",
            "GERMAN" to "de-DE",
            "RUSSIAN" to "ru-RU",
            "INDONESIAN" to "id-ID",
            "JAPANESE" to "ja-JP",
            "KOREAN" to "ko-KR",
            "CHINESE" to "zh-CN"
        )
        fun refresh(q: String) {
            box.removeAllViews()
            val cur = sp.getString("ai_lang", "auto") ?: "auto"
            for ((lbl, code) in langs.filter { q.isBlank() || it.first.contains(q, true) }) {
                box.addView(Button(activity).apply {
                    text = if (cur == code) "SELECTED: $lbl" else lbl
                    isAllCaps = false
                    setOnClickListener {
                        sp.edit().putString("ai_lang", code).putString("ai_lang_label", lbl.substringBefore(" (")).apply()
                        onUpdated()
                        dlg.dismiss()
                    }
                })
            }
        }
        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) { refresh(s?.toString() ?: "") }
            override fun afterTextChanged(s: Editable?) {}
        })
        refresh("")
        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun openAiHelpScreen() {
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#2B2B2B")); setPadding(20, 20, 20, 20) }
        val dlg = AlertDialog.Builder(activity).setView(root).create()
        dialogs.registerChildDialog(dlg)
        val top = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(Button(activity).apply { text = "Navigate up"; isAllCaps = false; setOnClickListener { dlg.dismiss() } })
        top.addView(TextView(activity).apply { text = "Help"; setTextColor(Color.WHITE); textSize = 18f; setPadding(14, 0, 0, 0) })
        root.addView(top)
        val tv = TextView(activity).apply {
            text = "1. Overview & Supported AI Providers\n\nAI Assistant is an accessible AI assistant built for screen reader users inside the media player.\n\nIt supports 5 AI providers: Google Gemini, Groq, OpenRouter, OpenAI (ChatGPT), and xAI Grok.\n\nFree API keys can be created from Google AI Studio (aistudio.google.com/apikey), Groq Console (console.groq.com/keys), or OpenRouter (openrouter.ai/keys for :free models).\n\n2. API Settings\nOpen Settings -> API Settings and tap Add New API Key.\n\n3. Media & Player Control\nYou can ask AI to play songs/videos, rename or move files, change speed/pitch/equalizer, or start/stop bookmarks. File deletion is strictly blocked."
            setTextColor(Color.WHITE); textSize = 15f; setPadding(8, 16, 8, 16)
        }
        root.addView(ScrollView(activity).apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f); addView(tv) })
        root.addView(Button(activity).apply { text = "OK"; isAllCaps = false; setOnClickListener { dlg.dismiss() } })
        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun openAddNewApiKeyScreen(onSaved: () -> Unit) {
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#2B2B2B")); setPadding(20, 20, 20, 20) }
        val dlg = AlertDialog.Builder(activity).setView(root).create()
        dialogs.registerChildDialog(dlg)

        val top = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(TextView(activity).apply { text = "Add new API key"; setTextColor(Color.WHITE); textSize = 18f; setPadding(4, 0, 0, 8) })
        root.addView(top)

        val spProv = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, providers.map { it.name })
        }
        root.addView(spProv)

        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 12, 0, 12) }
        val etKey = EditText(activity).apply {
            hint = "Enter API key"
            setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnCancel = Button(activity).apply { text = "CANCEL"; isAllCaps = false; setOnClickListener { dlg.dismiss() } }
        val btnSave = Button(activity).apply {
            text = "SAVE"; isAllCaps = false
            setOnClickListener {
                val p = providers[spProv.selectedItemPosition]
                val k = etKey.text.toString().trim()
                if (k.isNotEmpty()) {
                    sp.edit().putString("key_${p.id}", k).putBoolean("key_disabled_${p.id}", false).apply()
                    onSaved()
                    dlg.dismiss()
                }
            }
        }
        row.addView(etKey); row.addView(btnCancel); row.addView(btnSave)
        root.addView(row)
        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun openApiKeysDialog() {
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#2B2B2B")); setPadding(20, 20, 20, 20) }
        val dlg = AlertDialog.Builder(activity).setView(root).create()
        dialogs.registerChildDialog(dlg)

        val top = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(Button(activity).apply { text = "Navigate up"; isAllCaps = false; setOnClickListener { dlg.dismiss() } })
        top.addView(TextView(activity).apply { text = "API Settings"; setTextColor(Color.WHITE); textSize = 18f; setPadding(14, 0, 0, 0) })
        root.addView(top)

        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 12, 0, 0) }
        root.addView(ScrollView(activity).apply { addView(box) })

        fun refreshList() {
            box.removeAllViews()
            box.addView(Button(activity).apply {
                text = "ADD NEW API KEY"
                isAllCaps = false
                setOnClickListener { openAddNewApiKeyScreen { refreshList() } }
            })
            box.addView(TextView(activity).apply { text = "Your API keys"; setTextColor(Color.LTGRAY); textSize = 16f; setPadding(4, 16, 4, 8) })
            val savedProvs = providers.filter { !sp.getString("key_${it.id}", "").isNullOrEmpty() }
            if (savedProvs.isEmpty()) {
                box.addView(TextView(activity).apply {
                    text = "No API keys saved yet."
                    setTextColor(Color.GRAY)
                    textSize = 15f
                    setPadding(8, 12, 8, 12)
                })
            } else {
                for (p in savedProvs) {
                    val disabled = sp.getBoolean("key_disabled_${p.id}", false)
                    val status = if (disabled) "Disabled" else "Enabled"
                    val reqs = sp.getInt("ai_total_req_${p.id}", 0)
                    val toks = sp.getLong("ai_total_tok_${p.id}", 0L)
                    box.addView(Button(activity).apply {
                        text = "${p.name} ($status) | Tokens: $toks | Req: $reqs"
                        isAllCaps = false
                        setOnClickListener { openProviderDetailsScreen(p) { refreshList() } }
                    })
                }
            }
        }
        refreshList()
        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun openProviderDetailsScreen(p: AiProviderDef, onUpdated: () -> Unit) {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#2B2B2B"))
            setPadding(20, 20, 20, 20)
        }
        val dlg = AlertDialog.Builder(activity).setView(root).create()
        dialogs.registerChildDialog(dlg)

        val top = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(Button(activity).apply { text = "Navigate up"; isAllCaps = false; setOnClickListener { dlg.dismiss() } })
        top.addView(TextView(activity).apply { text = p.name; setTextColor(Color.WHITE); textSize = 18f; setPadding(14, 0, 0, 0) })
        root.addView(top)

        val bodyBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 12, 0, 0) }
        val btnToggle = Button(activity).apply { isAllCaps = false }
        val btnEdit = Button(activity).apply { text = "EDIT"; isAllCaps = false }
        val btnRemove = Button(activity).apply { text = "REMOVE"; isAllCaps = false }
        val detailsBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(8, 12, 8, 12) }

        fun addInfoBlock(heading: String, value: String) {
            detailsBox.addView(TextView(activity).apply {
                text = heading
                setTextColor(Color.parseColor("#80CBC4"))
                textSize = 13f
                isFocusable = true
                setPadding(0, 10, 0, 2)
            })
            detailsBox.addView(TextView(activity).apply {
                text = value
                setTextColor(Color.WHITE)
                textSize = 15f
                isFocusable = true
                setPadding(0, 0, 0, 6)
            })
        }

        fun refreshDetails() {
            val key = sp.getString("key_${p.id}", "") ?: ""
            val disabled = sp.getBoolean("key_disabled_${p.id}", false)
            val todayReq = sp.getInt("ai_today_req_${p.id}", 0)
            val totalReq = sp.getInt("ai_total_req_${p.id}", 0)
            val totalTok = sp.getLong("ai_total_tok_${p.id}", 0L)
            val lastTok = sp.getLong("ai_last_tok_${p.id}", 0L)
            val status = when {
                key.isEmpty() -> "Not Set"
                disabled -> "Disabled"
                else -> "Enabled"
            }
            btnToggle.text = if (disabled) "Status: Disabled (Tap to Enable)" else "Status: Enabled (Tap to Disable)"
            detailsBox.removeAllViews()
            addInfoBlock("Provider", p.name)
            addInfoBlock("Status", status)
            addInfoBlock("Credit Balance", "Account balance API not provided; tracked via Tokens & Requests")
            addInfoBlock("Total Tokens Used", "$totalTok (Last request: $lastTok)")
            addInfoBlock("Requests", "Today: $todayReq | Total: $totalReq")
            addInfoBlock("Key Saved", if (key.isEmpty()) "No" else "Yes")
        }

        btnToggle.setOnClickListener {
            val next = !sp.getBoolean("key_disabled_${p.id}", false)
            sp.edit().putBoolean("key_disabled_${p.id}", next).apply()
            refreshDetails(); onUpdated()
        }
        btnEdit.setOnClickListener {
            val et = EditText(activity).apply { hint = p.hint; setText(sp.getString("key_${p.id}", "") ?: "") }
            AlertDialog.Builder(activity)
                .setTitle("Edit ${p.name} Key")
                .setView(et)
                .setPositiveButton("Save") { _, _ ->
                    sp.edit().putString("key_${p.id}", et.text.toString().trim()).putBoolean("key_disabled_${p.id}", false).apply()
                    refreshDetails(); onUpdated()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        btnRemove.setOnClickListener {
            sp.edit().remove("key_${p.id}").remove("key_disabled_${p.id}").apply()
            onUpdated(); dlg.dismiss()
        }

        val btnRefreshModels = Button(activity).apply {
            text = "REFRESH MODELS"
            isAllCaps = false
            setOnClickListener {
                text = "REFRESHING MODELS..."
                isEnabled = false
                executor.execute {
                    val models = fetchLiveModelsForProvider(p)
                    handler.post {
                        text = "REFRESH MODELS (${models.size} found)"
                        isEnabled = true
                        refreshDetails()
                    }
                }
            }
        }
        bodyBox.addView(btnToggle); bodyBox.addView(btnRefreshModels); bodyBox.addView(btnEdit); bodyBox.addView(btnRemove); bodyBox.addView(detailsBox)
        root.addView(ScrollView(activity).apply { addView(bodyBox) })
        refreshDetails()
        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun openTtsSettingsDialog() {
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#2B2B2B")); setPadding(20, 20, 20, 20) }
        val dlg = AlertDialog.Builder(activity).setView(root).create()
        dialogs.registerChildDialog(dlg)

        val top = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(Button(activity).apply { text = "Navigate up"; isAllCaps = false; setOnClickListener { dlg.dismiss() } })
        top.addView(TextView(activity).apply { text = "Voice Settings"; setTextColor(Color.WHITE); textSize = 18f; setPadding(14, 0, 0, 0) })
        root.addView(top)

        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 12, 0, 0) }
        box.addView(Button(activity).apply { text = "CUSTOM COMMAND"; isAllCaps = false; setOnClickListener { openCustomCommandsScreen() } })
        box.addView(Button(activity).apply {
            text = "READ EMOJIS IN TTS: ${if (sp.getBoolean("tts_emojis", false)) "ON" else "OFF"}"
            isAllCaps = false
            setOnClickListener {
                val n = !sp.getBoolean("tts_emojis", false); sp.edit().putBoolean("tts_emojis", n).apply()
                text = "READ EMOJIS IN TTS: ${if (n) "ON" else "OFF"}"
            }
        })
        box.addView(Button(activity).apply {
            text = "AUTO READ MESSAGES: ${if (sp.getBoolean("tts_auto", false)) "ON" else "OFF"}"
            isAllCaps = false
            setOnClickListener {
                val n = !sp.getBoolean("tts_auto", false); sp.edit().putBoolean("tts_auto", n).apply()
                text = "AUTO READ MESSAGES: ${if (n) "ON" else "OFF"}"
            }
        })
        box.addView(Button(activity).apply {
            text = "BACKGROUND LIVE CONVERSATION: ${if (config.isBgLiveConversationEnabled()) "ON" else "OFF"}"
            isAllCaps = false
            setOnClickListener {
                val n = !config.isBgLiveConversationEnabled(); config.setBgLiveConversationEnabled(n); onUpdateBgLivePref?.invoke(n)
                text = "BACKGROUND LIVE CONVERSATION: ${if (n) "ON" else "OFF"}"
            }
        })
        box.addView(Button(activity).apply {
            text = "TTS CONFIGURATION"
            isAllCaps = false
            setOnClickListener { openTtsConfigScreen() }
        })
        root.addView(ScrollView(activity).apply { addView(box) })
        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun openTtsConfigScreen() {
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#2B2B2B")); setPadding(20, 20, 20, 20) }
        val dlg = AlertDialog.Builder(activity).setView(root).create()
        dialogs.registerChildDialog(dlg)

        val top = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(Button(activity).apply { text = "Navigate up"; isAllCaps = false; setOnClickListener { dlg.dismiss() } })
        top.addView(TextView(activity).apply { text = "TTS Configuration"; setTextColor(Color.WHITE); textSize = 18f; setPadding(14, 0, 0, 0) })
        root.addView(top)

        val profiles = listOf("live" to "LIVE TTS ENGINE", "cmd" to "VOICE COMMAND TTS ENGINE", "msg" to "MESSAGE READING TTS ENGINE")
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 12, 0, 0) }
        for ((k, lbl) in profiles) {
            box.addView(Button(activity).apply {
                text = lbl; isAllCaps = false
                setOnClickListener { openSingleTtsEngineDialog(k, lbl) }
            })
        }
        root.addView(ScrollView(activity).apply { addView(box) })
        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun openSingleTtsEngineDialog(key: String, title: String) {
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#2B2B2B")); setPadding(24, 20, 24, 20) }
        val dlg = AlertDialog.Builder(activity).setTitle(title).setView(ScrollView(activity).apply { addView(root) }).create()
        dialogs.registerChildDialog(dlg)

        val engines = runCatching { ttsObj?.engines?.map { it.label to it.name } ?: emptyList() }.getOrDefault(emptyList())
        val engNames = listOf("System TTS" to "") + engines
        root.addView(TextView(activity).apply { text = "TTS Engine"; setTextColor(Color.LTGRAY) })
        val spEng = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, engNames.map { it.first })
            val curE = sp.getString("tts_prof_${key}_engine", "") ?: ""
            setSelection(engNames.indexOfFirst { it.second == curE }.coerceAtLeast(0))
        }
        root.addView(spEng)

        val channels = listOf("Media" to AudioManager.STREAM_MUSIC, "Accessibility" to 10, "Notification" to AudioManager.STREAM_NOTIFICATION, "Alarm" to AudioManager.STREAM_ALARM, "Ringtone" to AudioManager.STREAM_RING)
        root.addView(TextView(activity).apply { text = "Audio Channel"; setTextColor(Color.LTGRAY); setPadding(0, 10, 0, 0) })
        val spCh = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, channels.map { it.first })
            setSelection(sp.getInt("tts_prof_${key}_ch_idx", 0).coerceIn(0, channels.lastIndex))
        }
        root.addView(spCh)

        fun addSlider(label: String, prefKey: String, defVal: Int, minVal: Int, maxVal: Int) {
            var cur = sp.getInt(prefKey, defVal).coerceIn(minVal, maxVal)
            val tv = TextView(activity).apply { text = "$label: $cur%"; setTextColor(Color.WHITE); setPadding(0, 10, 0, 2) }
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            lateinit var sb: SeekBar
            fun applyVal(v: Int) {
                cur = v.coerceIn(minVal, maxVal)
                sp.edit().putInt(prefKey, cur).apply()
                tv.text = "$label: $cur%"
                sb.progress = cur - minVal
            }
            val bMinus = Button(activity).apply { text = "Decrease"; contentDescription = "Decrease $label"; isAllCaps = false; textSize = 11f; minWidth = 0; minimumWidth = 0; setOnClickListener { applyVal(cur - 1) } }
            sb = SeekBar(activity).apply {
                max = maxVal - minVal; progress = cur - minVal
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) { if (f) applyVal(p + minVal) }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            }
            val bPlus = Button(activity).apply { text = "Increase"; contentDescription = "Increase $label"; isAllCaps = false; textSize = 11f; minWidth = 0; minimumWidth = 0; setOnClickListener { applyVal(cur + 1) } }
            row.addView(bMinus); row.addView(sb); row.addView(bPlus)
            root.addView(tv); root.addView(row)
        }

        addSlider("Speed", "tts_prof_${key}_speed", 100, 50, 200)
        addSlider("Pitch", "tts_prof_${key}_pitch", 100, 50, 200)
        addSlider("Volume", "tts_prof_${key}_vol", 100, 10, 100)

        val actRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 14, 0, 0) }
        actRow.addView(Button(activity).apply {
            text = "TEST"; isAllCaps = false; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                sp.edit().putString("tts_prof_${key}_engine", engNames[spEng.selectedItemPosition].second)
                    .putInt("tts_prof_${key}_ch_idx", spCh.selectedItemPosition).apply()
                speak("This is a test of $title", key)
            }
        })
        actRow.addView(Button(activity).apply {
            text = "CANCEL"; isAllCaps = false; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                sp.edit().putString("tts_prof_${key}_engine", engNames[spEng.selectedItemPosition].second)
                    .putInt("tts_prof_${key}_ch_idx", spCh.selectedItemPosition).apply()
                dlg.dismiss()
            }
        })
        root.addView(actRow)
        dlg.show()
    }

    private fun openCustomCommandsScreen() {
        val et = EditText(activity).apply {
            hint = "trigger = action (one per line)"
            minLines = 5
            setText(sp.getString("ai_custom_commands_text", "") ?: "")
        }
        val dlg = AlertDialog.Builder(activity)
            .setTitle("Custom Commands")
            .setView(et)
            .setPositiveButton("Save") { _, _ ->
                sp.edit().putString("ai_custom_commands_text", et.text.toString()).apply()
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialogs.registerChildDialog(dlg)
        dlg.show()
    }

    // --- Live Mode, One-Shot Voice Command & Dictation ---
    fun toggleLiveModeFromOutside() {
        if (isLiveModeActive) stopLiveMode(false) else startLiveMode(false)
    }

    fun startLiveMode(showWindow: Boolean) {
        if (isLiveModeActive) {
            if (showWindow && liveDlg?.isShowing != true) openLiveModeWindow()
            return
        }
        isLiveModeActive = true
        liveGen++
        liveMicMuted = false
        player.safeVibrate(70L)
        playModernTone("open")
        if (showWindow) openLiveModeWindow()
        speak("Live Mode ON", "live") {
            if (isLiveModeActive && !liveMicMuted) startLiveListeningCycle(liveGen)
        }
    }

    fun stopLiveMode(silent: Boolean) {
        val wasActive = isLiveModeActive
        isLiveModeActive = false
        liveGen++
        liveIsSpeaking = false
        liveMicMuted = true
        suppressRecognizerBeepTemporarily()
        stopSpeaking()
        runCatching { liveSpeechRecognizer?.stopListening() }
        runCatching { liveSpeechRecognizer?.cancel() }
        runCatching { liveSpeechRecognizer?.destroy() }
        liveSpeechRecognizer = null
        runCatching { bargeThread?.interrupt() }
        bargeThread = null
        runCatching { liveDlg?.dismiss() }
        liveDlg = null
        handler.post { renderChat() }
        if (wasActive && !silent) {
            player.safeVibrate(260L)
            playModernTone("close")
            handler.postDelayed({ speak("Live Mode OFF", "live") }, 80L)
        }
    }

    private fun playModernTone(kind: String) {
        executor.execute {
            runCatching {
                val sr = 24000
                val notes = when (kind) {
                    "open" -> listOf(523.25 to 90, 659.25 to 90, 783.99 to 130)
                    "close" -> listOf(659.25 to 90, 440.0 to 140)
                    "mic_on" -> listOf(659.25 to 70, 880.0 to 90)
                    "mic_off" -> listOf(587.33 to 70, 392.0 to 100)
                    "thinking" -> listOf(523.25 to 65, 587.33 to 80)
                    else -> listOf(523.25 to 80)
                }
                val totalMs = notes.sumOf { it.second }
                val totalSamples = (sr * totalMs) / 1000
                val pcm = ShortArray(totalSamples)
                var offset = 0
                for ((freq, ms) in notes) {
                    val count = (sr * ms) / 1000
                    for (i in 0 until count) {
                        if (offset + i >= totalSamples) break
                        val env = sin(PI * i / count).toFloat()
                        val s = sin(2.0 * PI * freq * i / sr).toFloat() * 0.28f * env
                        pcm[offset + i] = (s * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                    }
                    offset += count
                }
                val track = android.media.AudioTrack.Builder()
                    .setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        android.media.AudioFormat.Builder()
                            .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sr)
                            .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(pcm.size * 2)
                    .setTransferMode(android.media.AudioTrack.MODE_STATIC)
                    .build()
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep((totalMs + 60).toLong())
                runCatching { track.stop(); track.release() }
            }
        }
    }

    private fun suppressRecognizerBeepTemporarily() {
        // Intentionally left empty: never alter system, notification, or ringer volumes without user action.
    }

    private fun openLiveModeWindow() {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#181A1F"))
            setPadding(24, 24, 24, 24)
        }
        val stateHeading = TextView(activity).apply {
            text = "Listening..."
            setTextColor(Color.parseColor("#80CBC4"))
            textSize = 20f
            gravity = Gravity.CENTER
            isFocusable = true
            setPadding(8, 12, 8, 12)
        }
        liveStatusTv = stateHeading
        root.addView(stateHeading)
        val tv = Button(activity).apply {
            text = "Tap to interrupt & speak"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#20232A"))
            isAllCaps = false
            textSize = 22f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setOnClickListener {
                if (liveIsSpeaking) {
                    stopSpeaking()
                    liveIsSpeaking = false
                    startLiveListeningCycle(liveGen)
                } else if (!liveMicMuted) {
                    startLiveListeningCycle(liveGen)
                }
            }
        }
        root.addView(tv)

        val btnRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val btnMic = Button(activity).apply {
            text = "Mute Microphone"
            isAllCaps = false
            textSize = 12f
            minWidth = 0
            minimumWidth = 0
            setOnClickListener {
                liveMicMuted = !liveMicMuted
                text = if (liveMicMuted) "Unmute Microphone" else "Mute Microphone"
                playModernTone(if (liveMicMuted) "mic_off" else "mic_on")
                if (liveMicMuted) {
                    suppressRecognizerBeepTemporarily()
                    runCatching { liveSpeechRecognizer?.cancel() }
                    stateHeading.text = "Microphone Muted"
                } else {
                    startLiveListeningCycle(liveGen)
                }
            }
        }
        val etLive = EditText(activity).apply {
            hint = "Ask me anything..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnEnd = Button(activity).apply {
            text = "End"
            isAllCaps = false
            textSize = 12f
            minWidth = 0
            minimumWidth = 0
            setOnClickListener {
                val typed = etLive.text.toString().trim()
                if (typed.isNotEmpty()) {
                    etLive.setText("")
                    handleLiveTurn(typed, liveGen)
                } else {
                    stopLiveMode(false)
                }
            }
        }
        etLive.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {
                btnEnd.text = if (s.isNullOrBlank()) "End" else "Send"
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        btnRow.addView(btnMic); btnRow.addView(etLive); btnRow.addView(btnEnd)
        root.addView(btnRow)

        val dlg = android.app.Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen).apply {
            setContentView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        liveDlg = dlg
        dialogs.registerChildDialog(dlg)
        dlg.setOnDismissListener {
            if (!config.isBgLiveConversationEnabled()) stopLiveMode(true)
        }
        dlg.show()
        dlg.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.parseColor("#181A1F")))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    private fun startLiveListeningCycle(gen: Int) {
        if (!isLiveModeActive || gen != liveGen || liveMicMuted) return
        handler.post {
            if (!isLiveModeActive || gen != liveGen) return@post
            liveStatusTv?.text = "Listening..."
            suppressRecognizerBeepTemporarily()
            runCatching { liveSpeechRecognizer?.destroy() }
            val sr = SpeechRecognizer.createSpeechRecognizer(activity)
            liveSpeechRecognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onError(error: Int) {
                    if (isLiveModeActive && gen == liveGen && !liveMicMuted) {
                        handler.postDelayed({ startLiveListeningCycle(gen) }, 240L)
                    }
                }
                override fun onResults(results: Bundle?) {
                    val text = results?.getStringArrayList("results_recognition")?.firstOrNull()?.trim() ?: ""
                    if (text.isEmpty()) {
                        if (isLiveModeActive && gen == liveGen && !liveMicMuted) {
                            handler.postDelayed({ startLiveListeningCycle(gen) }, 220L)
                        }
                        return
                    }
                    handleLiveTurn(text, gen)
                }
            })
            val selLang = sp.getString("ai_lang", "auto") ?: "auto"
            val intent = buildSpeechIntent(selLang, partialResults = true, suppressBeep = true)
            suppressRecognizerBeepTemporarily()
            sr.startListening(intent)
        }
    }

    private fun handleLiveTurn(spoken: String, gen: Int) {
        if (!isLiveModeActive || gen != liveGen) return
        chatMessages.add(AiChatMessage("user", spoken))

        tryAnswerApiCreditQuestion(spoken)?.let { ans ->
            speakLiveAndResume(ans, gen)
            return
        }
        tryExecuteLocalPersonalCommand(spoken, true)?.let { localReply ->
            speakLiveAndResume(localReply, gen)
            return
        }

        liveStatusTv?.text = "Thinking..."
        val hist = chatMessages.dropLast(1).takeLast(6)
        val attachments = pendingAttachments.toList()
        executor.execute {
            val (ok, raw, _) = callLlmSync(spoken, buildSystemPrompt(spoken) + "\nReply in 1-2 short spoken sentences.", hist, attachFiles = attachments)
            val reply = if (ok) handleEmbeddedCommands(raw) else raw
            handler.post {
                if (isLiveModeActive && gen == liveGen) {
                    chatMessages.add(AiChatMessage("assistant", reply))
                    speakLiveAndResume(reply, gen)
                }
            }
        }
    }

    private fun speakLiveAndResume(text: String, gen: Int) {
        if (!isLiveModeActive || gen != liveGen) return
        liveIsSpeaking = true
        liveStatusTv?.text = "Speaking..."
        startLiveBargeMonitor(gen)
        speak(text, "live") {
            liveIsSpeaking = false
            if (isLiveModeActive && gen == liveGen && !liveMicMuted) {
                handler.postDelayed({ startLiveListeningCycle(gen) }, 130L)
            }
        }
    }

    private fun startLiveBargeMonitor(gen: Int) {
        bargeThread?.interrupt()
        bargeThread = Thread {
            runCatching { Thread.sleep(220L) }
            val minBuf = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(2560)
            var rec: AudioRecord? = null
            var aec: AcousticEchoCanceler? = null
            var ns: NoiseSuppressor? = null
            try {
                rec = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf)
                if (rec.state != AudioRecord.STATE_INITIALIZED) return@Thread
                if (AcousticEchoCanceler.isAvailable()) aec = AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
                if (NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true }
                rec.startRecording()
                val buf = ShortArray(1280)
                var baseRms = 0.0
                var calCount = 0
                var hits = 0
                while (isLiveModeActive && liveIsSpeaking && gen == liveGen && !Thread.currentThread().isInterrupted) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    var sum = 0.0
                    for (i in 0 until n) sum += buf[i].toDouble() * buf[i].toDouble()
                    val rms = sqrt(sum / n)
                    if (calCount < 5) {
                        baseRms += rms
                        calCount++
                        if (calCount == 5) baseRms /= 5.0
                        continue
                    }
                    val thresh = maxOf(baseRms * 2.2 + 600.0, 1450.0)
                    if (rms > thresh) {
                        hits++
                        if (hits >= 3) {
                            handler.post {
                                if (isLiveModeActive && gen == liveGen && liveIsSpeaking) {
                                    stopSpeaking()
                                    startLiveListeningCycle(gen)
                                }
                            }
                            break
                        }
                    } else hits = 0
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { aec?.release() }
                runCatching { ns?.release() }
                runCatching { rec?.stop(); rec?.release() }
            }
        }.apply { start() }
    }

    fun startOneShotVoiceCommand() {
        runCatching { oneShotRecognizer?.destroy() }
        val sr = SpeechRecognizer.createSpeechRecognizer(activity)
        oneShotRecognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onError(error: Int) { runCatching { sr.destroy() } }
            override fun onResults(results: Bundle?) {
                val spoken = results?.getStringArrayList("results_recognition")?.firstOrNull()?.trim() ?: ""
                runCatching { sr.destroy() }
                if (spoken.isEmpty()) return
                tryExecuteLocalPersonalCommand(spoken, true)?.let {
                    speak(it, "cmd")
                    return
                }
                executor.execute {
                    val (ok, raw, _) = callLlmSync(spoken, "Output only [[PLAYER_CMD]]{\"command\":\"...\"}[[/PLAYER_CMD]] or [[CANCEL_CMD]].", emptyList())
                    if (ok && !raw.contains("[[CANCEL_CMD]]")) {
                        val rep = handleEmbeddedCommands(raw)
                        if (rep.isNotEmpty()) handler.post { speak(rep, "cmd") }
                    }
                }
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        }
        sr.startListening(intent)
    }

    private fun buildSpeechIntent(selLang: String, partialResults: Boolean, suppressBeep: Boolean): Intent {
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, partialResults)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, activity.packageName)
            if (suppressBeep) putExtra("android.speech.extra.BEEP_ENABLED", false)
            if (selLang != "auto" && selLang.isNotBlank()) {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, selLang)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, selLang)
                putExtra("android.speech.extra.LANGUAGE_PREFERENCE", selLang)
                putStringArrayListExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", arrayListOf(selLang))
                putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, true)
            } else {
                putExtra("android.speech.extra.ENABLE_LANGUAGE_DETECTION", true)
                putStringArrayListExtra(
                    "android.speech.extra.LANGUAGE_DETECTION_ALLOWED_LANGUAGES",
                    arrayListOf("hi-IN", "en-IN", "en-US", "ur-PK", "ne-NP", "ar-SA", "bn-IN", "pa-IN", "mr-IN", "gu-IN", "ta-IN", "te-IN", "kn-IN", "ml-IN")
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, Locale.getDefault().toLanguageTag())
            }
        }
    }

    private fun convertSpokenToNativeScript(spoken: String, langCode: String, onDone: (String) -> Unit) {
        val hasKey = providers.any { getActiveApiKey(it.id).isNotEmpty() }
        val hasLatin = spoken.any { it in 'a'..'z' || it in 'A'..'Z' }
        if (!hasKey || !hasLatin || langCode == "en-US" || langCode == "en-IN") {
            handler.post { onDone(spoken) }
            return
        }
        val langHint = when {
            langCode.startsWith("hi") -> "Hindi (Devanagari script)"
            langCode.startsWith("ne") -> "Nepali (Devanagari script)"
            langCode.startsWith("mr") -> "Marathi (Devanagari script)"
            langCode.startsWith("ur") -> "Urdu (Perso-Arabic Urdu script)"
            langCode.startsWith("ar") -> "Arabic (Arabic script)"
            langCode.startsWith("fa") -> "Persian/Farsi (Persian script)"
            langCode.startsWith("bn") -> "Bengali (Bengali script)"
            langCode.startsWith("pa") -> "Punjabi (Gurmukhi script)"
            langCode.startsWith("gu") -> "Gujarati (Gujarati script)"
            langCode.startsWith("ta") -> "Tamil (Tamil script)"
            langCode.startsWith("te") -> "Telugu (Telugu script)"
            langCode.startsWith("kn") -> "Kannada (Kannada script)"
            langCode.startsWith("ml") -> "Malayalam (Malayalam script)"
            langCode.startsWith("or") -> "Odia (Odia script)"
            langCode.startsWith("as") -> "Assamese (Assamese script)"
            langCode.startsWith("sd") -> "Sindhi (Arabic script)"
            else -> "auto-detected spoken language (convert Romanized Hindi/Nepali/Marathi to Devanagari, Urdu to Urdu script, Arabic to Arabic script, Bengali/Punjabi/etc. to native script; keep genuine English in English)"
        }
        val scriptSysPrompt = """
            You are a speech-to-text script normalizer. Target language: $langHint.
            Convert phonetic Romanized speech into authentic native script WITHOUT translating meaning or changing words.
            Rules:
            - Convert Romanized Hindi/Nepali/Marathi (e.g. "mera naam kya hai") to Devanagari ("मेरा नाम क्या है").
            - Convert Romanized Urdu (e.g. "aap kaise hain") to Urdu script ("آپ کیسے ہیں").
            - Convert Romanized Arabic (e.g. "kaifa haluk", "marhaba") to Arabic script ("كيف حالك", "مرحبا").
            - Keep actual English words/sentences (e.g. "open equalizer settings", "what is this video about") in English Latin script.
            - If the input mixes native words and English words, preserve authentic native script for the non-English words and English for technical/English terms.
            - Output ONLY the normalized text with zero explanation, no quotes, no prefixes.
        """.trimIndent()
        val snapTok = activeGenToken
        executor.execute {
            val (ok, converted, _) = callLlmSync(spoken, scriptSysPrompt, emptyList(), reqToken = snapTok)
            val cleaned = converted.trim().trim('"', '“', '”')
            val out = if (ok && cleaned.isNotEmpty() && !cleaned.startsWith("All configured AI")) cleaned else spoken
            handler.post { onDone(out) }
        }
    }

    private fun startVoiceDictation(
        onStateChanged: ((Boolean) -> Unit)? = null,
        onResult: (String) -> Unit
    ) {
        if (dictationListening) {
            dictationListening = false
            onStateChanged?.invoke(false)
            runCatching { dictationRecognizer?.stopListening() }
            runCatching { dictationRecognizer?.destroy() }
            dictationRecognizer = null
            return
        }
        if (ContextCompat.checkSelfPermission(activity, android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(activity, arrayOf(android.Manifest.permission.RECORD_AUDIO), 102)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
            android.widget.Toast.makeText(activity, "Speech recognition not available on this device", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        runCatching { dictationRecognizer?.destroy() }
        val sr = SpeechRecognizer.createSpeechRecognizer(activity)
        dictationRecognizer = sr
        dictationListening = true
        onStateChanged?.invoke(true)
        val selLang = sp.getString("ai_lang", "auto") ?: "auto"
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                dictationListening = false
                onStateChanged?.invoke(false)
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onError(error: Int) {
                dictationListening = false
                onStateChanged?.invoke(false)
                runCatching { sr.destroy() }
                if (dictationRecognizer === sr) dictationRecognizer = null
            }
            override fun onResults(results: Bundle?) {
                dictationListening = false
                onStateChanged?.invoke(false)
                val text = results?.getStringArrayList("results_recognition")?.firstOrNull()?.trim() ?: ""
                runCatching { sr.destroy() }
                if (dictationRecognizer === sr) dictationRecognizer = null
                if (text.isNotEmpty()) {
                    convertSpokenToNativeScript(text, selLang, onResult)
                }
            }
        })
        val intent = buildSpeechIntent(selLang, partialResults = false, suppressBeep = false)
        sr.startListening(intent)
    }
}
