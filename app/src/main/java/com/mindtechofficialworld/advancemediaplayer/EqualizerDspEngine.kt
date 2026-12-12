package com.mindtechofficialworld.advancemediaplayer

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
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
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

data class EqPreset(val n: String, val eq: DoubleArray)
data class VoicePreset(
    val n: String,
    val pitch: Double = 1.0,
    val speed: Double = 1.0,
    val bass: Int = 0,
    val virt: Int = 0,
    val loud: Int = 0,
    val eq: DoubleArray? = null
)
data class ReverbSpec(
    var rt: Double = 0.0,
    var pre: Double = 0.0,
    var wet: Double = 0.0,
    var size: Double = 1.0,
    var ed: Double = 0.0,
    var ef: Double = 0.0,
    var ew: Double = 0.0,
    var cho: Double = 0.0,
    var cmp: Double = 0.0,
    var exc: Double = 0.0
)
data class AudioEffectPreset(
    val n: String,
    val rv: String? = null,
    val pitch: Double = 1.0,
    val bass: Int = 0,
    val virt: Int = 0,
    val loud: Int = 0,
    val eq: DoubleArray? = null
)
data class BgSoundSpec(
    val a: Double = 0.1,
    val g: Double = 1.0,
    val hp: Boolean = false,
    val lp2: Double = 0.0,
    val modP: Double = 0.0,
    val modD: Double = 0.0,
    val click: Double = 0.0,
    val cg: Double = 0.5,
    val cd: Double = 0.98,
    val hum: Double = 0.0,
    val hg: Double = 0.1,
    val gate: Double = 0.0,
    val cp: Double = 0.0,
    val cl: Double = 0.0,
    val f0: Double = 0.0,
    val fk: Double = 0.0,
    val cg2: Double = 0.0
)
data class BgPreset(val n: String, val sp: BgSoundSpec? = null)

class EqualizerDspEngine(
    private val context: Context,
    private val config: ConfigManager
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private fun dp(n: Int): Int = (n * density + 0.5f).toInt()
    private fun clamp(x: Double, a: Double, b: Double): Double = max(a, min(b, x))

    var tab = 1
    var eqSel = 0
    var voiceSel = 0
    val fxSel = mutableSetOf<Int>()
    val bgSel = mutableSetOf<Int>()
    val sliderVals = mutableMapOf<String, Int>()
    var bands = 5
    val bandNames = mutableListOf<String>()
    var autoPan = false
    var panNow = 50.0
    var hasActiveSessionOverride = false

    private var eqFx: Equalizer? = null
    private var bbFx: BassBoost? = null
    private var vzFx: Virtualizer? = null
    private var leFx: LoudnessEnhancer? = null
    private var currentSid: Int = -1
    private var currentUri: String? = null
    private var attachedMp: MediaPlayer? = null
    private var isPlayingNow: Boolean = false
    private var isCurrentTrackVideo: Boolean = false
    private var isVideoUnmutedManually: Boolean = false
    private var baseSpeed: Float = 1.0f
    private var basePitch: Float = 1.0f

    private var isOnlineMode = false
    private var onlineRateCb: ((Float, Float) -> Unit)? = null
    private var onlineVolCb: ((Float, Float) -> Unit)? = null

    private val bgPlayers = mutableMapOf<Int, MediaPlayer>()
    private var autoBtnRef: Button? = null

    private var pcmFile: File? = null
    private var pcmRate: Int = 44100
    private var pcmCh: Int = 2
    private var pcmFrames: Long = 0L
    private var pcmKey: String? = null
    private var engTrack: AudioTrack? = null
    private var engThread: Thread? = null
    @Volatile private var engRunning = false
    @Volatile private var engMode = false
    @Volatile private var engStartFrame = 0L
    @Volatile private var engKey = "none"
    var onEngCompleted: (() -> Unit)? = null

    val eqPresets = listOf(
        EqPreset("Normal", doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0)),
        EqPreset("Pop", doubleArrayOf(-0.2, 0.4, 0.5, 0.3, -0.3)),
        EqPreset("Hip Hop", doubleArrayOf(0.7, 0.5, 0.0, 0.2, 0.4)),
        EqPreset("Gents", doubleArrayOf(0.3, 0.5, 0.3, 0.0, -0.2)),
        EqPreset("Ladies", doubleArrayOf(-0.3, -0.1, 0.3, 0.5, 0.4)),
        EqPreset("Classic", doubleArrayOf(0.4, 0.3, -0.1, 0.3, 0.5)),
        EqPreset("Rock", doubleArrayOf(0.6, 0.3, -0.3, 0.4, 0.7)),
        EqPreset("Jazz", doubleArrayOf(0.3, 0.1, -0.2, 0.3, 0.4)),
        EqPreset("Dance", doubleArrayOf(0.7, 0.3, 0.0, 0.4, 0.5)),
        EqPreset("Electronic", doubleArrayOf(0.6, 0.2, -0.2, 0.3, 0.6)),
        EqPreset("Bass Boost", doubleArrayOf(0.9, 0.6, 0.0, 0.0, 0.0)),
        EqPreset("Treble Boost", doubleArrayOf(0.0, 0.0, 0.0, 0.6, 0.9)),
        EqPreset("Vocal Boost", doubleArrayOf(-0.4, 0.0, 0.6, 0.5, -0.1)),
        EqPreset("Podcast Speech", doubleArrayOf(-0.6, 0.0, 0.6, 0.4, -0.2)),
        EqPreset("Latin", doubleArrayOf(0.4, 0.0, 0.0, 0.3, 0.5)),
        EqPreset("Folk", doubleArrayOf(0.3, 0.0, 0.2, 0.4, 0.2)),
        EqPreset("Soft", doubleArrayOf(0.2, 0.1, 0.0, -0.2, -0.4)),
        EqPreset("Live", doubleArrayOf(-0.2, 0.0, 0.3, 0.4, 0.2)),
        EqPreset("Club", doubleArrayOf(0.0, 0.3, 0.4, 0.4, 0.2)),
        EqPreset("Loudness", doubleArrayOf(0.7, 0.2, -0.2, 0.2, 0.7)),
        EqPreset("Headphones", doubleArrayOf(0.3, 0.5, 0.1, -0.2, 0.3))
    )

    private val rvPresets = mapOf(
        "SmallRoom" to ReverbSpec(rt = 0.6, pre = 6.0, wet = 0.32, size = 0.7),
        "MediumRoom" to ReverbSpec(rt = 1.1, pre = 10.0, wet = 0.38, size = 0.9),
        "LargeRoom" to ReverbSpec(rt = 1.9, pre = 15.0, wet = 0.42, size = 1.1),
        "SmallHall" to ReverbSpec(rt = 3.2, pre = 22.0, wet = 0.50, size = 1.3),
        "MediumHall" to ReverbSpec(rt = 4.8, pre = 28.0, wet = 0.55, size = 1.6),
        "LargeHall" to ReverbSpec(rt = 6.8, pre = 35.0, wet = 0.60, size = 1.9),
        "Palace" to ReverbSpec(rt = 9.0, pre = 45.0, wet = 0.58, size = 2.1),
        "Cathedral" to ReverbSpec(rt = 11.0, pre = 55.0, wet = 0.60, size = 2.3),
        "Stadium" to ReverbSpec(rt = 3.5, pre = 60.0, wet = 0.40, size = 2.0, ed = 180.0, ef = 0.35, ew = 0.30),
        "Cave" to ReverbSpec(rt = 6.0, pre = 45.0, wet = 0.45, size = 1.8, ed = 120.0, ef = 0.30, ew = 0.25),
        "Canyon" to ReverbSpec(rt = 2.5, pre = 10.0, wet = 0.30, size = 1.3, ed = 380.0, ef = 0.50, ew = 0.45),
        "Bathroom" to ReverbSpec(rt = 1.2, pre = 3.0, wet = 0.35, size = 0.5),
        "Studio" to ReverbSpec(rt = 0.3, pre = 3.0, wet = 0.15, size = 0.5),
        "Plate" to ReverbSpec(rt = 2.2, pre = 5.0, wet = 0.35, size = 1.0),
        "Echo" to ReverbSpec(ed = 300.0, ef = 0.45, ew = 0.60),
        "LongEcho" to ReverbSpec(ed = 500.0, ef = 0.55, ew = 0.65),
        "Singer" to ReverbSpec(rt = 0.9, pre = 8.0, wet = 0.30, size = 0.8, cho = 0.6, cmp = 0.9, exc = 0.6, ed = 90.0, ef = 0.2, ew = 0.18),
        "VocalTune" to ReverbSpec(rt = 0.7, pre = 6.0, wet = 0.26, size = 0.7, cho = 1.0, cmp = 1.0, exc = 0.8, ed = 60.0, ef = 0.15, ew = 0.12)
    )

    val voicePresets = listOf(
        VoicePreset("Normal"),
        VoicePreset("Male", pitch = 0.82, eq = doubleArrayOf(0.3, 0.2, 0.0, -0.1, -0.2)),
        VoicePreset("Female", pitch = 1.22, eq = doubleArrayOf(-0.3, 0.0, 0.2, 0.3, 0.3)),
        VoicePreset("Child", pitch = 1.5),
        VoicePreset("Teenager", pitch = 1.12),
        VoicePreset("Old Man", pitch = 0.85, speed = 0.95, eq = doubleArrayOf(0.2, 0.2, 0.0, -0.3, -0.4)),
        VoicePreset("Old Woman", pitch = 1.08, speed = 0.95),
        VoicePreset("Deep Voice", pitch = 0.7, bass = 600),
        VoicePreset("Giant", pitch = 0.5, bass = 800),
        VoicePreset("Monster", pitch = 0.6, bass = 700),
        VoicePreset("Demon", pitch = 0.55, bass = 600),
        VoicePreset("Ghost", pitch = 0.75, virt = 900),
        VoicePreset("Robot", pitch = 0.95, virt = 1000, eq = doubleArrayOf(0.0, 0.2, 0.6, 0.5, 0.0)),
        VoicePreset("Alien", pitch = 1.7, virt = 1000),
        VoicePreset("Chipmunk", pitch = 1.9),
        VoicePreset("Helium", pitch = 2.0, speed = 1.1),
        VoicePreset("Mouse", pitch = 1.8, speed = 1.05),
        VoicePreset("Cartoon", pitch = 1.4, speed = 1.1),
        VoicePreset("Telephone Voice", eq = doubleArrayOf(-1.0, -0.4, 0.8, 0.4, -1.0)),
        VoicePreset("Megaphone Voice", eq = doubleArrayOf(-1.0, 0.0, 0.9, 0.8, -0.4), loud = 800),
        VoicePreset("Underwater Voice", pitch = 0.9, eq = doubleArrayOf(0.5, 0.2, -0.6, -1.0, -1.0))
    )

    val audioEffects = listOf(
        AudioEffectPreset("Normal"),
        AudioEffectPreset("Auto-Tune (Classic)", eq = doubleArrayOf(-0.1, 0.0, 0.3, 0.4, 0.3)),
        AudioEffectPreset("Studio Mic Singer", rv = "Singer", loud = 300, eq = doubleArrayOf(-0.4, -0.1, 0.4, 0.6, 0.5)),
        AudioEffectPreset("Auto-Tune Studio Vocal", rv = "VocalTune", loud = 300, eq = doubleArrayOf(-0.3, 0.0, 0.4, 0.7, 0.5)),
        AudioEffectPreset("Auto-Tune", pitch = 1.03, eq = doubleArrayOf(0.0, 0.0, 0.2, 0.5, 0.3)),
        AudioEffectPreset("Auto-Tune Studio", pitch = 1.02, virt = 600, eq = doubleArrayOf(0.0, 0.0, 0.3, 0.4, 0.2)),
        AudioEffectPreset("Karaoke", eq = doubleArrayOf(0.2, 0.0, -0.8, -0.5, 0.2)),
        AudioEffectPreset("Karaoke Stage", virt = 600, eq = doubleArrayOf(0.3, 0.0, -0.8, -0.5, 0.3)),
        AudioEffectPreset("Studio", rv = "Studio", eq = doubleArrayOf(0.0, 0.0, 0.2, 0.3, 0.2)),
        AudioEffectPreset("Small Room", rv = "SmallRoom"),
        AudioEffectPreset("Medium Room", rv = "MediumRoom"),
        AudioEffectPreset("Large Room", rv = "LargeRoom"),
        AudioEffectPreset("Small Hall", rv = "SmallHall"),
        AudioEffectPreset("Medium Hall", rv = "MediumHall"),
        AudioEffectPreset("Large Hall", rv = "LargeHall"),
        AudioEffectPreset("Palace", rv = "Palace"),
        AudioEffectPreset("Cathedral", rv = "Cathedral"),
        AudioEffectPreset("Stadium", rv = "Stadium"),
        AudioEffectPreset("Cave", rv = "Cave"),
        AudioEffectPreset("Canyon Echo", rv = "Canyon"),
        AudioEffectPreset("Bathroom", rv = "Bathroom"),
        AudioEffectPreset("Plate Reverb", rv = "Plate"),
        AudioEffectPreset("Echo", rv = "Echo"),
        AudioEffectPreset("Long Echo", rv = "LongEcho"),
        AudioEffectPreset("Podcast", loud = 500, eq = doubleArrayOf(-0.5, 0.0, 0.5, 0.4, 0.0)),
        AudioEffectPreset("Radio", eq = doubleArrayOf(-1.0, -0.3, 0.6, 0.5, -0.8)),
        AudioEffectPreset("Telephone", eq = doubleArrayOf(-1.0, -0.4, 0.8, 0.4, -1.0)),
        AudioEffectPreset("Megaphone", loud = 800, eq = doubleArrayOf(-1.0, 0.0, 0.9, 0.8, -0.4)),
        AudioEffectPreset("Underwater", eq = doubleArrayOf(0.5, 0.2, -0.6, -1.0, -1.0)),
        AudioEffectPreset("Stereo Widen", virt = 1000),
        AudioEffectPreset("3D Surround", virt = 1000),
        AudioEffectPreset("Bass Boost", bass = 900),
        AudioEffectPreset("Loudness Boost", loud = 1500),
        AudioEffectPreset("Concert", virt = 800, eq = doubleArrayOf(0.3, 0.2, 0.0, 0.3, 0.4)),
        AudioEffectPreset("Warm", eq = doubleArrayOf(0.5, 0.4, 0.0, -0.3, -0.5)),
        AudioEffectPreset("Bright", eq = doubleArrayOf(-0.2, 0.0, 0.2, 0.5, 0.8)),
        AudioEffectPreset("Dreamy", virt = 900, pitch = 0.98, eq = doubleArrayOf(0.2, 0.1, 0.0, -0.2, -0.4))
    )

    val bgPresets = listOf(
        BgPreset("Normal"),
        BgPreset("Rain", BgSoundSpec(a = 0.3, hp = true, g = 0.45, click = 0.003, cg = 0.5, cd = 0.97)),
        BgPreset("Heavy Rain", BgSoundSpec(a = 0.35, hp = true, g = 0.8, click = 0.01, cg = 0.6, cd = 0.97)),
        BgPreset("Thunderstorm", BgSoundSpec(a = 0.03, g = 7.0, modP = 4.0, modD = 1.0)),
        BgPreset("Wind", BgSoundSpec(a = 0.02, g = 5.0, modP = 2.0, modD = 0.7)),
        BgPreset("Ocean Waves", BgSoundSpec(a = 0.04, g = 5.5, modP = 4.0, modD = 0.9)),
        BgPreset("River Stream", BgSoundSpec(a = 0.4, lp2 = 0.06, g = 2.0, modP = 1.0, modD = 0.3)),
        BgPreset("Traffic", BgSoundSpec(a = 0.02, g = 5.0, modP = 2.0, modD = 0.5, hum = 70.0, hg = 0.08)),
        BgPreset("Crowd Murmur", BgSoundSpec(a = 0.12, lp2 = 0.03, g = 4.0, modP = 1.0, modD = 0.4)),
        BgPreset("Market Crowd", BgSoundSpec(a = 0.15, lp2 = 0.04, g = 5.0, modP = 0.5, modD = 0.5, click = 0.0006, cg = 0.3, cd = 0.995)),
        BgPreset("Cafe", BgSoundSpec(a = 0.1, lp2 = 0.03, g = 3.0, modP = 2.0, modD = 0.3, click = 0.0004, cg = 0.25, cd = 0.99)),
        BgPreset("Campfire", BgSoundSpec(a = 0.02, g = 3.0, modP = 2.0, modD = 0.3, click = 0.003, cg = 0.9, cd = 0.985)),
        BgPreset("Birds", BgSoundSpec(a = 0.02, g = 1.5, cp = 1.0, cl = 0.2, f0 = 3200.0, fk = 4000.0, cg2 = 0.35)),
        BgPreset("Crickets Night", BgSoundSpec(a = 0.03, g = 1.5, hum = 4500.0, hg = 0.22, gate = 24.0)),
        BgPreset("Train", BgSoundSpec(a = 0.03, g = 4.0, cp = 0.5, cl = 0.08, f0 = 110.0, fk = -300.0, cg2 = 0.5)),
        BgPreset("Fan Hum", BgSoundSpec(a = 0.06, g = 4.0, hum = 120.0, hg = 0.12)),
        BgPreset("Clock Tick", BgSoundSpec(g = 0.0, cp = 1.0, cl = 0.015, f0 = 2000.0, fk = 0.0, cg2 = 0.5))
    )

    private val sliderDefs = listOf(
        "vol" to "Volume boost", "bass" to "Bass", "treble" to "Treble",
        "pitch" to "Pitch", "speed" to "Speed", "echo" to "Echo",
        "delay" to "Delay", "feedback" to "Feedback", "reverb" to "Reverb",
        "room" to "Room size", "tune" to "Auto-tune strength",
        "width" to "Stereo width", "pan" to "Left right balance",
        "bgvol" to "Background volume"
    )

    init {
        resetAll()
    }

    private fun pos(k: String): Double = max(0.0, ((sliderVals[k] ?: 50) - 50) / 50.0)
    private fun dev(k: String): Double = ((sliderVals[k] ?: 50) - 50) / 50.0
    private fun bgVolume(): Float = clamp(0.6 * (sliderVals["bgvol"] ?: 50) / 50.0, 0.0, 1.0).toFloat()

    private val panTickRunnable = object : Runnable {
        override fun run() {
            if (!autoPan) return
            panNow = 50.0 + 50.0 * sin(SystemClock.uptimeMillis() / 6000.0 * 2.0 * PI)
            applyVolumes()
            mainHandler.postDelayed(this, 35)
        }
    }

    private fun setAutoPan(on: Boolean) {
        autoPan = on
        mainHandler.removeCallbacks(panTickRunnable)
        if (on) {
            mainHandler.post(panTickRunnable)
        } else {
            panNow = (sliderVals["pan"] ?: 50).toDouble()
            applyVolumes()
        }
        refreshAutoBtn()
    }

    private fun refreshAutoBtn() {
        autoBtnRef?.let { b ->
            b.text = "Auto Pan: ${if (autoPan) "On" else "Off"}"
            b.contentDescription = "Auto pan, ${if (autoPan) "on" else "off"}"
            b.setBackgroundColor(Color.parseColor(if (autoPan) "#0B8043" else "#2A3441"))
        }
    }

    fun resetAll() {
        eqSel = 0
        voiceSel = 0
        fxSel.clear()
        bgSel.clear()
        autoPan = false
        panNow = 50.0
        mainHandler.removeCallbacks(panTickRunnable)
        stopAllBgSounds()
        for ((k, _) in sliderDefs) sliderVals[k] = 50
        for (i in 1..16) sliderVals["b$i"] = 50
        stopSoftwareEngine(returnToMp = true)
        hasActiveSessionOverride = false
    }

    private fun freeHardwareFx() {
        try { eqFx?.release() } catch (_: Exception) {}
        try { bbFx?.release() } catch (_: Exception) {}
        try { vzFx?.release() } catch (_: Exception) {}
        try { leFx?.release() } catch (_: Exception) {}
        eqFx = null; bbFx = null; vzFx = null; leFx = null
    }

    private fun initHardwareFx(sid: Int) {
        freeHardwareFx()
        if (sid <= 0) return
        currentSid = sid
        try { eqFx = Equalizer(0, sid).apply { enabled = true } } catch (_: Exception) {}
        try { bbFx = BassBoost(0, sid).apply { enabled = true } } catch (_: Exception) {}
        try { vzFx = Virtualizer(0, sid).apply { enabled = true } } catch (_: Exception) {}
        try { leFx = LoudnessEnhancer(sid).apply { enabled = true } } catch (_: Exception) {}
        bands = try { (eqFx?.numberOfBands?.toInt() ?: 5).coerceIn(1, 16) } catch (_: Exception) { 5 }
        bandNames.clear()
        for (i in 0 until bands) {
            val hz = try { (eqFx?.getCenterFreq(i.toShort()) ?: 0) / 1000 } catch (_: Exception) { 0 }
            bandNames.add(if (hz >= 1000) String.format("%.1f kHz band", hz / 1000.0) else "$hz Hz band")
        }
    }

    fun syncWithMediaPlayer(
        mp: MediaPlayer?,
        filePath: String?,
        playing: Boolean,
        isVideo: Boolean,
        videoUnmuted: Boolean,
        spd: Float,
        ptc: Float
    ) {
        isOnlineMode = false
        onlineRateCb = null
        onlineVolCb = null
        attachedMp = mp
        isPlayingNow = playing
        isCurrentTrackVideo = isVideo
        isVideoUnmutedManually = videoUnmuted
        baseSpeed = spd
        basePitch = ptc

        if (filePath != null && filePath != currentUri) {
            val hadPrev = !currentUri.isNullOrEmpty()
            val keep = config.isEqApplyAllEnabled() || config.isSettingsEqEnabled()
            if (hadPrev && !keep) {
                resetAll()
            } else {
                stopSoftwareEngine(returnToMp = false)
            }
            currentUri = filePath
            pcmKey = null
        }

        val sid = try { mp?.audioSessionId ?: -1 } catch (_: Exception) { -1 }
        if (sid > 0 && (sid != currentSid || eqFx == null)) {
            initHardwareFx(sid)
        }
        applyAll()
        syncBgPlayback(playing)
    }

    fun attachOnlineStream(
        mp: MediaPlayer?,
        sid: Int,
        playing: Boolean,
        onRate: (Float, Float) -> Unit,
        onVol: (Float, Float) -> Unit
    ) {
        isOnlineMode = true
        attachedMp = mp
        isPlayingNow = playing
        onlineRateCb = onRate
        onlineVolCb = onVol
        if (sid > 0 && (sid != currentSid || eqFx == null)) {
            initHardwareFx(sid)
        }
        applyAll()
        syncBgPlayback(playing)
    }

    fun syncBgPlayback(playing: Boolean) {
        isPlayingNow = playing
        val v = bgVolume()
        for (idx in bgSel) {
            ensureBgSound(idx)
            bgPlayers[idx]?.let { m ->
                try {
                    m.setVolume(v, v)
                    if (playing) {
                        if (!m.isPlaying) m.start()
                    } else {
                        if (m.isPlaying) m.pause()
                    }
                } catch (_: Exception) {}
            }
        }
    }

    fun pauseAllAux() {
        isPlayingNow = false
        try { engTrack?.pause() } catch (_: Exception) {}
        for (m in bgPlayers.values) {
            try { if (m.isPlaying) m.pause() } catch (_: Exception) {}
        }
    }

    fun stopAllBgSounds() {
        for (m in bgPlayers.values) {
            try { m.stop(); m.release() } catch (_: Exception) {}
        }
        bgPlayers.clear()
    }

    fun releaseAll() {
        stopAllBgSounds()
        stopSoftwareEngine(returnToMp = false)
        freeHardwareFx()
        mainHandler.removeCallbacks(panTickRunnable)
        currentSid = -1
        currentUri = null
    }

    private fun volPair(): Pair<Float, Float> {
        if (isCurrentTrackVideo && config.isVideoMuteOnStartEnabled() && !isVideoUnmutedManually) {
            return 0f to 0f
        }
        val v = if ((sliderVals["vol"] ?: 50) < 50) (sliderVals["vol"] ?: 50) / 50.0 else 1.0
        val p = panNow
        val l = (clamp((100.0 - p) / 50.0, 0.0, 1.0) * v).toFloat()
        val r = (clamp(p / 50.0, 0.0, 1.0) * v).toFloat()
        return l to r
    }

    fun applyVolumes() {
        val (l, r) = volPair()
        if (isOnlineMode) {
            onlineVolCb?.invoke(l, r)
        }
        try {
            if (engMode && engTrack != null) {
                engTrack?.setVolume(max(l, r))
            } else {
                attachedMp?.setVolume(l, r)
            }
        } catch (_: Exception) {}
    }

    private data class MixedSettings(
        val eq: DoubleArray = DoubleArray(5),
        var bass: Double = 0.0,
        var virt: Double = 0.0,
        var loud: Double = 0.0,
        var pitch: Double = 1.0,
        var speed: Double = 1.0,
        var rv: ReverbSpec? = null
    )

    private fun mixSettings(): MixedSettings {
        val m = MixedSettings()
        fun addEq(arr: DoubleArray?) {
            if (arr != null) for (i in 0..4) m.eq[i] += arr[i]
        }
        eqPresets.getOrNull(eqSel)?.let { addEq(it.eq) }
        voicePresets.getOrNull(voiceSel)?.let { v ->
            addEq(v.eq)
            m.bass = max(m.bass, v.bass.toDouble())
            m.virt = max(m.virt, v.virt.toDouble())
            m.loud += v.loud
            m.pitch *= v.pitch
            m.speed *= v.speed
        }
        for (j in fxSel) {
            audioEffects.getOrNull(j)?.let { fx ->
                addEq(fx.eq)
                m.bass = max(m.bass, fx.bass.toDouble())
                m.virt = max(m.virt, fx.virt.toDouble())
                m.loud += fx.loud
                m.pitch *= fx.pitch
                fx.rv?.let { rk ->
                    rvPresets[rk]?.let { r ->
                        val cur = m.rv ?: ReverbSpec().also { m.rv = it }
                        cur.rt = max(cur.rt, r.rt); cur.pre = max(cur.pre, r.pre)
                        cur.wet = max(cur.wet, r.wet); cur.size = max(cur.size, r.size)
                        cur.ed = max(cur.ed, r.ed); cur.ef = max(cur.ef, r.ef)
                        cur.ew = max(cur.ew, r.ew); cur.cho = max(cur.cho, r.cho)
                        cur.cmp = max(cur.cmp, r.cmp); cur.exc = max(cur.exc, r.exc)
                    }
                }
            }
        }
        m.bass = clamp(m.bass + pos("bass") * 1000.0, 0.0, 1000.0)
        m.virt = max(m.virt, pos("width") * 1000.0)
        m.loud += pos("vol") * 2000.0
        val t = pos("tune")
        if (t > 0.0) {
            m.eq[3] += t * 0.5
            m.pitch *= (1.0 + 0.05 * t)
        }
        return m
    }

    private fun buildReverbPlan(m: MixedSettings): ReverbSpec? {
        val a = pos("reverb"); val ro = pos("room"); val ec = pos("echo")
        val dl = pos("delay"); val fb = pos("feedback")
        val p = m.rv?.copy() ?: ReverbSpec()
        var any = (m.rv != null)
        if (a > 0) { p.rt = max(p.rt, 0.4 + a * 5); p.wet = max(p.wet, a * 0.45); p.pre = max(p.pre, 10 + a * 30); any = true }
        if (ro > 0) { p.size = max(p.size, 0.5 + ro * 1.7); p.rt = max(p.rt, 0.4 + ro * 6); p.wet = max(p.wet, 0.15 + ro * 0.3); any = true }
        if (ec > 0) { p.ed = max(p.ed, 120 + ec * 380); p.ew = max(p.ew, 0.25 + ec * 0.45); p.ef = max(p.ef, 0.25 + ec * 0.3); any = true }
        if (dl > 0) { p.ed = max(p.ed, 80 + dl * 400); p.ew = max(p.ew, 0.3); p.ef = max(p.ef, 0.3); any = true }
        if (fb > 0) {
            p.ef = max(p.ef, 0.2 + fb * 0.6)
            if (p.ed == 0.0) { p.ed = 200.0; p.ew = max(p.ew, 0.4) }
            if (p.rt > 0.0) p.rt *= (1.0 + fb * 0.8)
            any = true
        }
        if (!any) return null
        p.ef = clamp(p.ef, 0.0, 0.85)
        return p
    }

    private fun interp(a: DoubleArray, f: Double): Double {
        val x = f * 4.0
        val i = floor(x).toInt().coerceIn(0, 4)
        val j = min(4, i + 1)
        val r = x - i
        return a[i] * (1.0 - r) + a[j] * r
    }

    fun applyRate(overrideSpd: Float? = null, overridePtc: Float? = null) {
        val m = mixSettings()
        val spd = clamp((overrideSpd ?: baseSpeed) * m.speed * 2.0.pow(dev("speed")), 0.25, 3.0).toFloat()
        val ptc = clamp((overridePtc ?: basePitch) * m.pitch * 2.0.pow(dev("pitch")), 0.5, 2.0).toFloat()
        if (isOnlineMode) {
            onlineRateCb?.invoke(spd, ptc)
            return
        }
        try {
            val params = PlaybackParams().setSpeed(spd).setPitch(ptc)
            if (engMode && engTrack != null) {
                engTrack?.playbackParams = params
            } else if (attachedMp != null && isPlayingNow) {
                attachedMp?.playbackParams = params
            }
        } catch (_: Exception) {}
    }

    fun applyAll() {
        val m = mixSettings()
        eqFx?.let { eq ->
            try {
                val range = eq.bandLevelRange
                val lo = range[0].toInt()
                val hi = range[1].toInt()
                val n = eq.numberOfBands.toInt()
                for (i in 0 until n) {
                    val f = if (n > 1) i.toDouble() / (n - 1) else 0.0
                    val v = clamp(
                        interp(m.eq, f) +
                            dev("bass") * max(0.0, 1.0 - 2.0 * f) +
                            dev("treble") * max(0.0, 2.0 * f - 1.0) +
                            dev("b${i + 1}"),
                        -1.0, 1.0
                    )
                    val lvl = (if (v >= 0) v * hi else -v * lo).toInt().toShort()
                    eq.setBandLevel(i.toShort(), lvl)
                }
            } catch (_: Exception) {}
        }
        try { bbFx?.setStrength(m.bass.toInt().toShort()) } catch (_: Exception) {}
        try { vzFx?.setStrength(m.virt.toInt().toShort()) } catch (_: Exception) {}
        try { leFx?.setTargetGain(clamp(m.loud, 0.0, 3000.0).toInt()) } catch (_: Exception) {}
        if (!autoPan) panNow = (sliderVals["pan"] ?: 50).toDouble()
        applyVolumes()
        val bv = bgVolume()
        for (b in bgPlayers.values) try { b.setVolume(bv, bv) } catch (_: Exception) {}
        applyRate()

        if (!isOnlineMode && !isCurrentTrackVideo) {
            val plan = buildReverbPlan(m)
            val newKey = if (plan == null) "none" else
                "${plan.rt}:${plan.pre}:${plan.wet}:${plan.size}:${plan.ed}:${plan.ef}:${plan.ew}:${plan.cho}:${plan.cmp}:${plan.exc}"
            if (newKey != engKey) {
                engKey = newKey
                if (plan == null) {
                    stopSoftwareEngine(returnToMp = true)
                } else {
                    startSoftwareEngine(plan)
                }
            }
        }
    }

    fun isSoftwareEngineActive(): Boolean = engMode && engTrack != null

    fun getSoftwareEnginePosMs(): Int {
        val tr = engTrack ?: return 0
        val head = try { tr.playbackHeadPosition.toLong() and 0xFFFFFFFFL } catch (_: Exception) { 0L }
        return (((engStartFrame + head) * 1000L) / max(1, pcmRate)).toInt()
    }

    fun seekSoftwareEngineMs(posMs: Int) {
        if (!engMode) return
        val m = mixSettings()
        val plan = buildReverbPlan(m) ?: return
        startSoftwareEngine(plan, posMs)
    }

    private fun stopSoftwareEngine(returnToMp: Boolean) {
        val posMs = if (engMode) getSoftwareEnginePosMs() else -1
        engRunning = false
        engMode = false
        try { engTrack?.pause(); engTrack?.flush(); engTrack?.release() } catch (_: Exception) {}
        engTrack = null
        engThread = null
        if (returnToMp && posMs >= 0 && attachedMp != null) {
            try {
                attachedMp?.seekTo(posMs)
                applyVolumes()
                if (isPlayingNow) {
                    attachedMp?.start()
                    applyRate()
                }
            } catch (_: Exception) {}
        }
    }

    private fun startSoftwareEngine(plan: ReverbSpec, overridePosMs: Int? = null) {
        val path = currentUri ?: return
        if (!File(path).exists()) return
        val startMs = overridePosMs ?: try { attachedMp?.currentPosition ?: 0 } catch (_: Exception) { 0 }
        engRunning = false
        try { engTrack?.pause(); engTrack?.flush(); engTrack?.release() } catch (_: Exception) {}
        engTrack = null

        engThread = Thread {
            try {
                if (pcmKey != path || pcmFile?.exists() != true) {
                    decodeToPcm(path)
                }
                val pf = pcmFile ?: return@Thread
                if (!pf.exists() || pcmFrames <= 0) return@Thread

                val startFrame = ((startMs.toLong() * pcmRate) / 1000L).coerceIn(0L, max(0L, pcmFrames - 1))
                engStartFrame = startFrame
                val minBuf = AudioTrack.getMinBufferSize(
                    pcmRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
                )
                val bufSz = max(minBuf, (pcmRate / 5) * 4)
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
                val fmt = AudioFormat.Builder()
                    .setSampleRate(pcmRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
                val tr = if (currentSid > 0) {
                    AudioTrack(attrs, fmt, bufSz, AudioTrack.MODE_STREAM, currentSid)
                } else {
                    AudioTrack(attrs, fmt, bufSz, AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE)
                }
                if (tr.state != AudioTrack.STATE_INITIALIZED) {
                    tr.release()
                    return@Thread
                }

                engTrack = tr
                engRunning = true
                engMode = true
                mainHandler.post {
                    try { attachedMp?.pause() } catch (_: Exception) {}
                    if (isPlayingNow) {
                        try { tr.play() } catch (_: Exception) {}
                        applyRate()
                    }
                    applyVolumes()
                }

                val raf = RandomAccessFile(pf, "r")
                raf.seek(startFrame * 2L * pcmCh)
                val useRv = plan.rt > 0.0 && plan.wet > 0.0
                val echoN = max(1, (plan.ed / 1000.0 * pcmRate).toInt())
                val echoL = DoubleArray(echoN)
                val echoR = DoubleArray(echoN)
                var echoI = 0

                val combNsL = intArrayOf(1116, 1277, 1422, 1557).map { max(4, (it / 44100.0 * plan.size * pcmRate).toInt()) }
                val combNsR = intArrayOf(1188, 1356, 1491, 1617).map { max(4, (it / 44100.0 * plan.size * pcmRate).toInt()) }
                val cBufL = Array(4) { DoubleArray(combNsL[it]) }
                val cBufR = Array(4) { DoubleArray(combNsR[it]) }
                val cIdxL = IntArray(4)
                val cIdxR = IntArray(4)
                val cStL = DoubleArray(4)
                val cStR = DoubleArray(4)
                val rt = max(plan.rt, 0.05)
                val cGainL = DoubleArray(4) { clamp(10.0.pow(-3.0 * (combNsL[it].toDouble() / pcmRate) / rt), 0.0, 0.96) }
                val cGainR = DoubleArray(4) { clamp(10.0.pow(-3.0 * (combNsR[it].toDouble() / pcmRate) / rt), 0.0, 0.96) }

                val dry = if (useRv) 1.0 - 0.38 * plan.wet else 1.0
                val wetG = plan.wet * 1.15
                val chunkFrames = 1024
                val inBytes = ByteArray(chunkFrames * 2 * pcmCh)
                val outShorts = ShortArray(chunkFrames * 2)

                while (engRunning) {
                    if (!isPlayingNow) {
                        Thread.sleep(30)
                        continue
                    }
                    val nRead = raf.read(inBytes)
                    if (nRead <= 0) break
                    val framesRead = nRead / (2 * pcmCh)
                    val bb = ByteBuffer.wrap(inBytes, 0, nRead).order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until framesRead) {
                        val l = bb.short.toDouble()
                        val r = if (pcmCh > 1) bb.short.toDouble() else l
                        var wl = 0.0
                        var wr = 0.0
                        if (useRv) {
                            val mono = (l + r) * 0.5
                            var sL = 0.0; var sR = 0.0
                            for (k in 0..3) {
                                val yL = cBufL[k][cIdxL[k]]
                                cStL[k] = yL * 0.7 + cStL[k] * 0.3
                                cBufL[k][cIdxL[k]] = mono + cStL[k] * cGainL[k]
                                cIdxL[k] = (cIdxL[k] + 1) % combNsL[k]
                                sL += yL

                                val yR = cBufR[k][cIdxR[k]]
                                cStR[k] = yR * 0.7 + cStR[k] * 0.3
                                cBufR[k][cIdxR[k]] = mono + cStR[k] * cGainR[k]
                                cIdxR[k] = (cIdxR[k] + 1) % combNsR[k]
                                sR += yR
                            }
                            wl += sL * 0.25 * wetG
                            wr += sR * 0.25 * wetG
                        }
                        if (plan.ed > 0.0) {
                            val oL = echoL[echoI]; val oR = echoR[echoI]
                            echoL[echoI] = l + oL * plan.ef
                            echoR[echoI] = r + oR * plan.ef
                            echoI = (echoI + 1) % echoN
                            wl += oL * plan.ew
                            wr += oR * plan.ew
                        }
                        val outL = clamp(l * dry + wl, -32767.0, 32767.0).toInt().toShort()
                        val outR = clamp(r * dry + wr, -32767.0, 32767.0).toInt().toShort()
                        outShorts[2 * i] = outL
                        outShorts[2 * i + 1] = outR
                    }
                    tr.write(outShorts, 0, framesRead * 2)
                }
                raf.close()
                if (engRunning) {
                    engRunning = false
                    mainHandler.post { onEngCompleted?.invoke() }
                }
            } catch (_: Exception) {
                engMode = false
            }
        }.apply { start() }
    }

    private fun decodeToPcm(path: String) {
        val ex = MediaExtractor()
        ex.setDataSource(path)
        var ti = -1
        var mime = ""
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            val m = f.getString(MediaFormat.KEY_MIME) ?: ""
            if (m.startsWith("audio/")) {
                ti = i; mime = m; break
            }
        }
        if (ti < 0) { ex.release(); return }
        ex.selectTrack(ti)
        val fmt = ex.getTrackFormat(ti)
        var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(fmt, null, null, 0)
        codec.start()
        val raw = File(context.cacheDir, "pcm.raw")
        val fos = FileOutputStream(raw)
        val info = MediaCodec.BufferInfo()
        var inDone = false
        var outDone = false
        while (!outDone) {
            if (!inDone) {
                val ii = codec.dequeueInputBuffer(5000)
                if (ii >= 0) {
                    val buf = codec.getInputBuffer(ii)!!
                    val sz = ex.readSampleData(buf, 0)
                    if (sz < 0) {
                        codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inDone = true
                    } else {
                        codec.queueInputBuffer(ii, 0, sz, ex.sampleTime, 0)
                        ex.advance()
                    }
                }
            }
            val oi = codec.dequeueOutputBuffer(info, 5000)
            if (oi >= 0) {
                val ob = codec.getOutputBuffer(oi)!!
                val arr = ByteArray(info.size)
                ob.position(info.offset)
                ob.get(arr)
                fos.write(arr)
                codec.releaseOutputBuffer(oi, false)
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true
            } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val of = codec.outputFormat
                rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            }
        }
        fos.close()
        codec.stop(); codec.release(); ex.release()
        pcmFile = raw; pcmRate = rate; pcmCh = ch
        pcmFrames = raw.length() / (2L * ch)
        pcmKey = path
    }

    private fun ensureBgSound(idx: Int) {
        if (bgPlayers.containsKey(idx)) return
        val preset = bgPresets.getOrNull(idx) ?: return
        val spec = preset.sp ?: return
        val wavFile = File(context.cacheDir, "bgsound_$idx.wav")
        if (!wavFile.exists()) {
            generateBgWav(wavFile, spec)
        }
        try {
            val mp = MediaPlayer().apply {
                setDataSource(wavFile.absolutePath)
                isLooping = true
                prepare()
                val v = bgVolume()
                setVolume(v, v)
                if (isPlayingNow) start()
            }
            bgPlayers[idx] = mp
        } catch (_: Exception) {}
    }

    private fun generateBgWav(file: File, sp: BgSoundSpec) {
        val sr = 16000
        val total = sr * 4
        val pcm = ByteArray(total * 2)
        val rng = java.util.Random(11)
        var l1 = 0.0; var l2 = 0.0; var env = 0.0
        val tw = 2.0 * PI
        for (i in 0 until total) {
            val t = i.toDouble() / sr
            val w = rng.nextDouble() * 2.0 - 1.0
            l1 += sp.a * (w - l1)
            var s = when {
                sp.hp -> w - l1
                sp.lp2 > 0 -> { l2 += sp.lp2 * (l1 - l2); l1 - l2 }
                else -> l1
            } * sp.g
            if (sp.modP > 0) s *= (1.0 - sp.modD + sp.modD * (0.5 + 0.5 * sin(tw * t / sp.modP)))
            if (sp.click > 0) {
                if (rng.nextDouble() < sp.click) env = 1.0
                s += (rng.nextDouble() * 2.0 - 1.0) * env * sp.cg
                env *= sp.cd
            }
            if (sp.hum > 0) {
                val on = if (sp.gate > 0) ((t * sp.gate) % 1.0) < 0.5 else true
                if (on) s += sp.hg * sin(tw * sp.hum * t)
            }
            if (sp.cp > 0) {
                val bt = t % sp.cp
                if (bt < sp.cl) {
                    s += sp.cg2 * sin(tw * (sp.f0 * bt + 0.5 * sp.fk * bt * bt)) * sin(PI * bt / sp.cl)
                }
            }
            val v = (clamp(s, -1.0, 1.0) * 30000.0).toInt().toShort()
            pcm[2 * i] = (v.toInt() and 0xFF).toByte()
            pcm[2 * i + 1] = ((v.toInt() shr 8) and 0xFF).toByte()
        }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + pcm.size)
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sr)
            putInt(sr * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(pcm.size)
        }.array()
        FileOutputStream(file).use {
            it.write(header)
            it.write(pcm)
        }
    }

    fun applyEffectByName(hint: String, inSettings: Boolean = false): Pair<Boolean, String> {
        var mapped = hint.trim().lowercase()
        val reps = listOf(
            "बड़े" to "large", "बड़ा" to "large", "लार्ज" to "large",
            "छोटे" to "small", "छोटा" to "small", "स्मॉल" to "small",
            "मीडियम" to "medium", "रूम" to "room", "हॉल" to "hall",
            "स्टूडियो" to "studio", "ऑटो ट्यून" to "auto-tune", "कराओके" to "karaoke",
            "इको" to "echo", "बाथरूम" to "bathroom", "स्टेडियम" to "stadium",
            "गुफा" to "cave", "महल" to "palace", "बेस" to "bass", "बास" to "bass",
            "नॉर्मल" to "normal", "पॉडकास्ट" to "podcast", "बारिश" to "rain",
            "हवा" to "wind", "रोबोट" to "robot", "3डी" to "3d", "सराउंड" to "surround"
        )
        for ((k, v) in reps) mapped = mapped.replace(k, v)
        if (inSettings) {
            config.setSettingsEqEnabled(true)
            config.setEqApplyAllEnabled(true)
        }
        hasActiveSessionOverride = true

        audioEffects.indexOfFirst { it.n.lowercase().contains(mapped) || mapped.contains(it.n.lowercase()) }
            .takeIf { it >= 0 }?.let { idx ->
                if (idx == 0) fxSel.clear() else fxSel.add(idx)
                applyAll()
                return true to "Audio Effect लगा दिया गया है: ${audioEffects[idx].n}"
            }
        eqPresets.indexOfFirst { it.n.lowercase().contains(mapped) || mapped.contains(it.n.lowercase()) }
            .takeIf { it >= 0 }?.let { idx ->
                eqSel = idx; applyAll()
                return true to "Equalizer Preset लगा दिया गया है: ${eqPresets[idx].n}"
            }
        voicePresets.indexOfFirst { it.n.lowercase().contains(mapped) || mapped.contains(it.n.lowercase()) }
            .takeIf { it >= 0 }?.let { idx ->
                voiceSel = idx; applyAll()
                return true to "Voice Effect लगा दिया गया है: ${voicePresets[idx].n}"
            }
        bgPresets.indexOfFirst { it.n.lowercase().contains(mapped) || mapped.contains(it.n.lowercase()) }
            .takeIf { it >= 0 }?.let { idx ->
                if (idx == 0) { stopAllBgSounds(); bgSel.clear() }
                else { bgSel.add(idx); ensureBgSound(idx) }
                return true to "Background Effect लगा दिया गया है: ${bgPresets[idx].n}"
            }
        return false to "यह Audio Effect नहीं मिला: $hint"
    }

    fun showDialog(dialogMode: String = "player", initialSubTab: String? = null) {
        val isSettingsMode = (dialogMode == "settings")
        val dlg = Dialog(context)
        val cBg = Color.parseColor("#0E1116")
        val cBtn = Color.parseColor("#2A3441")
        val cOn = Color.parseColor("#0B8043")
        val cBlue = Color.parseColor("#1565C0")
        val cTab = Color.parseColor("#37474F")

        fun par(w: Int, h: Int, wt: Float? = null, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0): LinearLayout.LayoutParams {
            val lp = if (wt != null) LinearLayout.LayoutParams(w, h, wt) else LinearLayout.LayoutParams(w, h)
            lp.setMargins(dp(l), dp(t), dp(r), dp(b))
            return lp
        }
        fun mkBtn(txt: String, cd: String, bg: Int, sz: Float, fn: () -> Unit): Button {
            return Button(context).apply {
                setAllCaps(false); text = txt; contentDescription = cd
                setTextColor(Color.WHITE); textSize = sz; setBackgroundColor(bg)
                minHeight = dp(50); minimumHeight = dp(50)
                setOnClickListener { fn() }
            }
        }
        fun paintItem(b: Button, name: String, on: Boolean) {
            b.text = (if (on) "✔ " else "") + name
            b.contentDescription = "$name, ${if (on) "selected" else "not selected"}"
            b.setBackgroundColor(if (on) cOn else cBtn)
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cBg)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }

        val tabNames = listOf("Equalizer", "Voice Changer", "Audio Effects", "Background Effects", "Customize")
        val tabBtns = mutableMapOf<Int, Button>()
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        lateinit var showTabFn: (Int) -> Unit

        val hdr = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        hdr.addView(mkBtn("Back", "Back", cBtn, 15f) { dlg.dismiss() }, par(-2, -2, null, 2, 2, 4, 2))
        hdr.addView(TextView(context).apply {
            text = "Equalizer"; setTextColor(Color.WHITE); textSize = 19f
            gravity = Gravity.CENTER; setPadding(dp(8), dp(8), dp(8), dp(8))
        }, par(0, -2, 1f, 2, 2, 2, 2))
        hdr.addView(mkBtn("Reset", "Reset", cBtn, 15f) {
            resetAll(); refreshAutoBtn(); applyAll(); showTabFn(tab)
            Toast.makeText(context, "Reset done", Toast.LENGTH_SHORT).show()
        }, par(-2, -2, null, 4, 2, 2, 2))
        root.addView(hdr, par(-1, -2, null, 0, 0, 0, 4))

        val toggleRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val autoBtn = mkBtn("Auto Pan: Off", "Auto pan, off", cBtn, 15f) { setAutoPan(!autoPan) }
        autoBtnRef = autoBtn
        lateinit var applyAllBtn: Button
        fun refreshApplyBtn() {
            if (isSettingsMode) {
                val on = config.isSettingsEqEnabled()
                applyAllBtn.text = if (on) "Equalizer: ON" else "Equalizer: OFF"
                applyAllBtn.setBackgroundColor(if (on) cOn else cBtn)
            } else {
                val on = config.isEqApplyAllEnabled()
                applyAllBtn.text = if (on) "Apply All: ON" else "Apply All: OFF"
                applyAllBtn.setBackgroundColor(if (on) cOn else cBtn)
            }
        }
        applyAllBtn = mkBtn("Apply All: OFF", "Apply all", cBtn, 15f) {
            if (isSettingsMode) {
                val n = !config.isSettingsEqEnabled()
                config.setSettingsEqEnabled(n)
                refreshApplyBtn()
                Toast.makeText(context, if (n) "Equalizer: ON" else "Equalizer: OFF", Toast.LENGTH_SHORT).show()
            } else {
                val n = !config.isEqApplyAllEnabled()
                config.setEqApplyAllEnabled(n)
                refreshApplyBtn()
                Toast.makeText(context, if (n) "Apply All: ON" else "Apply All: OFF", Toast.LENGTH_SHORT).show()
            }
        }
        toggleRow.addView(autoBtn, par(0, -2, 1f, 2, 2, 2, 2))
        toggleRow.addView(applyAllBtn, par(0, -2, 1f, 2, 2, 2, 2))
        root.addView(toggleRow, par(-1, -2))
        refreshAutoBtn()
        refreshApplyBtn()

        fun addTabRow(a: Int, b: Int?) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            val ids = if (b != null) listOf(a, b) else listOf(a)
            for (id in ids) {
                val tb = mkBtn(tabNames[id - 1], "${tabNames[id - 1]} tab", cTab, 15f) { showTabFn(id) }
                tabBtns[id] = tb
                row.addView(tb, par(0, -2, 1f, 2, 2, 2, 2))
            }
            root.addView(row, par(-1, -2))
        }
        addTabRow(1, 2); addTabRow(3, 4); addTabRow(5, null)

        val sv = ScrollView(context).apply { addView(box) }
        root.addView(sv, par(-1, 0, 1f))

        fun addList(namesList: List<String>, isOn: (Int) -> Boolean, onPick: (Int) -> Unit) {
            val btns = mutableListOf<Button>()
            fun paintAll() { for (j in btns.indices) paintItem(btns[j], namesList[j], isOn(j)) }
            for (j in namesList.indices) {
                val b = mkBtn(namesList[j], namesList[j], cBtn, 17f) { onPick(j); paintAll() }
                btns.add(b)
                box.addView(b, par(-1, -2, null, 0, 3, 0, 3))
            }
            paintAll()
        }

        fun addSlider(key: String, title: String) {
            val tv = TextView(context).apply {
                setTextColor(Color.WHITE); textSize = 16f
                setPadding(dp(8), dp(8), dp(8), dp(2))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            fun upd() { tv.text = "$title: ${sliderVals[key] ?: 50}%" }
            upd()
            val sb = SeekBar(context).apply {
                max = 100
                progress = sliderVals[key] ?: 50
                contentDescription = title
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                        sliderVals[key] = p; upd(); applyAll()
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            }
            box.addView(tv, par(-1, -2))
            box.addView(sb, par(-1, dp(48)))
        }

        showTabFn = { idx ->
            tab = idx
            for ((k, b) in tabBtns) {
                b.setBackgroundColor(if (k == idx) cBlue else cTab)
                b.contentDescription = "${tabNames[k - 1]} tab${if (k == idx) ", selected" else ""}"
            }
            box.removeAllViews()
            when (idx) {
                1 -> addList(eqPresets.map { it.n }, { eqSel == it }) { j ->
                    eqSel = if (eqSel == j) 0 else j; hasActiveSessionOverride = true; applyAll()
                }
                2 -> addList(voicePresets.map { it.n }, { voiceSel == it }) { j ->
                    voiceSel = if (voiceSel == j) 0 else j; hasActiveSessionOverride = true; applyAll()
                }
                3 -> addList(audioEffects.map { it.n }, { j -> if (j == 0) fxSel.isEmpty() else fxSel.contains(j) }) { j ->
                    if (j == 0) fxSel.clear() else if (!fxSel.add(j)) fxSel.remove(j)
                    hasActiveSessionOverride = true; applyAll()
                }
                4 -> addList(bgPresets.map { it.n }, { j -> if (j == 0) bgSel.isEmpty() else bgSel.contains(j) }) { j ->
                    if (j == 0) { stopAllBgSounds(); bgSel.clear() }
                    else if (bgSel.contains(j)) { bgSel.remove(j); bgPlayers.remove(j)?.release() }
                    else { bgSel.add(j); ensureBgSound(j) }
                    hasActiveSessionOverride = true
                }
                else -> {
                    for ((k, lbl) in sliderDefs) addSlider(k, lbl)
                    for (b in 1..bands) addSlider("b$b", bandNames.getOrNull(b - 1) ?: "Band $b")
                }
            }
        }

        val startTab = when (initialSubTab) {
            "vc" -> 2; "fx" -> 3; "bg" -> 4; "cust" -> 5; else -> 1
        }
        showTabFn(startTab)

        dlg.setContentView(root)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(cBg))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        }
        dlg.show()
    }
}
