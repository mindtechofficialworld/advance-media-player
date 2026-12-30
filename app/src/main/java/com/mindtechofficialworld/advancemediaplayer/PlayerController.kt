package com.mindtechofficialworld.advancemediaplayer

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.provider.MediaStore
import android.telephony.TelephonyManager
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

data class TrackQueueItem(
    val displayName: String,
    val filePath: String,
    val contextMode: String = "folder"
)

object PlaybackRuntime {
    var mediaPlayer: MediaPlayer? = null
    var isPrepared = false
    var isPlaying = false
    var currentSoundFilePath: String? = null
    var currentSoundIndex = -1
    var currentPosition = 0
    var totalDuration = 0
    var playbackSpeed = 1.0f
    var playbackPitch = 1.0f
    var globalIsPlayerActive = false
    var activeFolderPlaybackPath = ""
    val playbackQueueItems = mutableListOf<TrackQueueItem>()
}

data class BookmarkSegment(val filePath: String, val startMs: Long, val endMs: Long)

class PlayerController(
    private val activity: Activity,
    val config: ConfigManager,
    val dsp: EqualizerDspEngine
) {
    private val handler = Handler(Looper.getMainLooper())
    private val audioManager = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    var mediaPlayer: MediaPlayer? = null
        private set
    var isPrepared = false
    var isPlaying = false
    var currentSoundFilePath: String? = null
    var currentSoundIndex: Int = -1
    var currentPosition: Int = 0
    var totalDuration: Int = 0

    var playbackSpeed: Float = 1.0f
    var playbackPitch: Float = 1.0f
    var isRepeatActivated = false
    var isShuffleActivated = false
    var isCurrentTrackVideo = false
    var pausedByScreenLock = false
    var pausedByPhoneCall = false
    var pausedByToolBackground = false
    var globalIsPlayerActive = false

    // Queue state
    val playbackQueueItems = mutableListOf<TrackQueueItem>()
    val queueIndexByPath = mutableMapOf<String, Int>()
    var cachedQueueFolderPath: String = ""
    val shufflePlayedHistory = mutableSetOf<String>()
    var isNavigatingQueue = false
    var isPlayingFromPinned = false
    var isPlayingFromFolder = false
    var activeFolderPlaybackPath: String = ""

    init {
        MediaPlaybackService.onServiceAction = { kc -> handler.post { dispatchMediaKeyAction(kc) } }
        if (PlaybackRuntime.mediaPlayer != null && PlaybackRuntime.globalIsPlayerActive && PlaybackRuntime.currentSoundFilePath != null) {
            mediaPlayer = PlaybackRuntime.mediaPlayer
            isPrepared = PlaybackRuntime.isPrepared
            isPlaying = PlaybackRuntime.isPlaying
            currentSoundFilePath = PlaybackRuntime.currentSoundFilePath
            currentSoundIndex = PlaybackRuntime.currentSoundIndex
            currentPosition = PlaybackRuntime.currentPosition
            totalDuration = PlaybackRuntime.totalDuration
            playbackSpeed = PlaybackRuntime.playbackSpeed
            playbackPitch = PlaybackRuntime.playbackPitch
            globalIsPlayerActive = PlaybackRuntime.globalIsPlayerActive
            activeFolderPlaybackPath = PlaybackRuntime.activeFolderPlaybackPath
            if (playbackQueueItems.isEmpty() && PlaybackRuntime.playbackQueueItems.isNotEmpty()) {
                playbackQueueItems.addAll(PlaybackRuntime.playbackQueueItems)
                rebuildPlaybackQueueCache(activeFolderPlaybackPath)
            }
            mediaPlayer?.setOnCompletionListener { handleMediaTrackCompleted() }
            mediaPlayer?.setOnVideoSizeChangedListener { _, w, h ->
                currentVideoWidth = w; currentVideoHeight = h; updateVideoSurfaceSize()
            }
            if (isPlaying) startProgressHandler()
        }
    }

    private fun syncToRuntime() {
        PlaybackRuntime.mediaPlayer = mediaPlayer
        PlaybackRuntime.isPrepared = isPrepared
        PlaybackRuntime.isPlaying = isPlaying
        PlaybackRuntime.currentSoundFilePath = currentSoundFilePath
        PlaybackRuntime.currentSoundIndex = currentSoundIndex
        PlaybackRuntime.currentPosition = currentPosition
        PlaybackRuntime.totalDuration = totalDuration
        PlaybackRuntime.playbackSpeed = playbackSpeed
        PlaybackRuntime.playbackPitch = playbackPitch
        PlaybackRuntime.globalIsPlayerActive = globalIsPlayerActive
        PlaybackRuntime.activeFolderPlaybackPath = activeFolderPlaybackPath
        PlaybackRuntime.playbackQueueItems.clear()
        PlaybackRuntime.playbackQueueItems.addAll(playbackQueueItems)
    }

    // Session flags
    var tempSessionBgPlay: Boolean? = null
    var tempSessionAutoPlay: Boolean? = null

    // Video display state
    var currentVideoWidth = 0
    var currentVideoHeight = 0
    var manualVideoOrientation: String? = null
    var orientationChangingUntilMs = 0L
    var playbackStartGraceUntilMs = 0L
    var videoUnmutedManually = false
    private var controlsHidden = false
    private var surfaceHolderReady = false

    // A-B Loop
    var loopState: String = "off" // "off" | "a_set" | "active"
    var loopStartMs: Int = 0
    var loopEndMs: Int = 0

    // Sleep Timers
    var currentTrackSleepMinutes = 0
    private var trackSleepRunnable: Runnable? = null
    private var trackSleepTargetFile: String? = null
    private var globalSleepRunnable: Runnable? = null

    // Ducking
    private var duckingMultiplier = 1.0f
    private var speechDuckUntilMs = 0L

    // Bookmark recording
    var isBookmarkRecording = false
    var isBookmarkPaused = false
    private var bmRecordStartMs = 0L
    private val bmSegments = mutableListOf<BookmarkSegment>()

    // UI References (bound by MainActivity)
    var layoutPlayerView: View? = null
    var playerTopControlsGroup: View? = null
    var playerBottomControlsGroup: View? = null
    var idPlayerVideoContainer: RelativeLayout? = null
    var idPlayerVideoSurface: SurfaceView? = null
    var idPlayerEmptyPlayingArea: TextView? = null
    var idSongName: TextView? = null
    var idStartTime: TextView? = null
    var idEndTime: TextView? = null
    var idProgress: SeekBar? = null
    var playPauseButton: Button? = null
    var idReplayButton: Button? = null
    var idRewindButton: Button? = null
    var idForwardButton: Button? = null
    var speedToggleButton: Button? = null
    var loopToggleButton: Button? = null
    var btnPlayerBgPlay: Button? = null
    var btnPlayerBookmark: Button? = null
    var btnChangeOrientation: Button? = null
    var favToggleButton: Button? = null

    var layoutHomeMiniPlayer: View? = null
    var layoutPlayLastBar: View? = null
    var idMiniPlayerTitle: TextView? = null
    var miniPlayPauseBtn: Button? = null
    var idMiniRewindBtn: Button? = null
    var idMiniForwardBtn: Button? = null

    // Callbacks to MainActivity / Dialogs / AI / OnlineStream
    var onSpeak: ((String) -> Unit)? = null
    var onUpdateFavoriteUI: (() -> Unit)? = null
    var onUpdateGoBackText: (() -> Unit)? = null
    var onRegisterChildDialog: ((AlertDialog) -> Unit)? = null
    var isAnyChildDialogShowing: () -> Boolean = { false }
    var isToolWindowOpen: () -> Boolean = { true }
    var currentTabProvider: () -> String = { "home" }
    var isInsideFolderProvider: () -> Boolean = { false }
    var isSelectionModeProvider: () -> Boolean = { false }
    var onExecuteGestureAction: ((String) -> Unit)? = null
    var onShowSpeedDialog: (() -> Unit)? = null
    var onShowSingleSeekDialog: ((String) -> Unit)? = null
    var onTriggerOneShotVoice: (() -> Unit)? = null
    var onOnlineStreamMediaKey: ((Int) -> Boolean)? = null
    var isOnlineStreamActive: () -> Boolean = { false }
    var onBookmarkTrimRequested: ((String, String, Long, Long) -> Unit)? = null
    var onBookmarkSegmentsTrimRequested: ((String, List<BookmarkSegment>) -> Unit)? = null

    // Receivers & MediaSession
    private var mediaSession: MediaSession? = null
    private var mediaButtonReceiver: BroadcastReceiver? = null
    private var headphoneReceiver: BroadcastReceiver? = null
    private var screenOffReceiver: BroadcastReceiver? = null
    private var phoneCallReceiver: BroadcastReceiver? = null
    private var sensorManager: SensorManager? = null
    private var shakeListener: SensorEventListener? = null
    private var lastMediaGestureAtMs = 0L

    // Hold temp speed/pitch state
    var holdActive = false
    private var traceStartX = 0f
    private var traceStartY = 0f
    private var traceMaxLeg1X = 0f
    private var traceMaxLeg1Y = 0f
    private var traceLastTimeMs = 0L

    private val progressRunnable = object : Runnable {
        private var lastSavedAtMs = 0L
        override fun run() {
            val mp = mediaPlayer
            val playingNow = isActuallyPlayingNow()
            if (isPhoneCallActiveNow() && playingNow && !pausedByPhoneCall) {
                pausePlaybackForPhoneCall()
            }
            if (playingNow && mp != null) {
                val pos = if (dsp.isEngineMode) dsp.enginePosMs.toInt() else runCatching { mp.currentPosition }.getOrDefault(0)
                val dur = runCatching { mp.duration }.getOrDefault(totalDuration)
                currentPosition = pos
                if (dur > 0) totalDuration = dur
                idProgress?.max = max(1, totalDuration)
                idProgress?.progress = pos.coerceIn(0, max(1, totalDuration))
                idStartTime?.text = formatTime(pos)
                idEndTime?.text = formatTime(totalDuration)

                val now = System.currentTimeMillis()
                if (now - lastSavedAtMs >= 2000L && currentSoundFilePath != null) {
                    lastSavedAtMs = now
                    config.saveTrackPosition(currentSoundFilePath, pos)
                }
            }
            handler.postDelayed(this, 500L)
        }
    }

    private val abLoopRunnable = object : Runnable {
        override fun run() {
            if (loopState == "active" && loopEndMs > loopStartMs + 100) {
                val pos = if (dsp.isEngineMode) dsp.enginePosMs.toInt() else runCatching { mediaPlayer?.currentPosition ?: 0 }.getOrDefault(0)
                if (pos >= loopEndMs) {
                    seekToPosition(loopStartMs)
                }
                handler.postDelayed(this, 150L)
            }
        }
    }

    private val autoHideRunnable = Runnable {
        if (isCurrentTrackVideo && isDedicatedPlayerVisible() && config.getAutoHideControlsSec() != 0) {
            setPlayerControlsHidden(true)
        }
    }

    init {
        dsp.getBaseSpeed = { playbackSpeed }
        dsp.getBasePitch = { playbackPitch }
        dsp.getMediaPlayer = { mediaPlayer }
        dsp.getCurrentFilePath = { currentSoundFilePath }
        dsp.isCurrentVideo = { isCurrentTrackVideo }
        dsp.onVolumeUpdateNeeded = { applyEffectiveMediaVolume() }
        dsp.onEngineCompleted = { handleMediaTrackCompleted() }
        dsp.onSpeak = { safeSpeak(it) }
        dsp.onRegisterChildDialog = { onRegisterChildDialog?.invoke(it) }
    }

    fun safeSpeak(msg: String) {
        onSpeak?.invoke(msg)
    }

    @Suppress("DEPRECATION")
    fun safeVibrate(ms: Long = 50L) {
        runCatching {
            val vib = config.vibrator ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                vib.vibrate(ms)
            }
        }
    }

    fun formatTime(ms: Int): String {
        val totalSec = max(0, ms / 1000)
        val hrs = totalSec / 3600
        val mins = (totalSec % 3600) / 60
        val secs = totalSec % 60
        return if (hrs > 0) String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
        else String.format(Locale.US, "%02d:%02d", mins, secs)
    }

    fun isDedicatedPlayerVisible(): Boolean = layoutPlayerView?.visibility == View.VISIBLE

    fun isActuallyPlayingNow(): Boolean {
        if (dsp.isEngineMode && !dsp.enginePaused) return true
        return runCatching { isPrepared && (mediaPlayer?.isPlaying == true) }.getOrDefault(false)
    }

    fun isBackgroundAllowedNow(): Boolean {
        tempSessionBgPlay?.let { return it }
        if (config.sp.contains("temp_session_bg_play")) {
            return config.sp.getBoolean("temp_session_bg_play", false)
        }
        return config.sp.getBoolean("bg_play_enabled", false)
    }

    fun isAutoPlayAllowedNow(): Boolean {
        tempSessionAutoPlay?.let { return it }
        if (config.sp.contains("temp_session_auto_play")) {
            return config.sp.getBoolean("temp_session_auto_play", true)
        }
        return config.isAutoPlayEnabled()
    }

    fun setSessionAutoPlayEnabled(enabled: Boolean) {
        tempSessionAutoPlay = enabled
        config.sp.edit().putBoolean("temp_session_auto_play", enabled).apply()
    }

    fun toggleSessionAutoPlay(): Boolean {
        val next = !isAutoPlayAllowedNow()
        setSessionAutoPlayEnabled(next)
        return next
    }

    fun applyGlobalAutoPlaySetting(enabled: Boolean) {
        tempSessionAutoPlay = null
        config.sp.edit().remove("temp_session_auto_play").apply()
        config.setAutoPlayEnabled(enabled)
    }

    fun togglePlayerBackgroundPlay(): Boolean {
        val next = !isBackgroundAllowedNow()
        tempSessionBgPlay = next
        config.sp.edit().putBoolean("temp_session_bg_play", next).apply()
        updatePlayerBgPlayButtonUI()
        safeSpeak(if (next) "Background Play ON" else "Background Play OFF")
        return next
    }

    fun updatePlayerBgPlayButtonUI() {
        val on = isBackgroundAllowedNow()
        btnPlayerBgPlay?.text = if (on) "Background Play: ON" else "Background Play: OFF"
    }

    fun resetShuffleHistory() {
        shufflePlayedHistory.clear()
    }

    fun rebuildPlaybackQueueCache(folderPath: String = "") {
        cachedQueueFolderPath = folderPath
        queueIndexByPath.clear()
        playbackQueueItems.forEachIndexed { idx, item ->
            queueIndexByPath[item.filePath] = idx
            if (item.filePath == currentSoundFilePath) currentSoundIndex = idx
        }
    }

    fun ensurePlaybackQueueLoaded() {
        if (playbackQueueItems.isNotEmpty()) return
        val curPath = currentSoundFilePath ?: return
        val (srcType, srcFolder) = config.getPlaybackSource()
        val list = when (srcType) {
            "favorites" -> config.loadFavoritesList().map { TrackQueueItem(File(it).name, it, "favorites") }
            "recent" -> config.loadRecentList().map { TrackQueueItem(File(it).name, it, "recent") }
            "playlist" -> {
                val pl = config.loadAllPlaylists().firstOrNull { it.name == srcFolder }
                pl?.files?.map { TrackQueueItem(File(it).name, it, "playlist_view") } ?: emptyList()
            }
            "bookmarks" -> config.loadBookmarksList().mapNotNull {
                val p = if (it.clipPath.isNotEmpty()) it.clipPath else it.filePath
                if (p.startsWith("http")) null else TrackQueueItem(it.name, p, "bookmarks")
            }
            else -> {
                val parentDir = if (srcFolder.isNotEmpty()) srcFolder else (File(curPath).parent ?: "")
                scanFolderMedia(parentDir)
            }
        }
        playbackQueueItems.clear()
        playbackQueueItems.addAll(list.filter { File(it.filePath).exists() && !config.isPathPendingDelete(it.filePath) })
        if (playbackQueueItems.none { it.filePath == curPath } && File(curPath).exists()) {
            playbackQueueItems.add(0, TrackQueueItem(File(curPath).name, curPath, "folder"))
        }
        rebuildPlaybackQueueCache(srcFolder)
    }

    fun scanFolderMedia(folderPath: String): List<TrackQueueItem> {
        if (folderPath == "__ALL_AUDIO__" || folderPath == "__ALL_VIDEO__" || folderPath == "__ALL_MEDIA__") {
            val fType = when (folderPath) {
                "__ALL_AUDIO__" -> "audio"
                "__ALL_VIDEO__" -> "video"
                else -> "all"
            }
            val hidden = config.loadHiddenFoldersMap()
            val folders = config.scanAllDeviceMediaFolders(fType, false).filter { !hidden.contains(it.path) }
            val out = mutableListOf<TrackQueueItem>()
            for (fld in folders) {
                File(fld.path).listFiles()?.forEach { f ->
                    if (f.isFile && !config.isPathPendingDelete(f.absolutePath)) {
                        val mt = config.getMediaTypeByExt(f.name)
                        if (mt != null && (fType == "all" || mt == fType)) {
                            out.add(TrackQueueItem(f.name, f.absolutePath, "folder"))
                        }
                    }
                }
            }
            return out
        }
        val dir = File(folderPath)
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        return dir.listFiles()?.mapNotNull { f ->
            if (f.isFile && !config.isPathPendingDelete(f.absolutePath) && config.getMediaTypeByExt(f.name) != null) {
                TrackQueueItem(f.name, f.absolutePath, "folder")
            } else null
        } ?: emptyList()
    }

    // --- Video Surface & Orientation ---
    fun initVideoSurfaceHolder() {
        val sv = idPlayerVideoSurface ?: return
        sv.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceHolderReady = true
                runCatching {
                    if (isCurrentTrackVideo) mediaPlayer?.setDisplay(holder)
                }
                updateVideoSurfaceSize()
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                updateVideoSurfaceSize()
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceHolderReady = false
                runCatching { mediaPlayer?.setDisplay(null) }
            }
        })
    }

    fun probeVideoDimensions(filePath: String) {
        var w = runCatching { mediaPlayer?.videoWidth ?: 0 }.getOrDefault(0)
        var h = runCatching { mediaPlayer?.videoHeight ?: 0 }.getOrDefault(0)
        if (w <= 0 || h <= 0) {
            runCatching {
                val mmr = MediaMetadataRetriever()
                mmr.setDataSource(filePath)
                val rw = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val rh = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                mmr.release()
                if (rot == 90 || rot == 270) {
                    w = rh; h = rw
                } else {
                    w = rw; h = rh
                }
            }
        }
        currentVideoWidth = w
        currentVideoHeight = h
    }

    fun updateVideoSurfaceSize() {
        val container = idPlayerVideoContainer ?: return
        val sv = idPlayerVideoSurface ?: return
        if (!isCurrentTrackVideo || currentVideoWidth <= 0 || currentVideoHeight <= 0) return
        container.post {
            val cw = container.width
            val ch = container.height
            if (cw <= 0 || ch <= 0) return@post
            val videoRatio = currentVideoWidth.toFloat() / currentVideoHeight.toFloat()
            val containerRatio = cw.toFloat() / ch.toFloat()
            val lp = sv.layoutParams ?: RelativeLayout.LayoutParams(cw, ch)
            if (videoRatio > containerRatio) {
                lp.width = cw
                lp.height = (cw / videoRatio).toInt()
            } else {
                lp.height = ch
                lp.width = (ch * videoRatio).toInt()
            }
            sv.layoutParams = lp
        }
    }

    fun setDeviceOrientation(orientKey: String) {
        orientationChangingUntilMs = System.currentTimeMillis() + 900L
        val code = when (orientKey) {
            "landscape" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            "portrait" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            "auto" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        runCatching { activity.requestedOrientation = code }
        handler.postDelayed({ updateVideoSurfaceSize() }, 220L)
    }

    fun resetOrientationToSystem() {
        manualVideoOrientation = null
        setDeviceOrientation("portrait")
    }

    fun applyInitialVideoOrientation(filePath: String) {
        if (!isCurrentTrackVideo) {
            setDeviceOrientation("portrait")
            return
        }
        val mode = manualVideoOrientation ?: config.getOrientationMode()
        when (mode) {
            "landscape" -> setDeviceOrientation("landscape")
            "portrait" -> setDeviceOrientation("portrait")
            "auto" -> {
                if (currentVideoWidth > 0 && currentVideoHeight > 0) {
                    setDeviceOrientation(if (currentVideoWidth >= currentVideoHeight) "landscape" else "portrait")
                } else {
                    setDeviceOrientation("auto")
                }
            }
            else -> setDeviceOrientation("system")
        }
    }

    fun toggleVideoOrientation() {
        if (!isCurrentTrackVideo) return
        val next = if (manualVideoOrientation == "landscape") "portrait" else "landscape"
        manualVideoOrientation = next
        setDeviceOrientation(next)
        if (config.getAutoHideControlsSec() != 0) {
            setPlayerControlsHidden(true)
        }
        safeSpeak(if (next == "landscape") "Landscape" else "Portrait")
    }

    fun setPlayerControlsHidden(hide: Boolean) {
        controlsHidden = hide
        playerTopControlsGroup?.visibility = if (hide) View.GONE else View.VISIBLE
        playerBottomControlsGroup?.visibility = if (hide) View.GONE else View.VISIBLE
        if (!hide && isCurrentTrackVideo) scheduleAutoHideControlsTimer()
    }

    fun scheduleAutoHideControlsTimer(overrideSeconds: Int? = null) {
        handler.removeCallbacks(autoHideRunnable)
        if (!isCurrentTrackVideo || !isDedicatedPlayerVisible()) return
        val sec = overrideSeconds ?: config.getAutoHideControlsSec()
        val effectiveSec = if (sec == -1) config.getSystemScreenTimeoutSec() else sec
        if (effectiveSec > 0) {
            handler.postDelayed(autoHideRunnable, effectiveSec * 1000L)
        }
    }

    fun detachVideoDisplay() {
        runCatching { mediaPlayer?.setDisplay(null) }
        idPlayerVideoContainer?.visibility = View.GONE
    }

    fun configureMediaVisualForTrack(filePath: String) {
        isCurrentTrackVideo = config.getMediaTypeByExt(File(filePath).name) == "video"
        if (isCurrentTrackVideo && isDedicatedPlayerVisible()) {
            idPlayerVideoContainer?.visibility = View.VISIBLE
            btnChangeOrientation?.visibility = View.VISIBLE
            if (surfaceHolderReady) {
                runCatching { idPlayerVideoSurface?.holder?.let { mediaPlayer?.setDisplay(it) } }
            }
            runCatching { mediaPlayer?.setScreenOnWhilePlaying(config.isVideoKeepScreenOnEnabled()) }
            scheduleAutoHideControlsTimer()
        } else {
            idPlayerVideoContainer?.visibility = View.GONE
            btnChangeOrientation?.visibility = View.GONE
            runCatching { mediaPlayer?.setDisplay(null) }
            runCatching { mediaPlayer?.setScreenOnWhilePlaying(false) }
            setPlayerControlsHidden(false)
        }
    }

    private var fadeMultiplier = 1.0f
    private var fadeAnimator: android.animation.ValueAnimator? = null

    fun applyEffectiveMediaVolume() {
        val muteVideo = isCurrentTrackVideo && config.isVideoMuteOnStartEnabled() && !videoUnmutedManually
        if (muteVideo) {
            runCatching { mediaPlayer?.setVolume(0f, 0f) }
            dsp.setEngineVolume(0f)
            return
        }
        val pan = dsp.getEffectivePan()
        val mult = (duckingMultiplier * fadeMultiplier).coerceIn(0f, 1f)
        val leftGain = (if (pan > 0f) 1f - pan else 1f) * mult
        val rightGain = (if (pan < 0f) 1f + pan else 1f) * mult
        if (dsp.isEngineMode) {
            runCatching { mediaPlayer?.setVolume(0f, 0f) }
            dsp.setEngineVolume(mult)
        } else {
            runCatching { mediaPlayer?.setVolume(leftGain.coerceIn(0f, 1f), rightGain.coerceIn(0f, 1f)) }
        }
    }

    private val duckRestoreRunnable = Runnable {
        duckingMultiplier = 1.0f
        applyEffectiveMediaVolume()
    }

    private var audioFocusListener: AudioManager.OnAudioFocusChangeListener? = null
    private var audioPlaybackCallbackRegistered = false

    fun ensureAudioFocusForPlayback() {
        val am = activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (audioFocusListener == null) {
            audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
                when (focusChange) {
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                        if (config.isAudioDuckingEnabled()) {
                            duckingMultiplier = 0.25f
                            applyEffectiveMediaVolume()
                        }
                    }
                    AudioManager.AUDIOFOCUS_GAIN -> {
                        duckingMultiplier = 1.0f
                        applyEffectiveMediaVolume()
                    }
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                        if (config.isAudioDuckingEnabled()) {
                            duckingMultiplier = 0.15f
                            applyEffectiveMediaVolume()
                        }
                    }
                }
            }
        }
        // Cross-device ducking via AudioPlaybackCallback (works even on Vivo FuntouchOS/OriginOS where TalkBack skips audio focus ducking)
        if (!audioPlaybackCallbackRegistered && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioPlaybackCallbackRegistered = true
            runCatching {
                am.registerAudioPlaybackCallback(object : AudioManager.AudioPlaybackCallback() {
                    override fun onPlaybackConfigChanged(configs: MutableList<android.media.AudioPlaybackConfiguration>) {
                        if (!config.isAudioDuckingEnabled()) {
                            if (duckingMultiplier < 0.99f) {
                                handler.post {
                                    duckingMultiplier = 1.0f
                                    applyEffectiveMediaVolume()
                                }
                            }
                            return
                        }
                        val speechActive = configs.any { cfg ->
                            val u = cfg.audioAttributes.usage
                            u == android.media.AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY ||
                                u == android.media.AudioAttributes.USAGE_ASSISTANT ||
                                u == android.media.AudioAttributes.USAGE_NOTIFICATION
                        }
                        handler.post {
                            if (speechActive) {
                                handler.removeCallbacks(duckRestoreRunnable)
                                speechDuckUntilMs = System.currentTimeMillis() + 3000L
                                duckingMultiplier = 0.25f
                                applyEffectiveMediaVolume()
                            } else {
                                handler.removeCallbacks(duckRestoreRunnable)
                                handler.postDelayed(duckRestoreRunnable, 350L)
                            }
                        }
                    }
                }, handler)
            }
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAcceptsDelayedFocusGain(true)
                    .setOnAudioFocusChangeListener(audioFocusListener!!)
                    .build()
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(audioFocusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            }
        }
    }

    fun notifySpeechDucking(durationMs: Long = 1600L) {
        if (!config.isAudioDuckingEnabled()) return
        speechDuckUntilMs = max(speechDuckUntilMs, System.currentTimeMillis() + durationMs)
        updateDuckingState()
    }

    fun updateDuckingState() {
        handler.removeCallbacks(duckRestoreRunnable)
        if (!config.isAudioDuckingEnabled()) {
            duckingMultiplier = 1.0f
            applyEffectiveMediaVolume()
            return
        }
        val now = System.currentTimeMillis()
        if (now < speechDuckUntilMs) {
            duckingMultiplier = 0.25f
            applyEffectiveMediaVolume()
            handler.postDelayed(duckRestoreRunnable, (speechDuckUntilMs - now).coerceAtLeast(100L))
        } else {
            duckingMultiplier = 1.0f
            applyEffectiveMediaVolume()
        }
    }

    fun attachTouchDuckingDetector(rootView: View?) {
        // Handled globally via MainActivity.dispatchTouchEvent + ensureAudioFocusForPlayback
        ensureAudioFocusForPlayback()
    }

    // --- Core Playback ---
    fun playSound(soundFilePath: String, startAtMs: Int? = null) {
        val f = File(soundFilePath)
        if (!f.exists()) {
            safeSpeak("File not found")
            return
        }
        playbackStartGraceUntilMs = System.currentTimeMillis() + 1800L
        videoUnmutedManually = false
        resetLoopMode(true)
        cancelCurrentTrackSleepTimer()

        val prevPath = currentSoundFilePath
        if (isBookmarkRecording && prevPath != null && prevPath != soundFilePath) {
            if (config.isBookmarkMultiFileEnabled()) {
                if (!isBookmarkPaused) {
                    val prevCur = if (dsp.isEngineMode) dsp.enginePosMs else runCatching { (mediaPlayer?.currentPosition ?: 0).toLong() }.getOrDefault(0L)
                    if (prevCur > bmRecordStartMs + 150L) {
                        bmSegments.add(BookmarkSegment(prevPath, bmRecordStartMs, prevCur))
                    }
                }
            } else {
                toggleBookmarkRecording()
            }
        }

        currentSoundFilePath = soundFilePath
        globalIsPlayerActive = true
        currentSoundIndex = queueIndexByPath[soundFilePath] ?: playbackQueueItems.indexOfFirst { it.filePath == soundFilePath }

        isCurrentTrackVideo = config.getMediaTypeByExt(f.name) == "video"
        playbackSpeed = config.getSavedTrackSpeed(soundFilePath) ?: config.getDefaultSpeed()
        playbackPitch = config.getSavedTrackPitch(soundFilePath) ?: config.getDefaultPitch()

        val resumePos = startAtMs ?: if (config.getPlaybackStartMode() == "resume") {
            config.getSavedTrackPosition(soundFilePath)
        } else 0

        dsp.stopEngineInternal()
        runCatching {
            mediaPlayer?.reset()
            mediaPlayer?.release()
        }
        mediaPlayer = MediaPlayer().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            setOnVideoSizeChangedListener { _, w, h ->
                currentVideoWidth = w
                currentVideoHeight = h
                updateVideoSurfaceSize()
            }
            setOnErrorListener { _, _, _ -> true }
            setOnCompletionListener { if (!dsp.isEngineMode) handleMediaTrackCompleted() }
        }
        isPrepared = false

        runCatching {
            mediaPlayer?.setDataSource(soundFilePath)
            mediaPlayer?.prepare()
            isPrepared = true
            totalDuration = mediaPlayer?.duration ?: 0
            val seekTarget = if (resumePos > 0 && resumePos < totalDuration - 1000) resumePos else 0
            if (seekTarget > 0) mediaPlayer?.seekTo(seekTarget)
            currentPosition = seekTarget
            if (isBookmarkRecording && !isBookmarkPaused && config.isBookmarkMultiFileEnabled()) {
                bmRecordStartMs = seekTarget.toLong()
            }

            configureMediaVisualForTrack(soundFilePath)
            if (isCurrentTrackVideo) {
                probeVideoDimensions(soundFilePath)
                applyInitialVideoOrientation(soundFilePath)
                updateVideoSurfaceSize()
            }

            dsp.applyAudioFxToSession(mediaPlayer?.audioSessionId ?: 0)
            dsp.applyRateToActiveTarget()
            applyEffectiveMediaVolume()

            mediaPlayer?.start()
            isPlaying = true

            val plan = dsp.computeReverbPlan()
            if (plan != null) {
                dsp.syncEngineState(soundFilePath, seekTarget.toLong(), true)
            }
            dsp.syncBackgroundAmbient(true)

            val srcType = currentTabProvider()
            config.addRecentTrack(soundFilePath, srcType, activeFolderPlaybackPath)

            startProgressHandler()
            syncToRuntime()
            updatePlayerUIAll()
            updateMediaSessionPlaybackState(true, true)
            if (isBackgroundAllowedNow()) {
                MediaPlaybackService.startOrUpdate(activity, f.name, true)
            }
        }.onFailure {
            isPrepared = false
            isPlaying = false
            safeSpeak("Unable to play file")
        }
    }

    fun handleMediaTrackCompleted() {
        if (loopState == "active" && loopEndMs > loopStartMs) {
            seekToPosition(loopStartMs)
            return
        }
        if (isRepeatActivated) {
            seekToPosition(0)
            runCatching {
                if (dsp.isEngineMode) {
                    dsp.syncEngineState(currentSoundFilePath, 0L, true)
                } else {
                    mediaPlayer?.start()
                }
            }
            isPlaying = true
            updatePlayerUIAll()
            return
        }
        currentSoundFilePath?.let { config.saveTrackPosition(it, 0) }
        if (!isAutoPlayAllowedNow()) {
            isPlaying = false
            dsp.stopBackgroundAmbient()
            playPauseButton?.visibility = View.GONE
            idReplayButton?.visibility = View.VISIBLE
            updateHomeMiniPlayerUI()
            updateMediaSessionPlaybackState(true, false)
            return
        }
        playNextTrack(true)
    }

    fun stopPauseButtonClicked(fromSystemEvent: Boolean = false) {
        val mp = mediaPlayer ?: return
        if (!isPrepared) return
        fadeAnimator?.cancel()
        fadeAnimator = null
        if (isPlaying) {
            currentPosition = if (dsp.isEngineMode) dsp.enginePosMs.toInt() else runCatching { mp.currentPosition }.getOrDefault(currentPosition)
            currentSoundFilePath?.let { config.saveTrackPosition(it, currentPosition) }
            val doPauseNow = {
                if (dsp.isEngineMode) dsp.pauseEngine()
                runCatching { if (mp.isPlaying) mp.pause() }
                dsp.stopBackgroundAmbient()
                fadeMultiplier = 1.0f
                applyEffectiveMediaVolume()
                isPlaying = false
                if (isCurrentTrackVideo && isDedicatedPlayerVisible()) {
                    handler.removeCallbacks(autoHideRunnable)
                    setPlayerControlsHidden(false)
                }
                syncToRuntime()
                updatePlayerUIAll()
                updateHomeMiniPlayerUI()
                updateMediaSessionPlaybackState(true, false)
                if (isBackgroundAllowedNow()) {
                    currentSoundFilePath?.let { MediaPlaybackService.startOrUpdate(activity, File(it).name, false) }
                }
            }
            if (!fromSystemEvent && config.isFadeInOutEnabled()) {
                isPlaying = false
                updatePlayerUIAll()
                fadeAnimator = android.animation.ValueAnimator.ofFloat(fadeMultiplier, 0f).apply {
                    duration = 280L
                    addUpdateListener { anim ->
                        fadeMultiplier = anim.animatedValue as Float
                        applyEffectiveMediaVolume()
                    }
                    addListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: android.animation.Animator) {
                            doPauseNow()
                        }
                    })
                    start()
                }
                return
            } else {
                doPauseNow()
                return
            }
        } else {
            val useFade = !fromSystemEvent && config.isFadeInOutEnabled()
            fadeMultiplier = if (useFade) 0.05f else 1.0f
            if (dsp.isEngineMode) {
                dsp.resumeEngine()
                if (isCurrentTrackVideo) runCatching { mp.start() }
            } else {
                runCatching { mp.start() }
            }
            dsp.applyRateToActiveTarget()
            applyEffectiveMediaVolume()
            if (useFade) {
                fadeAnimator = android.animation.ValueAnimator.ofFloat(0.05f, 1.0f).apply {
                    duration = 420L
                    addUpdateListener { anim ->
                        fadeMultiplier = anim.animatedValue as Float
                        applyEffectiveMediaVolume()
                    }
                    start()
                }
            }
            dsp.syncBackgroundAmbient(true)
            isPlaying = true
            pausedByPhoneCall = false
            pausedByScreenLock = false
            pausedByToolBackground = false
            if (isCurrentTrackVideo && isDedicatedPlayerVisible()) {
                scheduleAutoHideControlsTimer()
            }
        }
        syncToRuntime()
        updatePlayerUIAll()
        updateHomeMiniPlayerUI()
        updateMediaSessionPlaybackState(true, isPlaying)
        if (isBackgroundAllowedNow()) {
            currentSoundFilePath?.let { MediaPlaybackService.startOrUpdate(activity, File(it).name, isPlaying) }
        }
    }

    fun stopCurrentPlayback() {
        handler.removeCallbacks(progressRunnable)
        handler.removeCallbacks(abLoopRunnable)
        cancelCurrentTrackSleepTimer()
        resetLoopMode(true)
        if (currentSoundFilePath != null) {
            val pos = if (dsp.isEngineMode) dsp.enginePosMs.toInt() else runCatching { mediaPlayer?.currentPosition ?: 0 }.getOrDefault(0)
            config.saveTrackPosition(currentSoundFilePath, pos)
        }
        dsp.stopEngineInternal()
        dsp.stopBackgroundAmbient()
        dsp.freeAudioFxSafe()
        runCatching {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        }
        mediaPlayer = null
        isPrepared = false
        isPlaying = false
        globalIsPlayerActive = false
        currentSoundFilePath = null
        syncToRuntime()
        detachVideoDisplay()
        updateHomeMiniPlayerUI()
        updateMediaSessionPlaybackState(false, false)
        MediaPlaybackService.stopService(activity)
    }

    fun replayCurrentTrack() {
        val path = currentSoundFilePath ?: return
        playPauseButton?.visibility = View.VISIBLE
        idReplayButton?.visibility = View.GONE
        playSound(path, 0)
    }

    fun seekToPosition(posMs: Int) {
        val clamped = posMs.coerceIn(0, max(1, totalDuration))
        currentPosition = clamped
        runCatching { mediaPlayer?.seekTo(clamped) }
        if (dsp.isEngineMode) dsp.seekEngine(clamped.toLong())
        idProgress?.progress = clamped
        idStartTime?.text = formatTime(clamped)
        currentSoundFilePath?.let { config.saveTrackPosition(it, clamped) }
    }

    fun rewind10Seconds() {
        val delta = config.getRewindIntervalMs().toInt()
        val cur = if (dsp.isEngineMode) dsp.enginePosMs.toInt() else runCatching { mediaPlayer?.currentPosition ?: currentPosition }.getOrDefault(currentPosition)
        var target = max(0, cur - delta)
        if (loopState == "active" && target < loopStartMs) target = loopStartMs
        seekToPosition(target)
    }

    fun fastForward10Seconds() {
        val delta = config.getForwardIntervalMs().toInt()
        val cur = if (dsp.isEngineMode) dsp.enginePosMs.toInt() else runCatching { mediaPlayer?.currentPosition ?: currentPosition }.getOrDefault(currentPosition)
        var target = min(totalDuration, cur + delta)
        if (loopState == "active" && target > loopEndMs) target = loopStartMs
        seekToPosition(target)
    }

    fun playNextTrack(fromCompletion: Boolean = false) {
        ensurePlaybackQueueLoaded()
        if (playbackQueueItems.isEmpty()) return
        if (isShuffleActivated) {
            currentSoundFilePath?.let { shufflePlayedHistory.add(it) }
            val unplayed = playbackQueueItems.filter { !shufflePlayedHistory.contains(it.filePath) }
            val pool = if (unplayed.isNotEmpty()) unplayed else {
                shufflePlayedHistory.clear()
                playbackQueueItems
            }
            val nextItem = pool[Random.nextInt(pool.size)]
            playSound(nextItem.filePath, if (fromCompletion) 0 else null)
            return
        }
        val nextIdx = currentSoundIndex + 1
        if (nextIdx >= playbackQueueItems.size) {
            if (fromCompletion && config.getFolderEndBehavior() == "pause") {
                isPlaying = false
                dsp.stopBackgroundAmbient()
                updatePlayerUIAll()
                updateHomeMiniPlayerUI()
                return
            }
            playSound(playbackQueueItems[0].filePath, if (fromCompletion) 0 else null)
        } else {
            playSound(playbackQueueItems[nextIdx].filePath, if (fromCompletion) 0 else null)
        }
    }

    fun playPreviousTrack() {
        ensurePlaybackQueueLoaded()
        if (playbackQueueItems.isEmpty()) return
        val cur = if (dsp.isEngineMode) dsp.enginePosMs.toInt() else runCatching { mediaPlayer?.currentPosition ?: currentPosition }.getOrDefault(currentPosition)
        if (cur > 1500) {
            seekToPosition(0)
            return
        }
        val prevIdx = if (currentSoundIndex - 1 < 0) playbackQueueItems.lastIndex else currentSoundIndex - 1
        playSound(playbackQueueItems[prevIdx].filePath)
    }

    // --- Speed, Pitch, Repeat, Shuffle, A-B Loop ---
    private val speedStepsList = listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)

    fun applyPlaybackSpeed(newSpeed: Float) {
        playbackSpeed = newSpeed.coerceIn(0.25f, 3.0f)
        currentSoundFilePath?.let { config.saveTrackSpeed(it, playbackSpeed) }
        dsp.applyRateToActiveTarget()
        updateSpeedAndPitchButtonText()
    }

    fun togglePlaybackSpeed() {
        val idx = speedStepsList.indexOfFirst { abs(it - playbackSpeed) < 0.05f }
        val next = if (idx >= 0) speedStepsList[(idx + 1) % speedStepsList.size] else 1.0f
        applyPlaybackSpeed(next)
        safeSpeak("Speed ${String.format(Locale.US, "%.2fx", next)}")
    }

    fun updateSpeedAndPitchButtonText() {
        val sTxt = if (abs(playbackSpeed - 1.0f) < 0.01f) "normal speed" else String.format(Locale.US, "%.2fx", playbackSpeed)
        val pTxt = if (abs(playbackPitch - 1.0f) < 0.01f) "" else String.format(Locale.US, " P:%.2fx", playbackPitch)
        speedToggleButton?.text = "$sTxt$pTxt"
    }

    fun toggleRepeatMode(): Boolean {
        isRepeatActivated = !isRepeatActivated
        safeSpeak(if (isRepeatActivated) "Repeat ON" else "Repeat OFF")
        return isRepeatActivated
    }

    fun toggleShuffleMode(): Boolean {
        isShuffleActivated = !isShuffleActivated
        if (!isShuffleActivated) resetShuffleHistory()
        safeSpeak(if (isShuffleActivated) "Shuffle ON" else "Shuffle OFF")
        return isShuffleActivated
    }

    fun toggleLoopMode() {
        val cur = if (dsp.isEngineMode) dsp.enginePosMs.toInt() else runCatching { mediaPlayer?.currentPosition ?: currentPosition }.getOrDefault(currentPosition)
        when (loopState) {
            "off" -> {
                loopStartMs = cur
                loopState = "a_set"
                loopToggleButton?.text = "Loop: A"
                safeSpeak("Loop start A set")
            }
            "a_set" -> {
                loopEndMs = cur
                if (loopEndMs < loopStartMs) {
                    val tmp = loopStartMs
                    loopStartMs = loopEndMs
                    loopEndMs = tmp
                }
                if (loopEndMs - loopStartMs < 500) loopEndMs = min(totalDuration, loopStartMs + 500)
                loopState = "active"
                loopToggleButton?.text = "Loop: ON"
                seekToPosition(loopStartMs)
                handler.removeCallbacks(abLoopRunnable)
                handler.post(abLoopRunnable)
                safeSpeak("A-B Loop active")
            }
            else -> {
                resetLoopMode(false)
            }
        }
    }

    fun resetLoopMode(silent: Boolean) {
        loopState = "off"
        loopStartMs = 0
        loopEndMs = 0
        handler.removeCallbacks(abLoopRunnable)
        loopToggleButton?.text = "Loop: Off"
        if (!silent) safeSpeak("Loop OFF")
    }

    // --- Sleep Timers ---
    fun cancelCurrentTrackSleepTimer() {
        trackSleepRunnable?.let { handler.removeCallbacks(it) }
        trackSleepRunnable = null
        currentTrackSleepMinutes = 0
    }

    fun setCurrentTrackSleepTimer(minutes: Int) {
        cancelCurrentTrackSleepTimer()
        if (minutes <= 0) {
            safeSpeak("Sleep timer off")
            return
        }
        currentTrackSleepMinutes = minutes
        trackSleepTargetFile = currentSoundFilePath
        val r = Runnable {
            if (isPlaying && currentSoundFilePath == trackSleepTargetFile) {
                stopPauseButtonClicked(true)
                setPlayerControlsHidden(false)
                safeSpeak("Sleep timer finished")
            }
            currentTrackSleepMinutes = 0
        }
        trackSleepRunnable = r
        handler.postDelayed(r, minutes * 60_000L)
        safeSpeak("Sleep timer set for $minutes minutes")
    }

    fun setGlobalSleepTimer(minutes: Int) {
        globalSleepRunnable?.let { handler.removeCallbacks(it) }
        globalSleepRunnable = null
        config.saveGlobalSleepMinutes(minutes)
        if (minutes <= 0) {
            safeSpeak("Global sleep timer off")
            return
        }
        val r = Runnable {
            if (isPlaying) {
                stopPauseButtonClicked(true)
                setPlayerControlsHidden(false)
                safeSpeak("Sleep timer finished")
            }
        }
        globalSleepRunnable = r
        handler.postDelayed(r, minutes * 60_000L)
        safeSpeak("Global sleep timer set for $minutes minutes")
    }

    fun setCustomSleepTimerSeconds(totalSec: Int, isGlobalSettings: Boolean) {
        val mins = max(0, totalSec / 60)
        if (isGlobalSettings) {
            globalSleepRunnable?.let { handler.removeCallbacks(it) }
            config.saveGlobalSleepMinutes(mins)
            if (totalSec > 0) {
                val r = Runnable { if (isPlaying) stopPauseButtonClicked(true) }
                globalSleepRunnable = r
                handler.postDelayed(r, totalSec * 1000L)
            }
        } else {
            cancelCurrentTrackSleepTimer()
            if (totalSec > 0) {
                currentTrackSleepMinutes = max(1, mins)
                val r = Runnable { if (isPlaying) stopPauseButtonClicked(true) }
                trackSleepRunnable = r
                handler.postDelayed(r, totalSec * 1000L)
            }
        }
    }

    // --- Bookmark Recording ---
    fun toggleBookmarkRecording() {
        val path = currentSoundFilePath ?: return
        val cur = if (dsp.isEngineMode) dsp.enginePosMs else runCatching { (mediaPlayer?.currentPosition ?: 0).toLong() }.getOrDefault(0L)
        if (!isBookmarkRecording) {
            isBookmarkRecording = true
            isBookmarkPaused = false
            bmRecordStartMs = cur
            bmSegments.clear()
            btnPlayerBookmark?.text = "Stop Bookmark"
        } else {
            if (!isBookmarkPaused && cur > bmRecordStartMs + 150L) {
                bmSegments.add(BookmarkSegment(path, bmRecordStartMs, cur))
            }
            isBookmarkRecording = false
            isBookmarkPaused = false
            btnPlayerBookmark?.text = "Start Bookmark"
            val segs = bmSegments.toList()
            val startMs = segs.firstOrNull()?.startMs ?: bmRecordStartMs
            val endMs = segs.lastOrNull()?.endMs ?: cur
            val baseName = File(path).nameWithoutExtension + " BM " + formatTime(startMs.toInt())
            if (config.getBookmarkMode() == "advance" && segs.isNotEmpty()) {
                if (onBookmarkSegmentsTrimRequested != null) {
                    onBookmarkSegmentsTrimRequested?.invoke(baseName, segs)
                } else {
                    onBookmarkTrimRequested?.invoke(baseName, path, startMs, endMs)
                }
            } else {
                config.addBookmark(baseName, path, startMs, endMs, "")
            }
        }
    }

    fun showActiveBookmarkControlDialog() {
        fun calcDurationText(): String {
            val cur = if (dsp.isEngineMode) dsp.enginePosMs else runCatching { (mediaPlayer?.currentPosition ?: 0).toLong() }.getOrDefault(0L)
            val totalSegMs = bmSegments.sumOf { (it.endMs - it.startMs).coerceAtLeast(0L) } +
                if (!isBookmarkPaused && cur > bmRecordStartMs) (cur - bmRecordStartMs) else 0L
            val secs = totalSegMs / 1000L
            val mins = secs / 60L
            val remSec = secs % 60L
            return String.format(Locale.US, "%d.%02d", mins, remSec)
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 24)
        }
        val tvDur = TextView(activity).apply {
            text = calcDurationText()
            textSize = 16f
            setPadding(0, 0, 0, 18)
        }
        root.addView(tvDur)

        lateinit var dlg: AlertDialog
        val btnPauseResume = Button(activity).apply {
            text = if (isBookmarkPaused) "RESUME" else "PAUSE"
            isAllCaps = false
            setOnClickListener {
                val nowPos = if (dsp.isEngineMode) dsp.enginePosMs else runCatching { (mediaPlayer?.currentPosition ?: 0).toLong() }.getOrDefault(0L)
                val curPath = currentSoundFilePath
                if (!isBookmarkPaused) {
                    if (curPath != null && nowPos > bmRecordStartMs + 150L) {
                        bmSegments.add(BookmarkSegment(curPath, bmRecordStartMs, nowPos))
                    }
                    isBookmarkPaused = true
                    btnPlayerBookmark?.text = "Stop Bookmark (Paused)"
                    text = "RESUME"
                    tvDur.text = calcDurationText()
                    safeSpeak("Bookmark paused")
                } else {
                    bmRecordStartMs = nowPos
                    isBookmarkPaused = false
                    btnPlayerBookmark?.text = "Stop Bookmark"
                    text = "PAUSE"
                    tvDur.text = calcDurationText()
                    safeSpeak("Bookmark resumed")
                }
            }
        }
        val btnStop = Button(activity).apply {
            text = "STOP"
            isAllCaps = false
            setOnClickListener {
                dlg.dismiss()
                if (isBookmarkRecording) toggleBookmarkRecording()
            }
        }
        val btnMulti = Button(activity).apply {
            text = "ALLOW BOOKMARK ON OTHER FILES: ${if (config.isBookmarkMultiFileEnabled()) "ON" else "OFF"}"
            isAllCaps = false
            setOnClickListener {
                val next = !config.isBookmarkMultiFileEnabled()
                config.setBookmarkMultiFileEnabled(next)
                text = "ALLOW BOOKMARK ON OTHER FILES: ${if (next) "ON" else "OFF"}"
            }
        }
        root.addView(btnPauseResume)
        root.addView(btnStop)
        root.addView(btnMulti)

        dlg = AlertDialog.Builder(activity)
            .setTitle("Bookmark")
            .setView(root)
            .setNegativeButton("CLOSE", null)
            .create()
        val durTicker = object : Runnable {
            override fun run() {
                if (dlg.isShowing && isBookmarkRecording) {
                    tvDur.text = calcDurationText()
                    handler.postDelayed(this, 500L)
                }
            }
        }
        dlg.setOnDismissListener { handler.removeCallbacks(durTicker) }
        onRegisterChildDialog?.invoke(dlg)
        dlg.show()
        handler.postDelayed(durTicker, 500L)
    }

    fun showBookmarkOptionsDialog() {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 24)
        }
        val modeSpinner = Spinner(activity)
        val modes = listOf("Advance Bookmark (Trimmed clip only)", "Simple Bookmark (Full file + marker)")
        modeSpinner.adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, modes)
        modeSpinner.setSelection(if (config.getBookmarkMode() == "advance") 0 else 1)
        root.addView(modeSpinner)

        val multiBtn = Button(activity).apply {
            text = "Allow bookmark on other files: ${if (config.isBookmarkMultiFileEnabled()) "ON" else "OFF"}"
            isAllCaps = false
            setOnClickListener {
                val next = !config.isBookmarkMultiFileEnabled()
                config.setBookmarkMultiFileEnabled(next)
                text = "Allow bookmark on other files: ${if (next) "ON" else "OFF"}"
            }
        }
        root.addView(multiBtn)

        val dlg = AlertDialog.Builder(activity)
            .setTitle("Bookmark Options")
            .setView(root)
            .setPositiveButton("Save") { _, _ ->
                config.setBookmarkMode(if (modeSpinner.selectedItemPosition == 0) "advance" else "simple")
            }
            .setNegativeButton("Close", null)
            .create()
        onRegisterChildDialog?.invoke(dlg)
        dlg.show()
    }

    // --- UI Updates ---
    fun startProgressHandler() {
        handler.removeCallbacks(progressRunnable)
        handler.postDelayed(progressRunnable, 250L)
    }

    fun stopProgressHandler() {
        handler.removeCallbacks(progressRunnable)
    }

    fun updateSeekButtonsLabels() {
        val (rwV, rwU) = config.getRewindConfig()
        val (fwV, fwU) = config.getForwardConfig()
        val rwTxt = "Rewind $rwV${if (rwU == "minutes") "m" else "s"}"
        val fwTxt = "Forward $fwV${if (fwU == "minutes") "m" else "s"}"
        idRewindButton?.text = rwTxt
        idForwardButton?.text = fwTxt
        idMiniRewindBtn?.text = rwTxt
        idMiniForwardBtn?.text = fwTxt
    }

    fun updatePlayerUIAll() {
        val path = currentSoundFilePath
        idSongName?.text = if (path != null) File(path).name else "Now Playing"
        playPauseButton?.visibility = View.VISIBLE
        idReplayButton?.visibility = View.GONE
        playPauseButton?.text = if (isPlaying) "pause" else "play"
        updateSpeedAndPitchButtonText()
        updatePlayerBgPlayButtonUI()
        updateSeekButtonsLabels()
        onUpdateFavoriteUI?.invoke()
    }

    fun updateHomeMiniPlayerUI() {
        val showMini = currentTabProvider() == "home" && !isInsideFolderProvider() &&
            !isSelectionModeProvider() && !isDedicatedPlayerVisible() &&
            globalIsPlayerActive && currentSoundFilePath != null
        if (showMini) {
            layoutHomeMiniPlayer?.visibility = View.VISIBLE
            layoutPlayLastBar?.visibility = View.GONE
            val fn = File(currentSoundFilePath!!).name
            idMiniPlayerTitle?.text = "Now Playing: $fn"
            miniPlayPauseBtn?.text = if (isPlaying) "Pause" else "Play"
        } else {
            layoutHomeMiniPlayer?.visibility = View.GONE
            val showPlayLast = currentTabProvider() == "home" && !isInsideFolderProvider() &&
                !isSelectionModeProvider() && !isDedicatedPlayerVisible()
            layoutPlayLastBar?.visibility = if (showPlayLast) View.VISIBLE else View.GONE
        }
    }

    // --- MediaSession & Hardware Keys ---
    fun ensureMediaSession() {
        if (mediaSession != null) return
        val ms = MediaSession(activity, "AdvanceMediaPlayerSession")
        ms.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
        ms.setCallback(object : MediaSession.Callback() {
            override fun onPlay() { if (!isPlaying) stopPauseButtonClicked(true) }
            override fun onPause() { if (isPlaying) stopPauseButtonClicked(true) }
            override fun onSkipToNext() { playNextTrack() }
            override fun onSkipToPrevious() { playPreviousTrack() }
            override fun onFastForward() { fastForward10Seconds() }
            override fun onRewind() { rewind10Seconds() }
            override fun onStop() { stopCurrentPlayback() }
            override fun onSeekTo(pos: Long) { seekToPosition(pos.toInt()) }
            override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                val ke = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                }
                if (ke != null && ke.action == KeyEvent.ACTION_DOWN && ke.repeatCount == 0) {
                    return dispatchMediaKeyAction(ke.keyCode)
                }
                return super.onMediaButtonEvent(mediaButtonIntent)
            }
        })
        ms.isActive = true
        mediaSession = ms
    }

    fun updateMediaSessionPlaybackState(active: Boolean, playing: Boolean) {
        ensureMediaSession()
        val ms = mediaSession ?: return
        ms.isActive = active
        val stateCode = if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        val pb = PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
                    PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_FAST_FORWARD or
                    PlaybackState.ACTION_REWIND or PlaybackState.ACTION_SEEK_TO
            )
            .setState(stateCode, currentPosition.toLong(), playbackSpeed)
            .build()
        ms.setPlaybackState(pb)
        currentSoundFilePath?.let { p ->
            val meta = MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, File(p).name)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, totalDuration.toLong())
                .build()
            ms.setMetadata(meta)
        }
    }

    fun dispatchMediaKeyAction(keyCode: Int): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastMediaGestureAtMs < 200L) return true
        lastMediaGestureAtMs = now
        if (isOnlineStreamActive() && onOnlineStreamMediaKey?.invoke(keyCode) == true) return true
        if (!config.isHeadphoneControlEnabled()) return false
        return when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> {
                stopPauseButtonClicked(true); true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                if (!isPlaying) stopPauseButtonClicked(true); true
            }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (isPlaying) stopPauseButtonClicked(true); true
            }
            KeyEvent.KEYCODE_MEDIA_NEXT -> {
                playNextTrack(); true
            }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                playPreviousTrack(); true
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                fastForward10Seconds(); true
            }
            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                rewind10Seconds(); true
            }
            KeyEvent.KEYCODE_MEDIA_STOP -> {
                stopCurrentPlayback(); true
            }
            else -> false
        }
    }

    // --- Receivers & Shake Sensor ---
    fun registerReceivers() {
        if (headphoneReceiver == null) {
            headphoneReceiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY &&
                        config.isHeadphoneControlEnabled() && isPlaying
                    ) {
                        stopPauseButtonClicked(true)
                    }
                }
            }
            activity.registerReceiver(headphoneReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        }
        if (screenOffReceiver == null) {
            screenOffReceiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    when (intent?.action) {
                        Intent.ACTION_SCREEN_OFF -> {
                            config.runAutoCacheCleanup("on_screen_off")
                            if (!isBackgroundAllowedNow() && isPlaying) {
                                pausedByScreenLock = true
                                stopPauseButtonClicked(true)
                            }
                        }
                        Intent.ACTION_USER_PRESENT -> {
                            if (pausedByScreenLock && !isPlaying) {
                                pausedByScreenLock = false
                                stopPauseButtonClicked(true)
                            }
                        }
                    }
                }
            }
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            activity.registerReceiver(screenOffReceiver, filter)
        }
        if (mediaButtonReceiver == null) {
            mediaButtonReceiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (intent?.action == Intent.ACTION_MEDIA_BUTTON) {
                        val ke = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                        }
                        if (ke != null && ke.action == KeyEvent.ACTION_DOWN) {
                            dispatchMediaKeyAction(ke.keyCode)
                        }
                    }
                }
            }
            val mbFilter = IntentFilter(Intent.ACTION_MEDIA_BUTTON).apply { priority = IntentFilter.SYSTEM_HIGH_PRIORITY }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                activity.registerReceiver(mediaButtonReceiver, mbFilter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                activity.registerReceiver(mediaButtonReceiver, mbFilter)
            }
        }
    }

    fun unregisterReceivers() {
        headphoneReceiver?.let { runCatching { activity.unregisterReceiver(it) } }; headphoneReceiver = null
        screenOffReceiver?.let { runCatching { activity.unregisterReceiver(it) } }; screenOffReceiver = null
        mediaButtonReceiver?.let { runCatching { activity.unregisterReceiver(it) } }; mediaButtonReceiver = null
        mediaSession?.release(); mediaSession = null
    }

    fun isPhoneCallActiveNow(): Boolean {
        val m = audioManager.mode
        return m == AudioManager.MODE_RINGTONE || m == AudioManager.MODE_IN_CALL
    }

    fun pausePlaybackForPhoneCall() {
        if (!isPlaying) return
        pausedByPhoneCall = true
        stopPauseButtonClicked(true)
    }

    fun registerShakeDetector() {
        if (shakeListener != null) return
        val sm = activity.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        sensorManager = sm
        val gravity = FloatArray(3)
        var peak1At = 0L
        var lastShakeAt = 0L
        shakeListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (!config.isGestureControlsEnabled()) return
                val alpha = 0.8f
                gravity[0] = alpha * gravity[0] + (1 - alpha) * event.values[0]
                gravity[1] = alpha * gravity[1] + (1 - alpha) * event.values[1]
                gravity[2] = alpha * gravity[2] + (1 - alpha) * event.values[2]
                val lx = event.values[0] - gravity[0]
                val ly = event.values[1] - gravity[1]
                val lz = event.values[2] - gravity[2]
                val linG = sqrt(lx * lx + ly * ly + lz * lz) / SensorManager.GRAVITY_EARTH
                val gForce = sqrt(
                    event.values[0] * event.values[0] +
                        event.values[1] * event.values[1] +
                        event.values[2] * event.values[2]
                ) / SensorManager.GRAVITY_EARTH
                if (linG > 1.15f || gForce > 2.05f) {
                    val now = System.currentTimeMillis()
                    if (now - lastShakeAt < 1400L) return
                    if (peak1At == 0L || now - peak1At > 650L) {
                        peak1At = now
                    } else if (now - peak1At >= 100L) {
                        peak1At = 0L
                        lastShakeAt = now
                        onExecuteGestureAction?.invoke("shake")
                    }
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        sm.registerListener(shakeListener, acc, SensorManager.SENSOR_DELAY_UI)
    }

    fun unregisterShakeDetector() {
        shakeListener?.let { sensorManager?.unregisterListener(it) }
        shakeListener = null
    }

    // --- Playing Area & Speed Button Gestures ---
    fun bindPlayerGestures() {
        val density = activity.resources.displayMetrics.density
        val playingArea = idPlayerEmptyPlayingArea
        if (playingArea != null) {
            var downX = 0f
            var downY = 0f
            var downAt = 0L
            var lastTapAt = 0L
            var lastTapX = 0f
            var scrubActive = false
            var scrubStartPos = 0
            var holdRunnable: Runnable? = null
            var baseSpeedBeforeHold = 1.0f
            var basePitchBeforeHold = 1.0f
            var holdStartSpeed = 2.0f
            var holdStartPitch = 1.0f
            var lastVibSpeed = 2.0f
            var lastVibPitch = 1.0f
            var twoFingerActive = false
            var twoFingerDownY = 0f

            playingArea.setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        downX = ev.x
                        downY = ev.y
                        downAt = System.currentTimeMillis()
                        scrubActive = false
                        holdActive = false
                        twoFingerActive = false
                        val hr = Runnable {
                            if (twoFingerActive) return@Runnable
                            holdActive = true
                            baseSpeedBeforeHold = playbackSpeed
                            basePitchBeforeHold = playbackPitch
                            holdStartSpeed = config.sp.getFloat("playing_hold_speed", 2.0f)
                            holdStartPitch = config.sp.getFloat("playing_hold_pitch", 1.0f)
                            lastVibSpeed = holdStartSpeed
                            lastVibPitch = holdStartPitch
                            playbackSpeed = holdStartSpeed
                            playbackPitch = holdStartPitch
                            dsp.applyRateToActiveTarget()
                            updateSpeedAndPitchButtonText()
                            safeVibrate(25L)
                        }
                        holdRunnable = hr
                        handler.postDelayed(hr, 220L)
                        true
                    }
                    MotionEvent.ACTION_POINTER_DOWN -> {
                        if (ev.pointerCount >= 2) {
                            twoFingerActive = true
                            holdRunnable?.let { handler.removeCallbacks(it) }
                            twoFingerDownY = (ev.getY(0) + ev.getY(1)) / 2f
                        }
                        true
                    }
                    MotionEvent.ACTION_POINTER_UP -> {
                        if (twoFingerActive && ev.pointerCount >= 2) {
                            val curY = (ev.getY(0) + ev.getY(1)) / 2f
                            val dy2 = curY - twoFingerDownY
                            if (abs(dy2) > 45f * density) {
                                twoFingerActive = false
                                if (dy2 < 0) playNextTrack() else playPreviousTrack()
                                return@setOnTouchListener true
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (twoFingerActive) return@setOnTouchListener true
                        val dx = ev.x - downX
                        val dy = ev.y - downY
                        val distDp = sqrt(dx * dx + dy * dy) / density
                        if (!holdActive && distDp > 14f) {
                            holdRunnable?.let { handler.removeCallbacks(it) }
                            val slideMode = config.getSlideSeekMode()
                            if (slideMode != "off" && abs(dx) > abs(dy) * 1.3f) {
                                if (!scrubActive) {
                                    scrubActive = true
                                    scrubStartPos = currentPosition
                                }
                                if (slideMode == "unlimited") {
                                    val deltaMs = ((dx / density) * 140f).toInt()
                                    val previewPos = (scrubStartPos + deltaMs).coerceIn(0, totalDuration.coerceAtLeast(scrubStartPos + deltaMs))
                                    currentPosition = previewPos
                                    idProgress?.progress = previewPos
                                    idStartTime?.text = formatTime(previewPos)
                                }
                            }
                        } else if (holdActive) {
                            if (abs(dx) > abs(dy)) {
                                val deltaSpd = (dx / density) * 0.008f
                                playbackSpeed = (holdStartSpeed + deltaSpd).coerceIn(0.25f, 3.0f)
                                config.sp.edit().putFloat("playing_hold_speed", playbackSpeed).apply()
                                dsp.applyRateToActiveTarget()
                                updateSpeedAndPitchButtonText()
                                if (abs(playbackSpeed - lastVibSpeed) >= 0.08f) {
                                    lastVibSpeed = playbackSpeed
                                    safeVibrate(25L)
                                }
                            } else {
                                val deltaPtc = (-dy / density) * 0.005f
                                playbackPitch = (holdStartPitch + deltaPtc).coerceIn(0.5f, 2.0f)
                                config.sp.edit().putFloat("playing_hold_pitch", playbackPitch).apply()
                                dsp.applyRateToActiveTarget()
                                updateSpeedAndPitchButtonText()
                                if (abs(playbackPitch - lastVibPitch) >= 0.05f) {
                                    lastVibPitch = playbackPitch
                                    safeVibrate(25L)
                                }
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        holdRunnable?.let { handler.removeCallbacks(it) }
                        if (holdActive) {
                            holdActive = false
                            playbackSpeed = baseSpeedBeforeHold
                            playbackPitch = basePitchBeforeHold
                            dsp.applyRateToActiveTarget()
                            updateSpeedAndPitchButtonText()
                            safeVibrate(25L)
                            return@setOnTouchListener true
                        }
                        if (scrubActive) {
                            val slideMode = config.getSlideSeekMode()
                            if (slideMode == "rewind_forward") {
                                if (ev.x - downX > 0) fastForward10Seconds() else rewind10Seconds()
                            } else if (slideMode == "unlimited") {
                                val deltaMs = (((ev.x - downX) / density) * 140f).toInt()
                                seekToPosition(scrubStartPos + deltaMs)
                            }
                            scrubActive = false
                            return@setOnTouchListener true
                        }
                        val am = activity.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
                        val isTouchExplore = am?.isTouchExplorationEnabled == true
                        if (!isTouchExplore && !scrubActive && ev.actionMasked == MotionEvent.ACTION_UP) {
                            val dxF = ev.x - downX
                            val dyF = ev.y - downY
                            if (abs(dyF) > abs(dxF) * 1.3f && abs(dyF) > 55f * density) {
                                // Screen reader OFF: 1-finger swipe UP -> Next, DOWN -> Previous
                                if (dyF < 0) playNextTrack() else playPreviousTrack()
                                return@setOnTouchListener true
                            }
                        }
                        val now = System.currentTimeMillis()
                        if (!isTouchExplore && now - lastTapAt < 320L && abs(ev.x - lastTapX) < 60f * density) {
                            lastTapAt = 0L
                            val w = max(1, v.width)
                            if (ev.x < w * 0.33f && config.isDoubleTapSeekEnabled()) {
                                seekToPosition(currentPosition - 5000)
                            } else if (ev.x > w * 0.67f && config.isDoubleTapSeekEnabled()) {
                                seekToPosition(currentPosition + 5000)
                            } else if (config.isDoubleTapPlayPauseEnabled()) {
                                stopPauseButtonClicked()
                            }
                        } else {
                            lastTapAt = now
                            lastTapX = ev.x
                            setPlayerControlsHidden(!controlsHidden)
                        }
                        true
                    }
                    else -> false
                }
            }

            playingArea.isFocusable = true
            playingArea.setOnClickListener { setPlayerControlsHidden(!controlsHidden) }
        }

        // Accessibility (TalkBack / Jieshuo) SeekBar swipe up/down & volume scrubbing
        idProgress?.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
                when (action) {
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> {
                        seekToPosition(currentPosition + 5000); return true
                    }
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
                        seekToPosition(currentPosition - 5000); return true
                    }
                    android.R.id.accessibilityActionSetProgress -> {
                        val p = args?.getFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE)?.toInt()
                        if (p != null) { seekToPosition(p); return true }
                    }
                }
                return super.performAccessibilityAction(host, action, args)
            }
        }

        // Speed button: tap = toggle/cycle, hold & slide L/R = permanent Speed, U/D = permanent Pitch, hold & release = Speed/Pitch dialog
        speedToggleButton?.let { sBtn ->
            val density = activity.resources.displayMetrics.density
            var sDownX = 0f
            var sDownY = 0f
            var sHold = false
            var sDragged = false
            var sStartSpd = 1.0f
            var sStartPtc = 1.0f
            var sLastVibSpd = 1.0f
            var sLastVibPtc = 1.0f
            var sHoldRun: Runnable? = null

            fun applyPermRate() {
                if (!dsp.isEngineMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    runCatching { mediaPlayer?.playbackParams = PlaybackParams().setSpeed(playbackSpeed).setPitch(playbackPitch) }
                } else {
                    dsp.applyRateToActiveTarget()
                }
                currentSoundFilePath?.let { p ->
                    config.saveTrackSpeed(p, playbackSpeed)
                    config.saveTrackPitch(p, playbackPitch)
                }
                updateSpeedAndPitchButtonText()
            }

            sBtn.setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        sDownX = ev.rawX; sDownY = ev.rawY
                        sHold = false; sDragged = false
                        val hr = Runnable {
                            sHold = true
                            sStartSpd = playbackSpeed
                            sStartPtc = playbackPitch
                            sLastVibSpd = sStartSpd
                            sLastVibPtc = sStartPtc
                            safeVibrate(25L)
                        }
                        sHoldRun = hr
                        handler.postDelayed(hr, 260L)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = ev.rawX - sDownX; val dy = ev.rawY - sDownY
                        if (sHold && sqrt(dx * dx + dy * dy) / density > 10f) {
                            sDragged = true
                            if (abs(dx) >= abs(dy)) {
                                playbackSpeed = (sStartSpd + (dx / density) * 0.008f).coerceIn(0.25f, 3.0f)
                                applyPermRate()
                                if (abs(playbackSpeed - sLastVibSpd) >= 0.08f) {
                                    sLastVibSpd = playbackSpeed; safeVibrate(25L)
                                }
                            } else {
                                playbackPitch = (sStartPtc + (-dy / density) * 0.005f).coerceIn(0.5f, 2.0f)
                                applyPermRate()
                                if (abs(playbackPitch - sLastVibPtc) >= 0.04f) {
                                    sLastVibPtc = playbackPitch; safeVibrate(25L)
                                }
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        sHoldRun?.let { handler.removeCallbacks(it) }
                        if (sHold) {
                            sHold = false
                            if (!sDragged && ev.actionMasked == MotionEvent.ACTION_UP) {
                                onShowSpeedDialog?.invoke()
                            } else {
                                safeVibrate(25L)
                            }
                            return@setOnTouchListener true
                        }
                        if (!sDragged && ev.actionMasked == MotionEvent.ACTION_UP) {
                            sBtn.performClick()
                        }
                        true
                    }
                    else -> false
                }
            }
        }
        idRewindButton?.setOnLongClickListener {
            onShowSingleSeekDialog?.invoke("rewind")
            true
        }
        idForwardButton?.setOnLongClickListener {
            onShowSingleSeekDialog?.invoke("forward")
            true
        }
        btnPlayerBookmark?.setOnLongClickListener {
            if (isBookmarkRecording) showActiveBookmarkControlDialog() else showBookmarkOptionsDialog()
            true
        }

        // Hold & drag Play/Pause button for real-time Speed (L/R) and Pitch (U/D) with 25ms haptic feedback
        playPauseButton?.let { btn ->
            val density = activity.resources.displayMetrics.density
            var bDownX = 0f
            var bDownY = 0f
            var bHold = false
            var bMoved = false
            var bBaseSpd = 1.0f
            var bBasePtc = 1.0f
            var bStartSpd = 2.0f
            var bStartPtc = 1.0f
            var bLastVibSpd = 2.0f
            var bLastVibPtc = 1.0f
            var bHoldRun: Runnable? = null

            fun applyImmediateRate() {
                if (!dsp.isEngineMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    runCatching {
                        mediaPlayer?.playbackParams = PlaybackParams()
                            .setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_DEFAULT)
                            .setSpeed(playbackSpeed)
                            .setPitch(playbackPitch)
                    }
                } else {
                    dsp.applyRateToActiveTarget()
                }
                updateSpeedAndPitchButtonText()
            }

            btn.setOnClickListener { stopPauseButtonClicked() }
            btn.setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        bDownX = ev.rawX
                        bDownY = ev.rawY
                        bHold = false
                        bMoved = false
                        val hr = Runnable {
                            bHold = true
                            holdActive = true
                            bBaseSpd = playbackSpeed
                            bBasePtc = playbackPitch
                            bStartSpd = config.sp.getFloat("playing_hold_speed", 2.0f)
                            bStartPtc = config.sp.getFloat("playing_hold_pitch", 1.0f)
                            bLastVibSpd = bStartSpd
                            bLastVibPtc = bStartPtc
                            playbackSpeed = bStartSpd
                            playbackPitch = bStartPtc
                            applyImmediateRate()
                            safeVibrate(25L)
                        }
                        bHoldRun = hr
                        handler.postDelayed(hr, 240L)
                        false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = ev.rawX - bDownX
                        val dy = ev.rawY - bDownY
                        val distDp = sqrt(dx * dx + dy * dy) / density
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
                        if (!bHold && distDp > 26f) {
                            bMoved = true
                            bHoldRun?.let { handler.removeCallbacks(it) }
                        } else if (bHold) {
                            if (abs(dx) >= abs(dy)) {
                                val steps = ((dx / density) / 26f).toInt()
                                val targetSpd = pickPreset(bStartSpd, steps)
                                if (targetSpd != playbackSpeed) {
                                    playbackSpeed = targetSpd
                                    config.sp.edit().putFloat("playing_hold_speed", playbackSpeed).apply()
                                    applyImmediateRate()
                                    safeVibrate(25L)
                                }
                            } else {
                                val steps = ((-dy / density) / 26f).toInt()
                                val targetPtc = pickPreset(bStartPtc, steps)
                                if (targetPtc != playbackPitch) {
                                    playbackPitch = targetPtc
                                    config.sp.edit().putFloat("playing_hold_pitch", playbackPitch).apply()
                                    applyImmediateRate()
                                    safeVibrate(25L)
                                }
                            }
                            return@setOnTouchListener true
                        }
                        false
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        bHoldRun?.let { handler.removeCallbacks(it) }
                        if (bHold) {
                            bHold = false
                            holdActive = false
                            playbackSpeed = bBaseSpd
                            playbackPitch = bBasePtc
                            applyImmediateRate()
                            safeVibrate(25L)
                            return@setOnTouchListener true
                        }
                        false
                    }
                    else -> false
                }
            }
        }
    }

    private var traceHadMultiTouch = false

    fun detectContinuousCompoundGesture(ev: MotionEvent): Boolean {
        if (!config.isGestureControlsEnabled()) return false
        if (holdActive) {
            traceHadMultiTouch = true
            return false
        }
        val density = activity.resources.displayMetrics.density
        val minLegPx = 32f * density
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                traceStartX = ev.rawX
                traceStartY = ev.rawY
                traceMaxLeg1X = 0f
                traceMaxLeg1Y = 0f
                traceHadMultiTouch = false
                traceLastTimeMs = System.currentTimeMillis()
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                traceHadMultiTouch = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (ev.pointerCount > 1) {
                    traceHadMultiTouch = true
                    return false
                }
                val dx = ev.rawX - traceStartX
                val dy = ev.rawY - traceStartY
                if (abs(dx) > abs(traceMaxLeg1X)) traceMaxLeg1X = dx
                if (abs(dy) > abs(traceMaxLeg1Y)) traceMaxLeg1Y = dy
            }
            MotionEvent.ACTION_UP -> {
                if (traceHadMultiTouch) {
                    traceHadMultiTouch = false
                    return false
                }
                val dt = System.currentTimeMillis() - traceLastTimeMs
                if (dt > 1200L) return false
                val endDx = ev.rawX - traceStartX
                val endDy = ev.rawY - traceStartY
                val key: String? = when {
                    traceMaxLeg1Y < -minLegPx && endDy > traceMaxLeg1Y + minLegPx -> "swipe_up_down"
                    traceMaxLeg1Y > minLegPx && endDy < traceMaxLeg1Y - minLegPx -> "swipe_down_up"
                    traceMaxLeg1X > minLegPx && endDx < traceMaxLeg1X - minLegPx -> "swipe_right_left"
                    traceMaxLeg1X < -minLegPx && endDx > traceMaxLeg1X + minLegPx -> "swipe_left_right"
                    traceMaxLeg1Y > minLegPx && endDx > minLegPx -> "swipe_down_right"
                    traceMaxLeg1Y > minLegPx && endDx < -minLegPx -> "swipe_down_left"
                    traceMaxLeg1Y < -minLegPx && endDx > minLegPx -> "swipe_up_right"
                    traceMaxLeg1Y < -minLegPx && endDx < -minLegPx -> "swipe_up_left"
                    traceMaxLeg1X > minLegPx && endDy > minLegPx -> "swipe_right_down"
                    traceMaxLeg1X < -minLegPx && endDy > minLegPx -> "swipe_left_down"
                    traceMaxLeg1X > minLegPx && endDy < -minLegPx -> "swipe_right_up"
                    traceMaxLeg1X < -minLegPx && endDy < -minLegPx -> "swipe_left_up"
                    else -> null
                }
                if (key != null && config.getGestureAction(key) != "none") {
                    onExecuteGestureAction?.invoke(key)
                    return true
                }
            }
        }
        return false
    }

    fun openFileWithExternalApp(filePath: String) {
        runCatching {
            val f = File(filePath)
            val uri: Uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", f)
            val mime = if (config.getMediaTypeByExt(f.name) == "video") "video/*" else "audio/*"
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(intent, "Open with"))
        }
    }
}
