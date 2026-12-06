package com.lastwave.app.ui.settings

import android.content.Context
import androidx.annotation.StringRes
import com.lastwave.app.R
import com.lastwave.app.data.local.AppLanguage
import com.lastwave.app.util.EarHavenLinks
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.BubbleChart
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FormatListBulleted
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.SwitchAccount
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.SpeakerPhone
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Categorization of different setting entry interaction types.
 */
enum class EntryType {
    ACTION,
    TOGGLE,
    SLIDER,
    THEME_SELECTOR,
    ACCENT_PICKER,
    CUSTOM,
}

/**
 * A searchable settings entry indexed for fuzzy search.
 *
 * @property id Unique stable identifier for this setting (e.g. "audio.streaming_quality")
 * @property title Primary title or original search text in the base catalog
 * @property subtitle Descriptive explanation or original search text in the base catalog
 * @property keywords List of curated keywords, synonyms, and technical terms to match against
 * @property icon The icon vector representing this setting
 * @property iconContainer Composable color provider for the icon background
 * @property iconTint Composable color provider for the icon foreground
 * @property parentTab The [SettingsTab] where this setting is located
 * @property section The parent tab section key in the base catalog or the localized label for results
 * @property titleRes String resource for the result title
 * @property subtitleRes String resource for the result subtitle, or zero for a literal address
 * @property type The interaction type of the setting
 */
data class SettingsEntry(
    val id: String,
    val title: String,
    val subtitle: String,
    val keywords: List<String>,
    val icon: ImageVector,
    val iconContainer: @Composable () -> Color,
    val iconTint: @Composable () -> Color,
    val parentTab: SettingsTab,
    val section: String,
    @StringRes val titleRes: Int,
    @StringRes val subtitleRes: Int = 0,
    val type: EntryType = EntryType.ACTION,
)

/**
 * Static registry of all searchable settings entries across all tabs.
 */
object SettingsSearchIndex {

    private val sectionResources = mapOf(
        "Audio & Playback" to R.string.settings_section_audio,
        "Output & Loudness" to R.string.settings_search_output,
        "Appearance" to R.string.settings_section_appearance,
        "Accent Color" to R.string.settings_section_accent,
        "Experimental & Features" to R.string.settings_section_experimental,
        "Canvas" to R.string.settings_canvas_enabled,
        "YouTube & Sync" to R.string.settings_section_youtube,
        "Spotify" to R.string.set_cat_spotify,
        "Recommendations" to R.string.settings_section_recommendations,
        "Session Token" to R.string.settings_search_session_token,
        "Scrobblers" to R.string.set_cat_scrobblers,
        "Home & Organization" to R.string.settings_search_home,
        "Content" to R.string.settings_section_content,
        "Imports & Addons" to R.string.settings_section_imports,
        "Storage" to R.string.settings_section_storage,
        "Backup & Restore" to R.string.settings_section_backup,
        "Data Management" to R.string.settings_section_data,
        "Language" to R.string.settings_section_language,
        "About & Community" to R.string.settings_section_about,
    )

    fun entriesFor(context: Context): List<SettingsEntry> = allEntries.map { entry ->
        val title = context.getString(entry.titleRes)
        val subtitle = if (entry.subtitleRes == 0) entry.subtitle else context.getString(entry.subtitleRes)
        val section = context.getString(sectionResources.getValue(entry.section))
        entry.copy(
            title = title,
            subtitle = subtitle,
            section = section,
            keywords = buildList {
                addAll(entry.keywords)
                if (!entry.title.equals(title, ignoreCase = true)) add(entry.title)
                if (!entry.subtitle.equals(subtitle, ignoreCase = true)) add(entry.subtitle)
                if (!entry.section.equals(section, ignoreCase = true)) add(entry.section)
            },
        )
    }

    val allEntries: List<SettingsEntry> by lazy {
        buildList {
            // ==========================================
            // TAB: AUDIO & PLAYBACK
            // ==========================================
            add(
                SettingsEntry(
                    id = "audio.wifi_streaming_quality",
                    title = "Wi-Fi Streaming Quality",
                    subtitle = "Choose audio quality while connected to Wi-Fi",
                    titleRes = R.string.earhaven_audio_quality_wifi,
                    subtitleRes = R.string.settings_search_wifi_sub,
                    keywords = listOf(
                        "quality", "bitrate", "flac", "lossless", "hires", "hi-res", "dolby", "atmos",
                        "mp3", "aac", "opus", "streaming", "audio quality", "sound quality", "192khz",
                        "24-bit", "stream", "format", "wifi", "wireless", "无线网络", "在线播放"
                    ),
                    icon = Icons.Filled.HighQuality,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Audio & Playback",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.cellular_streaming_quality",
                    title = "Cellular Streaming Quality",
                    subtitle = "Choose audio quality while using mobile data",
                    titleRes = R.string.earhaven_audio_quality_cellular,
                    subtitleRes = R.string.settings_search_cellular_sub,
                    keywords = listOf("quality", "bitrate", "streaming", "cellular", "mobile data", "data usage", "audio", "auto", "adaptive", "流量", "蜂窝网络"),
                    icon = Icons.Filled.HighQuality,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Audio & Playback",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.download_quality",
                    title = "Download Quality",
                    subtitle = "Offline download format & bitrate, Lossless FLAC or YouTube stream",
                    titleRes = R.string.settings_download_quality,
                    subtitleRes = R.string.settings_search_download_quality_sub,
                    keywords = listOf(
                        "download", "offline", "storage", "bitrate", "flac", "lossless", "cache",
                        "download quality", "save songs", "music downloads", "下载品质", "离线音质"
                    ),
                    icon = Icons.Filled.CloudDownload,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Audio & Playback",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.auto_upgrade_hi_res",
                    title = "Playback start",
                    subtitle = "Fast start, best quality first, or never upgrade",
                    titleRes = R.string.earhaven_playback_start,
                    subtitleRes = R.string.settings_search_playback_start_sub,
                    keywords = listOf(
                        "auto upgrade", "hi-res", "hires", "lossless", "flac", "opus",
                        "upgrade", "streaming", "quality", "background upgrade", "start", "direct", "best quality"
                    ),
                    icon = Icons.Filled.HighQuality,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Audio & Playback",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.bit_perfect",
                    title = "Bit-Perfect Mode",
                    subtitle = "Bypass Android mixer & DSP; stream bit-exact audio to USB DAC",
                    titleRes = R.string.settings_bit_perfect,
                    subtitleRes = R.string.settings_bit_perfect_sub,
                    keywords = listOf(
                        "bit-perfect", "bitperfect", "direct output", "bypass mixer", "dac", "usb dac",
                        "audiophile", "lossless", "exclusive", "sample rate match", "native playback",
                        "dsp bypass", "hi-res direct", "位完美", "比特直通"
                    ),
                    icon = Icons.Filled.Tune,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Audio & Playback",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.automix",
                    title = "AutoMix",
                    subtitle = "Beat-matched, key-locked seamless dual-deck mixing",
                    titleRes = R.string.settings_search_automix,
                    subtitleRes = R.string.settings_search_automix_sub,
                    keywords = listOf(
                        "autodj", "automix", "camelot", "beat match", "dj blend",
                        "transition", "crossfade", "phrase loop"
                    ),
                    icon = Icons.Filled.Bolt,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Audio & Playback",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.music_haptics",
                    title = "Music haptics",
                    subtitle = "Vibrate along with the music",
                    titleRes = R.string.earhaven_audio_haptics,
                    subtitleRes = R.string.settings_search_music_haptics_sub,
                    keywords = listOf("music haptics", "sound vibration", "rhythm", "音乐震动", "节拍振动"),
                    icon = Icons.Filled.Vibration,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Audio & Playback",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.crossfade",
                    title = "Crossfade",
                    subtitle = "Blend the end of a track smoothly into the next one",
                    titleRes = R.string.settings_crossfade,
                    subtitleRes = R.string.settings_crossfade_sub,
                    keywords = listOf(
                        "crossfade", "fade", "transition", "overlap", "gapless", "mix tracks",
                        "smooth playback", "dj fade", "交叉淡化", "歌曲过渡"
                    ),
                    icon = Icons.Filled.GraphicEq,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Audio & Playback",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.crossfade_duration",
                    title = "Crossfade Duration",
                    subtitle = "Adjust crossfade duration slider in seconds between songs",
                    titleRes = R.string.settings_search_crossfade_duration,
                    subtitleRes = R.string.settings_search_crossfade_duration_sub,
                    keywords = listOf(
                        "crossfade seconds", "crossfade duration", "fade length", "crossfade time",
                        "slider", "seconds", "transition time"
                    ),
                    icon = Icons.Filled.Timer,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Audio & Playback",
                    type = EntryType.SLIDER,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.keep_lyrics_screen_awake",
                    title = "Keep Screen Awake on Lyrics",
                    subtitle = "Prevent screen from turning off while viewing lyrics",
                    titleRes = R.string.settings_keep_lyrics_screen_awake,
                    subtitleRes = R.string.settings_keep_lyrics_screen_awake_desc,
                    keywords = listOf(
                        "keep screen awake", "keep screen on", "lyrics sleep", "screen timeout",
                        "display awake", "lyrics screen"
                    ),
                    icon = Icons.Filled.Lyrics,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Audio & Playback",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.stop_on_recents",
                    title = "Stop Playback When Swiped Away",
                    subtitle = "Stop music when LastWave is removed from Recents",
                    titleRes = R.string.settings_stop_on_recents,
                    subtitleRes = R.string.settings_stop_on_recents_on,
                    keywords = listOf(
                        "recents", "swipe", "swipe away", "stop playback", "background playback",
                        "continue playing", "task removed", "kill app", "close app"
                    ),
                    icon = Icons.Filled.StopCircle,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Audio & Playback",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.pause_on_zero_volume",
                    title = "Pause Playback at Volume 0",
                    subtitle = "Automatically pause playback when media volume reaches 0",
                    titleRes = R.string.settings_pause_on_zero_volume,
                    subtitleRes = R.string.settings_pause_on_zero_volume_desc,
                    keywords = listOf(
                        "pause", "volume", "zero volume", "mute", "silent",
                        "auto pause", "media volume", "volume 0"
                    ),
                    icon = Icons.AutoMirrored.Rounded.VolumeOff,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Audio & Playback",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.download_lyrics",
                    title = "Download Lyrics",
                    subtitle = "Save .lrc companion files & embed lyrics in downloaded tracks",
                    titleRes = R.string.settings_download_lyrics,
                    subtitleRes = R.string.settings_download_lyrics_on,
                    keywords = listOf(
                        "lyrics", "lrc", "download lyrics", "embed lyrics", "karaoke offline",
                        "save lyrics", "text", "song words"
                    ),
                    icon = Icons.Filled.Lyrics,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Audio & Playback",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.battery_optimization",
                    title = "Background Playback (Battery Optimization)",
                    subtitle = "Exempt app from device battery restrictions, sleeping apps, and Samsung Device Care",
                    titleRes = R.string.settings_battery_title,
                    subtitleRes = R.string.settings_search_battery_sub,
                    keywords = listOf(
                        "battery", "background", "sleep", "sleeping apps", "device care", "power saving",
                        "keep alive", "doze", "stop playing", "playback killed", "后台播放", "省电限制"
                    ),
                    icon = Icons.Filled.Bolt,
                    iconContainer = { MaterialTheme.colorScheme.errorContainer },
                    iconTint = { MaterialTheme.colorScheme.onErrorContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Audio & Playback",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.usb_exclusive",
                    title = "USB Exclusive Output",
                    subtitle = "Direct usbdevfs communication with external USB DACs (Android 10+)",
                    titleRes = R.string.set_usb_title,
                    subtitleRes = R.string.settings_search_usb_sub,
                    keywords = listOf(
                        "usb", "dac", "exclusive", "usb exclusive", "usbdevfs", "external dac",
                        "hardware volume", "headphone amp", "dongle dac"
                    ),
                    icon = Icons.Filled.Usb,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Output & Loudness",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.internal_direct",
                    title = "Internal direct output",
                    subtitle = "Bypass the Android mixer on the speaker / jack without a USB DAC",
                    titleRes = R.string.settings_internal_direct,
                    subtitleRes = R.string.settings_search_internal_direct_sub,
                    keywords = listOf(
                        "direct", "mixer", "bypass", "hires direct", "uapp", "aaudio", "mmap",
                        "exclusive", "sortie directe", "interne", "contourner", "speaker", "jack",
                    ),
                    icon = Icons.Filled.SpeakerPhone,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Output & Loudness",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.force_software_volume",
                    title = "Software volume (USB DAC)",
                    subtitle = "Scale volume in the app instead of the DAC's hardware volume",
                    titleRes = R.string.settings_force_sw_volume,
                    subtitleRes = R.string.settings_search_software_volume_sub,
                    keywords = listOf(
                        "volume", "software volume", "hardware volume", "dac", "logiciel", "matériel",
                    ),
                    icon = Icons.Filled.VolumeUp,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Output & Loudness",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.loudness_normalization",
                    title = "Loudness Normalization",
                    subtitle = "ReplayGain volume leveling: Track (-14 LUFS), Album dynamics, or Off",
                    titleRes = R.string.set_loud_title,
                    subtitleRes = R.string.settings_search_loudness_sub,
                    keywords = listOf(
                        "loudness", "normalization", "volume", "replaygain", "lufs", "track volume",
                        "leveling", "equal volume", "album loudness", "gain"
                    ),
                    icon = Icons.Filled.VolumeUp,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Output & Loudness",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.autoeq",
                    title = "AutoEQ",
                    subtitle = "Headphone correction from the AutoEQ database, parametric EQ, per-device profiles",
                    titleRes = R.string.autoeq_title,
                    subtitleRes = R.string.settings_search_autoeq_sub,
                    keywords = listOf(
                        "autoeq", "auto eq", "headphone", "casque", "iem", "harman", "parametric",
                        "peq", "correction", "oratory1990", "crinacle", "target",
                    ),
                    icon = Icons.Filled.GraphicEq,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Output & Loudness",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.show_autoeq_in_volume_panel",
                    title = "Show AutoEQ in volume panel",
                    subtitle = "Show AutoEQ and Parametric EQ shortcuts in Now Playing audio controls",
                    titleRes = R.string.settings_search_volume_panel_eq,
                    subtitleRes = R.string.settings_search_volume_panel_eq_sub,
                    keywords = listOf("autoeq", "parametric eq", "now playing", "volume panel", "均衡器快捷入口", "播放页均衡器"),
                    icon = Icons.Filled.GraphicEq,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Output & Loudness",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.equalizer",
                    title = "Equalizer",
                    subtitle = "Shape sound across 15 frequency bands with custom curves and presets",
                    titleRes = R.string.settings_equalizer,
                    subtitleRes = R.string.settings_equalizer_sub,
                    keywords = listOf(
                        "equalizer", "eq", "15-band", "presets", "bass", "treble", "midrange",
                        "bass boost", "sound profile", "frequencies", "audio shape"
                    ),
                    icon = Icons.Filled.GraphicEq,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Output & Loudness",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.system_audio_effects",
                    title = "System Audio Effects",
                    subtitle = "Allow external equalizers (Dolby Atmos, Wavelet) to process playback",
                    titleRes = R.string.set_sys_fx_title,
                    subtitleRes = R.string.set_sys_fx_off,
                    keywords = listOf(
                        "system audio effects", "wavelet", "dolby system", "external eq", "audio fx",
                        "dsp apps", "system equalizer", "sound enhancer"
                    ),
                    icon = Icons.Filled.VolumeUp,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Output & Loudness",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "audio.studio_clarity",
                    title = "Studio Master Clarity",
                    subtitle = "Crystal-clear open sound, airy detail, and deep clean stereo separation",
                    titleRes = R.string.settings_studio_clarity,
                    subtitleRes = R.string.settings_studio_clarity_on,
                    keywords = listOf(
                        "clarity", "studio master", "master clarity", "separation", "detail", "crisp",
                        "highs", "vocal clarity", "soundstage", "dsp clarity"
                    ),
                    icon = Icons.Filled.Waves,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.AUDIO,
                    section = "Output & Loudness",
                    type = EntryType.TOGGLE,
                )
            )

            // ==========================================
            // TAB: APPEARANCE & VISUALS
            // ==========================================
            add(
                SettingsEntry(
                    id = "appearance.theme_mode",
                    title = "Theme Mode",
                    subtitle = "Select System default, Light theme, or Dark theme",
                    titleRes = R.string.settings_theme_mode,
                    subtitleRes = R.string.settings_theme_mode_sub,
                    keywords = listOf(
                        "theme", "dark mode", "light mode", "system theme", "night mode", "day mode",
                        "appearance", "color scheme", "style"
                    ),
                    icon = Icons.Filled.Contrast,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Appearance",
                    type = EntryType.THEME_SELECTOR,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.app_icon",
                    title = "App Icon",
                    subtitle = "Choose your home screen & in-app logo",
                    titleRes = R.string.settings_section_app_icon,
                    subtitleRes = R.string.settings_app_icon_sub,
                    keywords = listOf(
                        "app icon", "logo", "desktop logo", "white logo", "black logo", "launcher", "icon", "theme"
                    ),
                    icon = Icons.Filled.Apps,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Appearance",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.lastwave_theme",
                    title = "LastWave Signature Theme",
                    subtitle = "Bespoke logo palette with Electric Lime and Obsidian Teal",
                    titleRes = R.string.settings_lastwave_theme,
                    subtitleRes = R.string.settings_lastwave_theme_sub,
                    keywords = listOf(
                        "lastwave theme", "brand theme", "special theme", "logo theme", "lime",
                        "teal", "obsidian", "electric lime", "iconic theme", "brand colors"
                    ),
                    icon = Icons.Filled.AutoAwesome,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Appearance",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.amoled",
                    title = "Pure Black AMOLED",
                    subtitle = "Pitch black surfaces for OLED and AMOLED screens to save battery",
                    titleRes = R.string.settings_amoled,
                    subtitleRes = R.string.settings_amoled_sub,
                    keywords = listOf(
                        "amoled", "oled", "pure black", "pitch black", "true black", "battery saver",
                        "dark mode", "contrast"
                    ),
                    icon = Icons.Filled.Contrast,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Appearance",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.legacy_colors",
                    title = "Use Legacy Colours",
                    subtitle = "Use authentic Material You background and surface tones instead of deep obsidian surfaces",
                    titleRes = R.string.settings_legacy_colors,
                    subtitleRes = R.string.settings_legacy_colors_sub,
                    keywords = listOf(
                        "legacy colors", "legacy colours", "material you background", "base colour", "original background",
                        "bright background", "solid background", "monet"
                    ),
                    icon = Icons.Filled.Palette,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Appearance",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.legacy_track_menu",
                    title = "Use Classic Song Menu",
                    subtitle = "Use the classic card-based song options menu instead of the redesigned sheet",
                    titleRes = R.string.settings_legacy_track_menu,
                    subtitleRes = R.string.settings_legacy_track_menu_sub,
                    keywords = listOf(
                        "classic song menu", "legacy track menu", "old song menu", "3 dots menu", "context menu", "track menu"
                    ),
                    icon = Icons.Filled.MoreVert,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Appearance",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.dynamic_color",
                    title = "Dynamic Color (Material You)",
                    subtitle = "Match UI accent colors to wallpaper and system palette",
                    titleRes = R.string.settings_dynamic_color,
                    subtitleRes = R.string.settings_dynamic_color_sub,
                    keywords = listOf(
                        "dynamic color", "material you", "monet", "wallpaper color", "system colors",
                        "adaptive color", "android 12 color"
                    ),
                    icon = Icons.Filled.Palette,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Appearance",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.liquid_glass",
                    title = "Liquid Glass",
                    subtitle = "Dynamic translucent frosted glass backgrounds and blur effects",
                    titleRes = R.string.settings_liquid_glass,
                    subtitleRes = R.string.settings_liquid_glass_sub,
                    keywords = listOf(
                        "liquid glass", "glassmorphism", "blur", "frosted glass", "translucent",
                        "acrylic", "transparency", "visual effect", "毛玻璃", "半透明", "玻璃效果"
                    ),
                    icon = Icons.Filled.BubbleChart,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Appearance",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.md3_nav_bar",
                    title = "Material 3 Navigation Bar",
                    subtitle = "Compact floating dock with a label beside the selected icon",
                    titleRes = R.string.settings_md3_nav_bar,
                    subtitleRes = R.string.settings_md3_nav_bar_sub,
                    keywords = listOf(
                        "md3", "material 3", "navigation bar", "bottom bar", "nav bar",
                        "dock", "floating dock", "full width nav"
                    ),
                    icon = Icons.Filled.Apps,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Appearance",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.hide_nav_tabs",
                    title = "Hide navigation tabs",
                    subtitle = "Hide the bottom navigation tabs and use swipe gestures",
                    titleRes = R.string.settings_hide_nav_tabs,
                    subtitleRes = R.string.settings_hide_nav_tabs_sub,
                    keywords = listOf("hide tabs", "bottom navigation", "swipe gestures", "隐藏底栏", "手势切换"),
                    icon = Icons.Filled.VisibilityOff,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Appearance",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.collapsing_nav_bar",
                    title = "Collapsing navigation bar",
                    subtitle = "Shrink the navigation bar when scrolling",
                    titleRes = R.string.settings_collapsing_nav_bar,
                    subtitleRes = R.string.settings_collapsing_nav_bar_sub,
                    keywords = listOf("collapse tabs", "bottom navigation", "scroll", "收起底栏", "迷你播放器"),
                    icon = Icons.Filled.Dashboard,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Appearance",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.dynamic_now_playing",
                    title = "Dynamic Now Playing Screen",
                    subtitle = "Adaptive color background on the now playing screen driven by album art",
                    titleRes = R.string.settings_dynamic_now_playing,
                    subtitleRes = R.string.settings_dynamic_now_playing_sub,
                    keywords = listOf(
                        "dynamic now playing", "player screen", "adaptive background", "album art color",
                        "gradient player", "now playing theme", "cover art color"
                    ),
                    icon = Icons.Filled.Album,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Appearance",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.app_font",
                    title = "App Font",
                    subtitle = "Toggle between system font and custom typography",
                    titleRes = R.string.settings_app_font,
                    subtitleRes = R.string.settings_app_font_sub,
                    keywords = listOf(
                        "font", "typeface", "typography", "text style", "custom font", "app font",
                        "lettering", "outfit font"
                    ),
                    icon = Icons.Filled.TextFields,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Appearance",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.ui_haptics",
                    title = "Haptic Feedback",
                    subtitle = "Vibrate on taps, buttons, toggles and gestures",
                    titleRes = R.string.settings_ui_haptics,
                    subtitleRes = R.string.settings_ui_haptics_sub,
                    keywords = listOf(
                        "haptic", "haptics", "vibration", "vibrate", "touch feedback",
                        "tap feedback", "buzz", "tactile"
                    ),
                    icon = Icons.Filled.Vibration,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Appearance",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.home_sections",
                    title = "Home Screen Sections",
                    subtitle = "Reorder, show, or hide sections displayed on your Home screen",
                    titleRes = R.string.settings_home_sections,
                    subtitleRes = R.string.home_sections_desc,
                    keywords = listOf(
                        "home", "home sections", "feed", "customize home", "reorder home",
                        "layout", "hide sections", "shelves", "front page"
                    ),
                    icon = Icons.Filled.Dashboard,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Appearance",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.accent_preset",
                    title = "Accent Color & Palette",
                    subtitle = "Pick presets, monochrome palette, or custom color wheel",
                    titleRes = R.string.settings_section_accent,
                    subtitleRes = R.string.settings_search_accent_sub,
                    keywords = listOf(
                        "accent", "color", "palette", "monochrome", "color wheel", "hex",
                        "custom color", "theme color", "tint"
                    ),
                    icon = Icons.Filled.Palette,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Accent Color",
                    type = EntryType.ACCENT_PICKER,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.lyrics_animation",
                    title = "Lyrics Animation Style",
                    subtitle = "Karaoke glow, sliding, fade, bounce, or Modern full-screen UI",
                    titleRes = R.string.settings_lyrics_animation,
                    subtitleRes = R.string.settings_search_lyrics_animation_sub,
                    keywords = listOf(
                        "lyrics animation", "karaoke", "lyrics style", "modern lyrics", "lyrics ui",
                        "smooth scroll", "glow lyrics", "lyrics presentation"
                    ),
                    icon = Icons.Filled.Lyrics,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Experimental & Features",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.word_by_word_lyrics",
                    title = "Word-by-word lyrics",
                    subtitle = "Switch between word-by-word and line-by-line lyrics",
                    titleRes = R.string.set_lyrics_wbw,
                    subtitleRes = R.string.settings_search_word_by_word_sub,
                    keywords = listOf("word by word", "lyrics", "lrc", "karaoke", "逐字歌词", "逐句歌词"),
                    icon = Icons.Filled.Lyrics,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Experimental & Features",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.wavy_seekbar",
                    title = "Seekbar Style",
                    subtitle = "Choose between Default, Wavy, and Waveform slider styles",
                    titleRes = R.string.settings_seekbar_style,
                    subtitleRes = R.string.settings_search_seekbar_sub,
                    keywords = listOf(
                        "wavy seekbar", "wave slider", "progress bar", "fluid seekbar", "waveform",
                        "scrubber", "timeline", "squiggly line", "slider style", "seekbar style"
                    ),
                    icon = Icons.Filled.Waves,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Experimental & Features",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.music_video",
                    title = "Music Video",
                    subtitle = "Watch exact-sync music video of currently playing song in player menu",
                    titleRes = R.string.settings_music_video,
                    subtitleRes = R.string.settings_music_video_on,
                    keywords = listOf(
                        "video", "music video", "watch video", "mv", "synced video", "youtube video",
                        "fullscreen video", "exact ms sync", "now playing video"
                    ),
                    icon = Icons.Filled.SmartDisplay,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Experimental & Features",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.button_now_playing",
                    title = "Floating Now Playing button",
                    subtitle = "Show a floating player button in place of the bottom mini player",
                    titleRes = R.string.settings_search_floating_player,
                    subtitleRes = R.string.settings_search_floating_player_sub,
                    keywords = listOf("floating player", "now playing", "mini player", "悬浮按钮", "迷你播放器"),
                    icon = Icons.Filled.PlayCircle,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Experimental & Features",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.rotating_background",
                    title = "Rotating Background",
                    subtitle = "Animate fluid rotating artwork in player and lyrics view (disable for static background)",
                    titleRes = R.string.settings_rotating_background,
                    subtitleRes = R.string.settings_rotating_background_on,
                    keywords = listOf(
                        "rotating background", "rotating artwork", "fluid background", "static background",
                        "disable rotation", "android 11", "spinning artwork", "player background",
                        "lyrics background", "album rotation", "static artwork"
                    ),
                    icon = Icons.Filled.RestartAlt,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Experimental & Features",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.lyrics_rotating_background",
                    title = "Lyrics Background Motion",
                    subtitle = "Animate fluid rotating artwork in lyrics view (disable for static background)",
                    titleRes = R.string.settings_lyrics_rotating_background,
                    subtitleRes = R.string.settings_lyrics_rotating_background_on,
                    keywords = listOf(
                        "lyrics background motion", "lyrics rotating background", "lyrics fluid background",
                        "lyrics motion", "lyrics background"
                    ),
                    icon = Icons.Filled.RestartAlt,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Experimental & Features",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.fluid_beat_sync",
                    title = "Beat-Synced Fluid Motion",
                    subtitle = "Fluid artwork pulses and swirls in sync with musical beats",
                    titleRes = R.string.settings_fluid_beat_sync,
                    subtitleRes = R.string.settings_fluid_beat_sync_on,
                    keywords = listOf(
                        "beat synced fluid motion", "beat sync", "fluid motion", "beat pulse",
                        "fluid beat", "audio reactive", "fluid animation", "per beat",
                        "beat animation", "kick pulse", "music beat"
                    ),
                    icon = Icons.Filled.Waves,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Experimental & Features",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.lyrics_provider",
                    title = "Lyrics Provider",
                    subtitle = "Choose preferred synced lyrics provider (LRCLIB, Musixmatch, etc.)",
                    titleRes = R.string.settings_lyrics_provider,
                    subtitleRes = R.string.settings_lyrics_provider_desc,
                    keywords = listOf(
                        "lyrics provider", "lrclib", "musixmatch", "synced lyrics source",
                        "lyrics engine", "lyrics fetcher"
                    ),
                    icon = Icons.Filled.Lyrics,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Experimental & Features",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.lyrics_offset",
                    title = "Lyrics Sync Offset",
                    subtitle = "Adjust timing offset in milliseconds to match lyrics with vocals",
                    titleRes = R.string.set_lyrics_offset_title,
                    subtitleRes = R.string.settings_search_lyrics_offset_sub,
                    keywords = listOf(
                        "lyrics offset", "lyrics sync", "delay lyrics", "early lyrics", "ms offset",
                        "timing", "sync adjustment", "vocals match"
                    ),
                    icon = Icons.Filled.Timer,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Experimental & Features",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.lyrics_size",
                    title = "Lyrics Text Size",
                    subtitle = "Scale and resize lyrics font size across the player and full-screen views",
                    titleRes = R.string.set_lyrics_size_title,
                    subtitleRes = R.string.settings_search_lyrics_size_sub,
                    keywords = listOf(
                        "lyrics size", "lyrics font size", "font size", "text size", "resize lyrics",
                        "bigger lyrics", "smaller lyrics", "lyrics scale", "lyrics zoom", "歌词字号", "歌词字体"
                    ),
                    icon = Icons.Filled.FormatSize,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Experimental & Features",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.lyrics_autohide",
                    title = "Hide Lyrics Buttons",
                    subtitle = "Idle time before the floating lyrics buttons fade out (2-10 s or Never)",
                    titleRes = R.string.set_lyrics_autohide_title,
                    subtitleRes = R.string.set_lyrics_autohide_desc,
                    keywords = listOf(
                        "hide lyrics buttons", "auto hide", "idle", "fade out", "lyrics controls",
                        "font size button", "fullscreen button", "never", "seconds", "timeout"
                    ),
                    icon = Icons.Filled.VisibilityOff,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Experimental & Features",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.translation_language",
                    title = "Translation Language",
                    subtitle = "Language the lyrics translate button turns songs into (blank follows the app language)",
                    titleRes = R.string.set_translation_language_title,
                    subtitleRes = R.string.set_translation_language_desc,
                    keywords = listOf(
                        "translation language", "translate lyrics", "lyrics language", "romanization",
                        "romanize", "language of lyrics", "translate to", "lyrics translate"
                    ),
                    icon = Icons.Filled.Translate,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Experimental & Features",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.canvas_enabled",
                    title = "Canvas Video Backgrounds",
                    subtitle = "Looping visual canvas videos during playback like Spotify Canvas",
                    titleRes = R.string.settings_canvas_enabled,
                    subtitleRes = R.string.settings_canvas_enabled_sub,
                    keywords = listOf(
                        "canvas", "video", "looping video", "spotify canvas", "video background",
                        "visualizer", "moving artwork"
                    ),
                    icon = Icons.Filled.SmartDisplay,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Canvas",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.canvas_full_bleed",
                    title = "Canvas Full Bleed",
                    subtitle = "Expand canvas video to fill entire screen behind controls",
                    titleRes = R.string.settings_canvas_full_bleed,
                    subtitleRes = R.string.settings_canvas_full_bleed_sub,
                    keywords = listOf(
                        "canvas full bleed", "full screen canvas", "edge to edge", "immersion",
                        "canvas size", "fit screen"
                    ),
                    icon = Icons.Filled.Visibility,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Canvas",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.canvas_gradient_blur",
                    title = "Gradient Blur on Canvas",
                    subtitle = "Blend canvas bottom into ambient background gradients",
                    titleRes = R.string.settings_canvas_gradient_blur,
                    subtitleRes = R.string.settings_canvas_gradient_blur_sub,
                    keywords = listOf(
                        "canvas gradient blur", "canvas blur", "gradient blur", "hero canvas",
                        "ambient blur", "canvas edge to edge"
                    ),
                    icon = Icons.Filled.AutoAwesome,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Canvas",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "appearance.canvas_cellular",
                    title = "Canvas on Cellular Data",
                    subtitle = "Allow canvas video streaming over mobile and cellular networks",
                    titleRes = R.string.settings_canvas_cellular,
                    subtitleRes = R.string.settings_canvas_cellular_sub,
                    keywords = listOf(
                        "canvas cellular", "mobile data", "canvas data saver", "lte", "5g",
                        "stream canvas mobile", "data usage"
                    ),
                    icon = Icons.Filled.CloudDownload,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.APPEARANCE,
                    section = "Canvas",
                    type = EntryType.TOGGLE,
                )
            )

            // ==========================================
            // TAB: YOUTUBE & SYNC
            // ==========================================
            add(
                SettingsEntry(
                    id = "youtube.account",
                    title = "YouTube Account Connection",
                    subtitle = "Connect or manage your Google / YouTube Music account",
                    titleRes = R.string.settings_connect_yt,
                    subtitleRes = R.string.settings_connect_yt_sub,
                    keywords = listOf(
                        "youtube", "google account", "yt music", "login", "sign in", "oauth",
                        "connect youtube", "disconnect youtube", "account"
                    ),
                    icon = Icons.Filled.CloudSync,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.YOUTUBE,
                    section = "YouTube & Sync",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "youtube.sync",
                    title = "24/7 Library Sync",
                    subtitle = "Keep playlists and favorites continuously synced with YouTube Music",
                    titleRes = R.string.settings_yt_sync,
                    subtitleRes = R.string.settings_search_youtube_sync_sub,
                    keywords = listOf(
                        "youtube sync", "library sync", "cloud sync", "auto sync", "mirror playlists",
                        "24/7 sync", "background sync", "sync interval"
                    ),
                    icon = Icons.Filled.CloudSync,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.YOUTUBE,
                    section = "YouTube & Sync",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "youtube.channel",
                    title = "YouTube Channel",
                    subtitle = "Switch between personal and brand channels linked to your account",
                    titleRes = R.string.set_yt_channel_row,
                    subtitleRes = R.string.set_yt_channel_sub,
                    keywords = listOf(
                        "youtube channel", "brand account", "channel selector", "switch channel",
                        "yt profile", "sub channel"
                    ),
                    icon = Icons.Filled.SwitchAccount,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.YOUTUBE,
                    section = "YouTube & Sync",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "youtube.select_playlists",
                    title = "Select Playlists to Sync",
                    subtitle = "Choose specific playlists to mirror with your YouTube Music account",
                    titleRes = R.string.settings_select_playlists,
                    subtitleRes = R.string.settings_search_youtube_select_sub,
                    keywords = listOf(
                        "sync playlists", "playlist selection", "choose playlists", "mirror playlists",
                        "synced playlists", "filter sync"
                    ),
                    icon = Icons.Filled.FormatListBulleted,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.YOUTUBE,
                    section = "YouTube & Sync",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "youtube.shown_playlists",
                    title = "Show / Hide Account Playlists",
                    subtitle = "Control which playlists from your YouTube account appear in LastWave",
                    titleRes = R.string.settings_yt_shown,
                    subtitleRes = R.string.settings_search_youtube_shown_sub,
                    keywords = listOf(
                        "show playlists", "hide playlists", "visibility", "account playlists",
                        "library visibility", "filter playlists"
                    ),
                    icon = Icons.Filled.Visibility,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.YOUTUBE,
                    section = "YouTube & Sync",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "youtube.import",
                    title = "Import from YouTube Music",
                    subtitle = "Search, browse, or paste playlist links & IDs to import into library",
                    titleRes = R.string.set_import_yt,
                    subtitleRes = R.string.set_import_yt_sub,
                    keywords = listOf(
                        "import youtube", "import playlist", "paste link", "yt import", "copy playlist",
                        "transfer youtube", "make local"
                    ),
                    icon = Icons.Filled.QueueMusic,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.YOUTUBE,
                    section = "YouTube & Sync",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "youtube.history",
                    title = "YouTube Music Listening History",
                    subtitle = "Record plays and scrobbles in your official YouTube Music history",
                    titleRes = R.string.settings_yt_history,
                    subtitleRes = R.string.settings_search_youtube_history_sub,
                    keywords = listOf(
                        "youtube history", "watch history", "yt history sync", "scrobble to youtube",
                        "listening history", "sync plays"
                    ),
                    icon = Icons.Filled.History,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.YOUTUBE,
                    section = "YouTube & Sync",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "spotify.account",
                    title = "Connect Spotify Account",
                    subtitle = "Sign in to enable official Spotify Canvas video loops & library sync",
                    titleRes = R.string.settings_search_spotify_account,
                    subtitleRes = R.string.settings_search_spotify_account_sub,
                    keywords = listOf(
                        "spotify", "spotify account", "connect spotify", "sp_dc", "spotify login",
                        "canvas login", "disconnect spotify", "logout spotify", "sign out"
                    ),
                    icon = Icons.Filled.PlayCircle,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.primary },
                    parentTab = SettingsTab.SPOTIFY,
                    section = "Spotify",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "spotify.import",
                    title = "Your Spotify Playlists",
                    subtitle = "Import your Spotify playlists and Liked Songs into this app's library",
                    titleRes = R.string.settings_search_spotify_import,
                    subtitleRes = R.string.settings_search_spotify_import_sub,
                    keywords = listOf(
                        "spotify playlist", "import playlist", "my playlists", "liked songs",
                        "spotify library", "import from spotify"
                    ),
                    icon = Icons.Filled.QueueMusic,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.SPOTIFY,
                    section = "Spotify",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "spotify.canvas",
                    title = "Spotify Canvas (Looping background videos)",
                    subtitle = "Fetch and play Spotify's looping visual videos in background",
                    titleRes = R.string.settings_search_spotify_canvas,
                    subtitleRes = R.string.settings_search_spotify_canvas_sub,
                    keywords = listOf(
                        "spotify canvas", "canvas", "video loop", "looping video", "moving background"
                    ),
                    icon = Icons.Filled.SmartDisplay,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.SPOTIFY,
                    section = "Spotify",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "spotify.prefer_canvas",
                    title = "Prefer Spotify Canvas",
                    subtitle = "Ask Spotify first, before Apple Music, Tidal and community artwork",
                    titleRes = R.string.settings_search_spotify_prefer_canvas,
                    subtitleRes = R.string.settings_search_spotify_prefer_canvas_requires_connection_sub,
                    keywords = listOf(
                        "spotify canvas", "prefer", "priority", "first", "apple music", "tidal"
                    ),
                    icon = Icons.Filled.AutoAwesome,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.SPOTIFY,
                    section = "Spotify",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "spotify.live_playlists",
                    title = "Live sync playlists",
                    subtitle = "Show Spotify playlists and Liked Songs in your library",
                    titleRes = R.string.settings_spotify_live_playlists_title,
                    subtitleRes = R.string.settings_search_spotify_live_playlists_sub,
                    keywords = listOf("spotify", "sync", "liked songs", "实时同步", "同步歌单", "已点赞"),
                    icon = Icons.Filled.CloudSync,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.SPOTIFY,
                    section = "Spotify",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "spotify.recommendations",
                    title = "Recommendation provider",
                    subtitle = "Seed recommendations from YouTube Music or Spotify",
                    titleRes = R.string.settings_recommendations_title,
                    subtitleRes = R.string.settings_search_recommendations_sub,
                    keywords = listOf(
                        "recommendation", "recommendations", "algorithm", "provider", "radio",
                        "discover", "mix", "mixes", "spotify recommendations", "youtube recommendations"
                    ),
                    icon = Icons.Filled.AutoAwesome,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.SPOTIFY,
                    section = "Recommendations",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "spotify.token",
                    title = "Import sp_dc token",
                    subtitle = "Paste a session cookie from your browser instead of signing in here",
                    titleRes = R.string.settings_search_spotify_token,
                    subtitleRes = R.string.settings_search_spotify_token_sub,
                    keywords = listOf(
                        "sp_dc", "cookie", "token", "paste", "import", "session", "spotify login"
                    ),
                    icon = Icons.Filled.Key,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.SPOTIFY,
                    section = "Session Token",
                    type = EntryType.ACTION,
                )
            )

            // ==========================================
            // TAB: SCROBBLERS
            // ==========================================
            for ((id, name, description, terms) in listOf(
                listOf("listenbrainz.connect", "ListenBrainz", "Connect with your user token; optional compatible server", "listenbrainz token maloja koito self-hosted"),
                listOf("librefm.connect", "Libre.fm", "Connect with your username and password; optional GNU FM server", "librefm libre.fm gnu fm password self-hosted"),
            )) {
                add(
                    SettingsEntry(
                        id = id,
                        title = "$name Account Connection",
                        subtitle = description,
                        titleRes = if (name == "ListenBrainz") R.string.settings_search_listenbrainz else R.string.settings_search_librefm,
                        subtitleRes = if (name == "ListenBrainz") R.string.set_scrobbler_lb_desc else R.string.set_scrobbler_lf_desc,
                        keywords = terms.split(" ") + listOf("scrobblers", "scrobble", "scrobbling", "connect", "login"),
                        icon = Icons.Filled.Album,
                        iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                        iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                        parentTab = SettingsTab.SCROBBLERS,
                        section = "Scrobblers",
                        type = EntryType.ACTION,
                    )
                )
            }
            add(
                SettingsEntry(
                    id = "lastfm.connect",
                    title = "Last.fm Account Connection",
                    subtitle = "Connect Last.fm account for global scrobbling, loved tracks, and listening stats",
                    titleRes = R.string.set_lfm_connect,
                    subtitleRes = R.string.settings_search_lastfm_sub,
                    keywords = listOf(
                        "lastfm", "last.fm", "scrobble", "scrobbling", "login lastfm", "connect lastfm",
                        "auth", "stats", "loved tracks", "profile"
                    ),
                    icon = Icons.Filled.Album,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.SCROBBLERS,
                    section = "Scrobblers",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "lastfm.api_credentials",
                    title = "Last.fm Custom API Credentials",
                    subtitle = "Configure custom Last.fm API key and secret to bypass shared rate limits",
                    titleRes = R.string.settings_search_lastfm_credentials,
                    subtitleRes = R.string.settings_search_lastfm_credentials_sub,
                    keywords = listOf(
                        "lastfm api key", "custom api", "api secret", "developer key", "credentials",
                        "rate limit", "last.fm token"
                    ),
                    icon = Icons.Filled.Code,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.SCROBBLERS,
                    section = "Scrobblers",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "discord.presence",
                    title = "Discord Rich Presence",
                    subtitle = "Show the playing track, quality and cover on your Discord profile",
                    titleRes = R.string.set_discord_title,
                    subtitleRes = R.string.set_discord_on,
                    keywords = listOf(
                        "discord", "rich presence", "discord rpc", "now playing discord",
                        "discord status", "listening to", "presence", "show what im playing"
                    ),
                    icon = Icons.Filled.Public,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.SCROBBLERS,
                    section = "Scrobblers",
                    type = EntryType.TOGGLE,
                )
            )

            // ==========================================
            // TAB: NOTIFICATION SCROBBLER
            // ==========================================


            // ==========================================
            // TAB: LIBRARY & CONTENT
            // ==========================================
            add(
                SettingsEntry(
                    id = "library.home_sections",
                    title = "Home Layout & Sections",
                    subtitle = "Configure visible feeds, shelves, and quick access on the Home tab",
                    titleRes = R.string.settings_home_sections,
                    subtitleRes = R.string.home_sections_desc,
                    keywords = listOf(
                        "home layout", "home sections", "feed", "organize home", "shelves",
                        "customize library", "home screen layout"
                    ),
                    icon = Icons.Filled.Dashboard,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.LIBRARY,
                    section = "Home & Organization",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "library.excluded_songs",
                    title = "Recommendation Exclusions",
                    subtitle = "Manage songs excluded from recommendations and smart mixes",
                    titleRes = R.string.settings_excluded_songs,
                    subtitleRes = R.string.settings_search_excluded_sub,
                    keywords = listOf(
                        "excluded songs", "recommendations", "blocked tracks", "hidden songs",
                        "don't recommend", "exclude from mixes", "reset exclusions"
                    ),
                    icon = Icons.Filled.RestartAlt,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.LIBRARY,
                    section = "Home & Organization",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "library.podcasts",
                    title = "Podcasts",
                    subtitle = "Show or hide podcast shelves, show pages and episode search",
                    titleRes = R.string.settings_podcasts,
                    subtitleRes = R.string.settings_podcasts_sub_on,
                    keywords = listOf(
                        "podcast", "podcasts", "shows", "episodes", "hide podcasts",
                        "youtube music podcasts", "episode search"
                    ),
                    icon = Icons.Filled.Mic,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.LIBRARY,
                    section = "Content",
                    type = EntryType.TOGGLE,
                )
            )
            add(
                SettingsEntry(
                    id = "library.import_yt",
                    title = "Import from YouTube Music",
                    subtitle = "Search, browse, or paste playlist links & IDs to import into library",
                    titleRes = R.string.set_import_yt,
                    subtitleRes = R.string.set_import_yt_sub,
                    keywords = listOf(
                        "import youtube", "import playlist", "yt music import", "paste playlist url",
                        "transfer youtube playlists"
                    ),
                    icon = Icons.Filled.QueueMusic,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.LIBRARY,
                    section = "Imports & Addons",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "library.import_external",
                    title = "Import from Spotify / Apple Music",
                    subtitle = "Paste a public playlist URL from Spotify or Apple Music to transfer tracks",
                    titleRes = R.string.set_import_spotify,
                    subtitleRes = R.string.set_import_spotify_sub,
                    keywords = listOf(
                        "import spotify", "import apple music", "transfer playlist", "spotify to lastwave",
                        "apple to lastwave", "playlist converter", "public link"
                    ),
                    icon = Icons.Filled.QueueMusic,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.LIBRARY,
                    section = "Imports & Addons",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "library.import_file",
                    title = "Import Playlists from File (CSV / M3U)",
                    subtitle = "Import playlist files, CSV listening logs, or M3U/M3U8 playlists from storage",
                    titleRes = R.string.settings_import_file,
                    subtitleRes = R.string.settings_import_file_sub,
                    keywords = listOf(
                        "import file", "csv", "m3u", "m3u8", "import local", "playlist file",
                        "local file import", "open playlist"
                    ),
                    icon = Icons.Filled.FileDownload,
                    iconContainer = { MaterialTheme.colorScheme.tertiaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onTertiaryContainer },
                    parentTab = SettingsTab.LIBRARY,
                    section = "Imports & Addons",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "library.modules",
                    title = "Extensions & Modules",
                    subtitle = "Browse and configure modular plugins and extra features",
                    titleRes = R.string.settings_modules_title,
                    subtitleRes = R.string.settings_modules_sub,
                    keywords = listOf(
                        "modules", "extensions", "plugins", "addons", "modularity", "extra features"
                    ),
                    icon = Icons.Filled.Extension,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.LIBRARY,
                    section = "Imports & Addons",
                    type = EntryType.ACTION,
                )
            )

            // ==========================================
            // TAB: DATA & STORAGE
            // ==========================================
            add(
                SettingsEntry(
                    id = "storage.media",
                    title = "Storage",
                    subtitle = "View cached media and manage offline music",
                    titleRes = R.string.settings_storage_title,
                    subtitleRes = R.string.settings_storage_sub,
                    keywords = listOf("storage", "cache", "offline music", "本地缓存", "存储占用", "清理缓存", "离线音乐"),
                    icon = Icons.Filled.Dashboard,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.DATA_BACKUP,
                    section = "Storage",
                )
            )
            add(
                SettingsEntry(
                    id = "storage.webdav",
                    title = "WebDAV",
                    subtitle = "Connect to a NAS or other WebDAV server",
                    titleRes = R.string.webdav_title,
                    subtitleRes = R.string.webdav_settings_description,
                    keywords = listOf("webdav", "nas", "network storage", "飞牛", "网盘", "网络存储"),
                    icon = Icons.Filled.CloudSync,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.DATA_BACKUP,
                    section = "Storage",
                )
            )
            add(
                SettingsEntry(
                    id = "storage.fn_music",
                    title = "fnOS Music",
                    subtitle = "Connect to fnOS Music and play account playlists",
                    titleRes = R.string.fn_music_title,
                    subtitleRes = R.string.fn_music_settings_description,
                    keywords = listOf("fnos", "fn music", "fin music", "nas", "飞牛", "飞牛音乐", "网络曲库"),
                    icon = Icons.Filled.Album,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.DATA_BACKUP,
                    section = "Storage",
                )
            )
            add(
                SettingsEntry(
                    id = "backup.create",
                    title = "Backup Settings & Playlists",
                    subtitle = "Export your local playlists, credentials, and app preferences to a JSON file",
                    titleRes = R.string.settings_backup,
                    subtitleRes = R.string.settings_search_backup_sub,
                    keywords = listOf(
                        "backup", "export data", "save backup", "export json", "backup playlists",
                        "backup settings", "save configuration", "导出备份", "备份歌单"
                    ),
                    icon = Icons.Filled.Backup,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.DATA_BACKUP,
                    section = "Backup & Restore",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "backup.restore",
                    title = "Restore from Backup",
                    subtitle = "Import a previously saved LastWave backup file to restore settings & playlists",
                    titleRes = R.string.settings_restore,
                    subtitleRes = R.string.settings_restore_sub,
                    keywords = listOf(
                        "restore", "import backup", "recover data", "load backup", "restore playlists",
                        "restore settings", "json restore"
                    ),
                    icon = Icons.Filled.CloudDownload,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.DATA_BACKUP,
                    section = "Backup & Restore",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "backup.clear_all",
                    title = "Reset App & Clear All Data",
                    subtitle = "Remove credentials, playlists, cached audio, and reset all preferences",
                    titleRes = R.string.settings_clear_all,
                    subtitleRes = R.string.settings_clear_all_sub,
                    keywords = listOf(
                        "clear all", "reset", "erase", "wipe data", "delete everything", "factory reset",
                        "danger", "remove data", "clear cache"
                    ),
                    icon = Icons.Filled.Delete,
                    iconContainer = { MaterialTheme.colorScheme.errorContainer },
                    iconTint = { MaterialTheme.colorScheme.onErrorContainer },
                    parentTab = SettingsTab.DATA_BACKUP,
                    section = "Data Management",
                    type = EntryType.ACTION,
                )
            )

            // ==========================================
            // TAB: ABOUT & SYSTEM
            // ==========================================
            if (AppLanguage.SELECTABLE.size > 1) {
                add(
                    SettingsEntry(
                        id = "about.language",
                        title = "App Language",
                        subtitle = "Follow device language or select English or Simplified Chinese",
                        titleRes = R.string.settings_language_title,
                        subtitleRes = R.string.settings_search_app_language_sub,
                        keywords = listOf(
                            "language", "locale", "translation", "english", "chinese",
                            "change language", "应用语言", "跟随系统", "简体中文", "英文"
                        ),
                        icon = Icons.Filled.Language,
                        iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                        iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                        parentTab = SettingsTab.ABOUT,
                        section = "Language",
                        type = EntryType.ACTION,
                    )
                )
            }
            add(
                SettingsEntry(
                    id = "about.earhaven_releases",
                    title = "EarHaven releases",
                    subtitle = "Version history and downloads",
                    titleRes = R.string.earhaven_releases,
                    subtitleRes = R.string.earhaven_releases_sub,
                    keywords = listOf("静听", "版本", "更新", "下载"),
                    icon = Icons.Filled.Refresh,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.ABOUT,
                    section = "About & Community",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "about.earhaven_feedback",
                    title = "Report an issue",
                    subtitle = "Bugs and feature requests on GitHub",
                    titleRes = R.string.earhaven_feedback,
                    subtitleRes = R.string.earhaven_feedback_sub,
                    keywords = listOf("静听", "反馈", "问题", "建议"),
                    icon = Icons.AutoMirrored.Filled.Send,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.ABOUT,
                    section = "About & Community",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "about.more_apps",
                    title = "More Apps from Clash Projects",
                    subtitle = "Discover projects from the upstream LastWave team",
                    titleRes = R.string.settings_more_from_us,
                    subtitleRes = R.string.settings_search_more_apps_sub,
                    keywords = listOf(
                        "more apps", "material you app", "other apps", "clash projects", "developer"
                    ),
                    icon = Icons.Filled.AutoAwesome,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.ABOUT,
                    section = "About & Community",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "about.diagnostics",
                    title = "Export Diagnostics & Logs",
                    subtitle = "Export diagnostic report, crash logs, and hardware device info",
                    titleRes = R.string.settings_diagnostics,
                    subtitleRes = R.string.settings_search_diagnostics_sub,
                    keywords = listOf(
                        "diagnostics", "logs", "crash logs", "debug info", "report issue", "bug report",
                        "troubleshooting", "system info"
                    ),
                    icon = Icons.Filled.Code,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.ABOUT,
                    section = "About & Community",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "about.check_updates",
                    title = "Check for updates",
                    subtitle = "Find new releases and release notes",
                    titleRes = R.string.earhaven_update_check,
                    subtitleRes = R.string.settings_search_updates_sub,
                    keywords = listOf(
                        "update", "check updates", "new version", "github releases", "changelog",
                        "download update", "latest release", "upgrade"
                    ),
                    icon = Icons.Filled.CloudDownload,
                    iconContainer = { MaterialTheme.colorScheme.primaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onPrimaryContainer },
                    parentTab = SettingsTab.ABOUT,
                    section = "About & Community",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "about.source_code",
                    title = "Source code",
                    subtitle = EarHavenLinks.REPOSITORY.removePrefix("https://"),
                    titleRes = R.string.settings_source_code,
                    keywords = listOf(
                        "source code", "github", "open source", "repository", "gpl", "license",
                        "contribute", "git"
                    ),
                    icon = Icons.Filled.Code,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.ABOUT,
                    section = "About & Community",
                    type = EntryType.ACTION,
                )
            )
            add(
                SettingsEntry(
                    id = "about.desktop_app",
                    title = "Download Desktop App",
                    subtitle = "github.com/Clash-Projects/LastWave-Desktop",
                    titleRes = R.string.settings_desktop_app,
                    keywords = listOf(
                        "desktop", "pc", "windows", "mac", "linux", "electron", "github", "clash-projects",
                        "download"
                    ),
                    icon = Icons.Filled.Download,
                    iconContainer = { MaterialTheme.colorScheme.secondaryContainer },
                    iconTint = { MaterialTheme.colorScheme.onSecondaryContainer },
                    parentTab = SettingsTab.ABOUT,
                    section = "About & Community",
                    type = EntryType.ACTION,
                )
            )
        }
    }
}
