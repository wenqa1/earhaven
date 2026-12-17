package com.earhaven.rebuild

import kotlin.random.Random

import android.app.Activity
import android.app.Application
import android.app.LocaleManager
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import com.earhaven.rebuild.audio.loadEmbeddedTags
import com.earhaven.rebuild.audio.AudioController
import com.earhaven.rebuild.audio.AudioState
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Activity and playback service share one lazy, process-local audio engine. No Activity
// context, playback request or active queue is restored by a cold process start.
class EarHavenApplication : Application() {
    internal val listening by lazy { ListeningModel(this) }
}

class MainActivity : ComponentActivity() {
    private val player by lazy { ListeningModel.retained(application) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Titles, lyrics and artwork appear outside video dialogs too. Redact only the
        // system task thumbnail for this Activity's lifetime, not foreground screenshots.
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        enableEdgeToEdge()
        setContent {
            AppLanguage(player.language) {
                val fallback = stringResource(R.string.local_audio)
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                    player.addSelection(uris, fallback)
                }
                val folder = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                    if (result.resultCode == Activity.RESULT_OK) {
                        result.data?.let { data ->
                            data.data?.let { tree -> player.previewFolder(tree, data.flags, fallback) }
                        }
                    }
                }
                EarHaven(player, pickFolder = {
                    try {
                        folder.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
                        ))
                    } catch (_: ActivityNotFoundException) {
                        player.notice = R.string.folder_unavailable
                    }
                }) pick@{
                    if (player.importProgress != null || player.folderCommitting) {
                        player.notice = R.string.import_busy
                        return@pick
                    }
                    player.libraryNotice?.let { blocking ->
                        player.notice = blocking
                        return@pick
                    }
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
        player.syncAppLanguage()
        player.enterForeground()
    }

    override fun onPause() {
        player.localVideo?.pause()
        super.onPause()
    }

    override fun onDestroy() {
        if (isFinishing) player.dismissLocalVideo()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        player.syncAppLanguage()
    }

    override fun onStop() {
        // A rotation or a background transition can interrupt an in-progress drag.
        player.saveGlass()
        player.saveAppVolume()
        player.leaveForeground()
        super.onStop()
    }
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
        val resourcesContext = context.createConfigurationContext(override)
        // Translate resources without removing the Activity from the ContextWrapper chain:
        // Compose discovers the file chooser, Back and window owners through that chain.
        object : ContextWrapper(context) {
            override fun getResources(): Resources = resourcesContext.resources
            override fun getAssets(): AssetManager = resourcesContext.assets
            override fun getTheme(): Resources.Theme = resourcesContext.theme
        }
    }
    CompositionLocalProvider(
        LocalContext provides localized,
        LocalConfiguration provides localized.resources.configuration,
        LocalLayoutDirection provides LayoutDirection.Ltr,
        content = content,
    )
}

internal data class Track(
    val id: LocalTrackId, val uri: Uri, val title: String, val retained: Boolean,
    val source: LocalAudioSource = LocalAudioSource.Direct(uri.toString()),
    val readGrant: String = uri.toString(),
) {
    val isLocalVideo: Boolean get() = (source as? LocalAudioSource.Direct)?.video != null
    val sourceLabel: Int get() = when {
        isLocalVideo -> R.string.video_title
        retained -> R.string.local_audio
        else -> R.string.temporary
    }
}
internal data class LocalPlaylistMember(val trackId: LocalTrackId, val track: Track?)

internal const val EFFECT_INTERVALS = 20

private fun effectLevel(value: Float, fallback: Float): Float {
    if (!value.isFinite()) return fallback
    return (value.coerceIn(0f, 1f) * EFFECT_INTERVALS).roundToInt() / EFFECT_INTERVALS.toFloat()
}

private const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION
private const val APP_VOLUME_KEY = "app-volume"

internal class ListeningModel(private val app: Application) {
    companion object {
        fun retained(application: Application): ListeningModel =
            (application as EarHavenApplication).listening
    }

    // The process owns this scope; an Activity finishing does not cancel a live session.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val resolver = app.contentResolver
    private val preferences = app.getSharedPreferences("listening", 0)
    private val library = LocalLibraryStore(app.getSharedPreferences("local-library", 0), preferences)
    private val libraryWrites = Mutex()
    private var treeLeases = emptyList<LocalTreeLease>()
    internal data class FolderReview(val tree: Uri, val flags: Int, val preview: FolderPreview)
    var folderReview by mutableStateOf<FolderReview?>(null)
        private set
    var folderScanning by mutableStateOf(false)
        private set
    var folderCommitting by mutableStateOf(false)
        private set
    private var folderPreviewJob: Job? = null

    private val lyricsStore = LocalLyricsStore(File(app.noBackupFilesDir, "lyrics-v1"))
    private var lyricsEditEpoch = 0L

    private val checkpointStore = LocalPlaybackCheckpointStore(app.getSharedPreferences("local-playback", 0))
    private data class CheckpointWrite(val value: LocalPlaybackCheckpoint?)
    private val checkpointWrites = Channel<CheckpointWrite>(Channel.CONFLATED)
    private val checkpointThrottle = LocalCheckpointThrottle()
    private var selectedByUser = false
    private var resumePendingGeneration: Long? = null
    private var parkedCheckpoint: LocalPlaybackCheckpoint? = null
    private var parkedCheckpointIds = emptySet<LocalTrackId>()
    var checkpointOffer by mutableStateOf<LocalPlaybackCheckpoint?>(null)
        private set
    var stagedCheckpoint by mutableStateOf<LocalPlaybackCheckpoint?>(null)
        private set
    var checkingCheckpoint by mutableStateOf(false)
        private set
    var checkpointIssue by mutableStateOf<Int?>(null)
        private set

    private val tagsPreferences = app.getSharedPreferences("local-user-tags", 0)
    private val userTagStore = LocalUserTagStore(
        { tagsPreferences.getString(LOCAL_USER_TAGS_KEY, null) },
        { encoded -> tagsPreferences.edit().putString(LOCAL_USER_TAGS_KEY, encoded).commit() },
    )
    var userTagSnapshot by mutableStateOf<LocalTagSnapshot?>(null)
        private set
    var userTagsLoading by mutableStateOf(false)
        private set
    var userTagsUnavailable by mutableStateOf(false)
        private set

    private val playlistStore = LocalPlaylistStore(app.getSharedPreferences("local-playlists", 0))
    private var playlistLoading by mutableStateOf(true)
    private var playlistBlocked by mutableStateOf(false)
    var playlists by mutableStateOf(emptyList<LocalPlaylist>())
        private set
    val playlistNotice: Int? get() = when {
        playlistLoading -> R.string.loading
        playlistBlocked -> R.string.playlists_cannot_open
        else -> null
    }

    private var libraryLoading by mutableStateOf(true)
    private var libraryBlocked by mutableStateOf(false)
    val libraryNotice: Int? get() = when {
        libraryLoading -> R.string.loading
        libraryBlocked -> R.string.error_library_storage
        else -> null
    }
    private var favoriteIds by mutableStateOf(emptySet<LocalTrackId>())
    private val gain = ListeningGain(try {
        preferences.getInt(APP_VOLUME_KEY, 100)
    } catch (_: ClassCastException) {
        0
    })
    var appVolume by mutableStateOf(gain.percent)
        private set
    private var savedVolume = appVolume
    val audio = AudioController(app, gain)

    fun previewAppVolume(fraction: Float) {
        if (!gain.preview(fraction)) return
        appVolume = gain.percent
        audio.refreshGain()
        localVideo?.engine?.refreshGain()
    }

    fun saveAppVolume() {
        if (appVolume == savedVolume) return
        preferences.edit().putInt(APP_VOLUME_KEY, appVolume).apply()
        savedVolume = appVolume
    }

    // One ephemeral, foreground-only video. Keep the audio queue parked, not replaced.
    var localVideo by mutableStateOf<LocalVideoClip?>(null)
        private set

    fun showLocalVideo(uri: Uri) {
        if (localVideo != null) return
        if (!validLocalAudioReference(uri.toString())) {
            notice = R.string.video_unavailable
            return
        }
        pausePlayback() // invalidates pending imports/EOF even when the decoder is still preparing
        localVideo = LocalVideoClip(uri, (sleepTimer as? SleepTimerPlan.Countdown)?.deadlineMs, gain)
    }

    fun dismissLocalVideo() {
        localVideo?.dismiss()
        localVideo = null
    }

    val tracks = mutableStateListOf<Track>()
    private val access = PlaybackAccess()
    private val inForeground get() = access.visible
    private var queue by mutableStateOf<PlaybackQueue<LocalTrackId>?>(null)
    var playbackMode by mutableStateOf(PlaybackMode.InOrder)
        private set
    private var sourceQueueOrder: List<LocalTrackId>? = null
    private var generation = 0L
    private var queueDecoder: QueueDecoderBinding<LocalTrackId>? = null
    private var advanceEnabled = false
    var sleepTimer by mutableStateOf<SleepTimerPlan?>(null)
        private set
    private var sleepWake: Job? = null
    private var sleepRemoteBlocked = false
    @Volatile private var interaction = 0L
    val selected: Track? get() = trackFor(queue?.current)
    private val manualPlaybackMode: PlaybackMode get() =
        (sleepTimer as? SleepTimerPlan.FinishQueue)?.timer?.manualMode(queue, playbackMode) ?: playbackMode
    val previous: Track? get() = trackFor(queue?.manualNeighbor(-1, manualPlaybackMode))
    val next: Track? get() = trackFor(queue?.manualNeighbor(1, manualPlaybackMode))
    val upcoming: List<Track> get() = queue?.upcoming?.mapNotNull(::trackFor).orEmpty()

    private fun trackFor(id: LocalTrackId?) = tracks.firstOrNull { it.id == id }

    private val tagsById = mutableStateMapOf<LocalTrackId, LocalTrackTags?>()
    var metadataRevision by mutableStateOf(0)
        private set

    fun tagsFor(track: Track): LocalTrackTags? = tagsById[track.id]
    fun displayTitle(track: Track): String = audioDisplayTitle(track.title, tagsFor(track))
    fun hasPendingTags(rows: List<Track>): Boolean = rows.any { !tagsById.containsKey(it.id) }

    // Only the visible app library/selection calls this. Cache missing tags for the session.
    suspend fun enrichTags(rows: List<Track>, revision: Int) {
        for (track in rows) {
            if (revision != metadataRevision) return
            if (tagsById.containsKey(track.id) || trackFor(track.id) !== track) continue
            val tags = loadEmbeddedTags(app, track.uri)
            if (revision != metadataRevision) return
            if (trackFor(track.id) === track) tagsById[track.id] = tags
        }
    }

    private fun forgetTags(id: LocalTrackId) {
        tagsById.remove(id)
        metadataRevision++
    }

    var notice by mutableStateOf<Int?>(null)
    var importProgress by mutableStateOf<LocalImportProgress?>(null)
        private set
    var stoppingImport by mutableStateOf(false)
        private set
    private var requestedImportStop = false

    fun stopImport() {
        if (importProgress == null) return
        requestedImportStop = true
        stoppingImport = true
    }

    var importReport by mutableStateOf<LocalImportReport?>(null)
        private set

    private var importSerial = 0
    var importAnnouncement by mutableStateOf<Int?>(null)
        private set

    fun consumeImportAnnouncement(id: Int) {
        if (importAnnouncement == id) importAnnouncement = null
    }

    fun clearImportReport() { importReport = null }
    var palette by mutableStateOf(Palette.entries.firstOrNull {
        it.name == preferences.getString("palette", null)
    } ?: Palette.Pine)
        private set
    var language by mutableStateOf(Language.restore(preferences.getString("language", null)))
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
        scope.launch {
            val saved = withContext(Dispatchers.IO) { checkpointStore.read() }
            if (!selectedByUser && selected == null) checkpointOffer = saved
            for (request in checkpointWrites) {
                if (!withContext(Dispatchers.IO) { checkpointStore.save(request.value) } && request.value == null) {
                    checkpointIssue = R.string.resume_storage
                }
            }
        }
        scope.launch {
            var previous = AudioState()
            audio.state.collect { state ->
                retargetQueueSleep(state)
                if (state.generation == generation && state.generation == resumePendingGeneration) {
                    if (state.error || state.resumeRejected) {
                        resumePendingGeneration = null
                        checkpointIssue = if (state.resumeRejected) R.string.resume_changed else R.string.resume_unavailable
                    } else if (state.isPlaying) {
                        resumePendingGeneration = null
                        checkpointOffer = null
                        requestBackground()
                    }
                }
                captureCheckpoint(state, force = previous.generation == state.generation && previous.isPlaying && !state.isPlaying)
                previous = state
            }
        }
    }

    init {
        scope.launch {
            val loaded = withContext(Dispatchers.IO) { playlistStore.read() }
            if (loaded == null) playlistBlocked = true else playlists = loaded
            playlistLoading = false
        }
    }

    init {
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                library.read()?.let { saved ->
                    runCatching {
                        val rows = saved.tracks.map { materialize(it, saved) }
                        saved to rows
                    }.getOrNull()
                }
            }
            if (loaded == null) {
                libraryBlocked = true
            } else {
                val (saved, rows) = loaded
                tracks.addAll(rows)
                favoriteIds = saved.favorites
                treeLeases = saved.trees
            }
            libraryLoading = false
        }
    }

    fun isFavorite(track: Track): Boolean = track.id in favoriteIds

    fun toggleFavorite(track: Track) {
        scope.launch {
            libraryWrites.withLock {
                if (!allowLibraryEdit()) return@withLock
                val current = trackFor(track.id) ?: return@withLock
                val next = if (isFavorite(current)) favoriteIds - current.id else favoriteIds + current.id
                if (current.retained && !persistLibrary(tracks, next)) return@withLock
                favoriteIds = next
                if (!current.retained && current.id in next) notice = R.string.favorite_session
            }
        }
    }

    private fun allowLibraryEdit(): Boolean {
        val blocked = libraryNotice ?: return true
        notice = blocked
        return false
    }

    private fun materialize(reference: LocalTrackReference, catalog: LocalLibrarySnapshot): Track {
        val grant = checkNotNull(catalog.requiredReadGrant(reference.source))
        val uri = when (val source = reference.source) {
            is LocalAudioSource.Direct -> Uri.parse(source.uri)
            is LocalAudioSource.TreeChild -> DocumentsContract.buildDocumentUriUsingTree(Uri.parse(grant), source.documentId)
        }
        return Track(reference.id, uri, reference.title, true, reference.source, grant)
    }

    private fun diskCatalog(
        rows: List<Track>, favorites: Set<LocalTrackId>, availableTrees: List<LocalTreeLease> = treeLeases,
    ): LocalLibrarySnapshot {
        val refs = rows.filter { it.retained }.map { LocalTrackReference(it.id, it.source, it.title) }
        val roots = refs.mapNotNull { (it.source as? LocalAudioSource.TreeChild)?.leaseId }.toSet()
        return LocalLibrarySnapshot(refs, favorites.intersect(refs.map { it.id }.toSet()), availableTrees.filter { it.id in roots })
    }

    private suspend fun persistLibrary(rows: List<Track>, favorites: Set<LocalTrackId>): Boolean =
        persistCatalog(diskCatalog(rows, favorites))

    private suspend fun persistCatalog(snapshot: LocalLibrarySnapshot): Boolean {
        val saved = withContext(Dispatchers.IO) { library.save(snapshot) }
        if (saved) treeLeases = snapshot.trees
        else {
            libraryBlocked = true
            notice = R.string.error_library_storage
        }
        return saved
    }

    private var folderFallback = "Audio"
    fun previewFolder(tree: Uri, flags: Int, fallback: String) {
        if (!allowLibraryEdit() || folderCommitting || importProgress != null) return
        folderPreviewJob?.cancel()
        folderFallback = fallback
        folderReview = null
        folderScanning = true
        folderPreviewJob = scope.launch {
            val result = previewSelectedFolder(resolver, tree)
            folderReview = FolderReview(tree, flags, result)
            folderScanning = false
        }
    }

    fun dismissFolderReview() {
        if (folderCommitting) return
        folderPreviewJob?.cancel()
        folderScanning = false
        folderReview = null
    }

    fun folderCounts(review: FolderReview): Pair<Int, Int> {
        val lease = treeLeases.firstOrNull { it.readGrantUri == review.tree.toString() }
        val existing = review.preview.audio.count { entry ->
            lease?.let { tree -> tracks.any { it.source == LocalAudioSource.TreeChild(tree.id, entry.documentId) } } == true
        }
        return existing to (MAX_LOCAL_TRACKS - tracks.size).coerceAtLeast(0)
    }

    /** A preview only uses transient access; confirmation may obtain exactly one read-only root. */
    fun isKnownFolder(review: FolderReview): Boolean =
        treeLeases.any { it.readGrantUri == review.tree.toString() }

    fun confirmFolderReview() {
        val review = folderReview ?: return
        if (!inForeground || folderCommitting || importProgress != null) return
        folderCommitting = true
        scope.launch {
            try {
                libraryWrites.withLock {
                    if (folderReview !== review || !allowLibraryEdit() || importProgress != null) return@withLock
                    val root = review.tree.toString()
                    if (!validLocalTreeGrant(root) || review.preview.ending == FolderPreview.Ending.Unavailable) {
                        notice = R.string.folder_unavailable
                        return@withLock
                    }
                    val before = diskCatalog(tracks, favoriteIds)
                    val known = before.findTree(root)
                    val leaseID = known?.id ?: LocalTreeLeaseId.create()
                    val existing = before.tracks.mapTo(mutableSetOf()) { it.source }
                    val chosen = review.preview.audio.map { entry ->
                        LocalTrackReference(
                            LocalTrackId.create(), LocalAudioSource.TreeChild(leaseID, entry.documentId),
                            entry.displayName ?: folderFallback,
                        )
                    }.filter { it.source !in existing }
                    val room = (MAX_LOCAL_TRACKS - tracks.size).coerceAtLeast(0)
                    val newRefs = chosen.take(room)
                    if (newRefs.isEmpty() && known == null) {
                        notice = if (chosen.isNotEmpty()) R.string.limit else R.string.folder_no_new
                        folderReview = null
                        return@withLock
                    }
                    var writeAttempted = false
                    val committed = withContext(Dispatchers.IO + NonCancellable) {
                        fun actualReadGrant(): Boolean? = runCatching {
                            resolver.persistedUriPermissions.any { it.isReadPermission && it.uri.toString() == root }
                        }.getOrNull()
                        val preheld = actualReadGrant() ?: return@withContext null
                        if (!preheld) {
                            val readOffered = review.flags and READ != 0
                            val persistOffered = review.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0
                            if (!readOffered || !persistOffered) return@withContext null
                            val taken = runCatching { resolver.takePersistableUriPermission(review.tree, READ) }.isSuccess
                            if (!taken || actualReadGrant() != true) return@withContext null
                        }
                        if (newRefs.isEmpty()) return@withContext before
                        val owned = known ?: LocalTreeLease(leaseID, root, mayRelease = !preheld)
                        val next = before.copy(tracks = before.tracks + newRefs,
                            trees = if (known != null) before.trees else before.trees + owned)
                        writeAttempted = true
                        // On a failed or indeterminate disk result leave this exact grant untouched.
                        if (library.save(next)) next else null
                    }
                    if (committed == null) {
                        if (writeAttempted) {
                            libraryBlocked = true
                            notice = R.string.error_library_storage
                        } else notice = R.string.folder_unavailable
                        return@withLock
                    }
                    treeLeases = committed.trees
                    if (newRefs.isEmpty()) {
                        notice = R.string.folder_reconnected
                        folderReview = null
                        return@withLock
                    }
                    tracks.addAll(newRefs.map { materialize(it, committed) })
                    importReport = LocalImportReport(
                        added = newRefs.size,
                        existing = review.preview.audio.size - chosen.size,
                        capacity = chosen.size - newRefs.size,
                    )
                    importAnnouncement = ++importSerial
                    folderReview = null
                }
            } finally {
                folderCommitting = false
            }
        }
    }

    fun choose(value: Palette) {
        palette = value
        preferences.edit().putString("palette", value.name).apply()
    }

    fun syncAppLanguage() {
        if (Build.VERSION.SDK_INT < 33) return
        val manager = app.getSystemService(LocaleManager::class.java) ?: return
        val locales = manager.applicationLocales
        val legacy = preferences.getString("language", null)
        val choice = Language.platformChoice(if (locales.isEmpty) null else locales[0], legacy)
        if (locales.isEmpty && choice.tag != null) {
            manager.applicationLocales = LocaleList.forLanguageTags(choice.tag)
        }
        // Android now owns persistence. A later system reset must not resurrect the old choice.
        if (legacy != null) preferences.edit().remove("language").apply()
        language = choice
    }

    fun choose(value: Language) {
        if (Build.VERSION.SDK_INT >= 33) {
            app.getSystemService(LocaleManager::class.java)?.let { manager ->
                val locales = value.tag?.let { LocaleList.forLanguageTags(it) } ?: LocaleList.getEmptyLocaleList()
                if (manager.applicationLocales != locales) manager.applicationLocales = locales
                syncAppLanguage()
                return
            }
        }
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

    fun addSelection(uris: List<Uri>, fallback: String) {
        if (uris.isEmpty()) return
        if (importProgress != null || folderCommitting) {
            notice = R.string.import_busy
            return
        }
        if (!allowLibraryEdit()) return
        if (uris.size == 1) {
            val importWindow = access.window
            val importEvent = ++interaction
            val importGeneration = generation
            scope.launch {
                val attempt = importOne(uris.single(), fallback, null)
                when (attempt.outcome) {
                    LocalImportOutcome.Capacity -> notice = R.string.limit
                    LocalImportOutcome.Failed -> notice = R.string.error_read
                    else -> Unit
                }
                val track = attempt.track
                if (track != null && inForeground && importWindow == access.window &&
                    importEvent == interaction && importGeneration == generation
                ) {
                    start(track, listOf(track), toggleCurrent = false)
                }
            }
            return
        }
        // Importing multiple tracks does not alter the current playback or queue.
        val addedIds = mutableSetOf<LocalTrackId>()
        importReport = null
        requestedImportStop = false
        stoppingImport = false
        val locators = uris.map { it.toString() }.distinct()
        importProgress = LocalImportProgress(0, locators.size)
        scope.launch {
            try {
                importReport = runLocalImportBatch(locators, { importProgress = it }, { requestedImportStop }) { locator ->
                    val attempt = importOne(Uri.parse(locator), fallback, addedIds, { requestedImportStop })
                    if (attempt.outcome == LocalImportOutcome.Added ||
                        attempt.outcome == LocalImportOutcome.AddedForSession
                    ) {
                        attempt.track?.let { addedIds += it.id }
                    }
                    attempt.outcome
                }
                importAnnouncement = ++importSerial
            } finally {
                importProgress = null
                requestedImportStop = false
                stoppingImport = false
            }
        }
    }

    var checkingVideo by mutableStateOf(false)
        private set

    // A library mutation, never an instruction to replace the queue or start playback.
    fun importLocalVideo(uri: Uri, flags: Int, fallback: String) {
        if (checkingVideo || importProgress != null || folderCommitting) {
            notice = R.string.import_busy
            return
        }
        if (!allowLibraryEdit()) return
        val locator = uri.toString()
        val prior = tracks.firstOrNull { it.uri == uri }
        val blocked = when (SavedVideoPolicy.admission(locator, prior?.source, tracks.size)) {
            VideoAdmission.Invalid -> R.string.video_unavailable
            VideoAdmission.Full -> R.string.limit
            VideoAdmission.Conflict -> R.string.video_conflict
            else -> null
        }
        if (blocked != null || flags and READ == 0) {
            notice = blocked ?: R.string.video_grant_missing
            return
        }
        checkingVideo = true
        scope.launch {
            try {
                // A slow document provider cannot block favorites or catalog removal while probing.
                val name = inspectPickedVideo(resolver, uri, fallback)
                if (name == null) {
                    notice = R.string.video_unavailable
                    return@launch
                }
                libraryWrites.withLock {
                    if (!allowLibraryEdit()) return@withLock
                    val current = tracks.firstOrNull { it.uri == uri }
                    if (current != prior || importProgress != null || folderCommitting) {
                        // A removal, another import or a conflicting URI won the race. Never resurrect it.
                        notice = R.string.video_retry
                        return@withLock
                    }
                    if (current == null && tracks.size >= MAX_LOCAL_TRACKS) {
                        notice = R.string.limit
                        return@withLock
                    }
                    val previousGrant = (current?.source as? LocalAudioSource.Direct)?.video
                    val grant = withContext(Dispatchers.IO) {
                        retainVideoRead(resolver, uri, flags, previousGrant, validated = true)
                    }
                    if (grant == null) {
                        notice = R.string.video_grant_missing
                        return@withLock
                    }
                    val source = LocalAudioSource.Direct(locator, grant)
                    val updated = current?.copy(source = source)
                        ?: Track(LocalTrackId.create(), uri, name, retained = true, source = source)
                    if (updated != current) {
                        val index = current?.let { tracks.indexOf(it) } ?: 0
                        val next = tracks.toMutableList().apply {
                            if (current == null) add(index, updated) else set(index, updated)
                        }
                        // A failed commit may have changed the process map. Do not release a grant
                        // that a recovered snapshot might still own or publish an uncommitted track.
                        if (!persistLibrary(next, favoriteIds)) return@withLock
                        if (current == null) tracks.add(index, updated) else tracks[index] = updated
                    }
                    forgetTags(updated.id)
                    notice = if (current == null) R.string.video_added else R.string.video_existing
                }
            } finally {
                checkingVideo = false
            }
        }
    }

    private data class ImportAttempt(val outcome: LocalImportOutcome, val track: Track? = null)

    // Keep picker order for newly added items without moving existing ones.
    private suspend fun importOne(
        uri: Uri,
        fallback: String,
        batchPrefix: Set<LocalTrackId>?,
        shouldStop: () -> Boolean = { false },
    ): ImportAttempt {
        if (shouldStop()) return ImportAttempt(LocalImportOutcome.StoppedBeforeStart)
        if (!allowLibraryEdit()) return ImportAttempt(LocalImportOutcome.StorageBlocked)
        val locator = uri.toString()
        val failed = ImportAttempt(LocalImportOutcome.Failed)
        if (!validLocalAudioReference(locator) || validLocalTreeGrant(locator)) return failed
        val prior = tracks.firstOrNull { it.uri == uri }
        // Do not reinterpret a saved video or a folder child as a direct audio document.
        if (prior != null && (prior.isLocalVideo || prior.source !is LocalAudioSource.Direct)) return failed
        if (prior == null && tracks.size >= MAX_LOCAL_TRACKS) return ImportAttempt(LocalImportOutcome.Capacity)

        // Opening a document may involve a slow provider. Never block other edits on that I/O.
        val opened = withContext(Dispatchers.IO) {
            DirectAudioPolicy.inspect(
                openForRead = { resolver.openAssetFileDescriptor(uri, "r")?.use { true } == true },
                displayName = {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                },
            )
        }
        if (shouldStop()) return ImportAttempt(LocalImportOutcome.StoppedBeforeStart)
        if (opened == null) return failed
        return commitDirectAudio(uri, prior, opened.title ?: prior?.title ?: fallback, batchPrefix, shouldStop)
    }

    private suspend fun commitDirectAudio(
        uri: Uri, prior: Track?, title: String, batchPrefix: Set<LocalTrackId>?, shouldStop: () -> Boolean,
    ): ImportAttempt = libraryWrites.withLock {
        // A stop during the probe or lock wait must not take a grant. Once acquisition
        // starts, finish this item's commit safely before stopping the batch.
        if (shouldStop()) return@withLock ImportAttempt(LocalImportOutcome.StoppedBeforeStart)
        if (!allowLibraryEdit()) return@withLock ImportAttempt(LocalImportOutcome.StorageBlocked)
        val index = tracks.indexOfFirst { it.uri == uri }
        // A removal or replacement during the probe takes precedence over a late result.
        if (tracks.getOrNull(index) !== prior) return@withLock ImportAttempt(LocalImportOutcome.Failed)
        if (prior == null && tracks.size >= MAX_LOCAL_TRACKS) return@withLock ImportAttempt(LocalImportOutcome.Capacity)
        val access = withContext(Dispatchers.IO) {
            DirectAudioPolicy.confirmAccess(
                previouslyRetained = prior?.retained == true,
                hasExactRead = { resolver.persistedUriPermissions.any { it.isReadPermission && it.uri == uri } },
                takeRead = { resolver.takePersistableUriPermission(uri, READ) },
            )
        }
        if (access == DirectAudioAccess.Unavailable) return@withLock ImportAttempt(LocalImportOutcome.Failed)
        val track = Track(prior?.id ?: LocalTrackId.create(), uri, title, access == DirectAudioAccess.Retained)
        val target = when {
            batchPrefix == null -> 0
            prior != null -> index
            else -> tracks.indexOfLast { it.id in batchPrefix } + 1
        }
        if (target != index || track != prior) {
            val next = tracks.toMutableList().apply {
                if (index >= 0) removeAt(index)
                add(target, track)
            }
            if (track.retained && !persistLibrary(next, favoriteIds)) {
                // A failed disk commit can have changed the process map. Do not risk
                // revoking permission used by a recovered snapshot; stop the batch.
                return@withLock ImportAttempt(LocalImportOutcome.StorageFailed)
            }
            if (target == index) {
                tracks[index] = track
            } else {
                if (index >= 0) tracks.removeAt(index)
                tracks.add(target, track)
            }
        }
        forgetTags(track.id)
        val outcome = when {
            prior != null -> LocalImportOutcome.Existing
            track.retained -> LocalImportOutcome.Added
            else -> LocalImportOutcome.AddedForSession
        }
        ImportAttempt(outcome, track)
    }

    fun setSleepCountdown(minutes: Int): Boolean {
        if (!inForeground || selected == null || consumeSleepTimer()) return false
        val timer = SleepTimerReducer.countdown(SystemClock.elapsedRealtime(), minutes) ?: return false
        clearSleepUi()
        audio.setSleepDeadline(timer.deadlineMs)
        sleepTimer = timer
        sleepWake = scope.launch {
            while (sleepTimer === timer) {
                val remaining = SleepTimerReducer.remainingMs(timer, SystemClock.elapsedRealtime())
                if (remaining <= 0L) {
                    consumeSleepTimer()
                    return@launch
                }
                delay(remaining)
            }
        }
        return true
    }

    fun setFinishThisTrack(): Boolean {
        if (!inForeground || selected == null || generation <= 0L || consumeSleepTimer()) return false
        val state = audio.state.value
        if (state.error || (state.durationMs > 0L && state.positionMs >= state.durationMs)) return false
        clearSleepUi()
        audio.setSleepDeadline(null)
        sleepTimer = SleepTimerPlan.FinishTrack(generation)
        return true
    }

    private fun readyQueueDecoder(state: AudioState): QueueDecoderBinding<LocalTrackId>? {
        if (state.preparing || state.error || state.resumeRejected || state.durationMs <= 0L) return null
        return queueDecoder?.takeIf { it.confirms(queue, state.generation) }
    }

    fun canArmQueueSleep(state: AudioState): Boolean =
        inForeground && state.positionMs < state.durationMs && readyQueueDecoder(state) != null

    fun setFinishQueue(): Boolean {
        val state = audio.state.value
        if (consumeSleepTimer() || !canArmQueueSleep(state)) return false
        val ready = readyQueueDecoder(state) ?: return false
        val timer = FinishQueueTimer.arm(queue, ready.generation) ?: return false
        clearSleepUi()
        audio.setSleepDeadline(null)
        sleepTimer = SleepTimerPlan.FinishQueue(timer)
        return true
    }

    private fun retargetQueueSleep(state: AudioState) {
        val current = (sleepTimer as? SleepTimerPlan.FinishQueue)?.timer ?: return
        val ready = readyQueueDecoder(state) ?: return
        val rebound = current.retarget(queue, ready.generation) ?: return
        if (rebound !== current) sleepTimer = SleepTimerPlan.FinishQueue(rebound)
    }

    private fun commitNewQueue(committed: PlaybackQueue<LocalTrackId>) {
        queue = committed
        val armed = (sleepTimer as? SleepTimerPlan.FinishQueue)?.timer ?: return
        if (armed.keepFor(committed) == null) clearSleepUi()
    }

    fun cancelSleepTimer() {
        if (consumeSleepTimer()) return
        clearSleepUi()
        audio.setSleepDeadline(null)
    }

    private fun clearSleepUi() {
        sleepTimer = null
        sleepWake?.cancel()
        sleepWake = null
    }

    private fun consumeSleepTimer(naturalEof: Long? = null): Boolean {
        val old = sleepTimer
        val decision = SleepTimerReducer.observe(old, SystemClock.elapsedRealtime(), naturalEof)
        if (!decision.pause) return false
        if (old is SleepTimerPlan.Countdown) audio.consumeSleepDeadline(old.deadlineMs)
        pauseForSleep()
        return true
    }

    private fun pauseForSleep() {
        localVideo?.sleepExpired()
        sleepRemoteBlocked = true
        clearSleepUi()
        pausePlayback()
        notice = R.string.sleep_timer_ended
    }

    private fun checkpoint(value: LocalPlaybackCheckpoint?, force: Boolean = false) {
        if (checkpointThrottle.accept(value, SystemClock.elapsedRealtime(), force)) {
            checkpointWrites.trySend(CheckpointWrite(value))
        }
    }

    private fun captureCheckpoint(state: AudioState, force: Boolean = false) {
        if (state.generation != generation || generation == 0L || state.error || state.preparing ||
            state.resumeRejected || state.positionMs >= state.durationMs || stagedCheckpoint != null) return
        val current = selected?.takeIf { it.retained } ?: return
        val ids = queue?.orderedIds?.filter { trackFor(it)?.retained == true }.orEmpty()
        val order = parkedCheckpoint?.mergingParked(ids, parkedCheckpointIds) ?: ids
        val value = LocalPlaybackCheckpoint(order, current.id, state.positionMs, state.durationMs)
        if (value.valid()) checkpoint(value, force)
    }

    suspend fun readLyrics(id: LocalTrackId): LocalLyrics? {
        if (trackFor(id)?.retained != true) return null
        return withContext(Dispatchers.IO) {
            lyricsStore.read(id)?.let { (parseLocalLyrics(it) as? LocalLyricParse.Ready)?.lyrics }
        }
    }

    fun beginLyricsSelection(): Long = ++lyricsEditEpoch

    /** The picker response uses the stable ID and request captured at launch. */
    suspend fun attachLyrics(id: LocalTrackId, uri: Uri, epoch: Long): Int? {
        if (epoch != lyricsEditEpoch) return null
        if (trackFor(id)?.retained != true) return R.string.local_lyrics_temporary
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrBlank()) {
            return R.string.local_lyrics_failed
        }
        val parsed = try {
            withContext(Dispatchers.IO) {
                val suffix = runCatching {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0)?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)
                        else null
                    }
                }.getOrNull()
                if (suffix != null && suffix !in setOf("lrc", "txt")) return@withContext null
                if (suffix == null && resolver.getType(uri) != "text/plain") return@withContext null
                resolver.openInputStream(uri)?.use { stream ->
                    parseLocalLyrics(readBoundedLyrics(stream))
                } as? LocalLyricParse.Ready
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return R.string.local_lyrics_failed
        return libraryWrites.withLock {
            if (epoch != lyricsEditEpoch || trackFor(id)?.retained != true) return@withLock null
            try {
                withContext(Dispatchers.IO) {
                    ensureActive()
                    lyricsStore.write(id, parsed.normalizedText.encodeToByteArray())
                }
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                R.string.local_lyrics_storage
            }
        }
    }

    suspend fun removeLyrics(id: LocalTrackId): Int? {
        ++lyricsEditEpoch
        return libraryWrites.withLock {
            if (trackFor(id)?.retained != true) return@withLock null
            try {
                withContext(Dispatchers.IO) { lyricsStore.remove(id) }
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                R.string.local_lyrics_storage
            }
        }
    }

    fun checkpointName(value: LocalPlaybackCheckpoint): String? =
        trackFor(value.currentId)?.let(::displayTitle)

    fun discardCheckpointOffer() {
        selectedByUser = true
        checkpointOffer = null
        stagedCheckpoint = null
        checkpointIssue = null
        checkpoint(null, force = true)
    }

    fun stageCheckpoint() {
        val offer = checkpointOffer ?: return
        if (!inForeground || checkingCheckpoint || selected != null || libraryNotice != null) return
        val window = access.window
        checkingCheckpoint = true
        checkpointIssue = null
        scope.launch {
            try {
                val readable = withContext(Dispatchers.IO) {
                    runCatching { resolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri.toString() }.toSet() }.getOrNull()
                }
                if (!inForeground || access.window != window || checkpointOffer !== offer || selected != null) return@launch
                if (readable == null) { checkpointIssue = R.string.resume_unavailable; return@launch }
                val allowed = tracks.filter { it.retained && it.readGrant in readable }.mapTo(mutableSetOf()) { it.id }
                val staged = offer.forAvailable(allowed)
                if (staged == null) checkpointIssue = R.string.resume_unavailable
                stagedCheckpoint = staged
                // Informational only: no real selection, source open, artwork, focus, or player service.
            } finally { checkingCheckpoint = false }
        }
    }

    fun playStagedCheckpoint(): Boolean {
        val stage = stagedCheckpoint ?: return false
        val offer = checkpointOffer ?: return false
        if (!inForeground || consumeSleepTimer() || selected != null) return false
        val ready = stage.forAvailable(tracks.filter { it.retained }.mapTo(mutableSetOf()) { it.id })
        if (ready == null) {
            checkpointIssue = R.string.resume_unavailable
            return false
        }
        commitNewQueue(PlaybackQueue.from(ready.orderedIds, ready.currentId) ?: return false)
        playbackMode = PlaybackMode.InOrder
        sourceQueueOrder = null
        stagedCheckpoint = null
        checkpointIssue = null
        selectedByUser = true
        parkedCheckpoint = offer
        parkedCheckpointIds = offer.orderedIds.toSet() - ready.orderedIds.toSet()
        activePlaylistOrigin = null
        openCurrent(deliberateStart = true, restore = ready)
        return true
    }

    fun enterForeground() {
        access.enter()
        consumeSleepTimer()
    }

    fun leaveForeground() {
        captureCheckpoint(audio.state.value, force = true)
        access.leave()
        if (!consumeSleepTimer() && !access.mayContinue) pausePlayback()
    }

    // Called on main after promotion, or when the service loses its foreground status.
    // A successful startForegroundService request by itself never grants this right.
    fun setBackgroundServiceActive(active: Boolean) {
        if (access.serviceActive == active) return
        access.setActive(active)
        if (!consumeSleepTimer() && !access.mayContinue) pausePlayback()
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
        if (consumeSleepTimer()) return
        interaction++
        advanceEnabled = true
        audio.play(deliberateStart = true)
    }

    // Only the already promoted service can dispatch system controls. Never start
    // one here, invent a selection, or silently reopen a failed track.
    fun systemPlay() {
        if (localVideo != null) return
        val state = audio.state.value
        if (access.serviceActive && !sleepRemoteBlocked && selected != null && !state.error && !state.resumeRejected) resumePlayback()
    }

    fun systemPause() {
        localVideo?.pause()
        if (access.serviceActive && !consumeSleepTimer()) pausePlayback()
    }

    fun systemStep(direction: Int) {
        if (localVideo != null) return
        if (access.serviceActive && !sleepRemoteBlocked && !audio.state.value.error && !audio.state.value.resumeRejected) move(direction, deliberateStart = true)
    }

    fun systemSeek(positionMs: Long) {
        if (localVideo != null) return
        if (access.serviceActive && !sleepRemoteBlocked && !audio.state.value.error && !audio.state.value.resumeRejected) seek(positionMs)
    }

    /** Capture the visible order once. Search, favorites and navigation can then change freely. */
    fun playlistMembers(id: LocalPlaylistId): List<LocalPlaylistMember> =
        playlists.firstOrNull { it.id == id }?.trackIds.orEmpty().map { key ->
            LocalPlaylistMember(key, trackFor(key)?.takeIf { it.retained })
        }

    var activePlaylistOrigin by mutableStateOf<LocalPlaylistId?>(null)
        private set

    fun startPlaylist(id: LocalPlaylistId, from: LocalTrackId? = null): Boolean {
        val ordered = playlistMembers(id).mapNotNull { it.track }
        val selected = (if (from == null) ordered.firstOrNull() else ordered.firstOrNull { it.id == from }) ?: return false
        return start(selected, ordered, toggleCurrent = false, origin = id)
    }

    fun loadUserTags() {
        if (userTagSnapshot != null || userTagsLoading || userTagsUnavailable) return
        userTagsLoading = true
        scope.launch {
            libraryWrites.withLock {
                try {
                    userTagSnapshot = withContext(Dispatchers.IO) { userTagStore.load() }
                    userTagsUnavailable = userTagSnapshot == null
                } finally {
                    userTagsLoading = false
                }
            }
        }
    }

    fun editUserTags(operation: LocalTagEdit, completion: (UserTagStoreResult) -> Unit) {
        scope.launch {
            libraryWrites.withLock {
                if (userTagsLoading || userTagsUnavailable || libraryNotice != null) {
                    completion(UserTagStoreResult.Unavailable)
                    return@withLock
                }
                val retained = tracks.filter { it.retained }.mapTo(mutableSetOf()) { it.id }
                val result = withContext(Dispatchers.IO) { userTagStore.edit(retained, operation) }
                when (result) {
                    is UserTagStoreResult.Accepted -> userTagSnapshot = result.snapshot
                    is UserTagStoreResult.Rejected -> Unit
                    UserTagStoreResult.Unavailable -> userTagsUnavailable = true
                }
                completion(result)
            }
        }
    }

    fun createPlaylist(name: String, result: (LocalPlaylistId?, LocalPlaylistIssue?) -> Unit) =
        editPlaylists(result) { LocalPlaylistRules.create(playlists, name) }

    fun renamePlaylist(id: LocalPlaylistId, name: String, result: (LocalPlaylistId?, LocalPlaylistIssue?) -> Unit) =
        editPlaylists(result) { LocalPlaylistRules.rename(playlists, id, name) }

    fun addPlaylistTrack(id: LocalPlaylistId, track: LocalTrackId, result: (LocalPlaylistId?, LocalPlaylistIssue?) -> Unit) =
        editPlaylists(result) { LocalPlaylistRules.add(playlists, id, track, trackFor(track)?.retained == true) }

    fun removePlaylistTrack(id: LocalPlaylistId, track: LocalTrackId, result: (LocalPlaylistId?, LocalPlaylistIssue?) -> Unit) =
        editPlaylists(result) { LocalPlaylistRules.remove(playlists, id, track) }

    fun movePlaylistMember(
        id: LocalPlaylistId, member: LocalTrackId, expectedNeighbor: LocalTrackId, direction: Int,
        result: (LocalPlaylistId?, LocalPlaylistIssue?) -> Unit,
    ) = editPlaylists(result) { LocalPlaylistRules.move(playlists, id, member, expectedNeighbor, direction) }

    fun deletePlaylist(id: LocalPlaylistId, name: String, result: (LocalPlaylistId?, LocalPlaylistIssue?) -> Unit) =
        editPlaylists(result) { LocalPlaylistRules.delete(playlists, id, name) }

    private fun editPlaylists(result: (LocalPlaylistId?, LocalPlaylistIssue?) -> Unit, mutation: () -> LocalPlaylistEdit) {
        scope.launch {
            libraryWrites.withLock {
                if (playlistNotice != null) {
                    result(null, LocalPlaylistIssue.Storage)
                    return@withLock
                }
                when (val edit = mutation()) {
                    is LocalPlaylistEdit.Rejected -> result(null, edit.issue)
                    is LocalPlaylistEdit.Accepted -> {
                        if (edit.playlists != playlists && !withContext(Dispatchers.IO) { playlistStore.save(edit.playlists) }) {
                            playlistBlocked = true
                            result(null, LocalPlaylistIssue.Storage)
                            return@withLock
                        }
                        playlists = edit.playlists
                        result(edit.id, null)
                    }
                }
            }
        }
    }

    fun start(track: Track, visible: List<Track>, toggleCurrent: Boolean = true, origin: LocalPlaylistId? = null): Boolean {
        if (localVideo != null || !inForeground || consumeSleepTimer()) return false
        val sameTrack = selected?.id == track.id
        val available = tracks.mapTo(mutableSetOf()) { it.id }
        val order = visible.map { it.id }.filter { it in available }.distinct()
        val keepShuffle = playbackMode == PlaybackMode.Shuffle && sameTrack && toggleCurrent &&
            sourceQueueOrder == order && activePlaylistOrigin == origin
        if (!keepShuffle) {
            val fresh = PlaybackQueue.from(order, track.id) ?: return false
            commitNewQueue(if (playbackMode == PlaybackMode.Shuffle) fresh.shuffledUpcoming(Random.nextLong()) else fresh)
            sourceQueueOrder = order
        }
        activePlaylistOrigin = origin
        selectedByUser = true
        checkpointOffer = null
        stagedCheckpoint = null
        checkpointIssue = null
        parkedCheckpoint = null
        parkedCheckpointIds = emptySet()
        sleepRemoteBlocked = false
        if (sameTrack && toggleCurrent) {
            toggle()
        } else {
            openCurrent(deliberateStart = true)
            requestBackground()
        }
        return true
    }

    fun choosePlaybackMode(value: PlaybackMode) {
        val current = queue ?: return
        if (!inForeground || playbackMode == value) return
        consumeSleepTimer()
        if (value == PlaybackMode.Shuffle) queue = current.shuffledUpcoming(Random.nextLong())
        playbackMode = value
        captureCheckpoint(audio.state.value, force = true)
    }

    // Edits, manual skips and natural completion consult the current queue snapshot.
    fun canPlaceUpcoming(track: Track): Boolean = queue?.canPlaceUpcoming(track.id) == true

    fun placeUpcoming(track: Track, placement: QueuePlacement) {
        val snapshot = queue ?: return
        if (!inForeground || localVideo != null || !allowLibraryEdit() ||
            !snapshot.canPlaceUpcoming(track.id) || trackFor(track.id) != track) return
        val window = access.window
        scope.launch {
            // A tree child uses the root's persisted grant. Permission alone does not
            // prove that the document still exists. Never prepare a decoder to check it.
            val readable = withContext(Dispatchers.IO) {
                runCatching {
                    validLocalAudioReference(track.uri.toString()) &&
                        (!track.retained || resolver.persistedUriPermissions.any {
                            it.isReadPermission && it.uri.toString() == track.readGrant
                        }) && resolver.openAssetFileDescriptor(track.uri, "r")?.use { true } == true
                }.getOrDefault(false)
            }
            if (!inForeground || access.window != window || localVideo != null) return@launch
            // Do not apply a delayed picker action to a new playhead, source or order.
            if (queue !== snapshot || trackFor(track.id) != track) {
                notice = R.string.queue_changed
                return@launch
            }
            if (!readable) {
                notice = R.string.error_read
                return@launch
            }
            val edited = snapshot.placeUpcoming(track.id, placement, parkedCheckpointIds, MAX_LOCAL_TRACKS)
            when {
                edited == null -> notice = R.string.queue_full
                edited === snapshot -> notice = R.string.queue_same
                else -> {
                    queue = edited
                    // A now-readable restored entry must not reappear after a later removal.
                    parkedCheckpointIds = parkedCheckpointIds - track.id
                    captureCheckpoint(audio.state.value, force = true)
                    notice = R.string.queue_updated
                }
            }
        }
    }

    fun moveUpcoming(track: Track, direction: Int) {
        if (inForeground) {
            queue = queue?.moveUpcoming(track.id, direction)
            captureCheckpoint(audio.state.value, force = true)
        }
    }

    fun removeUpcoming(track: Track) {
        if (inForeground) {
            queue = queue?.removeUpcoming(track.id)
            captureCheckpoint(audio.state.value, force = true)
        }
    }

    fun step(direction: Int) {
        if (localVideo != null) return
        if (inForeground && move(direction, deliberateStart = true)) {
            sleepRemoteBlocked = false
            requestBackground()
        }
    }

    private fun move(direction: Int, deliberateStart: Boolean = false): Boolean {
        if (consumeSleepTimer()) return false
        val target = queue?.step(direction, manualPlaybackMode) ?: return false
        return openQueueTarget(target, deliberateStart)
    }

    private fun openQueueTarget(target: PlaybackQueue<LocalTrackId>, deliberateStart: Boolean): Boolean {
        if (!access.mayContinue || trackFor(target.current) == null) return false
        queue = target
        openCurrent(deliberateStart)
        return true
    }

    fun toggle() {
        if (localVideo != null) return
        if (!inForeground || selected == null || consumeSleepTimer()) return
        val state = audio.state.value
        if (state.isPlaying || (state.preparing && advanceEnabled)) {
            pausePlayback()
            return
        }
        sleepRemoteBlocked = false
        if (state.error || state.resumeRejected) {
            checkpointIssue = null
            openCurrent(deliberateStart = true)
        } else resumePlayback()
        requestBackground()
    }

    fun seek(positionMs: Long) {
        if (!access.mayContinue || selected == null || consumeSleepTimer()) return
        interaction++
        audio.seekTo(positionMs)
    }

    private fun openCurrent(deliberateStart: Boolean, restore: LocalPlaybackCheckpoint? = null) {
        val committed = queue ?: return
        val track = trackFor(committed.current) ?: return
        val request = ++generation
        val binding = QueueDecoderBinding(committed, request)
        // A later same-track selection may replace the queue without opening another decoder.
        queueDecoder = binding
        resumePendingGeneration = if (restore != null) request else null
        sleepTimer = SleepTimerReducer.retarget(sleepTimer, request)
        advanceEnabled = true
        audio.open(track.uri, track.title, deliberateStart = deliberateStart, generation = request,
            checkpoint = restore, savedVideo = track.isLocalVideo) {
            // The audio worker posts only natural completions. Recheck the session and
            // user intent on main: a skip, pause, seek or backgrounding may have won.
            val event = interaction
            scope.launch {
                if (request == generation && event == interaction && advanceEnabled &&
                    access.mayContinue && selected?.id == track.id && !audio.state.value.error
                ) {
                    if (consumeSleepTimer(naturalEof = request)) {
                        captureCheckpoint(audio.state.value.copy(positionMs = 0), force = true)
                        return@launch
                    }
                    if (sleepTimer is SleepTimerPlan.FinishQueue) {
                        // A short file may finish before the StateFlow collector observes readiness.
                        // Its decoder state must still match the original binding and current queue.
                        retargetQueueSleep(audio.state.value)
                        val armed = (sleepTimer as SleepTimerPlan.FinishQueue).timer
                        when (val decision = armed.observe(queue, binding.naturalEof())) {
                            FinishQueueDecision.Ignore -> Unit // Never fall back to repeat on a stale event.
                            FinishQueueDecision.Pause -> {
                                pauseForSleep()
                                captureCheckpoint(audio.state.value.copy(positionMs = 0), force = true)
                            }
                            is FinishQueueDecision.Advance -> {
                                advanceEnabled = false
                                openQueueTarget(decision.target, deliberateStart = false)
                            }
                        }
                        return@launch
                    }
                    advanceEnabled = false
                    val target = queue?.afterNaturalEnd(playbackMode)
                    if (consumeSleepTimer()) {
                        captureCheckpoint(audio.state.value.copy(positionMs = 0), force = true)
                    } else if (target == null) {
                        checkpoint(null, force = true)
                    } else {
                        openQueueTarget(target, deliberateStart = false)
                    }
                }
            }
        }
    }

    fun remove(track: Track) {
        scope.launch {
            libraryWrites.withLock {
                if (!allowLibraryEdit()) return@withLock
                val current = trackFor(track.id) ?: return@withLock
                val keptFavorites = favoriteIds - current.id
                val removal = if (current.retained) diskCatalog(tracks, favoriteIds).withoutTrack(current.id) else null
                if (removal != null && !persistCatalog(removal.snapshot)) return@withLock
                if (selected?.id == current.id) {
                    cancelSleepTimer()
                    queueDecoder = null
                    generation++
                    advanceEnabled = false
                    audio.stop()
                }
                queue = queue?.without(current.id)
                tracks.removeAll { it.id == current.id }
                forgetTags(current.id)
                favoriteIds = keptFavorites
                removal?.releaseAfterCommit?.let { grant ->
                    withContext(Dispatchers.IO) {
                        runCatching { resolver.releasePersistableUriPermission(Uri.parse(grant), READ) }
                    }
                }
            }
        }
    }
}
