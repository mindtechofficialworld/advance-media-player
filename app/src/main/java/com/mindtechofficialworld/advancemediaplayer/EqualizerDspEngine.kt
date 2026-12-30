package com.mindtechofficialworld.advancemediaplayer

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Virtualizer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

data class EqPreset(val name: String, val bands: IntArray)

data class ReverbPlan(
    val wet: Float = 0f,
    val room: Float = 0.5f,
    val damp: Float = 0.4f,
    val predelayMs: Int = 10,
    val echoWet: Float = 0f,
    val echoDelayMs: Int = 0,
    val echoFb: Float = 0f,
    val cho: Float = 0f,
    val cmp: Float = 0f,
    val exc: Float = 0f
)

data class VoicePreset(
    val id: String,
    val label: String,
    val pitch: Float = 1.0f,
    val speed: Float = 1.0f,
    val eq: IntArray? = null,
    val bass: Int = 0,
    val virt: Int = 0,
    val loud: Int = 0,
    val rvp: String? = null
)

data class AudioEffectPreset(
    val id: String,
    val label: String,
    val eq: IntArray? = null,
    val bass: Int = 0,
    val virt: Int = 0,
    val loud: Int = 0,
    val rvp: String? = null
)

data class BgAmbientPreset(val id: String, val label: String)

data class DspState(
    var enabled: Boolean = true,
    var eqPreset: String = "Normal",
    var bands: IntArray = intArrayOf(0, 0, 0, 0, 0),
    var voiceId: String = "normal",
    var effects: MutableSet<String> = mutableSetOf(),
    var bgIds: MutableSet<String> = mutableSetOf(),
    var custom: MutableMap<String, Float> = mutableMapOf(
        "vol" to 0f, "bass" to 0f, "treble" to 0f, "pitch" to 1.0f, "speed" to 1.0f,
        "echo" to 50f, "delay" to 50f, "feedback" to 50f, "reverb" to 50f, "room" to 50f,
        "tune" to 50f, "width" to 0f, "pan" to 0f, "bgvol" to 50f
    )
)

class EqualizerDspEngine(
    private val context: Context,
    private val config: ConfigManager
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cacheDir: File by lazy {
        File(context.cacheDir, "amp_dsp").apply { mkdirs() }
    }

    var state = DspState()
    var sessionOverrideActive = false

    // AudioFX handles
    private var fxEq: Equalizer? = null
    private var fxBb: BassBoost? = null
    private var fxVz: Virtualizer? = null
    private var fxLe: LoudnessEnhancer? = null
    private var attachedSessionId: Int = 0

    // Background Ambient players
    private val bgPlayers = mutableMapOf<String, MediaPlayer>()

    // PCM DSP Engine
    @Volatile
    var isEngineMode = false
        private set
    private var engineTrack: AudioTrack? = null
    @Volatile
    private var engineGenThread: Thread? = null
    @Volatile
    private var engineCancelled = false
    @Volatile
    private var engineGenId = 0
    @Volatile
    var enginePosMs = 0L
        private set
    @Volatile
    var enginePaused = false
        private set
    @Volatile
    private var livePlan: ReverbPlan? = null

    // Auto Pan
    private var autoPanEnabled = false
    private var panPhase = 0.0
    private var currentPan = 0f
    private val panRunnable = object : Runnable {
        override fun run() {
            if (!autoPanEnabled) return
            panPhase += (2.0 * PI * 0.035) / 6.0
            currentPan = sin(panPhase).toFloat()
            onVolumeUpdateNeeded?.invoke()
            mainHandler.postDelayed(this, 35L)
        }
    }

    // Callbacks to PlayerController
    var getBaseSpeed: () -> Float = { 1.0f }
    var getBasePitch: () -> Float = { 1.0f }
    var getMediaPlayer: () -> MediaPlayer? = { null }
    var getCurrentFilePath: () -> String? = { null }
    var isCurrentVideo: () -> Boolean = { false }
    var onVolumeUpdateNeeded: (() -> Unit)? = null
    var onEngineCompleted: (() -> Unit)? = null
    var onSpeak: ((String) -> Unit)? = null
    var onRegisterChildDialog: ((AlertDialog) -> Unit)? = null

    // Online Stream callbacks
    private var onlineSessionId: Int = 0
    private var onlineVolumeCb: ((Float, Float) -> Unit)? = null
    private var onlineRateCb: ((Float, Float) -> Unit)? = null

    // --- 21 EQ Presets ---
    val eqPresets = listOf(
        EqPreset("Normal", intArrayOf(0, 0, 0, 0, 0)),
        EqPreset("Pop", intArrayOf(-150, 250, 450, 200, -100)),
        EqPreset("Hip Hop", intArrayOf(500, 350, 50, 150, 300)),
        EqPreset("Gents", intArrayOf(350, 200, 0, -100, -150)),
        EqPreset("Ladies", intArrayOf(-150, 0, 200, 350, 400)),
        EqPreset("Classic", intArrayOf(400, 250, -100, 200, 350)),
        EqPreset("Rock", intArrayOf(450, 250, -150, 300, 450)),
        EqPreset("Jazz", intArrayOf(300, 150, -150, 200, 350)),
        EqPreset("Dance", intArrayOf(550, 400, 50, 250, 400)),
        EqPreset("Electronic", intArrayOf(500, 350, 100, 300, 450)),
        EqPreset("Bass Boost", intArrayOf(700, 500, 100, 0, 0)),
        EqPreset("Treble Boost", intArrayOf(0, 0, 100, 450, 700)),
        EqPreset("Vocal Boost", intArrayOf(-200, -100, 400, 450, 200)),
        EqPreset("Podcast Speech", intArrayOf(-300, 0, 450, 500, 150)),
        EqPreset("Latin", intArrayOf(300, 100, -100, 150, 350)),
        EqPreset("Folk", intArrayOf(250, 150, 50, 200, 150)),
        EqPreset("Soft", intArrayOf(150, 100, 0, -100, -200)),
        EqPreset("Live", intArrayOf(-200, 150, 300, 350, 250)),
        EqPreset("Club", intArrayOf(400, 300, 150, 200, 100)),
        EqPreset("Loudness", intArrayOf(500, 300, 0, 300, 500)),
        EqPreset("Headphones", intArrayOf(350, 200, 100, 250, 400))
    )

    // --- 18 RVP Plans (High Reverb & Room Size) ---
    val rvpPlans = mapOf(
        "studio_mic_singer" to ReverbPlan(wet = 0.40f, room = 0.50f, damp = 0.25f, cmp = 0.70f, exc = 0.50f),
        "autotune_studio_vocal" to ReverbPlan(wet = 0.42f, room = 0.55f, damp = 0.22f, cho = 0.35f, cmp = 0.72f, exc = 0.58f),
        "autotune" to ReverbPlan(wet = 0.32f, room = 0.45f, damp = 0.25f, cho = 0.45f, cmp = 0.55f, exc = 0.40f),
        "autotune_studio" to ReverbPlan(wet = 0.46f, room = 0.58f, damp = 0.22f, cho = 0.38f, cmp = 0.72f, exc = 0.52f),
        "karaoke" to ReverbPlan(wet = 0.55f, room = 0.68f, damp = 0.28f, echoWet = 0.32f, echoDelayMs = 180, echoFb = 0.35f),
        "karaoke_stage" to ReverbPlan(wet = 0.68f, room = 0.80f, damp = 0.22f, echoWet = 0.38f, echoDelayMs = 240, echoFb = 0.42f),
        "studio" to ReverbPlan(wet = 0.34f, room = 0.42f, damp = 0.32f, cmp = 0.45f),
        "small_room" to ReverbPlan(wet = 0.48f, room = 0.45f, damp = 0.38f, predelayMs = 8),
        "medium_room" to ReverbPlan(wet = 0.64f, room = 0.68f, damp = 0.30f, echoWet = 0.16f, echoDelayMs = 75, echoFb = 0.22f, predelayMs = 14),
        "large_room" to ReverbPlan(wet = 0.82f, room = 0.90f, damp = 0.22f, echoWet = 0.28f, echoDelayMs = 115, echoFb = 0.34f, predelayMs = 20),
        "small_hall" to ReverbPlan(wet = 0.72f, room = 0.82f, damp = 0.25f, echoWet = 0.22f, echoDelayMs = 130, echoFb = 0.28f, predelayMs = 24),
        "medium_hall" to ReverbPlan(wet = 0.84f, room = 0.92f, damp = 0.20f, echoWet = 0.32f, echoDelayMs = 165, echoFb = 0.38f, predelayMs = 30),
        "large_hall" to ReverbPlan(wet = 0.95f, room = 1.00f, damp = 0.15f, echoWet = 0.44f, echoDelayMs = 210, echoFb = 0.48f, predelayMs = 38),
        "palace" to ReverbPlan(wet = 0.94f, room = 1.00f, damp = 0.15f, echoWet = 0.42f, echoDelayMs = 230, echoFb = 0.46f, predelayMs = 42),
        "cathedral" to ReverbPlan(wet = 0.98f, room = 1.00f, damp = 0.12f, echoWet = 0.48f, echoDelayMs = 260, echoFb = 0.52f, predelayMs = 48),
        "stadium" to ReverbPlan(wet = 0.88f, room = 0.98f, damp = 0.20f, echoWet = 0.46f, echoDelayMs = 350, echoFb = 0.48f, predelayMs = 42),
        "cave" to ReverbPlan(wet = 0.94f, room = 1.00f, damp = 0.40f, echoWet = 0.52f, echoDelayMs = 290, echoFb = 0.55f),
        "bathroom" to ReverbPlan(wet = 0.76f, room = 0.55f, damp = 0.10f, echoWet = 0.24f, echoDelayMs = 60, echoFb = 0.30f, predelayMs = 8)
    )

    // --- 21 Voice Changer Presets ---
    val voicePresets = listOf(
        VoicePreset("normal", "Normal"),
        VoicePreset("male", "Male", pitch = 0.82f, eq = intArrayOf(300, 150, 0, -100, -150)),
        VoicePreset("female", "Female", pitch = 1.24f, eq = intArrayOf(-150, 0, 150, 300, 250)),
        VoicePreset("child", "Child", pitch = 1.42f, speed = 1.04f, eq = intArrayOf(-200, 0, 200, 350, 300)),
        VoicePreset("teenager", "Teenager", pitch = 1.15f, eq = intArrayOf(-100, 50, 150, 200, 150)),
        VoicePreset("old_man", "Old Man", pitch = 0.76f, speed = 0.92f, eq = intArrayOf(250, 100, -100, -200, -250)),
        VoicePreset("old_woman", "Old Woman", pitch = 1.12f, speed = 0.93f, eq = intArrayOf(-100, 100, 150, -100, -200)),
        VoicePreset("deep_voice", "Deep Voice", pitch = 0.68f, bass = 450, eq = intArrayOf(500, 300, 0, -150, -250)),
        VoicePreset("giant", "Giant", pitch = 0.58f, speed = 0.88f, bass = 600, rvp = "cave"),
        VoicePreset("monster", "Monster", pitch = 0.62f, speed = 0.9f, bass = 550, virt = 400, rvp = "cave"),
        VoicePreset("demon", "Demon", pitch = 0.55f, speed = 0.92f, bass = 650, loud = 600, rvp = "cathedral"),
        VoicePreset("ghost", "Ghost", pitch = 1.18f, speed = 0.94f, virt = 650, rvp = "large_hall"),
        VoicePreset("robot", "Robot", pitch = 0.95f, eq = intArrayOf(-300, 400, -200, 450, -300), rvp = "small_room"),
        VoicePreset("alien", "Alien", pitch = 1.35f, virt = 700, eq = intArrayOf(-200, 300, -250, 400, 350), rvp = "stadium"),
        VoicePreset("chipmunk", "Chipmunk", pitch = 1.65f, speed = 1.08f, eq = intArrayOf(-350, -100, 250, 400, 350)),
        VoicePreset("helium", "Helium", pitch = 1.85f, speed = 1.05f, eq = intArrayOf(-400, -150, 300, 450, 400)),
        VoicePreset("mouse", "Mouse", pitch = 1.75f, speed = 1.1f, eq = intArrayOf(-350, -100, 250, 400, 350)),
        VoicePreset("cartoon", "Cartoon", pitch = 1.48f, speed = 1.06f, eq = intArrayOf(-200, 100, 250, 300, 200)),
        VoicePreset("telephone_voice", "Telephone Voice", pitch = 1.05f, eq = intArrayOf(-900, -300, 550, 450, -900)),
        VoicePreset("megaphone_voice", "Megaphone Voice", pitch = 1.08f, loud = 900, eq = intArrayOf(-700, 200, 650, 550, -600)),
        VoicePreset("underwater_voice", "Underwater Voice", pitch = 0.88f, eq = intArrayOf(500, 300, -400, -800, -1000), rvp = "bathroom")
    )

    // --- 36 Audio Effects ---
    val audioEffects = listOf(
        AudioEffectPreset("normal", "Normal"),
        AudioEffectPreset("studio_mic_singer", "Studio Mic Singer", eq = intArrayOf(-150, 100, 350, 400, 300), loud = 450, rvp = "studio_mic_singer"),
        AudioEffectPreset("autotune_studio_vocal", "Auto-Tune Studio Vocal", eq = intArrayOf(-100, 100, 350, 450, 350), loud = 400, rvp = "autotune_studio_vocal"),
        AudioEffectPreset("autotune", "Auto-Tune", eq = intArrayOf(0, 100, 300, 350, 250), rvp = "autotune"),
        AudioEffectPreset("autotune_studio", "Auto-Tune Studio", eq = intArrayOf(-100, 150, 350, 400, 300), loud = 350, rvp = "autotune_studio"),
        AudioEffectPreset("karaoke", "Karaoke", eq = intArrayOf(100, 0, -250, 200, 300), virt = 500, rvp = "karaoke"),
        AudioEffectPreset("karaoke_stage", "Karaoke Stage", eq = intArrayOf(150, 50, -200, 250, 350), virt = 600, rvp = "karaoke_stage"),
        AudioEffectPreset("studio", "Studio", eq = intArrayOf(150, 100, 200, 250, 200), loud = 300, rvp = "studio"),
        AudioEffectPreset("small_room", "Small Room", rvp = "small_room"),
        AudioEffectPreset("medium_room", "Medium Room", rvp = "medium_room"),
        AudioEffectPreset("large_room", "Large Room", rvp = "large_room"),
        AudioEffectPreset("small_hall", "Small Hall", rvp = "small_hall"),
        AudioEffectPreset("medium_hall", "Medium Hall", rvp = "medium_hall"),
        AudioEffectPreset("large_hall", "Large Hall", rvp = "large_hall"),
        AudioEffectPreset("palace", "Palace", rvp = "palace"),
        AudioEffectPreset("cathedral", "Cathedral", rvp = "cathedral"),
        AudioEffectPreset("stadium", "Stadium", rvp = "stadium"),
        AudioEffectPreset("cave", "Cave", rvp = "cave"),
        AudioEffectPreset("canyon_echo", "Canyon Echo", rvp = "stadium"),
        AudioEffectPreset("bathroom", "Bathroom", rvp = "bathroom"),
        AudioEffectPreset("plate_reverb", "Plate Reverb", rvp = "small_hall"),
        AudioEffectPreset("echo", "Echo", rvp = "karaoke"),
        AudioEffectPreset("long_echo", "Long Echo", rvp = "stadium"),
        AudioEffectPreset("podcast", "Podcast", eq = intArrayOf(-300, 0, 450, 500, 200), loud = 500, rvp = "studio"),
        AudioEffectPreset("radio", "Radio", eq = intArrayOf(-700, -100, 500, 400, -600), loud = 450),
        AudioEffectPreset("telephone", "Telephone", eq = intArrayOf(-900, -300, 550, 450, -900)),
        AudioEffectPreset("megaphone", "Megaphone", eq = intArrayOf(-700, 200, 650, 550, -600), loud = 800),
        AudioEffectPreset("underwater", "Underwater", eq = intArrayOf(500, 300, -400, -800, -1000), rvp = "bathroom"),
        AudioEffectPreset("stereo_widen", "Stereo Widen", virt = 850),
        AudioEffectPreset("3d_surround", "3D Surround", virt = 1000, bass = 250, rvp = "medium_room"),
        AudioEffectPreset("bass_boost", "Bass Boost", bass = 800, eq = intArrayOf(650, 450, 100, 0, 0)),
        AudioEffectPreset("loudness_boost", "Loudness Boost", loud = 1200),
        AudioEffectPreset("concert", "Concert", eq = intArrayOf(350, 200, 100, 250, 350), virt = 500, rvp = "large_hall"),
        AudioEffectPreset("warm", "Warm", eq = intArrayOf(350, 250, 100, -150, -250)),
        AudioEffectPreset("bright", "Bright", eq = intArrayOf(-100, 0, 150, 400, 600)),
        AudioEffectPreset("dreamy", "Dreamy", virt = 600, eq = intArrayOf(200, 100, -100, 200, 300), rvp = "medium_hall")
    )

    // --- 17 Background Ambient Presets ---
    val bgPresets = listOf(
        BgAmbientPreset("normal", "Normal"),
        BgAmbientPreset("rain", "Rain"),
        BgAmbientPreset("heavy_rain", "Heavy Rain"),
        BgAmbientPreset("thunderstorm", "Thunderstorm"),
        BgAmbientPreset("wind", "Wind"),
        BgAmbientPreset("ocean_waves", "Ocean Waves"),
        BgAmbientPreset("river_stream", "River Stream"),
        BgAmbientPreset("traffic", "Traffic"),
        BgAmbientPreset("crowd_murmur", "Crowd Murmur"),
        BgAmbientPreset("market_crowd", "Market Crowd"),
        BgAmbientPreset("cafe", "Cafe"),
        BgAmbientPreset("campfire", "Campfire"),
        BgAmbientPreset("birds", "Birds"),
        BgAmbientPreset("crickets_night", "Crickets Night"),
        BgAmbientPreset("train", "Train"),
        BgAmbientPreset("fan_hum", "Fan Hum"),
        BgAmbientPreset("clock_tick", "Clock Tick")
    )

    init {
        loadDspState()
    }

    fun saveDspState() {
        runCatching {
            val obj = JSONObject().apply {
                put("enabled", state.enabled)
                put("eqPreset", state.eqPreset)
                put("bands", JSONArray(state.bands.toList()))
                put("voiceId", state.voiceId)
                put("effects", JSONArray(state.effects.toList()))
                put("bgIds", JSONArray(state.bgIds.toList()))
                val cObj = JSONObject()
                for ((k, v) in state.custom) cObj.put(k, v.toDouble())
                put("custom", cObj)
            }
            config.sp.edit().putString("amp_dsp_state_json", obj.toString()).apply()
        }
    }

    fun loadDspState() {
        val raw = config.sp.getString("amp_dsp_state_json", null) ?: return
        runCatching {
            val obj = JSONObject(raw)
            state.enabled = obj.optBoolean("enabled", true)
            state.eqPreset = obj.optString("eqPreset", "Normal")
            val bArr = obj.optJSONArray("bands")
            if (bArr != null && bArr.length() > 0) {
                state.bands = IntArray(bArr.length()) { bArr.optInt(it, 0) }
            }
            state.voiceId = obj.optString("voiceId", "normal")
            state.effects.clear()
            obj.optJSONArray("effects")?.let { arr ->
                for (i in 0 until arr.length()) state.effects.add(arr.optString(i))
            }
            state.bgIds.clear()
            obj.optJSONArray("bgIds")?.let { arr ->
                for (i in 0 until arr.length()) state.bgIds.add(arr.optString(i))
            }
            obj.optJSONObject("custom")?.let { cObj ->
                val keys = cObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    state.custom[k] = cObj.optDouble(k, state.custom[k]?.toDouble() ?: 0.0).toFloat()
                }
            }
        }
    }

    fun clearSessionOverride() {
        sessionOverrideActive = false
    }

    fun resetAll() {
        state = DspState()
        saveDspState()
        stopBackgroundAmbient()
        if (isEngineMode) toMediaPlayer()
        applyAudioFxToSession(attachedSessionId)
        applyRateToActiveTarget()
    }

    fun getEffectivePan(): Float {
        if (!state.enabled) return 0f
        if (autoPanEnabled) return currentPan
        return ((state.custom["pan"] ?: 0f) / 100f).coerceIn(-1f, 1f)
    }

    fun setAutoPan(enabled: Boolean) {
        autoPanEnabled = enabled
        mainHandler.removeCallbacks(panRunnable)
        if (enabled) mainHandler.post(panRunnable) else {
            currentPan = 0f
            onVolumeUpdateNeeded?.invoke()
        }
    }

    fun computeEffectiveRate(): Pair<Float, Float> {
        var spd = getBaseSpeed()
        var ptc = getBasePitch()
        if (state.enabled) {
            val vp = voicePresets.firstOrNull { it.id == state.voiceId }
            if (vp != null) {
                spd *= vp.speed
                ptc *= vp.pitch
            }
            val custSpd = state.custom["speed"] ?: 1.0f
            val custPtc = state.custom["pitch"] ?: 1.0f
            val tempoPct = state.custom["tempo"] ?: 0f
            spd *= custSpd * (1f + tempoPct / 100f)
            ptc *= custPtc
        }
        return spd.coerceIn(0.25f, 3.0f) to ptc.coerceIn(0.5f, 2.0f)
    }

    fun applyRateToActiveTarget() {
        val (spd, ptc) = computeEffectiveRate()
        if (onlineRateCb != null) {
            onlineRateCb?.invoke(spd, ptc)
            return
        }
        if (isEngineMode && engineTrack != null) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val pp = PlaybackParams().setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_DEFAULT)
                        .setSpeed(spd).setPitch(ptc)
                    engineTrack?.playbackParams = pp
                }
            }
            val mp = getMediaPlayer()
            if (mp != null && isCurrentVideo()) {
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && mp.isPlaying) {
                        mp.playbackParams = PlaybackParams().setSpeed(spd).setPitch(1.0f)
                    }
                }
            }
            return
        }
        val mp = getMediaPlayer() ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val wasPlaying = mp.isPlaying
                val pp = PlaybackParams()
                    .setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_DEFAULT)
                    .setSpeed(spd)
                    .setPitch(ptc)
                mp.playbackParams = pp
                if (!wasPlaying && mp.isPlaying) mp.pause()
            }
        }
    }

    fun setEngineVolume(gain: Float) {
        val g = gain.coerceIn(0f, 1f)
        runCatching { engineTrack?.setVolume(g) }
    }

    fun applyAudioFxToSession(sessionId: Int) {
        if (sessionId < 0) return
        if (attachedSessionId != sessionId) {
            freeAudioFxSafe()
            attachedSessionId = sessionId
            runCatching { fxEq = Equalizer(0, sessionId) }
            runCatching { fxBb = BassBoost(0, sessionId) }
            runCatching { fxVz = Virtualizer(0, sessionId) }
            runCatching { fxLe = LoudnessEnhancer(sessionId) }
        }
        val active = state.enabled
        val vp = voicePresets.firstOrNull { it.id == state.voiceId }
        val activeFxList = state.effects.mapNotNull { id -> audioEffects.firstOrNull { it.id == id } }

        runCatching {
            fxEq?.let { eq ->
                eq.enabled = active
                if (active) {
                    val numBands = eq.numberOfBands.toInt().coerceIn(1, 16)
                    val range = eq.bandLevelRange
                    val minLvl = range[0].toInt()
                    val maxLvl = range[1].toInt()
                    val bassCust = ((state.custom["bass"] ?: 0f) * 10f).toInt()
                    val trebCust = ((state.custom["treble"] ?: 0f) * 10f).toInt()
                    for (i in 0 until numBands) {
                        val bIdx = min(i, state.bands.size - 1)
                        var lvl = state.bands.getOrElse(bIdx) { 0 }
                        if (vp?.eq != null) lvl += vp.eq.getOrElse(bIdx) { 0 }
                        for (fx in activeFxList) {
                            if (fx.eq != null) lvl += fx.eq.getOrElse(bIdx) { 0 }
                        }
                        if (i == 0) lvl += bassCust
                        if (i == numBands - 1) lvl += trebCust
                        eq.setBandLevel(i.toShort(), lvl.coerceIn(minLvl, maxLvl).toShort())
                    }
                }
            }
        }
        runCatching {
            fxBb?.let { bb ->
                var str = ((state.custom["bass"] ?: 0f) * 10f).toInt() + (vp?.bass ?: 0)
                for (fx in activeFxList) str += fx.bass
                bb.enabled = active && str > 0
                if (active && str > 0) bb.setStrength(str.coerceIn(0, 1000).toShort())
            }
        }
        runCatching {
            fxVz?.let { vz ->
                var str = ((state.custom["width"] ?: 0f) * 10f).toInt() + (vp?.virt ?: 0)
                for (fx in activeFxList) str += fx.virt
                vz.enabled = active && str > 0
                if (active && str > 0) vz.setStrength(str.coerceIn(0, 1000).toShort())
            }
        }
        runCatching {
            fxLe?.let { le ->
                var gain = ((state.custom["vol"] ?: 0f) * 25f).toInt() + (vp?.loud ?: 0)
                for (fx in activeFxList) gain += fx.loud
                le.enabled = active && gain > 0
                if (active && gain > 0) le.setTargetGain(gain.coerceIn(0, 3000))
            }
        }
    }

    fun freeAudioFxSafe() {
        runCatching { fxEq?.release() }
        runCatching { fxBb?.release() }
        runCatching { fxVz?.release() }
        runCatching { fxLe?.release() }
        fxEq = null; fxBb = null; fxVz = null; fxLe = null
        attachedSessionId = 0
    }

    fun computeReverbPlan(): ReverbPlan? {
        if (!state.enabled) return null
        val revSlider = (state.custom["reverb"] ?: 50f).coerceIn(0f, 100f)
        val roomSlider = (state.custom["room"] ?: 50f).coerceIn(0f, 100f)
        val echoSlider = (state.custom["echo"] ?: 50f).coerceIn(0f, 100f)
        val delaySlider = (state.custom["delay"] ?: 50f).coerceIn(0f, 100f)
        val fbSlider = (state.custom["feedback"] ?: 50f).coerceIn(0f, 100f)
        val tuneSlider = (state.custom["tune"] ?: 50f).coerceIn(0f, 100f)

        val revScale = (revSlider / 50f).coerceIn(0f, 1.8f)
        val roomScale = (roomSlider / 50f).coerceIn(0.2f, 1.5f)
        val echoScale = (echoSlider / 50f).coerceIn(0f, 1.5f)
        val delayScale = (delaySlider / 50f).coerceIn(0.2f, 2.0f)
        val fbScale = (fbSlider / 50f).coerceIn(0f, 1.2f)
        val tuneScale = (tuneSlider / 50f).coerceIn(0f, 1.5f)

        var wet = if (revSlider > 50f) (revSlider - 50f) / 70f else 0f
        var room = (roomSlider / 100f).coerceIn(0.05f, 0.92f)
        var damp = 0.42f
        var predelay = 12
        var echoWet = if (echoSlider > 50f) (echoSlider - 50f) / 70f else 0f
        var echoDelay = ((delaySlider * 4f).toInt()).coerceIn(40, 600)
        var echoFb = if (fbSlider > 50f) ((fbSlider - 50f) / 110f).coerceIn(0f, 0.72f) else 0f
        var cho = if (tuneSlider > 50f) (tuneSlider - 50f) / 70f else 0f
        var cmp = 0f
        var exc = 0f

        val vp = voicePresets.firstOrNull { it.id == state.voiceId }
        vp?.rvp?.let { rvpPlans[it] }?.let { p ->
            wet = max(wet, p.wet * revScale)
            room = max(room, (p.room * roomScale).coerceIn(0.05f, 0.92f))
            damp = p.damp; predelay = p.predelayMs
            echoWet = max(echoWet, p.echoWet * echoScale)
            echoDelay = max(echoDelay, (p.echoDelayMs * delayScale).toInt().coerceIn(40, 800))
            echoFb = max(echoFb, (p.echoFb * fbScale).coerceIn(0f, 0.72f))
            cho = max(cho, p.cho * tuneScale)
            cmp = max(cmp, p.cmp); exc = max(exc, p.exc)
        }
        for (id in state.effects) {
            val fx = audioEffects.firstOrNull { it.id == id } ?: continue
            fx.rvp?.let { rvpPlans[it] }?.let { p ->
                wet = max(wet, p.wet * revScale)
                room = max(room, (p.room * roomScale).coerceIn(0.05f, 0.92f))
                damp = p.damp; predelay = p.predelayMs
                echoWet = max(echoWet, p.echoWet * echoScale)
                echoDelay = max(echoDelay, (p.echoDelayMs * delayScale).toInt().coerceIn(40, 800))
                echoFb = max(echoFb, (p.echoFb * fbScale).coerceIn(0f, 0.72f))
                cho = max(cho, p.cho * tuneScale)
                cmp = max(cmp, p.cmp); exc = max(exc, p.exc)
            }
        }
        if (wet <= 0.01f && echoWet <= 0.01f && cho <= 0.01f && cmp <= 0.01f && exc <= 0.01f) return null
        if (echoWet > 0.01f && echoDelay < 40) echoDelay = 200
        return ReverbPlan(wet.coerceIn(0f, 1.1f), room.coerceIn(0.05f, 0.92f), damp, predelay, echoWet.coerceIn(0f, 0.95f), echoDelay, echoFb.coerceIn(0f, 0.72f), cho.coerceIn(0f, 0.9f), cmp, exc)
    }

    // --- Background Ambient WAV Generator & Players ---
    private fun ensureAmbientWav(id: String): File {
        val outFile = File(cacheDir, "bgsound_$id.wav")
        if (outFile.exists() && outFile.length() > 1024) return outFile
        val sr = 16000
        val secs = 4
        val samples = sr * secs
        val pcm = ShortArray(samples)
        var lp = 0f
        var ph = 0.0
        for (i in 0 until samples) {
            val t = i.toDouble() / sr
            val noise = (Random.nextFloat() * 2f - 1f)
            val s = when (id) {
                "rain", "heavy_rain" -> {
                    val alpha = if (id == "heavy_rain") 0.32f else 0.18f
                    lp += alpha * (noise - lp)
                    lp * (if (id == "heavy_rain") 0.85f else 0.6f)
                }
                "thunderstorm" -> {
                    lp += 0.12f * (noise - lp)
                    val rumble = if (t in 1.0..2.2) sin(2.0 * PI * 48.0 * t).toFloat() * 0.45f else 0f
                    lp * 0.6f + rumble
                }
                "wind" -> {
                    lp += 0.05f * (noise - lp)
                    lp * (0.4f + 0.35f * sin(2.0 * PI * 0.25 * t).toFloat())
                }
                "ocean_waves" -> {
                    lp += 0.1f * (noise - lp)
                    val env = 0.3f + 0.55f * ((sin(2.0 * PI * 0.25 * t - PI / 2.0) + 1.0) * 0.5).toFloat()
                    lp * env
                }
                "river_stream" -> {
                    lp += 0.25f * (noise - lp)
                    lp * 0.55f
                }
                "fan_hum" -> {
                    lp += 0.08f * (noise - lp)
                    (sin(2.0 * PI * 110.0 * t).toFloat() * 0.2f + lp * 0.35f)
                }
                "clock_tick" -> {
                    val beat = (t % 1.0)
                    if (beat < 0.015) sin(2.0 * PI * 1400.0 * beat).toFloat() * 0.7f * (1f - (beat / 0.015f).toFloat()) else 0f
                }
                "crickets_night" -> {
                    val chirp = ((t % 0.5) < 0.18) && (((t * 25.0).toInt() % 2) == 0)
                    if (chirp) sin(2.0 * PI * 4200.0 * t).toFloat() * 0.35f else lp * 0.05f
                }
                "birds" -> {
                    val chirp = (t % 1.0) in 0.1..0.28
                    if (chirp) {
                        val f = 2200.0 + 900.0 * sin(2.0 * PI * 8.0 * t)
                        ph += 2.0 * PI * f / sr
                        sin(ph).toFloat() * 0.3f
                    } else 0f
                }
                "train" -> {
                    lp += 0.14f * (noise - lp)
                    val clack = if ((t % 1.0) < 0.05 || ((t % 1.0) in 0.22..0.27)) 0.45f else 0.15f
                    lp * clack
                }
                else -> {
                    lp += 0.2f * (noise - lp)
                    lp * 0.45f
                }
            }
            pcm[i] = (s.coerceIn(-0.98f, 0.98f) * 32000f).toInt().toShort()
        }
        writeWav(outFile, pcm, sr)
        return outFile
    }

    private fun writeWav(outFile: File, pcm: ShortArray, sampleRate: Int) {
        val dataSize = pcm.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + dataSize)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(dataSize)
        }.array()
        FileOutputStream(outFile).use { fos ->
            fos.write(header)
            val bb = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
            for (s in pcm) bb.putShort(s)
            fos.write(bb.array())
        }
    }

    fun syncBackgroundAmbient(isMainPlaying: Boolean) {
        if (!state.enabled || !isMainPlaying || state.bgIds.isEmpty()) {
            stopBackgroundAmbient()
            return
        }
        val activeIds = state.bgIds.filter { it != "normal" }.toSet()
        val toRemove = bgPlayers.keys.filter { !activeIds.contains(it) }
        for (id in toRemove) {
            runCatching { bgPlayers[id]?.stop(); bgPlayers[id]?.release() }
            bgPlayers.remove(id)
        }
        val bgVol = ((state.custom["bgvol"] ?: 35f) / 100f).coerceIn(0f, 1f)
        for (id in activeIds) {
            val existing = bgPlayers[id]
            if (existing != null) {
                runCatching {
                    existing.setVolume(bgVol, bgVol)
                    if (!existing.isPlaying) existing.start()
                }
            } else {
                Thread {
                    val wav = ensureAmbientWav(id)
                    mainHandler.post {
                        if (!state.enabled || !state.bgIds.contains(id)) return@post
                        runCatching {
                            val mp = MediaPlayer()
                            mp.setDataSource(wav.absolutePath)
                            mp.isLooping = true
                            mp.setVolume(bgVol, bgVol)
                            mp.prepare()
                            mp.start()
                            bgPlayers[id] = mp
                        }
                    }
                }.start()
            }
        }
    }

    fun stopBackgroundAmbient() {
        for ((_, mp) in bgPlayers) {
            runCatching { if (mp.isPlaying) mp.stop(); mp.release() }
        }
        bgPlayers.clear()
    }

    // --- Hybrid PCM DSP Engine (AudioTrack + Schroeder Reverb/Echo/Chorus/Compressor/Exciter) ---
    fun syncEngineState(filePath: String?, startPosMs: Long, isMainPlaying: Boolean) {
        val plan = computeReverbPlan()
        livePlan = plan
        if (plan == null || filePath.isNullOrEmpty() || onlineSessionId != 0) {
            if (isEngineMode) toMediaPlayer()
            return
        }
        if (!isMainPlaying) return
        if (isEngineMode && engineTrack != null && engineGenThread?.isAlive == true) {
            return
        }
        startEnginePlayback(filePath, startPosMs, plan)
    }

    fun pauseEngine() {
        enginePaused = true
        runCatching { engineTrack?.pause() }
    }

    fun resumeEngine() {
        enginePaused = false
        runCatching { engineTrack?.play() }
    }

    fun seekEngine(posMs: Long) {
        val path = getCurrentFilePath() ?: return
        val plan = computeReverbPlan() ?: return
        livePlan = plan
        if (isEngineMode) {
            startEnginePlayback(path, posMs, plan)
        }
    }

    fun toMediaPlayer() {
        val resumeMs = enginePosMs
        stopEngineInternal()
        val mp = getMediaPlayer() ?: return
        runCatching {
            mp.seekTo(resumeMs.toInt())
            onVolumeUpdateNeeded?.invoke()
            mp.start()
        }
    }

    fun stopEngineInternal() {
        engineCancelled = true
        engineGenId++
        isEngineMode = false
        enginePaused = false
        livePlan = null
        runCatching { engineTrack?.pause(); engineTrack?.flush(); engineTrack?.release() }
        engineTrack = null
        engineGenThread = null
    }

    private fun startEnginePlayback(filePath: String, startPosMs: Long, plan: ReverbPlan) {
        stopEngineInternal()
        engineCancelled = false
        livePlan = plan
        val myGen = ++engineGenId
        isEngineMode = true
        enginePosMs = startPosMs
        enginePaused = false

        val mp = getMediaPlayer()
        if (mp != null) {
            runCatching {
                if (isCurrentVideo()) {
                    mp.setVolume(0f, 0f)
                    mp.seekTo(startPosMs.toInt())
                    if (!mp.isPlaying) mp.start()
                } else {
                    if (mp.isPlaying) mp.pause()
                }
            }
        }

        engineGenThread = Thread {
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            var track: AudioTrack? = null
            try {
                extractor.setDataSource(filePath)
                var audioTrackIdx = -1
                var format: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                    if (mime.startsWith("audio/")) {
                        audioTrackIdx = i
                        format = fmt
                        break
                    }
                }
                if (audioTrackIdx < 0 || format == null) {
                    mainHandler.post { toMediaPlayer() }
                    return@Thread
                }
                extractor.selectTrack(audioTrackIdx)
                if (startPosMs > 0) extractor.seekTo(startPosMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                val mime = format.getString(MediaFormat.KEY_MIME)!!
                var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

                codec = MediaCodec.createDecoderByType(mime)
                codec.configure(format, null, null, 0)
                codec.start()

                val minBuf = (AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT
                ) * 4).coerceAtLeast(32768)
                track = AudioTrack(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build(),
                    minBuf,
                    AudioTrack.MODE_STREAM,
                    AudioManager.AUDIO_SESSION_ID_GENERATE
                )
                engineTrack = track
                applyAudioFxToSession(track.audioSessionId)
                val (spd, ptc) = computeEffectiveRate()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    runCatching {
                        track.playbackParams = PlaybackParams().setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_DEFAULT)
                            .setSpeed(spd).setPitch(ptc)
                    }
                }
                track.play()

                // Schroeder Reverb + Echo + Chorus + Exciter + Compressor state
                val combSizesL = intArrayOf(1116, 1277, 1422, 1557)
                val combSizesR = intArrayOf(1188, 1356, 1491, 1617)
                val combsL = Array(4) { FloatArray(combSizesL[it]) }
                val combsR = Array(4) { FloatArray(combSizesR[it]) }
                val combIdxL = IntArray(4)
                val combIdxR = IntArray(4)
                val combFiltL = FloatArray(4)
                val combFiltR = FloatArray(4)

                val apSizesL = intArrayOf(556, 441)
                val apSizesR = intArrayOf(579, 464)
                val apsL = Array(2) { FloatArray(apSizesL[it]) }
                val apsR = Array(2) { FloatArray(apSizesR[it]) }
                val apIdxL = IntArray(2)
                val apIdxR = IntArray(2)

                val echoBufCap = max(1, (sampleRate * 0.9f).toInt())
                val echoBufL = FloatArray(echoBufCap)
                val echoBufR = FloatArray(echoBufCap)
                var echoIdx = 0

                val choMax = max(1, (sampleRate * 0.04f).toInt())
                val choBufL = FloatArray(choMax)
                val choBufR = FloatArray(choMax)
                var choIdx = 0
                var choPhase = 0.0

                var env = 0f
                var prevL = 0f
                var prevR = 0f

                val info = MediaCodec.BufferInfo()
                var sawInputEos = false
                var sawOutputEos = false
                var samplesPlayed = 0L

                while (!engineCancelled && myGen == engineGenId && !sawOutputEos) {
                    if (enginePaused) {
                        Thread.sleep(40)
                        continue
                    }
                    if (!sawInputEos) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                sawInputEos = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val nf = codec.outputFormat
                        if (nf.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            val newSr = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            if (newSr > 0 && newSr != sampleRate) {
                                sampleRate = newSr
                                runCatching { track.playbackRate = sampleRate }
                            }
                        }
                        if (nf.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    } else if (outIdx >= 0) {
                        val outBuf = codec.getOutputBuffer(outIdx)!!
                        if (info.size > 0) {
                            val shortBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            val nShorts = info.size / 2
                            val nFrames = nShorts / max(1, channels)
                            val outBytes = ByteArray(nFrames * 4)
                            val outSb = ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()

                            val curPlan = livePlan ?: plan
                            val fbGain = (0.68f + curPlan.room * 0.22f).coerceIn(0f, 0.90f)
                            val damp1 = (curPlan.damp * 0.5f).coerceIn(0.05f, 0.65f)
                            val damp2 = 1f - damp1
                            val curEchoLen = (sampleRate * (curPlan.echoDelayMs / 1000f)).toInt().coerceIn(1, echoBufCap)

                            for (f in 0 until nFrames) {
                                var l = shortBuf.get(f * channels) / 32768f
                                var r = if (channels > 1) shortBuf.get(f * channels + 1) / 32768f else l

                                if (curPlan.cmp > 0.01f) {
                                    val pk = max(abs(l), abs(r))
                                    env = if (pk > env) env * 0.9f + pk * 0.1f else env * 0.9995f
                                    if (env > 0.3f) {
                                        val ratio = 1f + curPlan.cmp * 3f
                                        val g = (0.3f + (env - 0.3f) / ratio) / env * (1f + curPlan.cmp * 0.25f)
                                        l *= g; r *= g
                                    }
                                }
                                if (curPlan.exc > 0.01f) {
                                    val hl = l - prevL; prevL = l
                                    val hr = r - prevR; prevR = r
                                    l += hl * curPlan.exc * 0.35f
                                    r += hr * curPlan.exc * 0.35f
                                }
                                if (curPlan.cho > 0.01f) {
                                    choBufL[choIdx] = l; choBufR[choIdx] = r
                                    choPhase += 2.0 * PI * 0.45 / sampleRate
                                    val dL = ((0.017 + 0.003 * sin(choPhase)) * sampleRate).toInt().coerceIn(1, choMax - 1)
                                    val dR = ((0.017 + 0.003 * cos(choPhase)) * sampleRate).toInt().coerceIn(1, choMax - 1)
                                    val pL = (choIdx - dL + choMax) % choMax
                                    val pR = (choIdx - dR + choMax) % choMax
                                    l = l * (1f - curPlan.cho * 0.25f) + choBufL[pL] * curPlan.cho * 0.4f
                                    r = r * (1f - curPlan.cho * 0.25f) + choBufR[pR] * curPlan.cho * 0.4f
                                    choIdx = (choIdx + 1) % choMax
                                }

                                var outL = l
                                var outR = r

                                if (curPlan.wet > 0.01f) {
                                    var rvL = 0f
                                    var rvR = 0f
                                    for (c in 0 until 4) {
                                        val idxL = combIdxL[c]
                                        val bufOutL = combsL[c][idxL]
                                        combFiltL[c] = bufOutL * damp2 + combFiltL[c] * damp1
                                        combsL[c][idxL] = (l * 0.14f + combFiltL[c] * fbGain).coerceIn(-1.2f, 1.2f)
                                        combIdxL[c] = (idxL + 1) % combSizesL[c]
                                        rvL += bufOutL

                                        val idxR = combIdxR[c]
                                        val bufOutR = combsR[c][idxR]
                                        combFiltR[c] = bufOutR * damp2 + combFiltR[c] * damp1
                                        combsR[c][idxR] = (r * 0.14f + combFiltR[c] * fbGain).coerceIn(-1.2f, 1.2f)
                                        combIdxR[c] = (idxR + 1) % combSizesR[c]
                                        rvR += bufOutR
                                    }
                                    rvL *= 0.25f
                                    rvR *= 0.25f
                                    for (a in 0 until 2) {
                                        val idxL = apIdxL[a]
                                        val bL = apsL[a][idxL]
                                        val inL = rvL
                                        apsL[a][idxL] = (inL + bL * 0.5f).coerceIn(-1.2f, 1.2f)
                                        rvL = (bL - inL).coerceIn(-1.2f, 1.2f)
                                        apIdxL[a] = (idxL + 1) % apSizesL[a]

                                        val idxR = apIdxR[a]
                                        val bR = apsR[a][idxR]
                                        val inR = rvR
                                        apsR[a][idxR] = (inR + bR * 0.5f).coerceIn(-1.2f, 1.2f)
                                        rvR = (bR - inR).coerceIn(-1.2f, 1.2f)
                                        apIdxR[a] = (idxR + 1) % apSizesR[a]
                                    }
                                    val wetMix = (curPlan.wet * 0.72f).coerceIn(0f, 0.85f)
                                    outL = outL * (1f - wetMix * 0.2f) + rvL * wetMix
                                    outR = outR * (1f - wetMix * 0.2f) + rvR * wetMix
                                }

                                if (curPlan.echoWet > 0.01f) {
                                    val readIdx = (echoIdx - curEchoLen + echoBufCap) % echoBufCap
                                    val eL = echoBufL[readIdx]
                                    val eR = echoBufR[readIdx]
                                    echoBufL[echoIdx] = (outL + eL * curPlan.echoFb).coerceIn(-1.0f, 1.0f)
                                    echoBufR[echoIdx] = (outR + eR * curPlan.echoFb).coerceIn(-1.0f, 1.0f)
                                    echoIdx = (echoIdx + 1) % echoBufCap
                                    outL += eL * curPlan.echoWet * 0.52f
                                    outR += eR * curPlan.echoWet * 0.52f
                                }

                                fun softClip(x: Float): Short {
                                    if (x.isNaN() || x.isInfinite()) return 0
                                    val limited = kotlin.math.tanh((x * 0.85f).toDouble()).toFloat()
                                    return (limited * 32000f).coerceIn(-32767f, 32767f).toInt().toShort()
                                }
                                outSb.put(softClip(outL))
                                outSb.put(softClip(outR))
                            }
                            track.write(outBytes, 0, outBytes.size)
                            samplesPlayed += nFrames
                            enginePosMs = startPosMs + (samplesPlayed * 1000L) / max(1, sampleRate)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) sawOutputEos = true
                    }
                }
                if (sawOutputEos && !engineCancelled && myGen == engineGenId) {
                    mainHandler.post {
                        stopEngineInternal()
                        onEngineCompleted?.invoke()
                    }
                }
            } catch (_: Throwable) {
                if (!engineCancelled && myGen == engineGenId) {
                    mainHandler.post { toMediaPlayer() }
                }
            } finally {
                runCatching { codec?.stop(); codec?.release() }
                runCatching { extractor.release() }
            }
        }.apply { start() }
    }

    // --- Online Stream EQ Hooks ---
    fun attachOnlineStream(
        sessionId: Int,
        volumeCb: ((Float, Float) -> Unit)? = null,
        rateCb: ((Float, Float) -> Unit)? = null
    ) {
        onlineSessionId = sessionId
        onlineVolumeCb = volumeCb
        onlineRateCb = rateCb
        applyAudioFxToSession(sessionId)
        applyRateToActiveTarget()
    }

    fun detachOnlineStream() {
        onlineSessionId = 0
        onlineVolumeCb = null
        onlineRateCb = null
    }

    // --- Equalizer & Effects Dialog (Exact Lua Layout: Back | Equalizer | Reset, Auto Pan + Apply All, 2+2+1 Tabs) ---
    fun showEqualizerDialog(mode: String = "player") {
        val isSettingsMode = mode == "settings"
        if (isSettingsMode) {
            val prof = config.getSettingsEqProfile()
            state.enabled = config.isSettingsEqEnabled()
            state.eqPreset = prof.preset
            state.bands = prof.bands.toIntArray()
            state.voiceId = prof.vcId
            state.effects = prof.fxMap.toMutableSet()
            state.bgIds = prof.bgMap.toMutableSet()
            state.custom["reverb"] = prof.reverb.toFloat()
            state.custom["echo"] = prof.echo.toFloat()
            state.custom["feedback"] = prof.echoFb.toFloat()
            state.custom["delay"] = prof.echoDelay.toFloat()
            state.custom["tune"] = prof.autoTune.toFloat()
            state.custom["tempo"] = prof.tempo.toFloat()
            state.custom["bass"] = prof.bass.toFloat()
            state.custom["width"] = prof.virt.toFloat()
            state.custom["bgvol"] = prof.bgVol.toFloat()
        }

        val cBg = Color.parseColor("#0E1116")
        val cBtn = Color.parseColor("#232934")
        val cTab = Color.parseColor("#1A1F28")
        val cBlue = Color.parseColor("#1565C0")
        val cOn = Color.parseColor("#1B5E20")

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cBg)
            setPadding(16, 16, 16, 16)
        }

        val dlg = AlertDialog.Builder(context).setView(root).create()
        onRegisterChildDialog?.invoke(dlg)

        // Header: Back | Equalizer | Reset
        val hdr = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 8)
        }
        val backBtn = Button(context).apply {
            text = "Back"
            textSize = 15f
            isAllCaps = false
            setBackgroundColor(cBtn)
            setTextColor(Color.WHITE)
            setOnClickListener { dlg.dismiss() }
        }
        val titleTv = TextView(context).apply {
            text = "Equalizer"
            setTextColor(Color.WHITE)
            textSize = 19f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val resetBtn = Button(context).apply {
            text = "Reset"
            textSize = 15f
            isAllCaps = false
            setBackgroundColor(cBtn)
            setTextColor(Color.WHITE)
        }
        hdr.addView(backBtn)
        hdr.addView(titleTv)
        hdr.addView(resetBtn)
        root.addView(hdr)

        // First row below Reset: Auto Pan (left) + Apply All / Equalizer ON-OFF (right)
        val toggleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, 6)
        }
        val autoBtn = Button(context).apply {
            textSize = 15f
            isAllCaps = false
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(2, 2, 4, 2)
            }
        }
        val applyAllBtn = Button(context).apply {
            textSize = 15f
            isAllCaps = false
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(4, 2, 2, 2)
            }
        }

        fun refreshAutoBtn() {
            autoBtn.text = if (autoPanEnabled) "Auto Pan: On" else "Auto Pan: Off"
            autoBtn.setBackgroundColor(if (autoPanEnabled) cOn else cBtn)
        }

        fun refreshApplyAllBtn() {
            if (isSettingsMode) {
                val stOn = config.isSettingsEqEnabled()
                applyAllBtn.text = if (stOn) "Equalizer: ON" else "Equalizer: OFF"
                applyAllBtn.setBackgroundColor(if (stOn) cOn else cBtn)
            } else {
                val appAll = config.isEqApplyAllEnabled()
                applyAllBtn.text = if (appAll) "Apply All: ON" else "Apply All: OFF"
                applyAllBtn.setBackgroundColor(if (appAll) cOn else cBtn)
            }
        }

        autoBtn.setOnClickListener {
            setAutoPan(!autoPanEnabled)
            saveDspState()
            refreshAutoBtn()
        }
        applyAllBtn.setOnClickListener {
            if (isSettingsMode) {
                val next = !config.isSettingsEqEnabled()
                config.setSettingsEqEnabled(next)
                state.enabled = next
                saveDspState()
                refreshApplyAllBtn()
            } else {
                val next = !config.isEqApplyAllEnabled()
                config.setEqApplyAllEnabled(next)
                if (next) config.saveGlobalEqConfig(state.eqPreset, state.bands.toList())
                refreshApplyAllBtn()
            }
        }
        refreshAutoBtn()
        refreshApplyAllBtn()
        toggleRow.addView(autoBtn)
        toggleRow.addView(applyAllBtn)
        root.addView(toggleRow)

        // 5 Tabs in exact 2 + 2 + 1 layout: Equalizer, Voice Changer / Audio Effects, Background Effects / Customize
        val tabNames = listOf("Equalizer", "Voice Changer", "Audio Effects", "Background Effects", "Customize")
        val tabButtons = mutableListOf<Button>()
        val contentScroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val contentBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(4, 10, 4, 10)
        }
        contentScroll.addView(contentBox)

        fun persistNow(updateLiveOnly: Boolean = false) {
            if (!updateLiveOnly) {
                state.enabled = true
            }
            saveDspState()
            if (isSettingsMode) {
                config.setSettingsEqEnabled(state.enabled)
                config.saveSettingsEqProfile(
                    SettingsEqProfile(
                        preset = state.eqPreset,
                        bands = state.bands.toMutableList(),
                        reverb = (state.custom["reverb"] ?: 0f).toInt(),
                        echo = (state.custom["echo"] ?: 0f).toInt(),
                        echoFb = (state.custom["feedback"] ?: 0f).toInt(),
                        echoDelay = (state.custom["delay"] ?: 0f).toInt(),
                        autoTune = (state.custom["tune"] ?: 0f).toInt(),
                        tempo = (state.custom["tempo"] ?: 0f).toInt(),
                        bass = (state.custom["bass"] ?: 0f).toInt(),
                        virt = (state.custom["width"] ?: 0f).toInt(),
                        speed = state.custom["speed"] ?: 1.0f,
                        vcId = state.voiceId,
                        vcPitch = state.custom["pitch"] ?: 1.0f,
                        fxMap = state.effects.toMutableSet(),
                        bgMap = state.bgIds.toMutableSet(),
                        bgVol = (state.custom["bgvol"] ?: 35f).toInt()
                    )
                )
            }
            val sid = if (onlineSessionId > 0) onlineSessionId else (engineTrack?.audioSessionId ?: getMediaPlayer()?.audioSessionId ?: 0)
            applyAudioFxToSession(sid)
            applyRateToActiveTarget()
            livePlan = computeReverbPlan()
            val curPath = getCurrentFilePath()
            val playing = getMediaPlayer()?.isPlaying == true || isEngineMode
            if (!updateLiveOnly) {
                syncBackgroundAmbient(playing)
            }
            if (onlineSessionId == 0 && playing && curPath != null) {
                val pos = if (isEngineMode) enginePosMs else (getMediaPlayer()?.currentPosition?.toLong() ?: 0L)
                val needEngine = livePlan != null
                if (needEngine != isEngineMode) {
                    syncEngineState(curPath, pos, true)
                }
            }
        }

        var currentTab = 0
        fun renderTab(tabIdx: Int) {
            currentTab = tabIdx
            tabButtons.forEachIndexed { i, b ->
                b.setBackgroundColor(if (i == tabIdx) cBlue else cTab)
                b.contentDescription = "${tabNames[i]} tab${if (i == tabIdx) ", selected" else ""}"
            }
            contentBox.removeAllViews()
            when (tabIdx) {
                0 -> {
                    val btns = mutableListOf<Button>()
                    fun refreshEqBtns() {
                        eqPresets.forEachIndexed { i, p ->
                            val sel = state.eqPreset == p.name
                            btns[i].text = if (sel) "✓ ${p.name} Selected" else p.name
                            btns[i].setBackgroundColor(if (sel) cOn else cBtn)
                        }
                    }
                    for (preset in eqPresets) {
                        val b = Button(context).apply {
                            isAllCaps = false
                            setTextColor(Color.WHITE)
                            setOnClickListener {
                                if (state.eqPreset == preset.name && preset.name != "Normal") {
                                    state.eqPreset = "Normal"
                                    state.bands = IntArray(5)
                                } else {
                                    state.eqPreset = preset.name
                                    state.bands = preset.bands.copyOf()
                                }
                                persistNow()
                                refreshEqBtns()
                            }
                        }
                        btns.add(b)
                        contentBox.addView(b)
                    }
                    refreshEqBtns()
                }
                1 -> {
                    val btns = mutableListOf<Button>()
                    fun refreshVoiceBtns() {
                        voicePresets.forEachIndexed { i, vp ->
                            val sel = state.voiceId == vp.id
                            btns[i].text = if (sel) "✓ ${vp.label} Selected" else vp.label
                            btns[i].setBackgroundColor(if (sel) cOn else cBtn)
                        }
                    }
                    for (vp in voicePresets) {
                        val b = Button(context).apply {
                            isAllCaps = false
                            setTextColor(Color.WHITE)
                            setOnClickListener {
                                state.voiceId = if (state.voiceId == vp.id && vp.id != "normal") "normal" else vp.id
                                persistNow()
                                refreshVoiceBtns()
                            }
                        }
                        btns.add(b)
                        contentBox.addView(b)
                    }
                    refreshVoiceBtns()
                }
                2 -> {
                    val btns = mutableListOf<Button>()
                    fun refreshFxBtns() {
                        audioEffects.forEachIndexed { i, fx ->
                            val sel = if (fx.id == "normal") state.effects.isEmpty() else state.effects.contains(fx.id)
                            btns[i].text = if (sel) "✓ ${fx.label} Selected" else fx.label
                            btns[i].setBackgroundColor(if (sel) cOn else cBtn)
                        }
                    }
                    for (fx in audioEffects) {
                        val b = Button(context).apply {
                            isAllCaps = false
                            setTextColor(Color.WHITE)
                            setOnClickListener {
                                if (fx.id == "normal") state.effects.clear()
                                else if (state.effects.contains(fx.id)) state.effects.remove(fx.id) else state.effects.add(fx.id)
                                persistNow()
                                refreshFxBtns()
                            }
                        }
                        btns.add(b)
                        contentBox.addView(b)
                    }
                    refreshFxBtns()
                }
                3 -> {
                    val btns = mutableListOf<Button>()
                    fun refreshBgBtns() {
                        bgPresets.forEachIndexed { i, bg ->
                            val sel = if (bg.id == "normal") state.bgIds.isEmpty() else state.bgIds.contains(bg.id)
                            btns[i].text = if (sel) "✓ ${bg.label} Selected" else bg.label
                            btns[i].setBackgroundColor(if (sel) cOn else cBtn)
                        }
                    }
                    for (bg in bgPresets) {
                        val b = Button(context).apply {
                            isAllCaps = false
                            setTextColor(Color.WHITE)
                            setOnClickListener {
                                if (bg.id == "normal") state.bgIds.clear()
                                else if (state.bgIds.contains(bg.id)) state.bgIds.remove(bg.id) else state.bgIds.add(bg.id)
                                persistNow()
                                refreshBgBtns()
                            }
                        }
                        btns.add(b)
                        contentBox.addView(b)
                    }
                    refreshBgBtns()
                }
                4 -> {
                    val sliderSpecs = listOf(
                        Triple("vol", "Volume Boost", 0..100),
                        Triple("bass", "Bass", 0..100),
                        Triple("treble", "Treble", 0..100),
                        Triple("reverb", "Reverb", 0..100),
                        Triple("room", "Room Size", 0..100),
                        Triple("echo", "Echo", 0..100),
                        Triple("delay", "Echo Delay", 0..100),
                        Triple("feedback", "Echo Feedback", 0..85),
                        Triple("tune", "Auto-Tune / Chorus", 0..100),
                        Triple("width", "Stereo Width", 0..100),
                        Triple("pan", "Balance (-100..100)", -100..100),
                        Triple("bgvol", "Background Volume", 0..100)
                    )
                    for ((key, label, range) in sliderSpecs) {
                        val tv = TextView(context).apply {
                            text = "$label: ${(state.custom[key] ?: 0f).roundToInt()}"
                            setTextColor(Color.WHITE)
                        }
                        val sb = SeekBar(context).apply {
                            max = range.last - range.first
                            progress = ((state.custom[key] ?: 0f).roundToInt() - range.first).coerceIn(0, max)
                            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                                    val v = p + range.first
                                    tv.text = "$label: $v"
                                    if (fromUser) {
                                        state.custom[key] = v.toFloat()
                                        state.enabled = true
                                        livePlan = computeReverbPlan()
                                        if (key == "pan") onVolumeUpdateNeeded?.invoke()
                                        else if (key == "bass" || key == "treble" || key == "width" || key == "vol") {
                                            val sid = if (onlineSessionId > 0) onlineSessionId else (engineTrack?.audioSessionId ?: getMediaPlayer()?.audioSessionId ?: 0)
                                            applyAudioFxToSession(sid)
                                        }
                                    }
                                }
                                override fun onStartTrackingTouch(s: SeekBar?) {}
                                override fun onStopTrackingTouch(s: SeekBar?) {
                                    persistNow()
                                }
                            })
                        }
                        contentBox.addView(tv)
                        contentBox.addView(sb)
                    }
                    for (i in state.bands.indices) {
                        val bTv = TextView(context).apply {
                            text = "Band ${i + 1}: ${state.bands[i]} mB"
                            setTextColor(Color.WHITE)
                        }
                        val bSb = SeekBar(context).apply {
                            max = 3000
                            progress = (state.bands[i] + 1500).coerceIn(0, 3000)
                            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                                    val v = p - 1500
                                    bTv.text = "Band ${i + 1}: $v mB"
                                    if (fromUser) {
                                        state.bands[i] = v
                                        state.eqPreset = "Custom"
                                        state.enabled = true
                                        val sid = if (onlineSessionId > 0) onlineSessionId else (engineTrack?.audioSessionId ?: getMediaPlayer()?.audioSessionId ?: 0)
                                        applyAudioFxToSession(sid)
                                    }
                                }
                                override fun onStartTrackingTouch(s: SeekBar?) {}
                                override fun onStopTrackingTouch(s: SeekBar?) {
                                    persistNow()
                                }
                            })
                        }
                        contentBox.addView(bTv)
                        contentBox.addView(bSb)
                    }
                }
            }
        }

        fun addTabRow(indices: List<Int>) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (idx in indices) {
                val tb = Button(context).apply {
                    text = tabNames[idx]
                    textSize = 15f
                    isAllCaps = false
                    setTextColor(Color.WHITE)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        setMargins(2, 2, 2, 2)
                    }
                    setOnClickListener { renderTab(idx) }
                }
                tabButtons.add(tb)
                row.addView(tb)
            }
            root.addView(row)
        }
        addTabRow(listOf(0, 1))
        addTabRow(listOf(2, 3))
        addTabRow(listOf(4))
        root.addView(contentScroll)

        resetBtn.setOnClickListener {
            resetAll()
            setAutoPan(false)
            refreshAutoBtn()
            refreshApplyAllBtn()
            renderTab(currentTab)
        }

        renderTab(0)
        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }
}
