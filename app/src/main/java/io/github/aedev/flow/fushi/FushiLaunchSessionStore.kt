package io.github.aedev.flow.fushi

import android.content.Context
import android.util.Log
import androidx.core.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.aedev.flow.data.local.VideoHistoryEntry
import io.github.aedev.flow.data.model.Video
import io.github.aedev.flow.data.profile.ProfileFiles
import io.github.aedev.flow.di.ApplicationScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
enum class FushiNeuroOutcome {
    NONE,
    SKIPPED,
    WATCHED,
}

@Serializable
data class FushiPriorHistorySnapshot(
    val videoId: String,
    val position: Long,
    val duration: Long,
    val timestamp: Long,
    val title: String,
    val thumbnailUrl: String,
    val channelName: String = "",
    val channelId: String = "",
    val isMusic: Boolean = false,
    val isShort: Boolean = false,
    val isLocal: Boolean = false,
) {
    fun toVideoHistoryEntry(): VideoHistoryEntry =
        VideoHistoryEntry(
            videoId = videoId,
            position = position,
            duration = duration,
            timestamp = timestamp,
            title = title,
            thumbnailUrl = thumbnailUrl,
            channelName = channelName,
            channelId = channelId,
            isMusic = isMusic,
            isShort = isShort,
            isLocal = isLocal,
        )

    companion object {
        fun from(entry: VideoHistoryEntry): FushiPriorHistorySnapshot =
            FushiPriorHistorySnapshot(
                videoId = entry.videoId,
                position = entry.position,
                duration = entry.duration,
                timestamp = entry.timestamp,
                title = entry.title,
                thumbnailUrl = entry.thumbnailUrl,
                channelName = entry.channelName,
                channelId = entry.channelId,
                isMusic = entry.isMusic,
                isShort = entry.isShort,
                isLocal = entry.isLocal,
            )
    }
}

@Serializable
data class FushiLaunchSession(
    val sessionId: String,
    val profileId: String,
    val launchedAtMs: Long,
    val videoId: String,
    val title: String,
    val channelName: String,
    val channelId: String,
    val thumbnailUrl: String,
    val durationSeconds: Int,
    val tags: List<String> = emptyList(),
    val category: String? = null,
    val descriptionFirstLine: String = "",
    val isLive: Boolean = false,
    val isShort: Boolean = false,
    val priorHistoryCaptured: Boolean = false,
    val hadPriorHistory: Boolean = false,
    val priorEntry: FushiPriorHistorySnapshot? = null,
    val neuroOutcome: FushiNeuroOutcome = FushiNeuroOutcome.NONE,
    val discarded: Boolean = false,
) {
    fun toVideo(
        durationMsOverride: Long,
        titleOverride: String = title,
        channelNameOverride: String = channelName,
        channelIdOverride: String = channelId,
        thumbnailUrlOverride: String = thumbnailUrl,
    ): Video {
        val resolvedDurationSeconds =
            durationSeconds.takeIf { it > 0 }
                ?: (durationMsOverride / MILLIS_PER_SECOND).toInt().coerceAtLeast(0)
        return Video(
            id = videoId,
            title = titleOverride,
            channelName = channelNameOverride,
            channelId = channelIdOverride,
            thumbnailUrl = thumbnailUrlOverride,
            duration = resolvedDurationSeconds,
            viewCount = 0L,
            uploadDate = "",
            description = descriptionFirstLine,
            tags = tags,
            category = category,
            isLive = isLive,
            isShort = isShort,
        )
    }

    private companion object {
        const val MILLIS_PER_SECOND = 1_000L
    }
}

@Serializable
private data class StoredFushiSessions(
    val sessions: List<FushiLaunchSession> = emptyList(),
)

/**
 * Per-profile JSON store holding metadata and lifecycle state for the latest [MAX_SESSIONS]
 * videos launched in Fushi.
 *
 * Updates the in-memory map synchronously on [recordLaunch] (0 ms on main thread, no Room reads)
 * and persists immediately via [AtomicFile] on [io] without a 5 s debounce. Every read and disk
 * write runs [ensureLoadedLocked] under [fileLock] and merges disk entries underneath in-memory
 * entries so a launch early in a cold-started process never overwrites previously saved sessions.
 */
@Singleton
class FushiLaunchSessionStore internal constructor(
    private val file: () -> File,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val maxEntries: Int = MAX_SESSIONS,
    private val writeFile: (File, ByteArray) -> Unit = ::writeWithAtomicFile,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @ApplicationScope scope: CoroutineScope,
    ) : this(
        file = { File(ProfileFiles.noBackupRoot(context), FILE_NAME) },
        scope = scope,
        io = Dispatchers.IO,
        maxEntries = MAX_SESSIONS,
    )

    private val sessions = ConcurrentHashMap<String, FushiLaunchSession>()
    private val fileLock = Mutex()
    private var loadedFromDisk = false

    fun recordLaunch(session: FushiLaunchSession) {
        sessions[session.sessionId] = session
        trimInMemoryIfOversized()
        scope.launch(io) {
            fileLock.withLock {
                ensureLoadedLocked()
                pruneAndWriteLocked()
            }
        }
    }

    suspend fun get(sessionId: String): FushiLaunchSession? =
        withContext(io) {
            fileLock.withLock {
                ensureLoadedLocked()
                sessions[sessionId]
            }
        }

    suspend fun update(
        sessionId: String,
        transform: (FushiLaunchSession) -> FushiLaunchSession,
    ): FushiLaunchSession? =
        withContext(io) {
            fileLock.withLock {
                ensureLoadedLocked()
                val current = sessions[sessionId] ?: return@withLock null
                val updated = transform(current)
                sessions[sessionId] = updated
                pruneAndWriteLocked()
                updated
            }
        }

    private fun trimInMemoryIfOversized() {
        val softLimit = maxEntries * 2
        if (sessions.size <= softLimit) return
        val keepIds =
            sessions.values
                .sortedByDescending { it.launchedAtMs }
                .take(maxEntries)
                .mapTo(HashSet()) { it.sessionId }
        sessions.keys.removeAll { it !in keepIds }
    }

    private fun ensureLoadedLocked() {
        if (loadedFromDisk) return
        loadedFromDisk = true
        val saved =
            runCatching {
                val target = AtomicFile(file())
                if (!target.baseFile.exists()) return@runCatching null
                val bytes = target.readFully()
                if (bytes.isEmpty()) return@runCatching null
                json.decodeFromString(StoredFushiSessions.serializer(), bytes.decodeToString())
            }.onFailure { error ->
                Log.w(TAG, "Unreadable Fushi launch session store", error)
            }.getOrNull() ?: return
        // Disk entries merge underneath in-memory entries so a launch recorded before load wins.
        for (diskSession in saved.sessions) {
            sessions.putIfAbsent(diskSession.sessionId, diskSession)
        }
    }

    private fun pruneAndWriteLocked() {
        val kept =
            sessions.values
                .sortedByDescending { it.launchedAtMs }
                .take(maxEntries)
        val keptIds = kept.mapTo(HashSet()) { it.sessionId }
        sessions.keys.removeAll { it !in keptIds }
        runCatching {
            val encoded = json.encodeToString(StoredFushiSessions.serializer(), StoredFushiSessions(kept))
            writeFile(file(), encoded.encodeToByteArray())
        }.onFailure { error ->
            Log.w(TAG, "Could not persist Fushi launch sessions", error)
        }
    }

    companion object {
        internal const val FILE_NAME = "fushi_launch_sessions.json"
        internal const val MAX_SESSIONS = 50
        private const val TAG = "FushiLaunchSessionStore"
        private val json = Json { ignoreUnknownKeys = true }

        private fun writeWithAtomicFile(
            destination: File,
            bytes: ByteArray,
        ) {
            val target = AtomicFile(destination)
            target.baseFile.parentFile?.mkdirs()
            val stream = target.startWrite()
            try {
                stream.write(bytes)
                target.finishWrite(stream)
            } catch (error: Throwable) {
                target.failWrite(stream)
                throw error
            }
        }
    }
}
