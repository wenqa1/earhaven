package com.earhaven.rebuild

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import com.earhaven.rebuild.audio.AudioController
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

// Activity and playback service share one lazy, process-local audio engine. No Activity
// context, playback request or active queue is restored by a cold process start.
class EarHavenApplication : Application() {
    internal val listening by lazy { ListeningModel(this) }
}

class MainActivity : ComponentActivity() {
    private val player by lazy { ListeningModel.retained(application) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AppLanguage(player.language) {
                val fallback = stringResource(R.string.local_audio)
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) player.add(uri, fallback)
                }
                EarHaven(player) {
                    try {
                        picker.launch(arrayOf("audio/*"))
                    } catch (_: ActivityNotFoundException) {
                        player.notice = R.string.error_picker
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        player.enterForeground()
    }

    override fun onStop() {
        // A rotation or a background transition can interrupt an in-progress drag.
        player.saveGlass()
        player.leaveForeground()
        super.onStop()
    }
}

internal enum class Language(val label: Int, val tag: String?) {
    System(R.string.system_language, null),
    Chinese(R.string.lang_zh, "zh-Hans"),
    English(R.string.lang_en, "en"),
}

// A scoped configuration keeps the system picker and other applications unchanged.
// The null choice always reads the current device configuration, even after a locale change.
@Composable
private fun AppLanguage(language: Language, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val localized = remember(context, configuration, language) {
        val override = Configuration(configuration)
        language.tag?.let { override.setLocale(Locale.forLanguageTag(it)) }
        context.createConfigurationContext(override)
    }
    CompositionLocalProvider(
        LocalContext provides localized,
        LocalConfiguration provides localized.resources.configuration,
        LocalLayoutDirection provides LayoutDirection.Ltr,
        content = content,
    )
}

internal data class Track(val uri: Uri, val title: String, val retained: Boolean)

internal const val EFFECT_INTERVALS = 20

private fun effectLevel(value: Float, fallback: Float): Float {
    if (!value.isFinite()) return fallback
    return (value.coerceIn(0f, 1f) * EFFECT_INTERVALS).roundToInt() / EFFECT_INTERVALS.toFloat()
}

private const val MAX_FILES = 96
private const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION

internal class ListeningModel(private val app: Application) {
    companion object {
        fun retained(application: Application): ListeningModel =
            (application as EarHavenApplication).listening
    }

    // The process owns this scope; an Activity finishing does not cancel a live session.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val resolver = app.contentResolver
    private val preferences = app.getSharedPreferences("listening", 0)
    private val favoriteStore = FavoriteStore(app)
    private var favoriteIds by mutableStateOf(emptySet<String>())
    val audio = AudioController(app)
    val tracks = mutableStateListOf<Track>()
    private val access = PlaybackAccess()
    private val inForeground get() = access.visible
    private var queue by mutableStateOf<PlaybackQueue<Uri>?>(null)
    private var generation = 0L
    private var advanceEnabled = false
    @Volatile private var interaction = 0L
    val selected: Track? get() = trackFor(queue?.current)
    val previous: Track? get() = trackFor(queue?.previous)
    val next: Track? get() = trackFor(queue?.next)
    val upcoming: List<Track> get() = queue?.upcoming?.mapNotNull(::trackFor).orEmpty()

    private fun trackFor(uri: Uri?) = tracks.firstOrNull { it.uri == uri }

    var notice by mutableStateOf<Int?>(null)
    var palette by mutableStateOf(Palette.entries.firstOrNull {
        it.name == preferences.getString("palette", null)
    } ?: Palette.Pine)
        private set
    var language by mutableStateOf(Language.entries.firstOrNull {
        it.name == preferences.getString("language", null)
    } ?: Language.System)
        private set
    var style by mutableStateOf(ThemeStyle.entries.firstOrNull {
        it.name == preferences.getString("style", null)
    } ?: ThemeStyle.Mist)
        private set
    var glass by mutableStateOf(loadGlass())
        private set
    private var savedGlass = glass

    private fun loadGlass(): GlassTuning {
        val defaults = GlassTuning()
        fun level(key: String, fallback: Float): Float {
            val stored = runCatching { preferences.getFloat(key, fallback) }.getOrDefault(fallback)
            return effectLevel(stored, fallback)
        }
        return GlassTuning(
            enabled = preferences.getBoolean("glass", defaults.enabled),
            frost = level("frost", defaults.frost),
            highlight = level("highlight", defaults.highlight),
        )
    }

    init {
        val saved = runCatching { JSONArray(preferences.getString("tracks", "[]").orEmpty()) }
            .getOrDefault(JSONArray())
        for (i in 0 until minOf(saved.length(), MAX_FILES)) {
            val row = saved.optJSONObject(i) ?: continue
            val uri = Uri.parse(row.optString("uri"))
            val title = row.optString("title")
            if (uri.scheme == ContentResolver.SCHEME_CONTENT && title.isNotBlank()) {
                tracks.add(Track(uri, title, retained = true))
            }
        }
        val savedFavorites = favoriteStore.read()
        favoriteIds = savedFavorites.intersect(tracks.map { it.uri.toString() })
        if (favoriteIds != savedFavorites) favoriteStore.write(favoriteIds)
    }

    fun isFavorite(track: Track): Boolean = track.uri.toString() in favoriteIds

    fun toggleFavorite(track: Track) {
        if (track !in tracks) return
        favoriteIds = favoriteStore.toggle(favoriteIds, track.uri.toString())
        if (track.retained) {
            saveFavorites()
        } else if (isFavorite(track)) {
            notice = R.string.favorite_session
        }
    }

    // Session-only documents can be liked in memory, but their temporary grants
    // must never be carried into a future library.
    private fun saveFavorites() {
        val retained = tracks.filter { it.retained }.map { it.uri.toString() }
        favoriteStore.write(favoriteIds.intersect(retained))
    }

    fun choose(value: Palette) {
        palette = value
        preferences.edit().putString("palette", value.name).apply()
    }

    fun choose(value: Language) {
        language = value
        preferences.edit().putString("language", value.name).apply()
    }

    fun choose(value: ThemeStyle) {
        style = value
        preferences.edit().putString("style", value.name).apply()
    }

    fun setTranslucent(enabled: Boolean) {
        glass = glass.copy(enabled = enabled)
        saveGlass()
    }

    fun previewFrost(value: Float) {
        glass = glass.copy(frost = effectLevel(value, glass.frost))
    }

    fun previewHighlight(value: Float) {
        glass = glass.copy(highlight = effectLevel(value, glass.highlight))
    }

    fun resetGlass() {
        glass = GlassTuning()
        saveGlass()
    }

    // Render changes immediately; persist one coherent snapshot per completed gesture.
    fun saveGlass() {
        if (glass == savedGlass) return
        preferences.edit()
            .putBoolean("glass", glass.enabled)
            .putFloat("frost", glass.frost)
            .putFloat("highlight", glass.highlight)
            .apply()
        savedGlass = glass
    }

    fun add(uri: Uri, fallback: String) {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
            notice = R.string.error_read
            return
        }
        if (tracks.size >= MAX_FILES && tracks.none { it.uri == uri }) {
            notice = R.string.limit
            return
        }
        // Don't let a slow document provider override a more recent playback choice.
        val importWindow = access.window
        val importEvent = ++interaction
        val importGeneration = generation
        scope.launch {
            val track = withContext(Dispatchers.IO) {
                val retained = runCatching {
                    resolver.takePersistableUriPermission(uri, READ)
                }.isSuccess
                val name = runCatching {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                }.getOrNull()?.trim()?.takeIf { it.isNotBlank() }
                Track(uri, name ?: fallback, retained)
            }
            tracks.removeAll { it.uri == uri }
            tracks.add(0, track)
            saveLibrary()
            // A picker import isn't a request to play the rest of the library.
            if (inForeground && importWindow == access.window &&
                importEvent == interaction && importGeneration == generation
            ) {
                start(track, listOf(track), toggleCurrent = false)
            }
        }
    }

    fun enterForeground() = access.enter()

    fun leaveForeground() {
        access.leave()
        if (!access.mayContinue) pausePlayback()
    }

    // Called on main after promotion, or when the service loses its foreground status.
    // A successful startForegroundService request by itself never grants this right.
    fun setBackgroundServiceActive(active: Boolean) {
        if (access.serviceActive == active) return
        access.setActive(active)
        if (!access.mayContinue) pausePlayback()
    }

    private fun requestBackground() {
        if (inForeground && !access.serviceActive) {
            // A refused request allows foreground use only. Neither success nor a late
            // confirmation is a command to restart a paused decoder.
            BackgroundPlaybackService.request(app)
        }
    }

    private fun pausePlayback() {
        interaction++
        advanceEnabled = false
        audio.pause()
    }

    private fun resumePlayback() {
        interaction++
        advanceEnabled = true
        audio.play()
    }

    // Only the already promoted service can dispatch system controls. Never start
    // one here, invent a selection, or silently reopen a failed track.
    fun systemPlay() {
        if (access.serviceActive && selected != null && !audio.state.value.error) resumePlayback()
    }

    fun systemPause() {
        if (access.serviceActive) pausePlayback()
    }

    fun systemStep(direction: Int) {
        if (access.serviceActive && !audio.state.value.error) move(direction)
    }

    fun systemSeek(positionMs: Long) {
        if (access.serviceActive && !audio.state.value.error) seek(positionMs)
    }

    /** Capture the visible order once. Search, favorites and navigation can then change freely. */
    fun start(track: Track, visible: List<Track>, toggleCurrent: Boolean = true) {
        if (!inForeground) return
        val sameTrack = selected?.uri == track.uri
        val available = tracks.mapTo(mutableSetOf()) { it.uri }
        queue = PlaybackQueue.from(visible.map { it.uri }.filter { it in available }, track.uri) ?: return
        if (sameTrack && toggleCurrent) {
            toggle()
        } else {
            openCurrent()
            requestBackground()
        }
    }

    // Editing the tail must not restart audio or invalidate the current completion callback.
    // Both manual skips and natural completion consult the latest queue via move().
    fun moveUpcoming(track: Track, direction: Int) {
        if (inForeground) queue = queue?.moveUpcoming(track.uri, direction)
    }

    fun removeUpcoming(track: Track) {
        if (inForeground) queue = queue?.removeUpcoming(track.uri)
    }

    fun step(direction: Int) {
        if (inForeground && move(direction)) requestBackground()
    }

    private fun move(direction: Int): Boolean {
        val target = queue?.step(direction) ?: return false
        if (!access.mayContinue || trackFor(target.current) == null) return false
        queue = target
        openCurrent()
        return true
    }

    fun toggle() {
        if (!inForeground || selected == null) return
        val state = audio.state.value
        if (state.isPlaying || (state.preparing && advanceEnabled)) {
            pausePlayback()
            return
        }
        if (state.error) openCurrent() else resumePlayback()
        requestBackground()
    }

    fun seek(positionMs: Long) {
        if (!access.mayContinue || selected == null) return
        interaction++
        audio.seekTo(positionMs)
    }

    private fun openCurrent() {
        val track = selected ?: return
        val request = ++generation
        advanceEnabled = true
        audio.open(track.uri, track.title) {
            // The audio worker posts only natural completions. Recheck the session and
            // user intent on main: a skip, pause, seek or backgrounding may have won.
            val event = interaction
            scope.launch {
                if (request == generation && event == interaction && advanceEnabled &&
                    access.mayContinue && selected?.uri == track.uri && !audio.state.value.error
                ) {
                    advanceEnabled = false
                    move(1)
                }
            }
        }
    }

    fun remove(track: Track) {
        if (selected?.uri == track.uri) {
            generation++
            advanceEnabled = false
            audio.stop()
        }
        queue = queue?.without(track.uri)
        tracks.removeAll { it.uri == track.uri }
        favoriteIds = favoriteIds - track.uri.toString()
        saveLibrary()
        if (track.retained) {
            runCatching { resolver.releasePersistableUriPermission(track.uri, READ) }
        }
    }

    private fun saveLibrary() {
        val rows = JSONArray()
        tracks.filter { it.retained }.forEach {
            rows.put(JSONObject().put("uri", it.uri.toString()).put("title", it.title))
        }
        preferences.edit().putString("tracks", rows.toString()).apply()
        saveFavorites()
    }
}
