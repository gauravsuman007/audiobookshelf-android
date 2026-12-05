package org.abs.app.playback

import org.abs.network.CastTrack
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.MediaCodecList
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.annotation.OptIn
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.abs.app.Graph
import org.abs.app.R
import org.abs.model.*
import org.abs.model.DeviceInfo
import java.util.Calendar
import java.util.UUID

private class Active(
    val timeline: BookTimeline, val serverSessionId: String?, val localId: String?, val scope: String,
    val startPosition: Double, val startedAt: Long, var listened: Double = 0.0,
)

/** Owns the single ExoPlayer used by the app, notification, Auto, Wear and the widget. Main thread only. */
@OptIn(UnstableApi::class)
class PlayerController(private val context: Context, private val graph: Graph) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val state = MutableStateFlow<NowPlaying?>(null)
    val nowPlaying: StateFlow<NowPlaying?> = state
    private var active: Active? = null
    private val accumulator = ListenAccumulator()
    private val syncLock = Mutex()
    private var pausedAt = 0L
    private var exo: Player? = null
    private var local: ExoPlayer? = null
    private var ticker: Job? = null
    private val upNext = MutableStateFlow<List<QueueEntry>>(emptyList())
    val queue: StateFlow<List<QueueEntry>> = upNext
    fun setQueue(entries: List<QueueEntry>) { upNext.value = entries }
    fun enqueue(entry: QueueEntry, next: Boolean = false) { upNext.value = if (next) Queue.playNext(upNext.value, entry) else Queue.add(upNext.value, entry) }
    fun playFromQueue(entry: QueueEntry) { upNext.value = Queue.remove(upNext.value, entry); scope.launch { play(entry.itemId, entry.episodeId) } }
    var onPlayerReplaced: (() -> Unit)? = null

    val sleep = SleepTimer(
        object : SleepPlayer {
            override val positionMs get() = bookPosition()
            override val durationMs get() = active?.timeline?.durationMs ?: 0
            override val isPlaying get() = exo?.isPlaying == true
            override val speed get() = exo?.playbackParameters?.speed ?: 1f
            override fun setVolume(volume: Float) { exo?.volume = volume * graph.settings.value.volume }
            override fun pause() { exo?.pause() }
            override fun play() { exo?.play() }
            override fun seekBack(ms: Long) = seekTo(bookPosition() - ms)
            override fun chapterEndMs(): Long? = active?.timeline?.let { t ->
                t.nextChapterStartMs(bookPosition()) ?: t.durationMs
            }
            override fun nextChapterEndMs(): Long? = active?.timeline?.let { t ->
                val end = t.nextChapterStartMs(bookPosition()) ?: return t.durationMs
                t.nextChapterStartMs(end) ?: t.durationMs
            }
            override fun chime() {
                MediaPlayer.create(context, R.raw.chime)?.apply { setVolume(0.7f, 0.7f); setOnCompletionListener { release() }; start() }
            }
            override fun vibrate() {
                context.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 150, 150, 150), -1))
            }
        },
        settings = { graph.settings.value.sleep() },
        now = System::currentTimeMillis,
        minuteOfDay = { Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) } },
    )

    private val shake = object : SensorEventListener {
        private var last = 0L
        var registered = false
        override fun onSensorChanged(e: SensorEvent) {
            val g = Math.sqrt((e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]).toDouble()) / SensorManager.GRAVITY_EARTH
            val now = System.currentTimeMillis()
            if (g > graph.settings.value.shakeSensitivity.gForce && now - last > 1000) { last = now; sleep.onShake(); publish() }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private fun updateShakeSensor() {
        val wanted = sleep.isRunning && !graph.settings.value.disableShake
        if (wanted == shake.registered) return
        val sm = context.getSystemService(SensorManager::class.java)
        if (wanted) sm.registerListener(shake, sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return, SensorManager.SENSOR_DELAY_UI)
        else sm.unregisterListener(shake)
        shake.registered = wanted
    }

    /** The player in use (local, or Cast in the play build), built on first use. */
    fun player(): Player = exo ?: build().also { built ->
        local = built
        val output = outputPlayer(context, built) { graph.session()?.connection?.address }
        output.addListener(listener)
        exo = output
    }

    private val casting get() = exo?.deviceInfo?.playbackType == androidx.media3.common.DeviceInfo.PLAYBACK_TYPE_REMOTE

    private fun build(): ExoPlayer {
        val extractors = DefaultExtractorsFactory()
        if (graph.settings.value.mp3IndexSeeking) extractors.setMp3ExtractorFlags(Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING)
        // Credentials and custom headers are added by the shared client, only for the server host.
        val http = androidx.media3.datasource.DataSource.Factory {
            OkHttpDataSource.Factory(graph.session()?.http ?: okhttp3.OkHttpClient()).createDataSource()
        }
        val renderers = object : androidx.media3.exoplayer.DefaultRenderersFactory(context) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): androidx.media3.exoplayer.audio.AudioSink =
                androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(DspProcessor { graph.settings.value.dsp() })).build()
        }
        return ExoPlayer.Builder(context, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(context, http), extractors))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
    }

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                startTicker()
                active?.let { history("play") }
                sleep.onPlay(active?.serverSessionId ?: active?.localId ?: "")
            } else if (active != null && exo?.playWhenReady == false) {
                pausedAt = System.currentTimeMillis()
                history("pause")
                sync()
            }
            publish()
        }
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) finished()
            publish()
        }
        override fun onPlayerError(error: PlaybackException) {
            graph.log("ERROR", "player", "${error.errorCodeName}: ${error.message}")
            state.value = state.value?.copy(error = error.errorCodeName, playing = false)
        }
    }

    fun bookPosition(): Long {
        val a = active ?: return 0
        val p = exo ?: return 0
        return a.timeline.toBookMs(p.currentMediaItemIndex, p.currentPosition)
    }

    private fun publish() {
        val p = exo ?: return
        updateShakeSensor()
        state.value = state.value?.copy(
            positionMs = bookPosition(), playing = p.playWhenReady && p.playbackState != Player.STATE_ENDED,
            buffering = p.playbackState == Player.STATE_BUFFERING, speed = p.playbackParameters.speed,
            sleepRemainingSec = sleep.remainingSeconds(), sleepIsChapter = sleep.isEndOfChapter,
        )
    }

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            var last = System.nanoTime()
            var second = 0.0
            while (exo?.isPlaying == true) {
                delay(500)
                val now = System.nanoTime()
                val elapsed = (now - last) / 1e9
                last = now
                accumulator.add(elapsed); active?.let { it.listened += elapsed }
                second += elapsed
                while (second >= 1) { second -= 1; sleep.tick() }
                skipOutro()
                publish()
                if (accumulator.isDue) sync()
            }
        }
    }

    private fun skipOutro() {
        val now = state.value ?: return
        val outro = graph.settings.value.podcastSkips[now.itemId]?.outroSec ?: 0
        if (outro > 0 && now.episodeId != null && now.durationMs - bookPosition() <= outro * 1000L) finished()
    }

    fun supportedMimeTypes(): List<String> = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { !it.isEncoder }.flatMap { it.supportedTypes.toList() }.filter { it.startsWith("audio/") }
        .plus(listOf("audio/mpeg", "audio/mp4", "audio/flac", "audio/ogg")).distinct()

    fun deviceInfo() = DeviceInfo(graph.settings.value.deviceId, Build.MANUFACTURER, Build.MODEL, Build.VERSION.SDK_INT, clientVersion = "0.1.0")

    /** Plays a downloaded copy when there is one, otherwise opens a server session. */
    suspend fun play(itemId: String, episodeId: String?, startAtSec: Double? = null, autoPlay: Boolean = true) {
        val current = active
        val now = state.value
        if (current != null && now?.itemId == itemId && now.episodeId == episodeId && now.error == null) {
            startAtSec?.let { seekTo((it * 1000).toLong()) }
            if (autoPlay) resume()
            return
        }
        stop()
        val session = graph.session() ?: return
        val local = graph.downloads.local(session.repo.scope, itemId, episodeId)
        val progress = session.repo.progress(itemId, episodeId)
        val resumeAt = startAtSec ?: progress?.takeUnless { it.isFinished }?.currentTime ?: 0.0
        try {
            if (local != null && local.tracks.isNotEmpty() && (!casting || isLocalOnly(itemId))) startLocal(session.repo.scope, local, resumeAt, autoPlay)
            else startRemote(itemId, episodeId, startAtSec, autoPlay)
            if (graph.settings.value.autoDownloadNext > 0) scope.launch { graph.downloadNext(itemId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            graph.log("ERROR", "player", "Could not start playback: ${e.message}")
            state.value = NowPlaying(itemId, episodeId, "Could not start playback", "", null, PlayMethod.DIRECT, emptyList(), 0, error = e.message)
        }
    }

    private fun startLocal(scopeId: String, item: LocalItem, resumeAt: Double, autoPlay: Boolean) {
        val items = item.tracks.map { track ->
            val uri = if (track.path.startsWith("content:")) Uri.parse(track.path) else Uri.fromFile(java.io.File(track.path))
            mediaItem("${item.key}#${track.index}", uri, item.title, item.author, item.coverPath)
        }
        val timeline = BookTimeline(item.tracks.map { it.duration }, item.chapters)
        load(
            Active(timeline, null, UUID.randomUUID().toString(), scopeId, resumeAt, System.currentTimeMillis()),
            NowPlaying(item.itemId, item.episodeId, item.title, item.author, item.coverPath, PlayMethod.LOCAL, item.chapters, timeline.durationMs),
            items, resumeAt, autoPlay,
        )
    }

    private suspend fun startRemote(itemId: String, episodeId: String?, startAtSec: Double?, autoPlay: Boolean) {
        val session = graph.session() ?: return
        val s = session.api.play(itemId, episodeId, PlayRequest(deviceInfo(), supportedMimeTypes()))
        val cover = session.api.coverUrl(itemId, 800)
        val items = s.audioTracks.map { t ->
            mediaItem("$itemId#${t.index}", Uri.parse(session.api.absolute(t.contentUrl)), s.displayTitle, s.displayAuthor, cover,
                mime = if (s.playMethod == 2) MimeTypes.APPLICATION_M3U8 else t.mimeType.ifEmpty { null },
                cast = CastTrack(s.id, t.index, transcode = s.playMethod == 2))
        }
        val timeline = BookTimeline(s.audioTracks.map { it.duration }, s.chapters)
        // Local unsent progress can be newer than what the server answered with.
        val unsent = session.repo.progress(itemId, episodeId)?.takeIf { it.lastUpdate > s.updatedAt && !it.isFinished }?.currentTime
        val resumeAt = startAtSec ?: unsent ?: s.currentTime
        load(
            Active(timeline, s.id, null, session.repo.scope, resumeAt, System.currentTimeMillis()),
            NowPlaying(itemId, episodeId, s.displayTitle, s.displayAuthor, cover, PlayMethod.entries.getOrElse(s.playMethod) { PlayMethod.DIRECT }, s.chapters, timeline.durationMs),
            items, resumeAt, autoPlay,
        )
    }

    private fun mediaItem(id: String, uri: Uri, title: String, author: String, artwork: String?, mime: String? = null, cast: CastTrack? = null) =
        MediaItem.Builder().setMediaId(id).setUri(uri).setMimeType(mime).setTag(cast)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(author)
                .setArtworkUri(artwork?.let { if (it.contains("://")) Uri.parse(it) else Uri.fromFile(java.io.File(it)) }).build())
            .build()

    private fun load(a: Active, now: NowPlaying, items: List<MediaItem>, resumeAt: Double, autoPlay: Boolean) {
        val p = player()
        active = a
        accumulator.take()
        pausedAt = 0
        state.value = now
        val intro = graph.settings.value.podcastSkips[now.itemId]?.introSec ?: 0
        var startMs = (resumeAt * 1000).toLong()
        if (now.episodeId != null && startMs == 0L) startMs = intro * 1000L
        val at = a.timeline.toTrackPosition(startMs)
        p.setMediaItems(items, at.trackIndex, at.offsetMs)
        p.setPlaybackSpeed(graph.settings.value.speedFor(now.itemId))
        applyAudioEffects()
        applyVolume()
        p.playWhenReady = autoPlay
        p.prepare()
        publish()
    }

    private var booster: android.media.audiofx.LoudnessEnhancer? = null

    fun applyAudioEffects() {
        val p = local ?: return
        p.skipSilenceEnabled = graph.settings.value.skipSilence
        runCatching {
            if (booster == null && graph.settings.value.volumeBoost) booster = android.media.audiofx.LoudnessEnhancer(p.audioSessionId).apply { setTargetGain(900) }
            booster?.enabled = graph.settings.value.volumeBoost
        }
    }

    fun resume() {
        val p = exo ?: return
        if (active == null) return
        if (!graph.settings.value.disableAutoRewind && pausedAt > 0) {
            val back = autoRewindMs(System.currentTimeMillis() - pausedAt)
            if (back > 0) seekTo(bookPosition() - back)
        }
        pausedAt = 0
        if (p.playbackState == Player.STATE_IDLE) p.prepare()
        p.play()
    }

    fun pause() { exo?.pause() }
    fun toggle() { if (exo?.playWhenReady == true && exo?.playbackState != Player.STATE_ENDED) pause() else resume() }

    fun seekTo(bookMs: Long) {
        val a = active ?: return
        val at = a.timeline.toTrackPosition(bookMs)
        exo?.seekTo(at.trackIndex, at.offsetMs)
        publish()
    }

    private fun jumpSeconds(forward: Boolean): Int {
        val s = graph.settings.value
        val podcast = state.value?.let { s.podcastSkips[it.itemId] }
        return if (forward) podcast?.jumpForwardSec ?: s.jumpForwardSec else podcast?.jumpBackSec ?: s.jumpBackSec
    }
    fun jumpForward() { history("seek"); seekTo(bookPosition() + jumpSeconds(true) * 1000L) }
    fun jumpBack() { history("seek"); seekTo(bookPosition() - jumpSeconds(false) * 1000L) }
    fun nextChapter() { active?.timeline?.nextChapterStartMs(bookPosition())?.let(::seekTo) }
    fun previousChapter() { active?.let { seekTo(it.timeline.previousChapterStartMs(bookPosition())) } }

    fun setSpeed(speed: Float) {
        val id = state.value?.itemId ?: ""
        graph.settings.update { it.withSpeed(id, speed) }
        exo?.setPlaybackSpeed(clampSpeed(speed))
        publish()
    }

    fun startSleep(lengthMs: Long) { sleep.start(active?.serverSessionId ?: active?.localId ?: "", lengthMs); publish() }
    fun adjustSleep(deltaMs: Long) { sleep.adjust(deltaMs); publish() }
    fun cancelSleep() { sleep.cancel(); publish() }

    private fun history(event: String) {
        val now = state.value ?: return
        val repo = graph.session()?.repo ?: return
        val position = bookPosition() / 1000.0
        scope.launch { repo.addHistory(now.itemId, now.episodeId, event, position) }
    }

    /** Saves progress locally, then reports it. Captures values first so a later book can't mix in. */
    fun sync(close: Boolean = false): Job? {
        val a = active ?: return null
        val now = state.value ?: return null
        val session = graph.session()?.takeIf { it.repo.scope == a.scope } ?: return null
        val position = bookPosition() / 1000.0
        val duration = a.timeline.durationMs / 1000.0
        val listened = accumulator.take()
        val total = a.listened
        return scope.launch {
            syncLock.withLock {
                session.repo.saveLocalProgress(now.itemId, now.episodeId, position, duration)
                var ok = true
                if (a.serverSessionId != null) {
                    try {
                        val payload = SyncPayload(position, listened, duration)
                        if (close) session.api.closeSession(a.serverSessionId, payload) else session.api.syncSession(a.serverSessionId, payload)
                        session.repo.flush()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ok = false
                        if (active === a) accumulator.restore(listened)
                        graph.log("WARN", "sync", "Progress sync failed: ${e.message}")
                    }
                } else if (a.localId != null && total >= 1 && !isLocalOnly(now.itemId)) {
                    session.repo.queueSession(LocalSession(
                        id = a.localId, libraryItemId = now.itemId, episodeId = now.episodeId,
                        mediaType = if (now.episodeId != null) "podcast" else "book", displayTitle = now.title, displayAuthor = now.author,
                        duration = duration, startTime = a.startPosition, currentTime = position, timeListening = total,
                        startedAt = a.startedAt, updatedAt = System.currentTimeMillis(), deviceInfo = deviceInfo(),
                    ))
                    ok = session.repo.flush()
                }
                if (active === a) state.value = state.value?.copy(syncFailed = !ok)
            }
        }
    }

    private fun finished() {
        val now = state.value ?: return
        if (active == null) return
        val repo = graph.session()?.repo ?: return
        val queued = upNext.value.firstOrNull()
        upNext.value = upNext.value.drop(1)
        history("finish")
        val closing = sync(close = true)
        active = null
        exo?.stop()
        state.value = null
        scope.launch {
            closing?.join()
            repo.setFinished(now.itemId, now.episodeId, true)
            if (queued != null) play(queued.itemId, queued.episodeId)
            else if (graph.settings.value.autoPlayNext) following(now.itemId, now.episodeId)?.let { play(it.first, it.second) }
        }
    }

    /** The next unfinished book of the series, or the next newer episode of the podcast. */
    private suspend fun following(itemId: String, episodeId: String?): Pair<String, String?>? = runCatching {
        val repo = graph.session()?.repo ?: return null
        val item = repo.item(itemId).value
        if (episodeId != null) {
            val episodes = item.media.episodes.sortedBy { it.publishedAt }
            val at = episodes.indexOfFirst { it.id == episodeId }
            if (at < 0) null else episodes.drop(at + 1).firstOrNull { repo.progress(itemId, it.id)?.isFinished != true }?.let { itemId to it.id }
        } else {
            val series = repo.series(item.libraryId).value.results.firstOrNull { s -> s.books.any { it.id == itemId } } ?: return null
            val books = series.books.map { it.id to it.media.metadata.seriesName?.substringAfterLast('#', "")?.trim() }
            nextInSeries(books, itemId, series.books.size) { false }.firstOrNull { repo.progress(it, null)?.isFinished != true }?.let { it to null }
        }
    }.getOrNull()

    fun applyVolume() { local?.volume = graph.settings.value.volume }

    /** Plays items one after another (collections and playlists). */
    suspend fun playQueue(items: List<Pair<String, String?>>) {
        val first = items.firstOrNull() ?: return
        play(first.first, first.second)
        upNext.value = items.drop(1).map { (id, episode) ->
            QueueEntry(id, episode, runCatching { graph.session()!!.repo.item(id).value.let { i -> i.media.episodes.firstOrNull { it.id == episode }?.title ?: i.title } }.getOrDefault("Queued item"))
        }
    }

    fun stop() {
        if (active != null) { sync(close = true); history("stop") }
        active = null
        sleep.cancel()
        ticker?.cancel()
        exo?.stop()
        exo?.clearMediaItems()
        updateShakeSensor()
        state.value = null
    }
}
