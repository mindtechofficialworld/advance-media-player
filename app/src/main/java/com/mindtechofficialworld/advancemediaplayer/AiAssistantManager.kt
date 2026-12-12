package com.mindtechofficialworld.advancemediaplayer

import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.text.Editable
import android.text.TextWatcher
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.max
import kotlin.math.sqrt

data class AiProvider(
    val id: String,
    val name: String,
    val kind: String,
    val base: String,
    val hint: String,
    val defaultModels: List<String>
)

data class ChatAttachment(
    val name: String,
    val path: String? = null,
    val rawBytes: ByteArray? = null,
    val mime: String,
    val kind: String,
    val size: Long,
    var b64: String? = null,
    var fileUri: String? = null
)

data class ChatMsg(
    val role: String,
    var text: String,
    val ai: String = "",
    val model: String = "",
    val elapsed: String = "",
    val att: String = "",
    var fb: String = "",
    var skip: Boolean = false
)

interface AssistantPlayerBridge {
    fun executeAction(action: String, params: JSONObject): Pair<Boolean, String?>
    fun getStatusSnapshot(): String
}

class AiAssistantManager(
    private val activity: MainActivity,
    private val config: ConfigManager,
    private val onlineStream: OnlineStreamManager,
    private val bridge: AssistantPlayerBridge
) {
    private val sp = activity.getSharedPreferences("AiAssistantToolPrefs", Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = activity.resources.displayMetrics.density
    private fun dp(n: Int) = (n * density + 0.5f).toInt()
    private fun lp(w: Int, h: Int, wt: Float? = null): LinearLayout.LayoutParams =
        if (wt != null) LinearLayout.LayoutParams(w, h, wt) else LinearLayout.LayoutParams(w, h)

    private val providers = listOf(
        AiProvider("gemini", "Google Gemini", "gemini", "https://generativelanguage.googleapis.com/v1beta",
            "Free key: aistudio.google.com/apikey",
            listOf("gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.0-flash")),
        AiProvider("groq", "Groq", "openai", "https://api.groq.com/openai/v1",
            "Free key: console.groq.com/keys",
            listOf("llama-3.3-70b-versatile", "llama-3.1-8b-instant", "qwen/qwen3-32b")),
        AiProvider("openrouter", "OpenRouter", "openai", "https://openrouter.ai/api/v1",
            "Free key: openrouter.ai/keys. Free models end with :free",
            listOf("meta-llama/llama-3.3-70b-instruct:free", "google/gemma-3-27b-it:free")),
        AiProvider("openai", "OpenAI (ChatGPT)", "openai", "https://api.openai.com/v1",
            "Usually paid: platform.openai.com/api-keys",
            listOf("gpt-4o-mini", "gpt-4.1-mini", "gpt-4o")),
        AiProvider("xai", "xAI Grok", "openai", "https://api.x.ai/v1",
            "Paid only: console.x.ai",
            listOf("grok-3-mini", "grok-3"))
    )

    private val starterPool = listOf(
        "Suggest video ideas for my YouTube channel",
        "Share latest TalkBack screen reader news",
        "Tell me about recent AI tools and updates",
        "Give me 5 useful Android accessibility tips",
        "Write a short catchy title for my next tech video",
        "Explain how AI assistants work in simple words",
        "Share 5 productivity tips for daily smartphone use",
        "Suggest trending technology topics for content creators",
        "Write a polite email to request app feedback",
        "Give me 5 quick tips to save phone battery",
        "Tell me an interesting science fact today",
        "Help me plan a 5-minute app review script",
        "Write a short Hindi shayari about technology and dreams",
        "How can I improve audio recording quality on my phone?",
        "Write a welcoming intro script for a YouTube video"
    )

    private val languages = listOf(
        "auto" to "Auto (detect from your message)",
        "en" to "English", "hi" to "Hindi", "ur" to "Urdu", "ne" to "Nepali",
        "bn" to "Bengali", "pa" to "Punjabi", "gu" to "Gujarati", "mr" to "Marathi",
        "ta" to "Tamil", "te" to "Telugu", "kn" to "Kannada", "ml" to "Malayalam",
        "ar" to "Arabic", "fa" to "Persian", "tr" to "Turkish", "es" to "Spanish",
        "fr" to "French", "de" to "German", "it" to "Italian", "pt" to "Portuguese",
        "ru" to "Russian", "zh" to "Chinese (Simplified)", "ja" to "Japanese", "ko" to "Korean"
    )

    fun getRawKey(pid: String): String = (sp.getString("key_$pid", "") ?: "").trim()
    fun isKeyDisabled(pid: String): Boolean = sp.getBoolean("key_disabled_$pid", false)
    fun setKeyDisabled(pid: String, dis: Boolean) { sp.edit().putBoolean("key_disabled_$pid", dis).apply() }
    fun getKey(pid: String): String = if (isKeyDisabled(pid)) "" else getRawKey(pid)
    fun setKey(pid: String, key: String) { sp.edit().putString("key_$pid", key.trim()).putBoolean("key_disabled_$pid", false).apply() }
    fun removeKey(pid: String) { sp.edit().remove("key_$pid").remove("key_disabled_$pid").apply() }
    fun anyKey(): Boolean = providers.any { getKey(it.id).isNotEmpty() }

    fun getModels(pid: String): List<String> {
        val saved = sp.getString("models_$pid", "") ?: ""
        val list = saved.lines().map { it.trim() }.filter { it.isNotEmpty() }
        return list.ifEmpty { providers.find { it.id == pid }?.defaultModels ?: emptyList() }
    }
    fun setModels(pid: String, list: List<String>) { sp.edit().putString("models_$pid", list.joinToString("\n")).apply() }
    fun getPrefModel(pid: String): String {
        val ms = getModels(pid)
        val pref = sp.getString("pref_$pid", "") ?: ""
        return if (ms.contains(pref)) pref else (ms.firstOrNull() ?: "")
    }
    fun setPrefModel(pid: String, m: String) { sp.edit().putString("pref_$pid", m).apply() }

    fun getEmojiMode(): String = sp.getString("ai_emoji_mode", "default") ?: "default"
    fun setEmojiMode(v: String) { sp.edit().putString("ai_emoji_mode", v).apply() }
    fun getToneMode(): String = sp.getString("ai_tone_mode", "default") ?: "default"
    fun setToneMode(v: String) { sp.edit().putString("ai_tone_mode", v).apply() }
    fun getCustomInstruction(): String = (sp.getString("ai_custom_instruction", "") ?: "").trim()
    fun setCustomInstruction(v: String) { sp.edit().putString("ai_custom_instruction", v.trim()).apply() }
    fun isPersonalAssistantEnabled(): Boolean = sp.getBoolean("ai_personal_assistant_enabled", true)
    fun setPersonalAssistantEnabled(v: Boolean) { sp.edit().putBoolean("ai_personal_assistant_enabled", v).apply() }
    fun isBgLiveConversationEnabled(): Boolean = sp.getBoolean("ai_bg_live_conversation", false)
    fun setBgLiveConversationEnabled(v: Boolean) { sp.edit().putBoolean("ai_bg_live_conversation", v).apply() }
    fun isTtsReadEmojiEnabled(): Boolean = sp.getBoolean("tts_read_emoji", false)
    fun setTtsReadEmojiEnabled(v: Boolean) { sp.edit().putBoolean("tts_read_emoji", v).apply() }
    fun isAutoReadEnabled(): Boolean = sp.getBoolean("tts_auto", false)
    fun setAutoReadEnabled(v: Boolean) { sp.edit().putBoolean("tts_auto", v).apply() }
    fun getLangCode(): String = sp.getString("lang_code", "auto") ?: "auto"
    fun setLangCode(v: String) { sp.edit().putString("lang_code", v).apply() }

    fun loadCustomCommands(): MutableList<String> {
        val out = mutableListOf<String>()
        val raw = sp.getString("ai_custom_commands_json", "") ?: ""
        if (raw.isNotEmpty()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i, "").trim()
                    if (s.isNotEmpty()) out.add(s)
                }
            } catch (_: Exception) {}
        }
        return out
    }
    fun saveCustomCommands(list: List<String>) {
        val arr = JSONArray()
        for (s in list) if (s.trim().isNotEmpty()) arr.put(s.trim())
        sp.edit().putString("ai_custom_commands_json", arr.toString()).apply()
    }

    private var commandsMap: Map<String, List<String>>? = null
    private fun getCommandsMap(): Map<String, List<String>> {
        commandsMap?.let { return it }
        val map = mutableMapOf<String, List<String>>()
        try {
            activity.assets.open("commands.txt").bufferedReader().useLines { lines ->
                lines.forEach { raw ->
                    val ln = raw.trim()
                    if (ln.isNotEmpty() && !ln.startsWith("#")) {
                        val parts = ln.split("|", limit = 2)
                        if (parts.size == 2) {
                            map[parts[0].trim()] = parts[1].split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        commandsMap = map
        return map
    }

    private fun matchCmd(low: String, key: String): Boolean {
        val list = getCommandsMap()[key] ?: return false
        return list.any { low == it || low.contains(it) }
    }

    private fun isEndLiveRequest(low: String): Boolean {
        if (matchCmd(low, "end_live")) return true
        val hasLive = listOf("live", "लाइव", "लाइफ", "लाईव", "लाइभ").any { low.contains(it) }
        if (hasLive) {
            val stops = listOf("stop", "end", "close", "exit", "off", "band", "khatam", "rok",
                "बंद", "बन्द", "स्टॉप", "स्टोप", "खत्म", "खतम", "रोक", "ऑफ", "एंड", "समाप्त")
            if (stops.any { low.contains(it) }) return true
        }
        return false
    }

    private fun isDeleteRequest(low: String): Boolean {
        return matchCmd(low, "delete_refuse") && !low.contains("favorite") && !low.contains("recent")
    }

    private var ttsObj: TextToSpeech? = null
    private var ttsReady = false
    private var ttsLoadedEngine: String? = null
    private var speechGen = 0
    private var speechDoneCb: (() -> Unit)? = null
    private var activePlayBtn: Button? = null

    private fun ensureTts(cb: (Boolean) -> Unit) {
        val want = sp.getString("tts_engine", "com.google.android.tts") ?: "com.google.android.tts"
        if (ttsObj != null && ttsReady && ttsLoadedEngine == want) { cb(true); return }
        shutdownTts()
        var called = false
        val listener = TextToSpeech.OnInitListener { status ->
            if (called) return@OnInitListener
            called = true
            ttsReady = (status == TextToSpeech.SUCCESS)
            if (ttsReady) ttsLoadedEngine = want
            mainHandler.post { cb(ttsReady) }
        }
        ttsObj = try { TextToSpeech(activity, listener, want) } catch (_: Exception) { TextToSpeech(activity, listener) }
    }

    fun shutdownTts() {
        speechGen++
        speechDoneCb = null
        try { ttsObj?.stop(); ttsObj?.shutdown() } catch (_: Exception) {}
        ttsObj = null; ttsReady = false; ttsLoadedEngine = null
    }

    fun resetSpeaking() {
        speechGen++
        speechDoneCb = null
        try { ttsObj?.stop() } catch (_: Exception) {}
        activePlayBtn?.let { it.text = "Play"; it.contentDescription = "Play this message" }
        activePlayBtn = null
    }

    private fun cleanForSpeech(text: String): String {
        var s = text.replace("**", "").replace("`", "").replace(Regex("^#+\\s*", RegexOption.MULTILINE), "")
        if (!isTtsReadEmojiEnabled()) {
            s = s.replace(Regex("[\\uD83C-\\uDBFF\\uDC00-\\uDFFF]+"), " ")
        }
        return s.trim()
    }

    fun ttsSpeak(text: String, btn: Button? = null, onDone: (() -> Unit)? = null) {
        val clean = cleanForSpeech(text)
        if (clean.isEmpty()) { onDone?.invoke(); return }
        ensureTts { ok ->
            if (!ok) { onDone?.invoke(); return@ensureTts }
            if (activePlayBtn != null && activePlayBtn != btn) resetSpeaking()
            speechGen++
            val myGen = speechGen
            speechDoneCb = onDone
            activePlayBtn = btn
            btn?.let { it.text = "Pause"; it.contentDescription = "Pause this message" }
            try {
                ttsObj?.stop()
                ttsObj?.setSpeechRate(sp.getInt("tts_speed", 100) / 100f)
                ttsObj?.setPitch(sp.getInt("tts_pitch", 100) / 100f)
                val code = getLangCode()
                val loc = when {
                    code != "auto" -> Locale(code)
                    clean.any { it in '\u0900'..'\u097F' } -> Locale("hi", "IN")
                    else -> Locale.getDefault()
                }
                ttsObj?.language = loc
                val b = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, sp.getInt("tts_volume", 100) / 100f) }
                val chunks = clean.chunked(650)
                chunks.forEachIndexed { idx, ch ->
                    val mode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                    ttsObj?.speak(ch, mode, b, "ai_${myGen}_$idx")
                }
            } catch (_: Exception) {}

            val startUp = SystemClock.uptimeMillis()
            var seenSpeaking = false
            var silentTicks = 0
            val poll = object : Runnable {
                override fun run() {
                    if (myGen != speechGen) return
                    val speaking = try { ttsObj?.isSpeaking == true } catch (_: Exception) { false }
                    if (speaking) {
                        seenSpeaking = true; silentTicks = 0
                        mainHandler.postDelayed(this, 350)
                    } else if (!seenSpeaking && (SystemClock.uptimeMillis() - startUp) < 4000) {
                        mainHandler.postDelayed(this, 350)
                    } else {
                        silentTicks++
                        if (silentTicks >= 3 || !seenSpeaking) {
                            activePlayBtn?.let { it.text = "Play"; it.contentDescription = "Play this message" }
                            activePlayBtn = null
                            val cb = speechDoneCb
                            speechDoneCb = null
                            cb?.invoke()
                        } else {
                            mainHandler.postDelayed(this, 350)
                        }
                    }
                }
            }
            mainHandler.postDelayed(poll, 450)
        }
    }

    private fun playToneBurst(toneType: Int, durMs: Int, volPct: Int) {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, volPct)
            tg.startTone(toneType, durMs)
            mainHandler.postDelayed({ try { tg.stopTone(); tg.release() } catch (_: Exception) {} }, (durMs + 120).toLong())
        } catch (_: Exception) {}
    }

    private fun playSoundCue(kind: String) {
        mainHandler.post {
            when (kind) {
                "live_open" -> {
                    playToneBurst(ToneGenerator.TONE_PROP_ACK, 160, 100)
                    mainHandler.postDelayed({ playToneBurst(ToneGenerator.TONE_PROP_BEEP, 220, 100) }, 180)
                }
                "live_close" -> {
                    playToneBurst(ToneGenerator.TONE_PROP_NACK, 220, 100)
                    mainHandler.postDelayed({ playToneBurst(ToneGenerator.TONE_SUP_PIP, 170, 98) }, 190)
                }
                "mic_on" -> playToneBurst(ToneGenerator.TONE_SUP_PIP, 95, 72)
                "mic_off" -> playToneBurst(ToneGenerator.TONE_PROP_NACK, 95, 68)
                "speech_sent" -> playToneBurst(ToneGenerator.TONE_PROP_ACK, 90, 82)
            }
        }
    }

    private fun vibrateMs(ms: Long) {
        try {
            val vib = activity.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            if (Build.VERSION.SDK_INT >= 26) vib.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
            else @Suppress("DEPRECATION") vib.vibrate(ms)
        } catch (_: Exception) {}
    }

    private fun isOnline(): Boolean {
        return try {
            val cm = activity.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            @Suppress("DEPRECATION")
            cm.activeNetworkInfo?.isConnected == true
        } catch (_: Exception) { true }
    }

    @Volatile var isLiveModeActive = false
    private var liveMicEnabled = true
    private var liveTurnBusy = false
    private var liveIsSpeaking = false
    private var liveSessionGen = 0
    private var liveListenGen = 0
    @Volatile private var liveBargeGen = 0
    private var liveRecognizer: SpeechRecognizer? = null
    private var oneShotRecognizer: SpeechRecognizer? = null
    private var oneShotActive = false
    private var liveDlg: Dialog? = null
    private var liveStatusTv: TextView? = null
    private var liveMicBtn: Button? = null

    private fun stopLiveBargeMonitor() { liveBargeGen++ }

    private fun startLiveBargeMonitor() {
        stopLiveBargeMonitor()
        if (!isLiveModeActive || !liveMicEnabled || !liveIsSpeaking) return
        val myGen = liveBargeGen
        val am = activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val isHeadset = try {
            @Suppress("DEPRECATION")
            am?.isWiredHeadsetOn == true || am?.isBluetoothA2dpOn == true || am?.isBluetoothScoOn == true
        } catch (_: Exception) { false }

        Thread {
            var rec: AudioRecord? = null
            var aec: AcousticEchoCanceler? = null
            var ns: NoiseSuppressor? = null
            var triggered = false
            try {
                val sr = 16000
                val minB = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val bufBytes = max(5120, minB)
                val sources = intArrayOf(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    MediaRecorder.AudioSource.MIC
                )
                for (src in sources) {
                    try {
                        val candidate = AudioRecord(src, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufBytes)
                        if (candidate.state == AudioRecord.STATE_INITIALIZED) { rec = candidate; break }
                        else candidate.release()
                    } catch (_: Exception) {}
                }
                val r = rec ?: return@Thread
                val sid = r.audioSessionId
                try { if (AcousticEchoCanceler.isAvailable()) { aec = AcousticEchoCanceler.create(sid); aec?.enabled = true } } catch (_: Exception) {}
                try { if (NoiseSuppressor.isAvailable()) { ns = NoiseSuppressor.create(sid); ns?.enabled = true } } catch (_: Exception) {}

                r.startRecording()
                val frameLen = 1280
                val buf = ShortArray(frameLen)
                var frames = 0
                var baseSum = 0.0
                var baseRms = 600.0
                var hits = 0
                val reqHits = if (isHeadset) 2 else 3

                while (frames < 2250 && liveBargeGen == myGen && isLiveModeActive) {
                    val n = r.read(buf, 0, frameLen)
                    if (n <= 0) break
                    var sq = 0.0; var cnt = 0
                    var i = 0
                    while (i < n) {
                        val v = buf[i].toDouble()
                        sq += v * v; cnt++; i += 8
                    }
                    val rms = if (cnt > 0) sqrt(sq / cnt) else 0.0
                    frames++
                    if (frames <= 5) {
                        baseSum += rms; baseRms = baseSum / frames
                    } else {
                        val thresh = if (isHeadset) max(baseRms * 1.9 + 320.0, 700.0) else max(baseRms * 2.2 + 600.0, 1450.0)
                        if (rms > thresh) {
                            hits++
                            if (hits >= reqHits) { triggered = true; break }
                        } else {
                            hits = 0
                            baseRms = baseRms * 0.88 + rms * 0.12
                        }
                    }
                }
            } catch (_: Exception) {}
            try { rec?.stop() } catch (_: Exception) {}
            try { aec?.release() } catch (_: Exception) {}
            try { ns?.release() } catch (_: Exception) {}
            try { rec?.release() } catch (_: Exception) {}

            if (triggered && liveBargeGen == myGen && isLiveModeActive) {
                mainHandler.post {
                    if (liveBargeGen != myGen || !isLiveModeActive || !liveIsSpeaking || liveTurnBusy) return@post
                    stopLiveBargeMonitor()
                    liveIsSpeaking = false
                    resetSpeaking()
                    updateLiveUi("Listening...")
                    playSoundCue("mic_on")
                    val sg = liveSessionGen
                    mainHandler.postDelayed({
                        if (sg == liveSessionGen && isLiveModeActive && liveMicEnabled && !liveTurnBusy && !liveIsSpeaking) {
                            startLiveListeningCycle()
                        }
                    }, 140)
                }
            }
        }.start()
    }

    private fun stopLiveRecognizerOnly() {
        liveListenGen++
        try { liveRecognizer?.cancel(); liveRecognizer?.stopListening(); liveRecognizer?.destroy() } catch (_: Exception) {}
        liveRecognizer = null
    }

    private fun updateLiveUi(status: String? = null) {
        mainHandler.post {
            val s = status ?: if (liveMicEnabled) "Listening..." else "Microphone OFF"
            liveStatusTv?.text = s
            liveStatusTv?.contentDescription = s
            liveMicBtn?.text = if (liveMicEnabled) "Mic ON" else "Mic OFF"
        }
    }

    private fun scheduleNextLiveListen(delayMs: Long = 450L) {
        if (!isLiveModeActive || !liveMicEnabled) { updateLiveUi(); return }
        val mg = liveListenGen
        val sg = liveSessionGen
        mainHandler.postDelayed({
            if (mg == liveListenGen && sg == liveSessionGen && isLiveModeActive && liveMicEnabled && !liveTurnBusy && !liveIsSpeaking) {
                startLiveListeningCycle()
            }
        }, delayMs)
    }

    private fun speakLiveAndResume(reply: String) {
        stopLiveRecognizerOnly()
        stopLiveBargeMonitor()
        if (!isLiveModeActive) return
        val sg = liveSessionGen
        liveIsSpeaking = true
        updateLiveUi("Speaking...")
        ttsSpeak(reply, null) {
            stopLiveBargeMonitor()
            liveIsSpeaking = false
            if (sg == liveSessionGen && isLiveModeActive && liveMicEnabled && !liveTurnBusy) {
                scheduleNextLiveListen(380L)
            } else {
                updateLiveUi()
            }
        }
        mainHandler.postDelayed({
            if (sg == liveSessionGen && isLiveModeActive && liveMicEnabled && liveIsSpeaking && !liveTurnBusy) {
                startLiveBargeMonitor()
            }
        }, 280)
    }

    private fun startLiveListeningCycle() {
        if (!isLiveModeActive || !liveMicEnabled || liveTurnBusy || liveIsSpeaking) {
            stopLiveRecognizerOnly(); return
        }
        stopLiveBargeMonitor()
        stopLiveRecognizerOnly()
        val mg = liveListenGen
        val sg = liveSessionGen
        updateLiveUi("Listening...")
        try {
            if (!SpeechRecognizer.isRecognitionAvailable(activity)) return
            val sr = SpeechRecognizer.createSpeechRecognizer(activity)
            liveRecognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(p: Bundle?) { if (mg == liveListenGen) updateLiveUi("Listening...") }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(v: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(b: Bundle?) {}
                override fun onEvent(t: Int, b: Bundle?) {}
                override fun onError(code: Int) {
                    if (mg != liveListenGen || sg != liveSessionGen) return
                    stopLiveRecognizerOnly()
                    if (isLiveModeActive && liveMicEnabled && !liveTurnBusy && !liveIsSpeaking) scheduleNextLiveListen(500L)
                }
                override fun onResults(bundle: Bundle?) {
                    if (mg != liveListenGen || sg != liveSessionGen) return
                    val list = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    stopLiveRecognizerOnly()
                    val spoken = list?.firstOrNull()?.trim() ?: ""
                    if (spoken.isNotEmpty() && isLiveModeActive) {
                        sendLiveTurn(spoken, true)
                    } else if (isLiveModeActive && liveMicEnabled && !liveTurnBusy && !liveIsSpeaking) {
                        scheduleNextLiveListen(400L)
                    }
                }
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                val lc = getLangCode()
                if (lc != "auto") putExtra(RecognizerIntent.EXTRA_LANGUAGE, lc)
            }
            sr.startListening(intent)
        } catch (_: Exception) {
            stopLiveRecognizerOnly()
        }
    }

    private fun sendLiveTurn(qText: String, fromVoice: Boolean) {
        stopLiveBargeMonitor()
        if (qText.isBlank()) { liveTurnBusy = false; scheduleNextLiveListen(450L); return }
        if (fromVoice) playSoundCue("speech_sent")
        liveTurnBusy = true
        updateLiveUi("Thinking...")
        chatHistory.add(ChatMsg("user", qText))

        val (handledLocal, localReply) = tryExecuteLocalCommand(qText, false)
        if (handledLocal && !localReply.isNullOrEmpty()) {
            chatHistory.add(ChatMsg("assistant", localReply, "Personal Assistant", "Live"))
            liveTurnBusy = false
            if (isLiveModeActive) speakLiveAndResume(localReply)
            return
        }

        if (!anyKey()) {
            val msg = "मुझे समझ में नहीं आया, क्या आप दोबारा रिपीट कर सकते हैं? ओपन बातचीत के लिए AI Settings में API key जोड़ें।"
            chatHistory.add(ChatMsg("assistant", msg, "Live Mode", "Offline"))
            liveTurnBusy = false
            speakLiveAndResume(msg)
            return
        }
        if (!isOnline()) {
            liveTurnBusy = false
            speakLiveAndResume("No internet connection")
            return
        }

        val sg = liveSessionGen
        callAiProvidersAsync(qText, emptyList()) { ok, reply, aiName, modelName ->
            if (sg != liveSessionGen || !isLiveModeActive) { liveTurnBusy = false; return@callAiProvidersAsync }
            liveTurnBusy = false
            if (ok && reply.isNotEmpty()) {
                val cleaned = processAiCommands(reply, qText)
                chatHistory.add(ChatMsg("assistant", cleaned, aiName, modelName))
                if (isLiveModeActive) speakLiveAndResume(cleaned)
            } else {
                speakLiveAndResume(reply.ifEmpty { "Could not get a response right now. Please try again." })
            }
        }
    }

    fun startLiveMode(showWindow: Boolean) {
        stopLiveBargeMonitor()
        stopLiveRecognizerOnly()
        liveSessionGen++
        val mySg = liveSessionGen
        isLiveModeActive = true
        liveTurnBusy = false
        liveIsSpeaking = false
        liveMicEnabled = true
        vibrateMs(30)
        Toast.makeText(activity, "Live Mode ON", Toast.LENGTH_SHORT).show()
        playSoundCue("live_open")
        if (showWindow) {
            openLiveWindow(mySg)
        } else {
            mainHandler.postDelayed({
                if (mySg == liveSessionGen && isLiveModeActive && liveMicEnabled && !liveTurnBusy && !liveIsSpeaking) {
                    startLiveListeningCycle()
                }
            }, 620)
        }
    }

    fun stopLiveMode(silent: Boolean) {
        val wasActive = isLiveModeActive
        liveSessionGen++
        isLiveModeActive = false
        liveTurnBusy = false
        liveIsSpeaking = false
        stopLiveBargeMonitor()
        stopLiveRecognizerOnly()
        resetSpeaking()
        try { liveDlg?.dismiss() } catch (_: Exception) {}
        liveDlg = null; liveStatusTv = null; liveMicBtn = null
        if (wasActive) {
            vibrateMs(30)
            Toast.makeText(activity, "Live Mode OFF", Toast.LENGTH_SHORT).show()
            playSoundCue("live_close")
        }
    }

    fun toggleLiveModeFromOutside() {
        if (isLiveModeActive) stopLiveMode(false) else startLiveMode(false)
    }

    private fun openLiveWindow(mySg: Int) {
        try { liveDlg?.dismiss() } catch (_: Exception) {}
        val d = Dialog(activity)
        liveDlg = d
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK); setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val stTv = TextView(activity).apply {
            text = "Listening..."; setTextColor(Color.WHITE); textSize = 24f; gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD); setPadding(dp(8), dp(12), dp(8), dp(12))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        liveStatusTv = stTv
        root.addView(stTv, lp(-1, -2))

        val spacer = View(activity).apply {
            isClickable = true; contentDescription = "Tap to interrupt and speak"
            setOnClickListener {
                if (liveIsSpeaking) {
                    stopLiveBargeMonitor(); liveIsSpeaking = false; resetSpeaking()
                    updateLiveUi("Listening...")
                    mainHandler.postDelayed({ if (isLiveModeActive && liveMicEnabled) startLiveListeningCycle() }, 150)
                }
            }
        }
        root.addView(spacer, lp(-1, 0, 1f))

        val bottomRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val micToggle = Button(activity).apply {
            setAllCaps(false); text = "Mic ON"; textSize = 11f
            setOnClickListener {
                liveMicEnabled = !liveMicEnabled
                updateLiveUi()
                if (liveMicEnabled) {
                    playSoundCue("mic_on")
                    mainHandler.postDelayed({ if (isLiveModeActive && liveMicEnabled && !liveTurnBusy && !liveIsSpeaking) startLiveListeningCycle() }, 320)
                } else {
                    stopLiveBargeMonitor(); stopLiveRecognizerOnly(); playSoundCue("mic_off")
                }
            }
        }
        liveMicBtn = micToggle
        val typeBox = EditText(activity).apply { hint = "Type message"; setSingleLine(true); setTextColor(Color.WHITE) }
        val sendBtn = Button(activity).apply {
            setAllCaps(false); text = "Send"; textSize = 11f; visibility = View.GONE
            setOnClickListener {
                val txt = typeBox.text.toString().trim()
                if (txt.isEmpty()) return@setOnClickListener
                typeBox.setText("")
                stopLiveBargeMonitor(); stopLiveRecognizerOnly()
                sendLiveTurn(txt, false)
            }
        }
        typeBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) { sendBtn.visibility = if (e?.toString()?.trim()?.isNotEmpty() == true) View.VISIBLE else View.GONE }
        })
        val endBtn = Button(activity).apply {
            setAllCaps(false); text = "End Live"; textSize = 11f
            setOnClickListener { stopLiveMode(false) }
        }
        bottomRow.addView(micToggle, lp(-2, -2))
        bottomRow.addView(typeBox, lp(0, -2, 1f))
        bottomRow.addView(sendBtn, lp(-2, -2))
        bottomRow.addView(endBtn, lp(-2, -2))
        root.addView(bottomRow, lp(-1, -2))

        d.setOnDismissListener {
            liveDlg = null; liveStatusTv = null; liveMicBtn = null
            if (!isBgLiveConversationEnabled()) stopLiveMode(true)
        }
        d.setContentView(root)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.BLACK))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        d.show()
        mainHandler.postDelayed({
            if (mySg == liveSessionGen && isLiveModeActive && liveMicEnabled && !liveTurnBusy && !liveIsSpeaking) {
                startLiveListeningCycle()
            }
        }, 620)
    }

    fun startOneShotVoiceCommand() {
        if (oneShotActive) {
            try { oneShotRecognizer?.stopListening(); oneShotRecognizer?.destroy() } catch (_: Exception) {}
            oneShotRecognizer = null; oneShotActive = false; return
        }
        try {
            if (!SpeechRecognizer.isRecognitionAvailable(activity)) return
            val sr = SpeechRecognizer.createSpeechRecognizer(activity)
            oneShotRecognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(p: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(v: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(b: Bundle?) {}
                override fun onEvent(t: Int, b: Bundle?) {}
                override fun onError(code: Int) {
                    oneShotActive = false; try { oneShotRecognizer?.destroy() } catch (_: Exception) {}; oneShotRecognizer = null
                }
                override fun onResults(bundle: Bundle?) {
                    val spoken = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim() ?: ""
                    oneShotActive = false; try { oneShotRecognizer?.destroy() } catch (_: Exception) {}; oneShotRecognizer = null
                    if (spoken.isEmpty()) return
                    val (handled, reply) = tryExecuteLocalCommand(spoken, true)
                    if (handled) {
                        if (!reply.isNullOrEmpty()) Toast.makeText(activity, reply, Toast.LENGTH_SHORT).show()
                        return
                    }
                    if (anyKey() && isOnline()) {
                        callAiProvidersAsync(spoken, emptyList()) { ok, rep, _, _ ->
                            if (ok && rep.contains("[[PLAYER_CMD]]")) {
                                val res = processAiCommands(rep, spoken)
                                if (res.isNotEmpty()) Toast.makeText(activity, res, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            }
            sr.startListening(intent)
            oneShotActive = true
        } catch (_: Exception) {
            oneShotActive = false; oneShotRecognizer = null
        }
    }

    private fun tryExecuteLocalCommand(rawText: String, isOneShot: Boolean): Pair<Boolean, String?> {
        val t = rawText.trim()
        if (t.isEmpty()) return false to null
        val low = t.lowercase()
        if (isDeleteRequest(low)) return true to "Main kisi bhi file ya folder ko delete nahi kar sakta."
        if (isEndLiveRequest(low)) {
            stopLiveMode(false)
            return true to "Live mode band kar diya gaya hai."
        }
        if (!isOneShot && anyKey()) return false to null
        if (!isPersonalAssistantEnabled() && !isOneShot) return false to null

        val mentionsSettings = low.contains("setting") || low.contains("सेटिंग")
        val hasOn = listOf("turn on", "enable", " on", "ऑन", "चालू", "शुरू").any { low.contains(it) }
        val hasOff = listOf("turn off", "disable", " off", "ऑफ", "बंद").any { low.contains(it) }
        val wantOn: Boolean? = when { hasOn && !hasOff -> true; hasOff && !hasOn -> false; else -> null }

        fun runAct(act: String, block: JSONObject.() -> Unit = {}): Pair<Boolean, String?> {
            val o = JSONObject().apply { put("action", act); block() }
            return bridge.executeAction(act, o)
        }

        if (matchCmd(low, "next")) return runAct("next")
        if (matchCmd(low, "previous")) return runAct("previous")
        if (matchCmd(low, "rewind")) return runAct("rewind")
        if (matchCmd(low, "forward")) return runAct("forward")
        if (matchCmd(low, "bg_play")) return runAct(if (mentionsSettings) "settings_bg_play" else "player_bg_play") { wantOn?.let { put("enabled", it) } }
        if (matchCmd(low, "auto_play")) return runAct(if (mentionsSettings) "settings_auto_play" else "player_auto_play") { wantOn?.let { put("enabled", it) } }
        if (matchCmd(low, "repeat")) return runAct("repeat") { wantOn?.let { put("enabled", it) } }
        if (matchCmd(low, "shuffle")) return runAct("shuffle") { wantOn?.let { put("enabled", it) } }
        if (matchCmd(low, "favorite")) return runAct("favorite") { wantOn?.let { put("enabled", it) } }
        if (matchCmd(low, "orientation")) return runAct("orientation")
        if (matchCmd(low, "equalizer")) return runAct(if (mentionsSettings && wantOn != null) "settings_equalizer" else "equalizer") { wantOn?.let { put("enabled", it) } }
        if (matchCmd(low, "open_settings")) return runAct("open_settings") { put("section", low) }
        val safePlay = low.replace("प्लेलिस्ट", " ").replace("प्लेबैक", " ").replace("playlist", " ").replace("playback", " ")
        if (matchCmd(safePlay, "pause")) return runAct("pause")
        if (matchCmd(safePlay, "play")) return runAct("play")
        return false to null
    }

    private fun processAiCommands(replyText: String, origUserText: String): String {
        var work = replyText.replace(Regex("<think>[\\s\\S]*?</think>\\s*"), "")
        val mediaRegex = Regex("\\[\\[MEDIA_CMD\\]\\]([\\s\\S]*?)\\[\\[/MEDIA_CMD\\]\\]")
        mediaRegex.findAll(work).forEach { m ->
            val raw = m.groupValues[1].trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            try {
                val arr = JSONObject(raw).optJSONArray("tasks")
                if (arr != null) {
                    val playUrls = mutableListOf<String>()
                    var playMode = "audio"; var playQ = ""
                    for (i in 0 until arr.length()) {
                        val tk = arr.optJSONObject(i) ?: continue
                        val act = tk.optString("action", "").lowercase()
                        if (act == "download") {
                            val u = tk.optString("url", "")
                            if (u.startsWith("http")) {
                                onlineStream.startDownloadFromAi(u, tk.optString("type", "video"), tk.optString("quality", ""), tk.optString("format", ""), tk.optString("title", ""))
                            }
                        } else if (act == "play" || act == "play_queue") {
                            playMode = if (tk.optString("type", "audio").lowercase() == "video") "video" else "audio"
                            playQ = tk.optString("quality", "")
                            val uArr = tk.optJSONArray("urls")
                            if (uArr != null) {
                                for (j in 0 until uArr.length()) {
                                    val u = uArr.optString(j, "")
                                    if (u.startsWith("http")) playUrls.add(u)
                                }
                            }
                            val su = tk.optString("url", "")
                            if (su.startsWith("http") && playUrls.isEmpty()) playUrls.add(su)
                        }
                    }
                    if (playUrls.isNotEmpty()) {
                        mainHandler.postDelayed({ onlineStream.playLinksFromAi(playUrls, playMode, playQ) }, 200)
                    }
                }
            } catch (_: Exception) {}
        }
        work = work.replace(mediaRegex, "").trim()

        val playerRegex = Regex("\\[\\[PLAYER_CMD\\]\\]([\\s\\S]*?)\\[\\[/PLAYER_CMD\\]\\]")
        val results = mutableListOf<String>()
        playerRegex.findAll(work).forEach { m ->
            val raw = m.groupValues[1].trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            try {
                val obj = JSONObject(raw)
                val list = mutableListOf<JSONObject>()
                val arr = obj.optJSONArray("actions")
                if (arr != null) {
                    for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { list.add(it) }
                } else if (obj.has("action")) {
                    list.add(obj)
                }
                if (isPersonalAssistantEnabled()) {
                    for (cmd in list) {
                        val act = cmd.optString("action", "").lowercase()
                        val (_, resMsg) = if (act == "end_live" || act == "stop_live") {
                            stopLiveMode(false); true to "Live mode ended."
                        } else {
                            bridge.executeAction(act, cmd)
                        }
                        if (!resMsg.isNullOrEmpty()) results.add(resMsg)
                    }
                }
            } catch (_: Exception) {}
        }
        work = work.replace(playerRegex, "").trim()
        if (work.isEmpty() && results.isNotEmpty()) work = results.joinToString(" ")
        return work
    }

    private fun buildSystemPrompt(): String {
        val sb = StringBuilder()
        sb.append("You are a helpful AI assistant inside Advance Media Player, built for blind users using TalkBack/Jieshuo screen readers. Keep answers clear, well organized, and avoid tables. ")
        sb.append("You ONLY accept Audio and Video files up to 1 GB (max 3 files). ")
        sb.append("For media link download/play requests, append [[MEDIA_CMD]]{\"tasks\":[{\"action\":\"download\",\"url\":\"...\",\"type\":\"video\",\"quality\":\"720p\",\"format\":\"MP4\"},{\"action\":\"play_queue\",\"urls\":[\"...\"],\"type\":\"audio\"}]}[[/MEDIA_CMD]]. ")
        when (getEmojiMode()) {
            "more" -> sb.append("Use plenty of relevant emojis. ")
            "less" -> sb.append("Use almost no emojis. ")
        }
        val tone = getToneMode()
        if (tone != "default") sb.append("Speak in a $tone tone. ")
        val ci = getCustomInstruction()
        if (ci.isNotEmpty()) sb.append("User custom instructions: $ci. ")
        if (isPersonalAssistantEnabled()) {
            sb.append(bridge.getStatusSnapshot()).append(" ")
            sb.append("You can control the player, folders, playlists, equalizer, rename files, and settings via [[PLAYER_CMD]]{\"actions\":[{\"action\":\"...\"}]}[[/PLAYER_CMD]]. Never delete files or folders. Valid actions: end_live, play, pause, play_pause, next, previous, rewind (seconds), forward (seconds), seek_to (time), ab_loop (start, end), loop_toggle, speed (value), pitch (value), set_volume (percent), repeat, shuffle, favorite, orientation, equalizer, apply_effect (effect), reset_equalizer, player_bg_play, player_sleep_timer (seconds), player_auto_play, settings_bg_play, settings_auto_play, open_settings (section), open_folder (folder), rename_file (target, new_name), create_playlist (name), play_media_by_name (query), play_last_track, file_info (target). ")
            val cmds = loadCustomCommands()
            if (cmds.isNotEmpty()) sb.append("Custom voice commands: ${cmds.joinToString(" | ")}. ")
        }
        val lc = getLangCode()
        if (lc == "auto") sb.append("Reply in the same language the user uses.")
        else sb.append("Reply only in ${languages.find { it.first == lc }?.second ?: lc}.")
        return sb.toString()
    }

    private val chatHistory = mutableListOf<ChatMsg>()
    private var selectedModelKey: String
        get() = sp.getString("last_selection", "AUTO") ?: "AUTO"
        set(v) { sp.edit().putString("last_selection", v).apply() }

    private fun callAiProvidersAsync(
        userText: String,
        atts: List<ChatAttachment>,
        cb: (ok: Boolean, reply: String, aiName: String, model: String) -> Unit
    ) {
        Thread {
            val needGemini = atts.any { it.kind == "audio" || it.kind == "video" }
            val plan = mutableListOf<Pair<AiProvider, String>>()
            val sel = selectedModelKey
            if (sel != "AUTO" && sel.contains("|")) {
                val (pid, mod) = sel.split("|", limit = 2)
                val p = providers.find { it.id == pid }
                if (p != null && getKey(p.id).isNotEmpty()) plan.add(p to mod)
            }
            if (plan.isEmpty()) {
                for (p in providers) {
                    if (getKey(p.id).isNotEmpty() && (!needGemini || p.kind == "gemini")) {
                        val m = getPrefModel(p.id)
                        if (m.isNotEmpty()) plan.add(p to m)
                    }
                }
            }
            if (plan.isEmpty()) {
                mainHandler.post { cb(false, "Please add a valid API key in AI Settings first.", "", "") }
                return@Thread
            }

            val gKey = getKey("gemini")
            for (a in atts) {
                if (a.rawBytes != null) {
                    a.b64 = Base64.encodeToString(a.rawBytes, Base64.NO_WRAP)
                } else if (a.path != null) {
                    val f = File(a.path)
                    if (f.length() <= 4 * 1024 * 1024) {
                        a.b64 = Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
                    } else if (gKey.isNotEmpty()) {
                        a.fileUri = uploadToGeminiFilesApi(f, a.mime, gKey)
                    }
                }
            }

            val sysPrompt = buildSystemPrompt()
            val hist = chatHistory.filter { (it.role == "user" || it.role == "assistant") && !it.skip }.takeLast(12)
            val errors = mutableListOf<String>()

            for ((prov, model) in plan) {
                val key = getKey(prov.id)
                try {
                    val urlStr: String
                    val body: String
                    val headers = mutableMapOf("Content-Type" to "application/json")
                    if (prov.kind == "gemini") {
                        urlStr = "${prov.base}/models/$model:generateContent?key=$key"
                        val contents = JSONArray()
                        val msgsToUse = if (hist.isEmpty()) listOf(ChatMsg("user", userText)) else hist
                        msgsToUse.forEachIndexed { idx, m ->
                            val parts = JSONArray().apply { put(JSONObject().put("text", m.text)) }
                            if (idx == msgsToUse.lastIndex) {
                                for (a in atts) {
                                    if (a.fileUri != null) {
                                        parts.put(JSONObject().put("file_data", JSONObject().put("mime_type", a.mime).put("file_uri", a.fileUri)))
                                    } else if (a.b64 != null) {
                                        parts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", a.mime).put("data", a.b64)))
                                    }
                                }
                            }
                            contents.put(JSONObject().put("role", if (m.role == "assistant") "model" else "user").put("parts", parts))
                        }
                        body = JSONObject().apply {
                            put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysPrompt))))
                            put("contents", contents)
                        }.toString()
                    } else {
                        urlStr = "${prov.base}/chat/completions"
                        headers["Authorization"] = "Bearer $key"
                        val messages = JSONArray().apply { put(JSONObject().put("role", "system").put("content", sysPrompt)) }
                        val msgsToUse = if (hist.isEmpty()) listOf(ChatMsg("user", userText)) else hist
                        for (m in msgsToUse) messages.put(JSONObject().put("role", m.role).put("content", m.text))
                        body = JSONObject().put("model", model).put("messages", messages).toString()
                    }

                    val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"; connectTimeout = 20000; readTimeout = 120000; doOutput = true
                        for ((hk, hv) in headers) setRequestProperty(hk, hv)
                    }
                    conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    val stream = if (code >= 400) conn.errorStream else conn.inputStream
                    val respText = stream?.bufferedReader()?.use { it.readText() } ?: ""
                    conn.disconnect()

                    if (code in 200..299) {
                        val reply = parseProviderReply(prov.kind, respText)
                        if (!reply.isNullOrBlank()) {
                            mainHandler.post { cb(true, reply, prov.name, model) }
                            return@Thread
                        }
                    } else {
                        errors.add("${prov.name} ($code)")
                    }
                } catch (e: Exception) {
                    errors.add("${prov.name}: ${e.message}")
                }
            }
            mainHandler.post { cb(false, "Could not get an answer.\n${errors.joinToString("\n")}", "", "") }
        }.start()
    }

    private fun uploadToGeminiFilesApi(file: File, mime: String, gKey: String): String? {
        return try {
            val conn = (URL("https://generativelanguage.googleapis.com/upload/v1beta/files?uploadType=media&key=$gKey").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; connectTimeout = 20000; readTimeout = 300000; doOutput = true
                setRequestProperty("Content-Type", mime)
                setFixedLengthStreamingMode(file.length())
            }
            BufferedOutputStream(conn.outputStream, 65536).use { out ->
                BufferedInputStream(FileInputStream(file), 65536).use { ins ->
                    ins.copyTo(out, 65536)
                }
            }
            val code = conn.responseCode
            val txt = (if (code >= 400) conn.errorStream else conn.inputStream)?.bufferedReader()?.use { it.readText() } ?: ""
            conn.disconnect()
            if (code in 200..299) {
                val obj = JSONObject(txt)
                val fObj = obj.optJSONObject("file") ?: obj
                fObj.optString("uri", "").ifEmpty { null }
            } else null
        } catch (_: Exception) { null }
    }

    private fun parseProviderReply(kind: String, jsonText: String): String? {
        return try {
            val obj = JSONObject(jsonText)
            if (kind == "gemini") {
                val parts = obj.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                val acc = StringBuilder()
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val p = parts.optJSONObject(i) ?: continue
                        if (!p.optBoolean("thought", false)) acc.append(p.optString("text", ""))
                    }
                }
                acc.toString().trim().ifEmpty { null }
            } else {
                obj.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content", "")?.trim()?.ifEmpty { null }
            }
        } catch (_: Exception) { null }
    }

    fun openHomeAi() = openAiWindow("home", null, null, null, false, 0)

    fun openPlayerAskAi(filePath: String, posMs: Int, isVideo: Boolean) =
        openAiWindow("player", filePath, null, null, isVideo, posMs)

    fun openOnlineStreamAskAi(title: String, url: String, site: String, isVideo: Boolean, posMs: Int) =
        openAiWindow("online", null, url, "$title|$site", isVideo, posMs)

    private fun openAiWindow(mode: String, filePath: String?, onlineUrl: String?, onlineMeta: String?, isVideo: Boolean, posMs: Int) {
        val dlg = Dialog(activity)
        val pendingAtts = mutableListOf<ChatAttachment>()
        var isBusy = false
        chatHistory.clear()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK); setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        fun mkBtn(txt: String, sz: Float = 12f, fn: () -> Unit): Button = Button(activity).apply {
            setAllCaps(false); text = txt; contentDescription = txt; textSize = sz
            setTextColor(Color.WHITE); setBackgroundColor(Color.parseColor("#2A3441"))
            setSingleLine(true); minHeight = dp(36); minimumHeight = dp(36)
            setPadding(dp(6), dp(2), dp(6), dp(2))
            setOnClickListener { fn() }
        }

        val chatBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val chatScroll = ScrollView(activity).apply { addView(chatBox) }
        val attachBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        lateinit var modelBtn: Button
        lateinit var sendBtn: Button
        lateinit var inputBox: EditText
        lateinit var renderAll: () -> Unit
        lateinit var sendPrompt: (String, List<ChatAttachment>) -> Unit

        fun refreshModelBtn() {
            val k = selectedModelKey
            modelBtn.text = if (k == "AUTO") "Auto" else k.substringAfter("|").take(12)
        }

        val topBar = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        topBar.addView(mkBtn("Back") {
            if (mode == "home" && chatHistory.isNotEmpty()) { chatHistory.clear(); renderAll() } else dlg.dismiss()
        })
        topBar.addView(mkBtn("Settings") { openAiSettingsDialog { refreshModelBtn() } })
        topBar.addView(TextView(activity).apply {
            text = if (mode == "home") "AI Assistant" else "Ask AI"
            setTextColor(Color.WHITE); textSize = 16f; setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
        }, lp(0, -2, 1f))
        modelBtn = mkBtn("Auto") { openModelPickerDialog { refreshModelBtn() } }
        if (mode == "home") {
            topBar.addView(modelBtn)
            topBar.addView(mkBtn("More") {
                AlertDialog.Builder(activity).setTitle("More options")
                    .setItems(arrayOf("New chat", "Settings")) { _, w ->
                        if (w == 0) { chatHistory.clear(); renderAll() } else openAiSettingsDialog { refreshModelBtn() }
                    }.show()
            })
        }
        root.addView(topBar, lp(-1, -2))
        root.addView(chatScroll, lp(-1, 0, 1f))
        root.addView(attachBox, lp(-1, -2))

        fun refreshAttachBox() {
            attachBox.removeAllViews()
            pendingAtts.forEachIndexed { idx, a ->
                val r = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                r.addView(TextView(activity).apply { text = "Attached: ${a.name}"; setTextColor(Color.WHITE); textSize = 13f }, lp(0, -2, 1f))
                r.addView(mkBtn("Remove", 11f) { pendingAtts.removeAt(idx); refreshAttachBox() })
                attachBox.addView(r, lp(-1, -2))
            }
            attachBox.visibility = if (pendingAtts.isEmpty()) View.GONE else View.VISIBLE
        }

        val inputRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (mode == "home") {
            inputRow.addView(mkBtn("+", 13f) {
                openAttachmentPickerDialog(pendingAtts) { refreshAttachBox() }
            })
        } else {
            inputRow.addView(modelBtn)
        }
        inputBox = EditText(activity).apply {
            hint = "Ask me anything"; maxLines = 4; setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#90A4AE"))
        }
        inputRow.addView(inputBox, lp(0, -2, 1f))

        var chatMicRec: SpeechRecognizer? = null
        val micBtn = mkBtn("Mic", 11f) {
            if (chatMicRec != null) {
                try { chatMicRec?.stopListening(); chatMicRec?.destroy() } catch (_: Exception) {}
                chatMicRec = null
                return@mkBtn
            }
            try {
                val sr = SpeechRecognizer.createSpeechRecognizer(activity)
                chatMicRec = sr
                sr.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(p: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(v: Float) {}
                    override fun onBufferReceived(b: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onPartialResults(b: Bundle?) {}
                    override fun onEvent(t: Int, b: Bundle?) {}
                    override fun onError(code: Int) { chatMicRec = null }
                    override fun onResults(b: Bundle?) {
                        val spk = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: ""
                        chatMicRec = null
                        if (spk.isNotEmpty()) {
                            val old = inputBox.text.toString()
                            inputBox.setText(if (old.isEmpty()) spk else "$old $spk")
                            inputBox.setSelection(inputBox.text.length)
                        }
                    }
                })
                sr.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                })
            } catch (_: Exception) {}
        }
        inputRow.addView(micBtn)

        sendBtn = mkBtn("Send", 11f) {
            val txt = inputBox.text.toString().trim()
            if (txt.isEmpty() && pendingAtts.isEmpty()) return@mkBtn
            inputBox.setText("")
            val sendAtts = pendingAtts.toMutableList()
            if (mode == "player" && sendAtts.isEmpty() && filePath != null && File(filePath).exists()) {
                val f = File(filePath)
                sendAtts.add(ChatAttachment(f.name, filePath, null, if (isVideo) "video/mp4" else "audio/mpeg", if (isVideo) "video" else "audio", f.length()))
            }
            pendingAtts.clear(); refreshAttachBox()
            sendPrompt(txt, sendAtts)
        }
        inputRow.addView(sendBtn)
        inputRow.addView(mkBtn("Live Mode", 11f) { startLiveMode(true) })
        root.addView(inputRow, lp(-1, -2))

        fun buildFrameAttachment(): ChatAttachment? {
            if (filePath == null || !File(filePath).exists()) return null
            return try {
                val ret = MediaMetadataRetriever()
                ret.setDataSource(filePath)
                val bmp = ret.getFrameAtTime(max(0L, posMs.toLong() * 1000L), MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: ret.getFrameAtTime(0)
                ret.release()
                if (bmp != null) {
                    val bos = ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.JPEG, 82, bos)
                    val bytes = bos.toByteArray()
                    bmp.recycle()
                    ChatAttachment("scene.jpg", null, bytes, "image/jpeg", "image", bytes.size.toLong())
                } else null
            } catch (_: Exception) { null }
        }

        renderAll = {
            chatBox.removeAllViews()
            if (chatHistory.isEmpty()) {
                val h = TextView(activity).apply {
                    text = when (mode) {
                        "player" -> "Ask AI: ${File(filePath ?: "").name}"
                        "online" -> "Ask AI: ${onlineMeta?.substringBefore("|") ?: "Online Stream"}"
                        else -> "Welcome. How can I help you?"
                    }
                    setTextColor(Color.WHITE); textSize = 18f; setTypeface(null, Typeface.BOLD); setPadding(dp(8), dp(10), dp(8), dp(8))
                }
                chatBox.addView(h, lp(-1, -2))
                if (mode == "player") {
                    val f = File(filePath ?: "")
                    val fullAtt = if (f.exists()) listOf(ChatAttachment(f.name, filePath, null, if (isVideo) "video/mp4" else "audio/mpeg", if (isVideo) "video" else "audio", f.length())) else emptyList()
                    if (isVideo) {
                        chatBox.addView(mkBtn("Describe current scene", 14f) {
                            val fr = buildFrameAttachment()
                            sendPrompt("Describe this current video scene in clear detail for a blind user.", if (fr != null) listOf(fr) else fullAtt)
                        }, lp(-1, -2))
                        chatBox.addView(mkBtn("Summarize the video", 14f) { sendPrompt("Provide a clear summary of this video.", fullAtt) }, lp(-1, -2))
                        chatBox.addView(mkBtn("Describe entire video", 14f) { sendPrompt("Describe this entire video from start to end.", fullAtt) }, lp(-1, -2))
                    } else {
                        chatBox.addView(mkBtn("Summarize audio", 14f) { sendPrompt("Provide a clear summary of this audio.", fullAtt) }, lp(-1, -2))
                        chatBox.addView(mkBtn("Transcribe entire audio", 14f) { sendPrompt("Transcribe this entire audio accurately.", fullAtt) }, lp(-1, -2))
                    }
                } else if (mode == "online") {
                    chatBox.addView(mkBtn("Summarize this link", 14f) { sendPrompt("Summarize this media: $onlineMeta ($onlineUrl)", emptyList()) }, lp(-1, -2))
                    chatBox.addView(mkBtn("Key points & details", 14f) { sendPrompt("List key points of this media: $onlineMeta ($onlineUrl)", emptyList()) }, lp(-1, -2))
                } else {
                    for (p in starterPool.shuffled().take(3)) {
                        chatBox.addView(mkBtn(p, 14f) { sendPrompt(p, emptyList()) }, lp(-1, -2).apply { topMargin = dp(4) })
                    }
                }
            } else {
                for (m in chatHistory) {
                    chatBox.addView(TextView(activity).apply {
                        text = if (m.role == "user") "You" else "Answered by ${m.ai} (${m.model})"
                        setTextColor(Color.parseColor("#90CAF9")); textSize = 14f; setTypeface(null, Typeface.BOLD)
                        setPadding(dp(8), dp(10), dp(8), dp(2))
                    })
                    chatBox.addView(TextView(activity).apply {
                        text = m.text; setTextColor(Color.WHITE); textSize = 16f; setTextIsSelectable(true)
                        setPadding(dp(8), dp(2), dp(8), dp(6))
                    })
                    if (m.role == "assistant") {
                        val actRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                        actRow.addView(mkBtn("Copy", 11f) {
                            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("AI", m.text))
                            Toast.makeText(activity, "Copied", Toast.LENGTH_SHORT).show()
                        }, lp(0, -2, 1f))
                        lateinit var playBtn: Button
                        playBtn = mkBtn("Play", 11f) {
                            if (activePlayBtn == playBtn) resetSpeaking() else ttsSpeak(m.text, playBtn)
                        }
                        actRow.addView(playBtn, lp(0, -2, 1f))
                        chatBox.addView(actRow, lp(-1, -2))
                    }
                }
            }
            mainHandler.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
        }

        sendPrompt = { promptText, atts ->
            if (!isBusy) {
                chatHistory.add(ChatMsg("user", promptText, att = atts.joinToString(", ") { it.name }))
                renderAll()
                if (!anyKey()) {
                    val (handled, offReply) = tryExecuteLocalCommand(promptText, true)
                    if (handled && !offReply.isNullOrEmpty()) {
                        chatHistory.add(ChatMsg("assistant", offReply, "Personal Assistant", "Offline"))
                        renderAll()
                    } else {
                        Toast.makeText(activity, "Please add an API key in AI Settings first", Toast.LENGTH_LONG).show()
                    }
                } else {
                    isBusy = true
                    chatBox.addView(TextView(activity).apply { text = "Processing..."; setTextColor(Color.YELLOW); setPadding(dp(8), dp(8), dp(8), dp(8)) })
                    callAiProvidersAsync(promptText, atts) { ok, rep, aiName, modName ->
                        isBusy = false
                        val finalRep = if (ok) processAiCommands(rep, promptText) else rep
                        chatHistory.add(ChatMsg("assistant", finalRep, aiName.ifEmpty { "AI" }, modName))
                        renderAll()
                        if (ok && isAutoReadEnabled()) ttsSpeak(finalRep, null)
                    }
                }
            }
        }

        refreshModelBtn()
        renderAll()
        dlg.setOnDismissListener {
            if (isLiveModeActive && !isBgLiveConversationEnabled()) stopLiveMode(true)
            resetSpeaking()
        }
        dlg.setContentView(root)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.BLACK))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dlg.show()
    }

    private fun openAttachmentPickerDialog(targetList: MutableList<ChatAttachment>, onDone: () -> Unit) {
        val folders = config.scanAllDeviceMediaFolders("all")
        val files = mutableListOf<File>()
        for (fld in folders) {
            File(fld.path).listFiles()?.forEach { f ->
                if (f.isFile && config.getMediaTypeByExt(f.name) != null) files.add(f)
            }
        }
        files.sortByDescending { it.lastModified() }
        val names = files.take(80).map { it.name }.toTypedArray()
        val checked = BooleanArray(names.size)
        AlertDialog.Builder(activity)
            .setTitle("Attach Audio / Video (Max 3)")
            .setMultiChoiceItems(names, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton("Done") { _, _ ->
                targetList.clear()
                for (i in checked.indices) {
                    if (checked[i] && targetList.size < 3) {
                        val f = files[i]
                        val mType = config.getMediaTypeByExt(f.name) ?: "audio"
                        targetList.add(ChatAttachment(f.name, f.absolutePath, null, if (mType == "video") "video/mp4" else "audio/mpeg", mType, f.length()))
                    }
                }
                onDone()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openModelPickerDialog(onPicked: () -> Unit) {
        val opts = mutableListOf("AUTO" to "Auto - best AI for each message")
        for (p in providers) {
            if (getKey(p.id).isNotEmpty()) {
                for (m in getModels(p.id)) opts.add("${p.id}|$m" to "${p.name} - $m")
            }
        }
        val labels = opts.map { (k, lbl) -> (if (k == selectedModelKey) "Selected: " else "") + lbl }.toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle("Select Model (Personal Assistant: ${if (isPersonalAssistantEnabled()) "ON" else "OFF"})")
            .setNeutralButton("Toggle Assistant") { _, _ ->
                setPersonalAssistantEnabled(!isPersonalAssistantEnabled())
                Toast.makeText(activity, "Personal Assistant: ${if (isPersonalAssistantEnabled()) "ON" else "OFF"}", Toast.LENGTH_SHORT).show()
            }
            .setItems(labels) { _, w ->
                val (k, _) = opts[w]
                selectedModelKey = k
                if (k.contains("|")) setPrefModel(k.substringBefore("|"), k.substringAfter("|"))
                onPicked()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun openAiSettingsDialog(onChanged: () -> Unit) {
        val items = arrayOf(
            "API Settings (Add / Manage Keys)",
            "Customise AI (Emoji / Tone / Custom Instruction)",
            "Voice Settings (TTS / Custom Commands / Background Live)",
            "Language: ${languages.find { it.first == getLangCode() }?.second ?: "Auto"}"
        )
        AlertDialog.Builder(activity)
            .setTitle("AI Settings")
            .setItems(items) { _, w ->
                when (w) {
                    0 -> openApiSettingsDialog(onChanged)
                    1 -> openCustomiseAiDialog()
                    2 -> openVoiceSettingsDialog()
                    3 -> {
                        val labels = languages.map { (c, n) -> (if (c == getLangCode()) "Selected: " else "") + n }.toTypedArray()
                        AlertDialog.Builder(activity).setTitle("Language").setItems(labels) { _, li ->
                            setLangCode(languages[li].first)
                        }.show()
                    }
                }
            }
            .setNegativeButton("Back", null)
            .show()
    }

    private fun openApiSettingsDialog(onChanged: () -> Unit) {
        val provNames = providers.map { p ->
            val k = getRawKey(p.id)
            val status = when { k.isEmpty() -> "No Key"; isKeyDisabled(p.id) -> "Disabled"; else -> "Saved" }
            "${p.name} ($status)"
        }.toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle("API Settings")
            .setItems(provNames) { _, idx ->
                val p = providers[idx]
                val et = EditText(activity).apply { setText(getRawKey(p.id)); hint = p.hint }
                AlertDialog.Builder(activity)
                    .setTitle(p.name)
                    .setView(et)
                    .setPositiveButton("Save") { _, _ ->
                        val k = et.text.toString().trim()
                        if (k.isNotEmpty()) { setKey(p.id, k); Toast.makeText(activity, "API key saved", Toast.LENGTH_SHORT).show() }
                        onChanged()
                    }
                    .setNeutralButton(if (isKeyDisabled(p.id)) "Enable" else "Disable") { _, _ ->
                        setKeyDisabled(p.id, !isKeyDisabled(p.id)); onChanged()
                    }
                    .setNegativeButton("Remove") { _, _ -> removeKey(p.id); onChanged() }
                    .show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun openCustomiseAiDialog() {
        val et = EditText(activity).apply { setText(getCustomInstruction()); hint = "Write custom instruction" }
        AlertDialog.Builder(activity)
            .setTitle("Customise AI (Emoji: ${getEmojiMode()}, Tone: ${getToneMode()})")
            .setView(et)
            .setPositiveButton("Save Instruction") { _, _ -> setCustomInstruction(et.text.toString()) }
            .setNeutralButton("Emoji / Tone") { _, _ ->
                AlertDialog.Builder(activity).setTitle("Tone")
                    .setItems(arrayOf("default", "friendly", "aggressive", "formal", "casual")) { _, w ->
                        setToneMode(arrayOf("default", "friendly", "aggressive", "formal", "casual")[w])
                    }.show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openVoiceSettingsDialog() {
        val items = arrayOf(
            "Custom Command",
            "Read emojis in TTS: ${if (isTtsReadEmojiEnabled()) "ON" else "OFF"}",
            "Auto read messages: ${if (isAutoReadEnabled()) "ON" else "OFF"}",
            "Background Live Conversation: ${if (isBgLiveConversationEnabled()) "ON" else "OFF"}",
            "Test Voice"
        )
        AlertDialog.Builder(activity)
            .setTitle("Voice Settings")
            .setItems(items) { _, w ->
                when (w) {
                    0 -> {
                        val et = EditText(activity).apply { hint = "e.g. next song = next" }
                        AlertDialog.Builder(activity).setTitle("Add Custom Command").setView(et)
                            .setPositiveButton("Save") { _, _ ->
                                val v = et.text.toString().trim()
                                if (v.isNotEmpty()) { val l = loadCustomCommands(); l.add(v); saveCustomCommands(l) }
                            }.setNegativeButton("Cancel", null).show()
                    }
                    1 -> setTtsReadEmojiEnabled(!isTtsReadEmojiEnabled())
                    2 -> setAutoReadEnabled(!isAutoReadEnabled())
                    3 -> setBgLiveConversationEnabled(!isBgLiveConversationEnabled())
                    4 -> ttsSpeak("This is a test of the selected text to speech engine.")
                }
            }
            .setNegativeButton("Back", null)
            .show()
    }
}
