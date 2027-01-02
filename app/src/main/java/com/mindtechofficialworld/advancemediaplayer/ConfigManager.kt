package com.mindtechofficialworld.advancemediaplayer

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioManager
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.os.Vibrator
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.view.SoundEffectConstants
import android.view.View
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.floor
import kotlin.math.max
import kotlin.random.Random

data class MediaFolderItem(
    val name: String,
    val path: String,
    var count: Int = 0,
    var latestTime: Long = 0L,
    var totalSize: Long = 0L,
    val isVirtualAll: Boolean = false
)

data class CachedTrackMeta(
    val lastModified: Long,
    val size: Long,
    val mediaType: String
)

data class PlaylistData(
    var name: String,
    val files: MutableList<String>
)

data class PinnedItem(
    val isFolder: Boolean,
    val path: String,
    val name: String,
    val count: Int = 0
)

data class BookmarkItem(
    val id: String,
    var name: String,
    val filePath: String,
    val startMs: Long,
    val endMs: Long,
    val createdAt: Long,
    var clipPath: String = "",
    var kind: String = "bookmark"
)

data class SettingsEqProfile(
    var preset: String = "Normal",
    var bands: MutableList<Int> = mutableListOf(0, 0, 0, 0, 0),
    var reverb: Int = 0,
    var echo: Int = 0,
    var echoFb: Int = 0,
    var echoDelay: Int = 0,
    var autoTune: Int = 0,
    var tempo: Int = 0,
    var bass: Int = 0,
    var virt: Int = 0,
    var speed: Float = 1.0f,
    var vcId: String = "normal",
    var vcPitch: Float = 1.0f,
    var fxMap: MutableSet<String> = mutableSetOf(),
    var bgMap: MutableSet<String> = mutableSetOf(),
    var bgVol: Int = 0
)

data class BackupOptions(
    val playlists: Boolean = true,
    val settings: Boolean = true,
    val favorites: Boolean = true,
    val pinned: Boolean = true,
    val hidden: Boolean = true,
    val aiSettings: Boolean = true,
    val apiKeys: Boolean = true
)

class ConfigManager(private val context: Context) {

    val sp: SharedPreferences =
        context.getSharedPreferences("AdvanceMediaPlayerSettings", Context.MODE_PRIVATE)

    @Suppress("DEPRECATION")
    val vibrator: Vibrator? = runCatching {
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }.getOrNull()

    private val audioManagerForClicks: AudioManager? = runCatching {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }.getOrNull()

    val cachedFolderScan = ConcurrentHashMap<String, MutableList<MediaFolderItem>>()
    val cachedFolderTracks = ConcurrentHashMap<String, List<TrackQueueItem>>()
    val cachedTrackMeta = ConcurrentHashMap<String, CachedTrackMeta>()
    @Volatile var lastFolderScanAtMs: Long = 0L
    @Volatile private var lastClickSoundAtMs: Long = 0L

    var cachedHiddenMap: MutableSet<String>? = null
    var cachedDisabledExtsMap: MutableSet<String>? = null
    val pendingDeletePaths = ConcurrentHashMap<String, Boolean>()

    var folderSortMode: String = getSavedFolderSort()
    var fileSortMode: String = getSavedFileSort()

    fun playClickSound(view: View? = null) {
        val now = SystemClock.uptimeMillis()
        if (now - lastClickSoundAtMs < 45L) return
        lastClickSoundAtMs = now
        runCatching {
            val enabled = Settings.System.getInt(
                context.contentResolver,
                Settings.System.SOUND_EFFECTS_ENABLED,
                1
            ) != 0
            if (!enabled) return
            if (view != null && view.isSoundEffectsEnabled) {
                view.playSoundEffect(SoundEffectConstants.CLICK)
            } else {
                audioManagerForClicks?.playSoundEffect(AudioManager.FX_KEY_CLICK)
            }
        }
    }

    fun getFileLastModifiedFast(path: String): Long {
        cachedTrackMeta[path]?.let { if (it.lastModified > 0L) return it.lastModified }
        val f = File(path)
        val lm = runCatching { f.lastModified() }.getOrDefault(0L)
        val sz = cachedTrackMeta[path]?.size ?: runCatching { f.length() }.getOrDefault(0L)
        val mt = cachedTrackMeta[path]?.mediaType ?: getMediaTypeByExt(f.name) ?: "audio"
        cachedTrackMeta[path] = CachedTrackMeta(lm, sz, mt)
        return lm
    }

    fun getFileSizeFast(path: String): Long {
        cachedTrackMeta[path]?.let { if (it.size > 0L) return it.size }
        val f = File(path)
        val sz = runCatching { f.length() }.getOrDefault(0L)
        val lm = cachedTrackMeta[path]?.lastModified ?: runCatching { f.lastModified() }.getOrDefault(0L)
        val mt = cachedTrackMeta[path]?.mediaType ?: getMediaTypeByExt(f.name) ?: "audio"
        cachedTrackMeta[path] = CachedTrackMeta(lm, sz, mt)
        return sz
    }

    fun isPathPendingDelete(p: String?): Boolean {
        if (p.isNullOrEmpty()) return false
        if (pendingDeletePaths[p] == true) return true
        for ((delPath, isDel) in pendingDeletePaths) {
            if (isDel && p.startsWith("$delPath/")) return true
        }
        return false
    }

    fun clearFolderScanCache() {
        cachedFolderScan.clear()
        cachedFolderTracks.clear()
        lastFolderScanAtMs = 0L
    }

    fun isHomeShowAllFolders(): Boolean = sp.getBoolean("home_show_all_folders", false)
    fun setHomeShowAllFolders(show: Boolean) { sp.edit().putBoolean("home_show_all_folders", show).apply() }
    fun getHomeFoldersFilter(): String = sp.getString("home_folders_filter", "all_folders") ?: "all_folders"
    fun setHomeFoldersFilter(filter: String) { sp.edit().putString("home_folders_filter", filter).apply() }

    // --- Sorting & Navigation & Theme ---
    fun getSavedFolderSort(): String = sp.getString("folder_sort", "a_to_z") ?: "a_to_z"
    fun saveFolderSort(valStr: String) {
        folderSortMode = valStr
        sp.edit().putString("folder_sort", valStr).apply()
    }

    fun getSavedFileSort(): String = sp.getString("file_sort", "newest") ?: "newest"
    fun saveFileSort(valStr: String) {
        fileSortMode = valStr
        sp.edit().putString("file_sort", valStr).apply()
    }

    fun getBookmarkSort(): String = sp.getString("bookmark_sort_mode", "newest") ?: "newest"
    fun saveBookmarkSort(mode: String) {
        sp.edit().putString("bookmark_sort_mode", mode).apply()
    }

    fun getDefaultStartupTab(): String = sp.getString("default_startup_tab", "home") ?: "home"
    fun saveDefaultStartupTab(tabMode: String?) {
        sp.edit().putString("default_startup_tab", tabMode ?: "home").apply()
    }

    fun getLastOpenedTab(): String = sp.getString("last_opened_tab", "home") ?: "home"
    fun saveLastOpenedTab(tabName: String?) {
        if (tabName == "home" || tabName == "audio" || tabName == "video" || tabName == "settings") {
            sp.edit().putString("last_opened_tab", tabName).apply()
        }
    }

    fun isDoubleBackPlayerCloseEnabled(): Boolean = sp.getBoolean("double_back_player_close", false)
    fun setDoubleBackPlayerCloseEnabled(valBool: Boolean) {
        sp.edit().putBoolean("double_back_player_close", valBool).apply()
    }

    fun getAppTheme(): String = sp.getString("app_theme", "system") ?: "system"
    fun setAppTheme(themeMode: String) {
        sp.edit().putString("app_theme", themeMode).apply()
    }

    // --- Playback, Video & Controls ---
    fun getPlaybackStartMode(): String = sp.getString("playback_start_mode", "resume") ?: "resume"
    fun savePlaybackStartMode(mode: String) {
        sp.edit().putString("playback_start_mode", mode).apply()
    }

    fun getOrientationMode(): String = sp.getString("video_orientation_mode", "system") ?: "system"
    fun saveOrientationMode(mode: String) {
        sp.edit().putString("video_orientation_mode", mode).apply()
    }

    fun getAutoHideControlsSec(): Int = sp.getInt("video_auto_hide_sec", 3)
    fun saveAutoHideControlsSec(sec: Int) {
        sp.edit().putInt("video_auto_hide_sec", sec).apply()
    }

    fun getSystemScreenTimeoutSec(): Int {
        var sec = 30
        runCatching {
            val ms = Settings.System.getInt(
                context.contentResolver,
                Settings.System.SCREEN_OFF_TIMEOUT,
                30000
            )
            if (ms > 0) sec = max(1, ms / 1000)
        }
        return sec
    }

    fun isVideoKeepScreenOnEnabled(): Boolean = sp.getBoolean("video_keep_screen_on", true)
    fun setVideoKeepScreenOnEnabled(valBool: Boolean) {
        sp.edit().putBoolean("video_keep_screen_on", valBool).apply()
    }

    fun isVideoMuteOnStartEnabled(): Boolean = sp.getBoolean("video_mute_on_start", false)
    fun setVideoMuteOnStartEnabled(valBool: Boolean) {
        sp.edit().putBoolean("video_mute_on_start", valBool).apply()
    }

    fun isFadeInOutEnabled(): Boolean = sp.getBoolean("fade_in_out_enabled", true)
    fun setFadeInOutEnabled(valBool: Boolean) {
        sp.edit().putBoolean("fade_in_out_enabled", valBool).apply()
    }

    fun getSlideSeekMode(): String {
        if (!sp.contains("slide_seek_mode")) {
            val legacyOn = sp.getBoolean("slide_seek_enabled", true)
            return if (legacyOn) "unlimited" else "off"
        }
        return sp.getString("slide_seek_mode", "unlimited") ?: "unlimited"
    }

    fun saveSlideSeekMode(mode: String?) {
        val m = mode ?: "unlimited"
        sp.edit()
            .putString("slide_seek_mode", m)
            .putBoolean("slide_seek_enabled", m != "off")
            .apply()
    }

    fun isSlideSeekEnabled(): Boolean = getSlideSeekMode() != "off"

    fun isAutoPlayEnabled(): Boolean = sp.getBoolean("auto_play_enabled", true)
    fun setAutoPlayEnabled(valBool: Boolean) {
        sp.edit().putBoolean("auto_play_enabled", valBool).apply()
    }

    fun getFolderEndBehavior(): String = sp.getString("folder_end_behavior", "loop") ?: "loop"
    fun saveFolderEndBehavior(valStr: String?) {
        sp.edit().putString("folder_end_behavior", valStr ?: "loop").apply()
    }

    fun isBgLiveConversationEnabled(): Boolean = sp.getBoolean("ai_bg_live_conversation", false)
    fun setBgLiveConversationEnabled(valBool: Boolean) {
        sp.edit().putBoolean("ai_bg_live_conversation", valBool).apply()
    }

    fun isDoubleTapSeekEnabled(): Boolean = sp.getBoolean("double_tap_seek_enabled", true)
    fun setDoubleTapSeekEnabled(valBool: Boolean) {
        sp.edit().putBoolean("double_tap_seek_enabled", valBool).apply()
    }

    fun isDoubleTapPlayPauseEnabled(): Boolean = sp.getBoolean("double_tap_play_pause_enabled", true)
    fun setDoubleTapPlayPauseEnabled(valBool: Boolean) {
        sp.edit().putBoolean("double_tap_play_pause_enabled", valBool).apply()
    }

    // --- Gestures ---
    fun isGestureControlsEnabled(): Boolean = sp.getBoolean("gesture_controls_enabled", true)
    fun setGestureControlsEnabled(valBool: Boolean) {
        sp.edit().putBoolean("gesture_controls_enabled", valBool).apply()
    }

    private val defaultGestureActionsMap = mapOf(
        "swipe_up" to "next",
        "swipe_down" to "previous",
        "swipe_left" to "rewind",
        "swipe_right" to "forward",
        "shake" to "live_mode",
        "swipe_up_down" to "none",
        "swipe_down_up" to "none",
        "swipe_left_right" to "none",
        "swipe_right_left" to "none",
        "swipe_down_right" to "none",
        "swipe_down_left" to "none",
        "swipe_up_right" to "none",
        "swipe_up_left" to "none",
        "swipe_right_down" to "none",
        "swipe_left_down" to "none",
        "swipe_right_up" to "none",
        "swipe_left_up" to "none"
    )

    fun getGestureAction(gestureKey: String): String {
        val defAct = defaultGestureActionsMap[gestureKey] ?: "none"
        return sp.getString("gesture_action_$gestureKey", defAct) ?: defAct
    }

    fun saveGestureAction(gestureKey: String?, actionId: String?) {
        if (gestureKey.isNullOrEmpty()) return
        sp.edit().putString("gesture_action_$gestureKey", actionId ?: "none").apply()
    }

    // --- Per-Track State ---
    fun getSavedTrackPosition(filePath: String?): Int {
        if (filePath.isNullOrEmpty()) return 0
        return sp.getInt("track_pos_$filePath", 0)
    }

    fun saveTrackPosition(filePath: String?, posMs: Int) {
        if (filePath.isNullOrEmpty()) return
        sp.edit().putInt("track_pos_$filePath", posMs).apply()
    }

    fun resetAllSavedTrackPositions(): Int {
        var count = 0
        runCatching {
            val edit = sp.edit()
            for (k in sp.all.keys) {
                if (k.startsWith("track_pos_")) {
                    edit.remove(k)
                    count++
                }
            }
            edit.apply()
        }
        return count
    }

    fun resetFolderTrackPositions(folderPath: String?): Int {
        if (folderPath.isNullOrEmpty()) return 0
        var count = 0
        val isVirtual = folderPath == "__ALL_AUDIO__" || folderPath == "__ALL_VIDEO__" || folderPath == "__ALL_MEDIA__"
        runCatching {
            val edit = sp.edit()
            val prefix = "track_pos_$folderPath/"
            for (k in sp.all.keys) {
                if (k.startsWith("track_pos_")) {
                    if (isVirtual) {
                        edit.remove(k)
                        count++
                    } else if (k.startsWith(prefix)) {
                        val rest = k.substring(prefix.length)
                        if (!rest.contains("/")) {
                            edit.remove(k)
                            count++
                        }
                    }
                }
            }
            edit.apply()
        }
        return count
    }

    fun getSavedTrackSpeed(filePath: String?): Float? {
        if (filePath.isNullOrEmpty() || !sp.contains("track_speed_$filePath")) return null
        return sp.getFloat("track_speed_$filePath", 1.0f)
    }

    fun saveTrackSpeed(filePath: String?, spd: Float) {
        if (filePath.isNullOrEmpty()) return
        sp.edit().putFloat("track_speed_$filePath", spd).apply()
    }

    fun getSavedTrackPitch(filePath: String?): Float? {
        if (filePath.isNullOrEmpty() || !sp.contains("track_pitch_$filePath")) return null
        return sp.getFloat("track_pitch_$filePath", 1.0f)
    }

    fun saveTrackPitch(filePath: String?, pitch: Float) {
        if (filePath.isNullOrEmpty()) return
        sp.edit().putFloat("track_pitch_$filePath", pitch).apply()
    }

    // --- EQ, Voice Changer, FX, Background Ambient ---
    private fun parseBandLevelsString(str: String?): MutableList<Int>? {
        if (str.isNullOrEmpty()) return null
        val arr = str.split(",").mapNotNull { it.trim().toIntOrNull() }.toMutableList()
        return if (arr.isEmpty()) null else arr
    }

    private fun serializeBandLevels(bands: List<Int>?): String {
        if (bands.isNullOrEmpty()) return ""
        return bands.joinToString(",")
    }

    private fun parseIdListString(str: String?): MutableSet<String> {
        val map = mutableSetOf<String>()
        if (str.isNullOrEmpty() || str == "none") return map
        for (token in str.split(",")) {
            val clean = token.trim()
            if (clean.isNotEmpty() && clean != "none") map.add(clean)
        }
        return map
    }

    private fun serializeIdMap(map: Set<String>?): String {
        if (map.isNullOrEmpty()) return "none"
        val arr = map.filter { it.isNotEmpty() && it != "none" }.sorted()
        return if (arr.isEmpty()) "none" else arr.joinToString(",")
    }

    fun isEqApplyAllEnabled(): Boolean = sp.getBoolean("eq_apply_all_enabled", false)
    fun setEqApplyAllEnabled(valBool: Boolean) {
        sp.edit().putBoolean("eq_apply_all_enabled", valBool).apply()
    }

    fun saveGlobalEqConfig(presetName: String?, bands: List<Int>?) {
        sp.edit()
            .putString("eq_global_preset", presetName ?: "Custom")
            .putString("eq_global_bands", serializeBandLevels(bands))
            .apply()
    }

    fun getGlobalEqConfig(): Pair<String, MutableList<Int>>? {
        val bands = parseBandLevelsString(sp.getString("eq_global_bands", "")) ?: return null
        val preset = sp.getString("eq_global_preset", "Custom") ?: "Custom"
        return preset to bands
    }

    fun saveTrackEqConfig(filePath: String?, presetName: String?, bands: List<Int>?) {
        if (filePath.isNullOrEmpty()) return
        sp.edit()
            .putString("eq_track_preset_$filePath", presetName ?: "Custom")
            .putString("eq_track_bands_$filePath", serializeBandLevels(bands))
            .apply()
    }

    fun getTrackEqConfig(filePath: String?): Pair<String, MutableList<Int>>? {
        if (filePath.isNullOrEmpty()) return null
        val bands = parseBandLevelsString(sp.getString("eq_track_bands_$filePath", "")) ?: return null
        val preset = sp.getString("eq_track_preset_$filePath", "Custom") ?: "Custom"
        return preset to bands
    }

    fun clearTrackEqConfig(filePath: String?) {
        if (filePath.isNullOrEmpty()) return
        sp.edit()
            .remove("eq_track_preset_$filePath")
            .remove("eq_track_bands_$filePath")
            .apply()
    }

    fun clearGlobalEqConfig() {
        sp.edit()
            .putBoolean("eq_apply_all_enabled", false)
            .remove("eq_global_preset")
            .remove("eq_global_bands")
            .apply()
    }

    fun saveGlobalEqExtras(rv: Int, ec: Int, fb: Int, dl: Int, at: Int, tm: Int, bs: Int, vr: Int) {
        sp.edit()
            .putInt("eq_global_reverb_lvl", rv)
            .putInt("eq_global_echo_lvl", ec)
            .putInt("eq_global_echo_fb", fb)
            .putInt("eq_global_echo_delay", dl)
            .putInt("eq_global_autotune_pct", at)
            .putInt("eq_global_tempo_pct", tm)
            .putInt("eq_global_bass_pct", bs)
            .putInt("eq_global_virt_pct", vr)
            .apply()
    }

    fun getGlobalEqExtras(): IntArray = intArrayOf(
        sp.getInt("eq_global_reverb_lvl", 0),
        sp.getInt("eq_global_echo_lvl", 0),
        sp.getInt("eq_global_echo_fb", 0),
        sp.getInt("eq_global_echo_delay", 0),
        sp.getInt("eq_global_autotune_pct", 0),
        sp.getInt("eq_global_tempo_pct", 0),
        sp.getInt("eq_global_bass_pct", 0),
        sp.getInt("eq_global_virt_pct", 0)
    )

    fun saveTrackEqExtras(filePath: String?, rv: Int, ec: Int, fb: Int, dl: Int, at: Int, tm: Int, bs: Int, vr: Int) {
        if (filePath.isNullOrEmpty()) return
        sp.edit()
            .putInt("eq_track_reverb_$filePath", rv)
            .putInt("eq_track_echo_$filePath", ec)
            .putInt("eq_track_echo_fb_$filePath", fb)
            .putInt("eq_track_echo_delay_$filePath", dl)
            .putInt("eq_track_autotune_$filePath", at)
            .putInt("eq_track_tempo_$filePath", tm)
            .putInt("eq_track_bass_$filePath", bs)
            .putInt("eq_track_virt_$filePath", vr)
            .apply()
    }

    fun getTrackEqExtras(filePath: String?): IntArray {
        if (filePath.isNullOrEmpty()) return IntArray(8)
        return intArrayOf(
            sp.getInt("eq_track_reverb_$filePath", 0),
            sp.getInt("eq_track_echo_$filePath", 0),
            sp.getInt("eq_track_echo_fb_$filePath", 0),
            sp.getInt("eq_track_echo_delay_$filePath", 0),
            sp.getInt("eq_track_autotune_$filePath", 0),
            sp.getInt("eq_track_tempo_$filePath", 0),
            sp.getInt("eq_track_bass_$filePath", 0),
            sp.getInt("eq_track_virt_$filePath", 0)
        )
    }

    fun isSettingsEqEnabled(): Boolean = sp.getBoolean("settings_eq_enabled", false)
    fun setSettingsEqEnabled(valBool: Boolean) {
        sp.edit().putBoolean("settings_eq_enabled", valBool).apply()
    }

    fun saveSettingsEqProfile(prof: SettingsEqProfile) {
        sp.edit()
            .putString("settings_eq_preset", prof.preset)
            .putString("settings_eq_bands", serializeBandLevels(prof.bands))
            .putInt("settings_eq_reverb", prof.reverb)
            .putInt("settings_eq_echo", prof.echo)
            .putInt("settings_eq_echo_fb", prof.echoFb)
            .putInt("settings_eq_echo_delay", prof.echoDelay)
            .putInt("settings_eq_autotune", prof.autoTune)
            .putInt("settings_eq_tempo", prof.tempo)
            .putInt("settings_eq_bass", prof.bass)
            .putInt("settings_eq_virt", prof.virt)
            .putFloat("settings_eq_speed", prof.speed)
            .putString("settings_eq_vc_id", prof.vcId)
            .putFloat("settings_eq_vc_pitch", prof.vcPitch)
            .putString("settings_eq_fx_map", serializeIdMap(prof.fxMap))
            .putString("settings_eq_bg_map", serializeIdMap(prof.bgMap))
            .putInt("settings_eq_bg_vol", prof.bgVol)
            .apply()
    }

    fun getSettingsEqProfile(): SettingsEqProfile {
        val bands = parseBandLevelsString(sp.getString("settings_eq_bands", "")) ?: mutableListOf(0, 0, 0, 0, 0)
        return SettingsEqProfile(
            preset = sp.getString("settings_eq_preset", "Normal") ?: "Normal",
            bands = bands,
            reverb = sp.getInt("settings_eq_reverb", 0),
            echo = sp.getInt("settings_eq_echo", 0),
            echoFb = sp.getInt("settings_eq_echo_fb", 0),
            echoDelay = sp.getInt("settings_eq_echo_delay", 0),
            autoTune = sp.getInt("settings_eq_autotune", 0),
            tempo = sp.getInt("settings_eq_tempo", 0),
            bass = sp.getInt("settings_eq_bass", 0),
            virt = sp.getInt("settings_eq_virt", 0),
            speed = sp.getFloat("settings_eq_speed", 1.0f),
            vcId = sp.getString("settings_eq_vc_id", "normal") ?: "normal",
            vcPitch = sp.getFloat("settings_eq_vc_pitch", 1.0f),
            fxMap = parseIdListString(sp.getString("settings_eq_fx_map", "none")),
            bgMap = parseIdListString(sp.getString("settings_eq_bg_map", "none")),
            bgVol = sp.getInt("settings_eq_bg_vol", 0)
        )
    }

    fun resetSettingsEqProfile() {
        sp.edit()
            .putBoolean("settings_eq_enabled", false)
            .remove("settings_eq_preset")
            .remove("settings_eq_bands")
            .remove("settings_eq_reverb")
            .remove("settings_eq_echo")
            .remove("settings_eq_echo_fb")
            .remove("settings_eq_echo_delay")
            .remove("settings_eq_autotune")
            .remove("settings_eq_tempo")
            .remove("settings_eq_bass")
            .remove("settings_eq_virt")
            .remove("settings_eq_speed")
            .remove("settings_eq_vc_id")
            .remove("settings_eq_vc_pitch")
            .remove("settings_eq_fx_map")
            .remove("settings_eq_bg_map")
            .remove("settings_eq_bg_vol")
            .apply()
    }

    fun saveGlobalAudioEffectsMap(fxMap: Set<String>) {
        sp.edit().putString("fx_global_id", serializeIdMap(fxMap)).apply()
    }

    fun getGlobalAudioEffectsMap(): MutableSet<String> = parseIdListString(sp.getString("fx_global_id", "none"))

    fun saveTrackAudioEffectsMap(filePath: String?, fxMap: Set<String>) {
        if (filePath.isNullOrEmpty()) return
        sp.edit().putString("fx_track_id_$filePath", serializeIdMap(fxMap)).apply()
    }

    fun getTrackAudioEffectsMap(filePath: String?): MutableSet<String> {
        if (filePath.isNullOrEmpty()) return mutableSetOf()
        return parseIdListString(sp.getString("fx_track_id_$filePath", "none"))
    }

    fun saveGlobalBgEffectsMap(bgMap: Set<String>, bgVol: Int) {
        sp.edit()
            .putString("bg_fx_global_id", serializeIdMap(bgMap))
            .putInt("bg_fx_global_vol", bgVol)
            .apply()
    }

    fun getGlobalBgEffectsMap(): Pair<MutableSet<String>, Int> =
        parseIdListString(sp.getString("bg_fx_global_id", "none")) to sp.getInt("bg_fx_global_vol", 0)

    fun saveTrackBgEffectsMap(filePath: String?, bgMap: Set<String>, bgVol: Int) {
        if (filePath.isNullOrEmpty()) return
        sp.edit()
            .putString("bg_fx_track_id_$filePath", serializeIdMap(bgMap))
            .putInt("bg_fx_track_vol_$filePath", bgVol)
            .apply()
    }

    fun getTrackBgEffectsMap(filePath: String?): Pair<MutableSet<String>, Int> {
        if (filePath.isNullOrEmpty()) return mutableSetOf<String>() to 0
        return parseIdListString(sp.getString("bg_fx_track_id_$filePath", "none")) to
            sp.getInt("bg_fx_track_vol_$filePath", 0)
    }

    fun saveGlobalVoiceChanger(vcId: String?, vcPitch: Float) {
        sp.edit()
            .putString("vc_global_id", vcId ?: "normal")
            .putFloat("vc_global_pitch", vcPitch)
            .apply()
    }

    fun getGlobalVoiceChanger(): Pair<String, Float> =
        (sp.getString("vc_global_id", "normal") ?: "normal") to sp.getFloat("vc_global_pitch", 1.0f)

    fun saveTrackVoiceChanger(filePath: String?, vcId: String?, vcPitch: Float) {
        if (filePath.isNullOrEmpty()) return
        sp.edit()
            .putString("vc_track_id_$filePath", vcId ?: "normal")
            .putFloat("vc_track_pitch_$filePath", vcPitch)
            .apply()
    }

    fun getTrackVoiceChanger(filePath: String?): Pair<String, Float> {
        if (filePath.isNullOrEmpty()) return "normal" to 1.0f
        return (sp.getString("vc_track_id_$filePath", "normal") ?: "normal") to
            sp.getFloat("vc_track_pitch_$filePath", 1.0f)
    }

    fun clearAllEqVoiceAndEffectsEverywhere() {
        val edit = sp.edit()
        edit.putBoolean("eq_apply_all_enabled", false)
        listOf(
            "eq_global_preset", "eq_global_bands", "eq_global_room_size",
            "eq_global_reverb_lvl", "eq_global_echo_lvl", "eq_global_echo_fb",
            "eq_global_echo_delay", "eq_global_autotune_pct", "eq_global_tempo_pct",
            "eq_global_bass_pct", "eq_global_virt_pct",
            "vc_global_id", "vc_global_pitch", "fx_global_id",
            "bg_fx_global_id", "bg_fx_global_vol"
        ).forEach { edit.remove(it) }

        val prefixes = listOf(
            "eq_track_preset_", "eq_track_bands_", "eq_track_room_",
            "eq_track_reverb_", "eq_track_echo_", "eq_track_autotune_",
            "eq_track_tempo_", "eq_track_bass_", "eq_track_virt_",
            "vc_track_id_", "vc_track_pitch_", "fx_track_id_",
            "bg_fx_track_", "track_pitch_"
        )
        runCatching {
            for (k in sp.all.keys) {
                if (prefixes.any { k.startsWith(it) }) edit.remove(k)
            }
        }
        edit.apply()
    }

    // --- Speed, Pitch, Seek, Ducking, Headphone, Sleep ---
    fun getDefaultSpeed(): Float = sp.getFloat("default_playback_speed", 1.0f)
    fun saveDefaultSpeed(spd: Float) {
        sp.edit().putFloat("default_playback_speed", spd).apply()
    }

    fun getDefaultPitch(): Float = sp.getFloat("default_playback_pitch", 1.0f)
    fun saveDefaultPitch(ptc: Float) {
        sp.edit().putFloat("default_playback_pitch", ptc).apply()
    }

    fun getRewindConfig(): Pair<Int, String> =
        sp.getInt("rewind_val", 10) to (sp.getString("rewind_unit", "seconds") ?: "seconds")

    fun saveRewindConfig(valInt: Int, unit: String) {
        sp.edit().putInt("rewind_val", valInt).putString("rewind_unit", unit).apply()
    }

    fun getForwardConfig(): Pair<Int, String> =
        sp.getInt("forward_val", 10) to (sp.getString("forward_unit", "seconds") ?: "seconds")

    fun saveForwardConfig(valInt: Int, unit: String) {
        sp.edit().putInt("forward_val", valInt).putString("forward_unit", unit).apply()
    }

    fun getRewindIntervalMs(): Long {
        val (v, u) = getRewindConfig()
        return if (u == "minutes") v * 60_000L else v * 1_000L
    }

    fun getForwardIntervalMs(): Long {
        val (v, u) = getForwardConfig()
        return if (u == "minutes") v * 60_000L else v * 1_000L
    }

    fun isAudioDuckingEnabled(): Boolean = sp.getBoolean("audio_ducking_enabled", true)
    fun setAudioDuckingEnabled(valBool: Boolean) {
        sp.edit().putBoolean("audio_ducking_enabled", valBool).apply()
    }

    fun isHeadphoneControlEnabled(): Boolean = sp.getBoolean("headphone_ctrl_enabled", true)
    fun setHeadphoneControlEnabled(valBool: Boolean) {
        sp.edit().putBoolean("headphone_ctrl_enabled", valBool).apply()
    }

    fun getGlobalSleepMinutes(): Int = sp.getInt("global_sleep_minutes", 0)
    fun saveGlobalSleepMinutes(mins: Int) {
        sp.edit().putInt("global_sleep_minutes", mins).apply()
    }

    fun getIgnoreShortAudioSec(): Int = sp.getInt("ignore_short_audio_sec", 0)
    fun saveIgnoreShortAudioSec(sec: Int) {
        sp.edit().putInt("ignore_short_audio_sec", sec).apply()
    }

    fun isSaveHistoryEnabled(): Boolean = sp.getBoolean("save_recent_history_enabled", true)
    fun setSaveHistoryEnabled(valBool: Boolean) {
        sp.edit().putBoolean("save_recent_history_enabled", valBool).apply()
    }

    fun getRecentHistoryLimit(): Int = sp.getInt("recent_history_limit", 5)
    fun saveRecentHistoryLimit(lim: Int) {
        sp.edit().putInt("recent_history_limit", lim).apply()
    }

    // --- Cache Management ---
    fun getCacheAutoClearMode(): String = sp.getString("cache_auto_clear_mode", "on_close") ?: "on_close"
    fun saveCacheAutoClearMode(mode: String?) {
        sp.edit().putString("cache_auto_clear_mode", mode ?: "never").apply()
    }

    private fun isSafeCacheFileName(name: String?): Boolean {
        if (name.isNullOrEmpty()) return false
        val low = name.lowercase()
        if (low.endsWith(".lua") || low.endsWith(".mp3") || low.endsWith(".mp4") ||
            low.endsWith(".m4a") || low.endsWith(".mkv") || low.endsWith(".flac") || low.endsWith(".ogg")
        ) return false
        return (low.startsWith("amp_bg_amb_") && low.endsWith(".wav")) ||
            low.endsWith(".tmp") || low.endsWith(".temp") || low.endsWith(".cache") ||
            low.startsWith("cache_") || low.startsWith("temp_")
    }

    private fun clearCacheFilesInternal(maxAgeMs: Long): Int {
        var deletedCount = 0
        val nowMs = System.currentTimeMillis()
        val dirs = mutableListOf<Pair<File, Boolean>>()
        context.cacheDir?.let { if (it.exists()) dirs.add(it to true) }
        context.externalCacheDir?.let { if (it.exists()) dirs.add(it to true) }
        val extRoot = Environment.getExternalStorageDirectory()
        if (extRoot != null && extRoot.exists()) dirs.add(extRoot to false)

        fun scanAndClean(dir: File, allFilesAreCache: Boolean, depth: Int) {
            if (!dir.exists() || !dir.isDirectory) return
            val children = dir.listFiles() ?: return
            for (f in children) {
                val nm = f.name
                if (f.isDirectory) {
                    if (allFilesAreCache) {
                        scanAndClean(f, true, depth + 1)
                        runCatching {
                            if ((f.listFiles()?.isEmpty() == true) && f.delete()) deletedCount++
                        }
                    } else if (depth <= 2) {
                        val lowNm = nm.lowercase()
                        if (lowNm == "cache" || lowNm == ".cache" || lowNm == "temp" || lowNm == ".temp") {
                            scanAndClean(f, false, depth + 1)
                        }
                    }
                } else if (f.isFile) {
                    val allowed = if (allFilesAreCache) !nm.lowercase().endsWith(".lua") else isSafeCacheFileName(nm)
                    if (allowed) {
                        val ageOk = if (maxAgeMs <= 0L) true else (nowMs - f.lastModified()) >= maxAgeMs
                        if (ageOk && runCatching { f.delete() }.getOrDefault(false)) deletedCount++
                    }
                }
            }
        }
        for ((d, allCache) in dirs) scanAndClean(d, allCache, 0)
        return deletedCount
    }

    fun getCacheSizeBytes(): Long {
        var total = 0L
        val dirs = mutableListOf<Pair<File, Boolean>>()
        context.cacheDir?.let { if (it.exists()) dirs.add(it to true) }
        context.externalCacheDir?.let { if (it.exists()) dirs.add(it to true) }
        val extRoot = Environment.getExternalStorageDirectory()
        if (extRoot != null && extRoot.exists()) dirs.add(extRoot to false)

        fun scanSize(dir: File, allFilesAreCache: Boolean, depth: Int) {
            if (!dir.exists() || !dir.isDirectory) return
            val children = dir.listFiles() ?: return
            for (f in children) {
                val nm = f.name
                if (f.isDirectory) {
                    if (allFilesAreCache) {
                        scanSize(f, true, depth + 1)
                    } else if (depth <= 2) {
                        val lowNm = nm.lowercase()
                        if (lowNm == "cache" || lowNm == ".cache" || lowNm == "temp" || lowNm == ".temp") {
                            scanSize(f, false, depth + 1)
                        }
                    }
                } else if (f.isFile) {
                    val allowed = if (allFilesAreCache) !nm.lowercase().endsWith(".lua") else isSafeCacheFileName(nm)
                    if (allowed) total += f.length()
                }
            }
        }
        for ((d, allCache) in dirs) scanSize(d, allCache, 0)
        return total
    }

    fun clearAllCacheFilesNow(): Int = clearCacheFilesInternal(0L)

    fun runAutoCacheCleanup(triggerEvent: String): Int {
        return when (getCacheAutoClearMode()) {
            "never" -> 0
            "on_close" -> if (triggerEvent == "on_close") clearCacheFilesInternal(0L) else 0
            "on_screen_off" -> if (triggerEvent == "on_screen_off") clearCacheFilesInternal(0L) else 0
            "1h" -> clearCacheFilesInternal(3600_000L)
            "24h" -> clearCacheFilesInternal(24 * 3600_000L)
            "2d" -> clearCacheFilesInternal(48 * 3600_000L)
            "7d" -> clearCacheFilesInternal(7 * 24 * 3600_000L)
            else -> 0
        }
    }

    // --- Media Extensions & Folder Scanning ---
    private val audioExts = listOf("mp3", "m4a", "aac", "wav", "ogg", "opus", "flac", "amr", "wma", "mid", "midi", "ac3", "aiff", "mka")
    private val videoExts = listOf("mp4", "mkv", "3gp", "webm", "avi", "mov", "flv", "m4v", "ts", "wmv", "mpg", "mpeg")

    fun getAllSupportedExtensions(): List<Pair<String, String>> =
        audioExts.map { it to "audio" } + videoExts.map { it to "video" }

    fun getDisabledExtensionsMap(): MutableSet<String> {
        cachedDisabledExtsMap?.let { return it }
        val str = sp.getString("disabled_media_exts", "") ?: ""
        val set = str.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toMutableSet()
        cachedDisabledExtsMap = set
        return set
    }

    fun saveDisabledExtensionsMap(map: Set<String>) {
        cachedDisabledExtsMap = map.toMutableSet()
        sp.edit().putString("disabled_media_exts", map.sorted().joinToString(",")).apply()
        clearFolderScanCache()
    }

    fun getMediaTypeByExt(fileName: String?): String? {
        if (fileName.isNullOrEmpty()) return null
        val dotIdx = fileName.lastIndexOf('.')
        if (dotIdx < 0 || dotIdx == fileName.length - 1) return null
        val ext = fileName.substring(dotIdx + 1).lowercase()
        if (getDisabledExtensionsMap().contains(ext)) return null
        return when {
            audioExts.contains(ext) -> "audio"
            videoExts.contains(ext) -> "video"
            else -> null
        }
    }

    private val scanLock = Any()

    fun scanAllDeviceMediaFolders(filterType: String = "all", forceRefresh: Boolean = false): MutableList<MediaFolderItem> {
        if (!forceRefresh) {
            cachedFolderScan[filterType]?.let { return it.toMutableList() }
        }

        synchronized(scanLock) {
            if (!forceRefresh) {
                cachedFolderScan[filterType]?.let { return it.toMutableList() }
            }

            val audioMap = linkedMapOf<String, MediaFolderItem>()
            val videoMap = linkedMapOf<String, MediaFolderItem>()
            val allMap = linkedMapOf<String, MediaFolderItem>()
            val perFolderTracks = hashMapOf<String, MutableList<TrackQueueItem>>()
            val allAudioTracks = mutableListOf<TrackQueueItem>()
            val allVideoTracks = mutableListOf<TrackQueueItem>()
            val allCombinedTracks = mutableListOf<TrackQueueItem>()

            fun addFileToMaps(path: String?, size: Long, dateAddedSec: Long, dateModSec: Long, mType: String?) {
                if (path.isNullOrEmpty() || isPathPendingDelete(path)) return
                val f = File(path)
                val parent = f.parent ?: return
                if (isPathPendingDelete(parent)) return
                val actualType = mType ?: getMediaTypeByExt(f.name) ?: return

                val lmMs = if (dateModSec > 0L) dateModSec * 1000L else dateAddedSec * 1000L
                cachedTrackMeta[path] = CachedTrackMeta(lmMs, size, actualType)
                val tItem = TrackQueueItem(f.name, path, "folder")
                perFolderTracks.getOrPut(parent) { mutableListOf() }.add(tItem)
                allCombinedTracks.add(tItem)
                if (actualType == "audio") allAudioTracks.add(tItem)
                if (actualType == "video") allVideoTracks.add(tItem)

                val sortTime = max(dateModSec, dateAddedSec)
                fun upsert(map: LinkedHashMap<String, MediaFolderItem>) {
                    val item = map.getOrPut(parent) {
                        MediaFolderItem(name = File(parent).name.ifEmpty { parent }, path = parent)
                    }
                    item.count++
                    item.totalSize += size
                    if (sortTime > item.latestTime) item.latestTime = sortTime
                }

                upsert(allMap)
                if (actualType == "audio") upsert(audioMap)
                if (actualType == "video") upsert(videoMap)
            }

            fun queryUri(uri: android.net.Uri, expectedType: String) {
                runCatching {
                    val proj = arrayOf(
                        MediaStore.MediaColumns.DATA,
                        MediaStore.MediaColumns.DATE_ADDED,
                        MediaStore.MediaColumns.DATE_MODIFIED,
                        MediaStore.MediaColumns.SIZE
                    )
                    context.contentResolver.query(uri, proj, null, null, null)?.use { c ->
                        val dataIdx = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                        val dateIdx = c.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
                        val modIdx = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                        val sizeIdx = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                        while (c.moveToNext()) {
                            val p = if (dataIdx >= 0) c.getString(dataIdx) else null
                            val d = if (dateIdx >= 0) c.getLong(dateIdx) else 0L
                            val m = if (modIdx >= 0) c.getLong(modIdx) else d
                            val s = if (sizeIdx >= 0) c.getLong(sizeIdx) else 0L
                            if (p != null) {
                                val slashIdx = p.lastIndexOf('/')
                                val fileName = if (slashIdx >= 0) p.substring(slashIdx + 1) else p
                                if (getMediaTypeByExt(fileName) == expectedType) {
                                    addFileToMaps(p, s, d, m, expectedType)
                                }
                            }
                        }
                    }
                }
            }

            queryUri(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "audio")
            queryUri(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "video")

            if (allMap.isEmpty()) {
                val skipDirs = setOf("Android", "MIUI", ".thumbnails", "cache", "temp", "logs")
                fun walkDirFast(dir: File, depth: Int) {
                    if (depth > 3 || !dir.exists() || !dir.isDirectory) return
                    val files = dir.listFiles() ?: return
                    for (f in files) {
                        val nm = f.name
                        if (nm.startsWith(".")) continue
                        if (f.isDirectory) {
                            if (!skipDirs.contains(nm)) walkDirFast(f, depth + 1)
                        } else if (f.isFile) {
                            val mt = getMediaTypeByExt(nm)
                            if (mt != null) {
                                val lmSec = f.lastModified() / 1000L
                                addFileToMaps(f.absolutePath, f.length(), lmSec, lmSec, mt)
                            }
                        }
                    }
                }
                Environment.getExternalStorageDirectory()?.let { walkDirFast(it, 0) }
            }

            cachedFolderTracks.clear()
            for ((k, v) in perFolderTracks) {
                cachedFolderTracks[k] = v
            }
            cachedFolderTracks["__ALL_AUDIO__"] = allAudioTracks
            cachedFolderTracks["__ALL_VIDEO__"] = allVideoTracks
            cachedFolderTracks["__ALL_MEDIA__"] = allCombinedTracks

            val audioList = audioMap.values.toMutableList()
            val videoList = videoMap.values.toMutableList()
            val allList = allMap.values.toMutableList()
            cachedFolderScan["audio"] = audioList
            cachedFolderScan["video"] = videoList
            cachedFolderScan["all"] = allList
            lastFolderScanAtMs = System.currentTimeMillis()

            return when (filterType) {
                "audio" -> audioList.toMutableList()
                "video" -> videoList.toMutableList()
                else -> allList.toMutableList()
            }
        }
    }

    // --- Hidden Folders ---
    fun loadHiddenFoldersMap(): MutableSet<String> {
        cachedHiddenMap?.let { return it }
        val str = sp.getString("hidden_folders_list", "") ?: ""
        val set = str.split("|").map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()
        cachedHiddenMap = set
        return set
    }

    fun saveHiddenFoldersMap(map: Set<String>) {
        cachedHiddenMap = map.toMutableSet()
        sp.edit().putString("hidden_folders_list", map.sorted().joinToString("|")).apply()
    }

    fun isFolderHidden(folderPath: String): Boolean = loadHiddenFoldersMap().contains(folderPath)
    fun setFolderHidden(folderPath: String, hidden: Boolean) {
        val m = loadHiddenFoldersMap()
        if (hidden) m.add(folderPath) else m.remove(folderPath)
        saveHiddenFoldersMap(m)
    }

    // --- Favorites & Recent History ---
    fun loadFavoritesList(): MutableList<String> {
        val str = sp.getString("favorites_list", "") ?: ""
        return str.split("|").filter { it.isNotEmpty() && !isPathPendingDelete(it) }.toMutableList()
    }

    fun saveFavoritesList(favs: List<String>) {
        sp.edit().putString("favorites_list", favs.joinToString("|")).apply()
    }

    fun loadRecentList(): MutableList<String> {
        val str = sp.getString("recent_list", "") ?: ""
        return str.split("|").filter { it.isNotEmpty() && !isPathPendingDelete(it) }.toMutableList()
    }

    fun saveRecentList(recs: List<String>) {
        sp.edit().putString("recent_list", recs.joinToString("|")).apply()
    }

    @Volatile
    private var lastCountedTrackPath: String? = null
    @Volatile
    private var lastCountedTrackAtMs = 0L

    fun incrementPlayCount(filePath: String?) {
        if (filePath.isNullOrEmpty() || filePath.startsWith("http")) return
        val now = System.currentTimeMillis()
        if (filePath == lastCountedTrackPath && now - lastCountedTrackAtMs < 3000L) return
        lastCountedTrackPath = filePath
        lastCountedTrackAtMs = now
        runCatching {
            val raw = sp.getString("play_counts_json", "{}") ?: "{}"
            val obj = org.json.JSONObject(raw)
            obj.put(filePath, obj.optInt(filePath, 0) + 1)
            sp.edit().putString("play_counts_json", obj.toString()).apply()
        }
    }

    fun getPlayCount(filePath: String?): Int {
        if (filePath.isNullOrEmpty()) return 0
        return runCatching {
            val raw = sp.getString("play_counts_json", "{}") ?: "{}"
            org.json.JSONObject(raw).optInt(filePath, 0)
        }.getOrDefault(0)
    }

    fun getRankedMostPlayedTracks(mediaType: String = "all"): List<String> {
        val ranked = mutableListOf<Pair<String, Int>>()
        runCatching {
            val raw = sp.getString("play_counts_json", "{}") ?: "{}"
            val obj = org.json.JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val p = keys.next()
                val cnt = obj.optInt(p, 0)
                if (cnt <= 0 || isPathPendingDelete(p)) continue
                val f = File(p)
                if (!f.exists() || !f.isFile) continue
                val extType = getMediaTypeByExt(f.name) ?: continue
                if (mediaType != "all" && extType != mediaType) continue
                ranked.add(p to cnt)
            }
        }
        val out = ranked.sortedByDescending { it.second }.map { it.first }.toMutableList()
        for (p in loadFavoritesList()) {
            if (p in out || isPathPendingDelete(p)) continue
            val f = File(p)
            val extType = if (f.exists() && f.isFile) getMediaTypeByExt(f.name) else null
            if (extType != null && (mediaType == "all" || extType == mediaType)) out.add(p)
        }
        for (p in loadRecentList()) {
            if (p in out || isPathPendingDelete(p)) continue
            val f = File(p)
            val extType = if (f.exists() && f.isFile) getMediaTypeByExt(f.name) else null
            if (extType != null && (mediaType == "all" || extType == mediaType)) out.add(p)
        }
        if (out.isEmpty()) {
            for (fld in scanAllDeviceMediaFolders(mediaType, false)) {
                val firstFile = File(fld.path).listFiles()?.firstOrNull { f ->
                    val ext = getMediaTypeByExt(f.name)
                    f.isFile && !isPathPendingDelete(f.absolutePath) && ext != null && (mediaType == "all" || ext == mediaType)
                }
                if (firstFile != null) {
                    out.add(firstFile.absolutePath)
                    break
                }
            }
        }
        return out
    }

    fun getMostPlayedTrack(mediaType: String = "all"): String? =
        getRankedMostPlayedTracks(mediaType).firstOrNull()

    fun getLastPlayedTrack(): String? {
        val p = sp.getString("last_played_track", null)
        return if (p.isNullOrEmpty() || isPathPendingDelete(p)) null else p
    }

    fun addRecentTrack(filePath: String?, sourceContext: String? = null, sourceFolder: String? = null) {
        if (filePath.isNullOrEmpty()) return
        incrementPlayCount(filePath)
        val edit = sp.edit()
        if (isSaveHistoryEnabled()) {
            val recs = loadRecentList()
            recs.removeAll { it == filePath }
            recs.add(0, filePath)
            val lim = getRecentHistoryLimit()
            while (recs.size > lim) recs.removeAt(recs.lastIndex)
            edit.putString("recent_list", recs.joinToString("|"))
        }
        edit.putString("last_played_track", filePath)
        edit.putBoolean("is_player_active", true)
        if (!sourceContext.isNullOrEmpty()) edit.putString("playback_source_type", sourceContext)
        if (sourceFolder != null) edit.putString("playback_source_folder", sourceFolder)
        edit.apply()
    }

    fun removeRecentTrack(filePath: String?) {
        if (filePath.isNullOrEmpty()) return
        val recs = loadRecentList()
        recs.removeAll { it == filePath }
        val edit = sp.edit()
        edit.putString("recent_list", recs.joinToString("|"))
        if (getLastPlayedTrack() == filePath) {
            edit.putString("last_played_track", recs.firstOrNull() ?: "")
        }
        edit.apply()
    }

    fun getPlaybackSource(): Pair<String, String> =
        (sp.getString("playback_source_type", "folder") ?: "folder") to
            (sp.getString("playback_source_folder", "") ?: "")

    // --- Playlists ---
    fun loadAllPlaylists(): MutableList<PlaylistData> {
        val freshSp = context.getSharedPreferences("AdvanceMediaPlayerSettings", Context.MODE_PRIVATE)
        val str = freshSp.getString("playlists_data", "") ?: ""
        val result = mutableListOf<PlaylistData>()
        for (entry in str.split(";")) {
            if (entry.isEmpty()) continue
            val colonIdx = entry.indexOf(':')
            if (colonIdx > 0) {
                val pName = entry.substring(0, colonIdx)
                val filesPart = entry.substring(colonIdx + 1)
                val files = filesPart.split(",").filter { it.isNotEmpty() && !isPathPendingDelete(it) }.toMutableList()
                result.add(PlaylistData(pName, files))
            }
        }
        return result
    }

    fun saveAllPlaylists(playlists: List<PlaylistData>) {
        val serialized = playlists.joinToString(";") { "${it.name}:${it.files.joinToString(",")}" }
        val freshSp = context.getSharedPreferences("AdvanceMediaPlayerSettings", Context.MODE_PRIVATE)
        freshSp.edit().putString("playlists_data", serialized).apply()
    }

    fun isFileInAnyPlaylist(filePath: String): Boolean =
        loadAllPlaylists().any { it.files.contains(filePath) }

    fun removeFileFromPlaylist(playlistName: String, filePath: String) {
        val pls = loadAllPlaylists()
        val target = pls.firstOrNull { it.name == playlistName } ?: return
        target.files.removeAll { it == filePath }
        saveAllPlaylists(pls)
    }

    // --- Pinned Items ---
    fun loadPinnedList(): MutableList<PinnedItem> {
        val str = sp.getString("pinned_items_list", "") ?: ""
        val items = mutableListOf<PinnedItem>()
        for (entry in str.split("|")) {
            if (entry.isEmpty()) continue
            val isFolder = entry.startsWith("folder::")
            val isFile = entry.startsWith("file::")
            if (!isFolder && !isFile) continue
            val itemPath = if (isFolder) entry.removePrefix("folder::") else entry.removePrefix("file::")
            if (isPathPendingDelete(itemPath)) continue
            if (isFolder && (itemPath == "__ALL_AUDIO__" || itemPath == "__ALL_VIDEO__")) {
                val nm = if (itemPath == "__ALL_AUDIO__") "All Audio" else "All Video"
                val filterType = if (itemPath == "__ALL_AUDIO__") "audio" else "video"
                val cnt = scanAllDeviceMediaFolders(filterType, false).sumOf { it.count }
                items.add(PinnedItem(true, itemPath, nm, cnt))
                continue
            }
            val f = File(itemPath)
            if (!f.exists()) continue
            if (isFolder) {
                val cnt = f.listFiles()?.count { it.isFile && !isPathPendingDelete(it.absolutePath) && getMediaTypeByExt(it.name) != null } ?: 0
                items.add(PinnedItem(true, itemPath, f.name, cnt))
            } else {
                items.add(PinnedItem(false, itemPath, f.name, 0))
            }
        }
        return items
    }

    fun savePinnedList(items: List<PinnedItem>) {
        val serialized = items.joinToString("|") { (if (it.isFolder) "folder::" else "file::") + it.path }
        sp.edit().putString("pinned_items_list", serialized).commit()
    }

    fun isItemPinned(path: String?): Boolean {
        if (path.isNullOrEmpty()) return false
        return loadPinnedList().any { it.path == path }
    }

    fun togglePinItem(path: String, isFolder: Boolean): Boolean {
        val items = loadPinnedList()
        val idx = items.indexOfFirst { it.path == path }
        return if (idx >= 0) {
            items.removeAt(idx)
            savePinnedList(items)
            false
        } else {
            val nm = when (path) {
                "__ALL_AUDIO__" -> "All Audio"
                "__ALL_VIDEO__" -> "All Video"
                else -> File(path).name
            }
            items.add(0, PinnedItem(isFolder, path, nm, 0))
            savePinnedList(items)
            true
        }
    }

    // --- Path Sync across Storage ---
    fun updatePathAcrossStorage(oldPath: String?, newPath: String?, isFolder: Boolean) {
        if (oldPath.isNullOrEmpty()) return
        clearFolderScanCache()

        fun remap(p: String): String? {
            if (p == oldPath) return newPath
            if (isFolder && p.startsWith("$oldPath/")) {
                return if (newPath != null) newPath + p.substring(oldPath.length) else null
            }
            return p
        }

        val recs = loadRecentList().mapNotNull { remap(it) }.distinct()
        saveRecentList(recs)

        val favs = loadFavoritesList().mapNotNull { remap(it) }.distinct()
        saveFavoritesList(favs)

        val pls = loadAllPlaylists()
        for (pl in pls) {
            val updated = pl.files.mapNotNull { remap(it) }.distinct()
            pl.files.clear()
            pl.files.addAll(updated)
        }
        saveAllPlaylists(pls)

        val pins = loadPinnedList().mapNotNull { item ->
            val np = remap(item.path) ?: return@mapNotNull null
            item.copy(path = np, name = File(np).name)
        }
        savePinnedList(pins)

        val edit = sp.edit()
        getLastPlayedTrack()?.let { lp ->
            val np = remap(lp)
            edit.putString("last_played_track", np ?: "")
        }
        sp.getString("active_playing_path", null)?.let { ap ->
            if (ap.isNotEmpty()) edit.putString("active_playing_path", remap(ap) ?: "")
        }
        sp.getString("playback_source_folder", null)?.let { sf ->
            if (sf.isNotEmpty()) edit.putString("playback_source_folder", remap(sf) ?: "")
        }

        if (!isFolder && newPath != null) {
            val oldPos = sp.getInt("track_pos_$oldPath", -1)
            if (oldPos >= 0) {
                edit.remove("track_pos_$oldPath").putInt("track_pos_$newPath", oldPos)
            }
            getTrackEqConfig(oldPath)?.let { (pr, bd) ->
                clearTrackEqConfig(oldPath)
                saveTrackEqConfig(newPath, pr, bd)
            }
        } else if (!isFolder) {
            edit.remove("track_pos_$oldPath")
            clearTrackEqConfig(oldPath)
        }
        edit.apply()
    }

    // --- Bookmarks ---
    fun getBookmarkMode(): String = sp.getString("bookmark_mode", "advance") ?: "advance"
    fun setBookmarkMode(mode: String) {
        sp.edit().putString("bookmark_mode", mode).apply()
    }

    fun isBookmarkMultiFileEnabled(): Boolean = sp.getBoolean("bookmark_multi_file_enabled", false)
    fun setBookmarkMultiFileEnabled(valBool: Boolean) {
        sp.edit().putBoolean("bookmark_multi_file_enabled", valBool).apply()
    }

    fun getBookmarksStorageDir(): File {
        val internal = File(context.filesDir, "amp_bookmarks")
        if (internal.exists() || internal.mkdirs()) return internal
        val fallback = File(Environment.getExternalStorageDirectory(), ".amp_bookmarks")
        fallback.mkdirs()
        return fallback
    }

    fun getDefaultBookmarkSaveDir(): File {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AdvanceMediaPlayer")
        dir.mkdirs()
        return dir
    }

    fun loadBookmarksList(): MutableList<BookmarkItem> {
        val raw = sp.getString("bookmarks_data_v1", "") ?: ""
        val list = mutableListOf<BookmarkItem>()
        for (line in raw.split("\n")) {
            if (line.isBlank()) continue
            val parts = line.split("|::|")
            if (parts.size >= 6) {
                list.add(
                    BookmarkItem(
                        id = parts[0],
                        name = parts[1],
                        filePath = parts[2],
                        startMs = parts[3].toLongOrNull() ?: 0L,
                        endMs = parts[4].toLongOrNull() ?: 0L,
                        createdAt = parts[5].toLongOrNull() ?: 0L,
                        clipPath = parts.getOrNull(6) ?: "",
                        kind = parts.getOrNull(7)?.takeIf { it.isNotBlank() } ?: "bookmark"
                    )
                )
            }
        }
        return list
    }

    fun saveBookmarksList(list: List<BookmarkItem>) {
        val raw = list.joinToString("\n") {
            "${it.id}|::|${it.name.replace("\n", " ")}|::|${it.filePath}|::|${it.startMs}|::|${it.endMs}|::|${it.createdAt}|::|${it.clipPath}|::|${it.kind}"
        }
        sp.edit().putString("bookmarks_data_v1", raw).apply()
    }

    fun addBookmark(name: String, filePath: String, startMs: Long, endMs: Long, clipPath: String = ""): BookmarkItem {
        val id = "${System.currentTimeMillis() / 1000}_${Random.nextInt(1000, 9999)}"
        val item = BookmarkItem(id, name, filePath, startMs, endMs, System.currentTimeMillis() / 1000L, clipPath, "bookmark")
        val list = loadBookmarksList()
        list.add(0, item)
        saveBookmarksList(list)
        return item
    }

    fun addTimestampNote(name: String, filePath: String, atMs: Long): BookmarkItem {
        val id = "note_${System.currentTimeMillis() / 1000}_${Random.nextInt(1000, 9999)}"
        val safeAt = atMs.coerceAtLeast(0L)
        val item = BookmarkItem(id, name, filePath, safeAt, safeAt, System.currentTimeMillis() / 1000L, "", "note")
        val list = loadBookmarksList()
        list.add(0, item)
        saveBookmarksList(list)
        return item
    }

    fun updateBookmarkNote(bmId: String, newName: String) {
        val list = loadBookmarksList()
        list.firstOrNull { it.id == bmId }?.let {
            it.name = newName
            saveBookmarksList(list)
        }
    }

    fun getNotesForFile(filePath: String): List<BookmarkItem> =
        loadBookmarksList()
            .filter { it.kind == "note" && it.filePath == filePath }
            .sortedBy { it.startMs }

    fun updateBookmarkClipPath(bmId: String, newClipPath: String) {
        val list = loadBookmarksList()
        list.firstOrNull { it.id == bmId }?.let {
            it.clipPath = newClipPath
            saveBookmarksList(list)
        }
    }

    fun removeBookmarkById(bmId: String) {
        val list = loadBookmarksList()
        val storageDir = getBookmarksStorageDir().absolutePath
        val target = list.firstOrNull { it.id == bmId }
        if (target != null && target.clipPath.startsWith(storageDir)) {
            runCatching { File(target.clipPath).delete() }
        }
        list.removeAll { it.id == bmId }
        saveBookmarksList(list)
    }

    fun clearAllBookmarks() {
        val list = loadBookmarksList()
        val storageDir = getBookmarksStorageDir().absolutePath
        for (bm in list) {
            if (bm.clipPath.startsWith(storageDir)) {
                runCatching { File(bm.clipPath).delete() }
            }
        }
        saveBookmarksList(emptyList())
    }

    // --- Backup, Restore & Full Reset ---
    private fun getDefaultBackupDir(): File {
        val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val dir = File(dl, "AdvanceMediaPlayer/Backups")
        if (dir.exists() || dir.mkdirs()) return dir
        val fallback = context.getExternalFilesDir("backups")
        if (fallback != null && (fallback.exists() || fallback.mkdirs())) return fallback
        dl.mkdirs()
        return dl
    }

    private fun getDefaultBackupFile(apiKeysOnly: Boolean = false): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val prefix = if (apiKeysOnly) "AdvanceMediaPlayer_APIKeys" else "AdvanceMediaPlayer_Backup"
        val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if ((dl.exists() || dl.mkdirs()) && dl.canWrite()) {
            return File(dl, "${prefix}_${stamp}.txt")
        }
        return File(getDefaultBackupDir(), "${prefix}_${stamp}.txt")
    }

    fun listBackupFiles(): List<File> {
        val seen = HashSet<String>()
        val found = mutableListOf<File>()
        val dirs = listOfNotNull(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AdvanceMediaPlayer/Backups"),
            context.getExternalFilesDir("backups")
        )
        for (dir in dirs) {
            if (!dir.exists() || !dir.isDirectory) continue
            dir.listFiles()?.forEach { f ->
                if (!f.isFile) return@forEach
                val low = f.name.lowercase(Locale.US)
                val looksLikeBackup = low.contains("advancemediaplayer") ||
                    low.contains("backup") ||
                    low.contains("apikey") ||
                    low.endsWith(".amp") ||
                    low.endsWith(".bak")
                if (looksLikeBackup) {
                    val canon = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
                    if (seen.add(canon)) found.add(f)
                }
            }
        }
        return found.sortedByDescending { it.lastModified() }
    }

    private fun isAiApiKeyPref(key: String): Boolean = key.startsWith("key_")

    private fun isTransientAiPref(key: String): Boolean {
        return key.startsWith("dead_") ||
            key.startsWith("fast_ts_") ||
            key.startsWith("models_sync_") ||
            key.startsWith("ai_day_") ||
            key.startsWith("ai_today_req_") ||
            key.startsWith("ai_total_") ||
            key.startsWith("ai_last_tok_") ||
            key.startsWith("cached_models_")
    }

    private fun encodePrefEntry(prefix: String, key: String, value: Any?): String? {
        if (value == null) return null
        val (t, raw) = when (value) {
            is Boolean -> "B" to value.toString()
            is Int -> "I" to value.toString()
            is Long -> "L" to value.toString()
            is Float -> "F" to value.toString()
            is String -> "S" to value
            else -> return null
        }
        val b64 = Base64.encodeToString(raw.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return "$prefix=$key=$t:$b64\n"
    }

    fun exportBackupData(opts: BackupOptions = BackupOptions()): Pair<Boolean, String> {
        return runCatching {
            val apiKeysOnly = opts.apiKeys && !opts.playlists && !opts.settings && !opts.favorites && !opts.pinned && !opts.hidden && !opts.aiSettings
            val outFile = getDefaultBackupFile(apiKeysOnly)
            val sb = StringBuilder()
            sb.append(if (apiKeysOnly) "# AdvanceMediaPlayer API Keys Backup\n" else "# AdvanceMediaPlayer Backup\n")
            sb.append("# Created: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}\n")
            if (opts.settings) {
                val (rwVal, rwUnit) = getRewindConfig()
                val (fwVal, fwUnit) = getForwardConfig()
                sb.append("BG_PLAY=${sp.getBoolean("bg_play_enabled", false)}\n")
                sb.append("AUTO_PLAY=${isAutoPlayEnabled()}\n")
                sb.append("SLIDE_SEEK_MODE=${getSlideSeekMode()}\n")
                sb.append("AUTO_HIDE_SEC=${getAutoHideControlsSec()}\n")
                sb.append("PLAYBACK_START=${getPlaybackStartMode()}\n")
                sb.append("REWIND_VAL=$rwVal\n")
                sb.append("REWIND_UNIT=$rwUnit\n")
                sb.append("FORWARD_VAL=$fwVal\n")
                sb.append("FORWARD_UNIT=$fwUnit\n")
                sb.append("FOLDER_END=${getFolderEndBehavior()}\n")
                sb.append("AUDIO_DUCKING=${isAudioDuckingEnabled()}\n")
                sb.append("HEADPHONE_CTRL=${isHeadphoneControlEnabled()}\n")
                sb.append("SLEEP_MINS=${getGlobalSleepMinutes()}\n")
                sb.append("KEEP_SCREEN=${isVideoKeepScreenOnEnabled()}\n")
                sb.append("MUTE_VIDEO_START=${isVideoMuteOnStartEnabled()}\n")
                sb.append("DOUBLE_BACK=${isDoubleBackPlayerCloseEnabled()}\n")
                sb.append("STARTUP_TAB=${getDefaultStartupTab()}\n")
                sb.append("FOLDER_SORT=${getSavedFolderSort()}\n")
                sb.append("FILE_SORT=${getSavedFileSort()}\n")
                sb.append("ORIENTATION=${getOrientationMode()}\n")
                sb.append("DEFAULT_SPEED=${getDefaultSpeed()}\n")
                sb.append("DEFAULT_PITCH=${getDefaultPitch()}\n")
                sb.append("GESTURE_ON=${isGestureControlsEnabled()}\n")
                sb.append("G_UP=${getGestureAction("swipe_up")}\n")
                sb.append("G_DOWN=${getGestureAction("swipe_down")}\n")
                sb.append("G_LEFT=${getGestureAction("swipe_left")}\n")
                sb.append("G_RIGHT=${getGestureAction("swipe_right")}\n")
                sb.append("G_SHAKE=${getGestureAction("shake")}\n")
                sb.append("CACHE_MODE=${getCacheAutoClearMode()}\n")
            }
            if (opts.playlists) {
                sb.append("PLAYLISTS=${sp.getString("playlists_data", "") ?: ""}\n")
            }
            if (opts.favorites) {
                sb.append("FAVORITES=${sp.getString("favorites_list", "") ?: ""}\n")
            }
            if (opts.pinned) {
                sb.append("PINNED=${sp.getString("pinned_items_list", "") ?: ""}\n")
            }
            if (opts.hidden) {
                sb.append("HIDDEN=${sp.getString("hidden_folders_list", "") ?: ""}\n")
            }
            if (opts.aiSettings || opts.apiKeys) {
                val aiSp = context.getSharedPreferences("AiAssistantToolPrefs", Context.MODE_PRIVATE)
                val all = aiSp.all
                for ((k, v) in all) {
                    if (isAiApiKeyPref(k)) {
                        if (opts.apiKeys) encodePrefEntry("AI_KEY_B64", k, v)?.let { sb.append(it) }
                    } else if (!isTransientAiPref(k)) {
                        if (opts.aiSettings) encodePrefEntry("AI_SETTING_B64", k, v)?.let { sb.append(it) }
                    }
                }
            }
            outFile.writeText(sb.toString(), Charsets.UTF_8)
            true to outFile.absolutePath
        }.getOrElse { false to (it.message ?: "Export failed") }
    }

    private fun applyPrefEntry(edit: SharedPreferences.Editor, payload: String) {
        val eqIdx = payload.indexOf('=')
        if (eqIdx <= 0) return
        val key = payload.substring(0, eqIdx)
        val rest = payload.substring(eqIdx + 1)
        val colonIdx = rest.indexOf(':')
        if (colonIdx <= 0) return
        val type = rest.substring(0, colonIdx)
        val b64 = rest.substring(colonIdx + 1)
        val raw = runCatching {
            String(Base64.decode(b64, Base64.NO_WRAP), Charsets.UTF_8)
        }.getOrNull() ?: return
        when (type) {
            "B" -> edit.putBoolean(key, raw == "true")
            "I" -> raw.toIntOrNull()?.let { edit.putInt(key, it) }
            "L" -> raw.toLongOrNull()?.let { edit.putLong(key, it) }
            "F" -> raw.toFloatOrNull()?.let { edit.putFloat(key, it) }
            "S" -> edit.putString(key, raw)
        }
    }

    private fun applyBackupText(rawText: String, opts: BackupOptions, sourceLabel: String): Pair<Boolean, String> {
        val edit = sp.edit()
        val aiSp = context.getSharedPreferences("AiAssistantToolPrefs", Context.MODE_PRIVATE)
        val aiEdit = aiSp.edit()
        var aiChanged = false
        for (line in rawText.lineSequence()) {
            if (line.isBlank() || line.startsWith("#")) continue
            val eqIdx = line.indexOf('=')
            if (eqIdx <= 0) continue
            val k = line.substring(0, eqIdx).trim()
            val v = line.substring(eqIdx + 1).trim()
            if (k == "AI_SETTING_B64") {
                if (opts.aiSettings) {
                    applyPrefEntry(aiEdit, v)
                    aiChanged = true
                }
                continue
            }
            if (k == "AI_KEY_B64") {
                if (opts.apiKeys) {
                    applyPrefEntry(aiEdit, v)
                    aiChanged = true
                }
                continue
            }
            if (opts.settings) {
                when (k) {
                    "BG_PLAY" -> edit.putBoolean("bg_play_enabled", v == "true")
                    "AUTO_PLAY" -> edit.putBoolean("auto_play_enabled", v == "true")
                    "SLIDE_SEEK_MODE" -> edit.putString("slide_seek_mode", v).putBoolean("slide_seek_enabled", v != "off")
                    "AUTO_HIDE_SEC" -> edit.putInt("video_auto_hide_sec", v.toIntOrNull() ?: 3)
                    "PLAYBACK_START" -> edit.putString("playback_start_mode", v)
                    "REWIND_VAL" -> edit.putInt("rewind_val", v.toIntOrNull() ?: 10)
                    "REWIND_UNIT" -> edit.putString("rewind_unit", v)
                    "FORWARD_VAL" -> edit.putInt("forward_val", v.toIntOrNull() ?: 10)
                    "FORWARD_UNIT" -> edit.putString("forward_unit", v)
                    "FOLDER_END" -> edit.putString("folder_end_behavior", v)
                    "AUDIO_DUCKING" -> edit.putBoolean("audio_ducking_enabled", v == "true")
                    "HEADPHONE_CTRL" -> edit.putBoolean("headphone_ctrl_enabled", v == "true")
                    "SLEEP_MINS" -> edit.putInt("global_sleep_minutes", v.toIntOrNull() ?: 0)
                    "KEEP_SCREEN" -> edit.putBoolean("video_keep_screen_on", v == "true")
                    "MUTE_VIDEO_START" -> edit.putBoolean("video_mute_on_start", v == "true")
                    "DOUBLE_BACK" -> edit.putBoolean("double_back_player_close", v == "true")
                    "STARTUP_TAB" -> edit.putString("default_startup_tab", v)
                    "FOLDER_SORT" -> edit.putString("folder_sort", v)
                    "FILE_SORT" -> edit.putString("file_sort", v)
                    "ORIENTATION" -> edit.putString("video_orientation_mode", v)
                    "DEFAULT_SPEED" -> edit.putFloat("default_playback_speed", v.toFloatOrNull() ?: 1.0f)
                    "DEFAULT_PITCH" -> edit.putFloat("default_playback_pitch", v.toFloatOrNull() ?: 1.0f)
                    "GESTURE_ON" -> edit.putBoolean("gesture_controls_enabled", v == "true")
                    "G_UP" -> edit.putString("gesture_action_swipe_up", v)
                    "G_DOWN" -> edit.putString("gesture_action_swipe_down", v)
                    "G_LEFT" -> edit.putString("gesture_action_swipe_left", v)
                    "G_RIGHT" -> edit.putString("gesture_action_swipe_right", v)
                    "G_SHAKE" -> edit.putString("gesture_action_shake", v)
                    "CACHE_MODE" -> edit.putString("cache_auto_clear_mode", v)
                }
            }
            if (opts.playlists && k == "PLAYLISTS") edit.putString("playlists_data", v)
            if (opts.favorites && k == "FAVORITES") edit.putString("favorites_list", v)
            if (opts.pinned && k == "PINNED") edit.putString("pinned_items_list", v)
            if (opts.hidden && k == "HIDDEN") edit.putString("hidden_folders_list", v)
        }
        edit.apply()
        if (aiChanged) aiEdit.apply()
        cachedHiddenMap = null
        folderSortMode = getSavedFolderSort()
        fileSortMode = getSavedFileSort()
        clearFolderScanCache()
        return true to sourceLabel
    }

    fun importBackupData(customFilePath: String? = null, opts: BackupOptions = BackupOptions()): Pair<Boolean, String> {
        return runCatching {
            val f = if (customFilePath != null) File(customFilePath) else listBackupFiles().firstOrNull()
            if (f == null || !f.exists()) return false to "Backup file not found"
            applyBackupText(f.readText(Charsets.UTF_8), opts, f.absolutePath)
        }.getOrElse { false to (it.message ?: "Restore failed") }
    }

    fun importBackupFromUri(uri: Uri, opts: BackupOptions = BackupOptions()): Pair<Boolean, String> {
        return runCatching {
            val text = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: return false to "Could not read selected file"
            applyBackupText(text, opts, uri.lastPathSegment ?: uri.toString())
        }.getOrElse { false to (it.message ?: "Restore failed") }
    }

    fun resetAllAppSettingsToDefault() {
        val edit = sp.edit()
        edit.putBoolean("bg_play_enabled", false)
            .remove("temp_session_bg_play")
            .putBoolean("auto_play_enabled", true)
            .remove("temp_session_auto_play")
            .putBoolean("fade_in_out_enabled", true)
            .putString("slide_seek_mode", "unlimited")
            .putBoolean("slide_seek_enabled", true)
            .putBoolean("double_tap_seek_enabled", true)
            .putBoolean("double_tap_play_pause_enabled", true)
            .putString("folder_end_behavior", "loop")
            .putString("playback_start_mode", "resume")
            .putString("video_orientation_mode", "system")
            .putInt("video_auto_hide_sec", 3)
            .putBoolean("video_keep_screen_on", true)
            .putBoolean("video_mute_on_start", false)
            .putInt("global_sleep_minutes", 0)
            .putInt("rewind_val", 10)
            .putString("rewind_unit", "seconds")
            .putInt("forward_val", 10)
            .putString("forward_unit", "seconds")
            .putFloat("default_playback_speed", 1.0f)
            .putFloat("default_playback_pitch", 1.0f)
            .putBoolean("audio_ducking_enabled", true)
            .putBoolean("headphone_ctrl_enabled", true)
            .putBoolean("gesture_controls_enabled", true)
            .putString("default_startup_tab", "home")
            .putBoolean("double_back_player_close", false)
            .putString("app_theme", "system")
            .putInt("ignore_short_audio_sec", 0)
            .putBoolean("save_recent_history_enabled", true)
            .putInt("recent_history_limit", 5)
            .putString("cache_auto_clear_mode", "on_close")
            .remove("disabled_media_exts")
            .remove("hidden_folders_list")
        for ((gKey, gDef) in defaultGestureActionsMap) {
            edit.putString("gesture_action_$gKey", gDef)
        }
        edit.apply()
        cachedHiddenMap = null
        cachedDisabledExtsMap = null
        resetSettingsEqProfile()
        clearAllEqVoiceAndEffectsEverywhere()
        clearFolderScanCache()
    }
}
