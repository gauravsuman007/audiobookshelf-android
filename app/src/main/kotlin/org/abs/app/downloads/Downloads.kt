package org.abs.app.downloads

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.documentfile.provider.DocumentFile
import androidx.work.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import org.abs.app.R
import org.abs.app.data.AbsDao
import org.abs.app.data.DownloadRow
import org.abs.app.graph
import org.abs.model.*
import org.abs.network.AbsJson
import java.io.File
import java.io.IOException

enum class DownloadState { QUEUED, RUNNING, DONE, FAILED }

@Serializable data class DownloadJob(val item: LocalItem, val files: List<PlannedFileDto>, val folder: String? = null)
@Serializable data class PlannedFileDto(val url: String, val name: String, val size: Long, val kind: String)

data class DownloadStatus(val scope: String, val key: String, val state: DownloadState, val job: DownloadJob, val doneBytes: Long, val totalBytes: Long)

/** Fetches one file, resuming a partial one with a Range request. */
suspend fun fetchResumable(http: OkHttpClient, url: String, target: File, onBytes: suspend (Long) -> Unit) = withContext(Dispatchers.IO) {
    val part = File(target.path + ".part")
    val have = if (part.exists()) part.length() else 0L
    val request = Request.Builder().url(url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
    http.newCall(request).execute().use { response ->
        // 416 with a partial file means the previous run already received everything.
        if (!(response.code == 416 && have > 0)) {
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val append = response.code == 206 && have > 0
            var total = if (append) have else 0L
            java.io.FileOutputStream(part, append).use { out ->
                val input = response.body.byteStream()
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    total += n
                    onBytes(total)
                }
            }
        }
    }
    if (!part.renameTo(target)) throw IOException("Could not save ${target.name}")
}

class Downloads(private val context: Context, private val dao: AbsDao) {
    private fun decode(row: DownloadRow) =
        DownloadStatus(row.scope, row.key, DownloadState.valueOf(row.state), AbsJson.decodeFromString(row.json), row.doneBytes, row.totalBytes)

    val all: Flow<List<DownloadStatus>> = dao.downloads().map { rows -> rows.mapNotNull { runCatching { decode(it) }.getOrNull() } }

    fun root(scope: String): File = File(context.getExternalFilesDir(null) ?: context.filesDir, "downloads/${safeFileName(scope)}")
    private fun directory(scope: String, item: LocalItem) =
        File(root(scope), safeFileName(item.itemId) + (item.episodeId?.let { "-" + safeFileName(it) } ?: ""))

    suspend fun addImported(scope: String, item: LocalItem) {
        val job = DownloadJob(item, emptyList())
        dao.putDownload(DownloadRow(scope, item.key, DownloadState.DONE.name, AbsJson.encodeToString(DownloadJob.serializer(), job), item.size, item.size, System.currentTimeMillis()))
    }

    /** The finished local copy, or null when absent or files have gone missing. */
    suspend fun local(scope: String, itemId: String, episodeId: String?): LocalItem? {
        val row = dao.download(scope, progressKey(itemId, episodeId)) ?: return null
        val status = decode(row)
        return status.job.item.takeIf { status.state == DownloadState.DONE && missing(it).isEmpty() }
    }

    suspend fun allLocal(): List<LocalItem> {
        val scope = context.graph.session()?.repo?.scope ?: return emptyList()
        return dao.downloadsFor(scope).map(::decode).filter { it.state == DownloadState.DONE }.map { it.job.item }
    }

    fun exists(path: String): Boolean =
        if (path.startsWith("content:")) DocumentFile.fromSingleUri(context, Uri.parse(path))?.exists() == true else File(path).exists()

    fun missing(item: LocalItem): List<String> = (item.tracks.map { it.path } + listOfNotNull(item.ebookPath)).filterNot(::exists)

    /** [folder] is a SAF tree the user picked; null keeps files in app storage. */
    suspend fun enqueue(scope: String, item: LibraryItem, episodeId: String?, folder: String?, cellularAllowed: Boolean) {
        val episode = item.media.episodes.firstOrNull { it.id == episodeId }
        val local = LocalItem(
            itemId = item.id, episodeId = episodeId, libraryId = item.libraryId, mediaType = item.mediaType,
            title = episode?.title ?: item.title, author = if (episode != null) item.title else item.author,
            duration = episode?.duration ?: item.media.duration, chapters = episode?.chapters ?: item.media.chapters,
            ebookFormat = item.media.ebookFile?.ebookFormat.takeIf { episodeId == null }, podcastTitle = item.title.takeIf { episode != null },
        )
        val files = planDownload(item, episodeId)
        if (files.none { it.kind != PlannedFile.Kind.COVER }) return
        val tracks = if (episode != null) listOfNotNull(episode.audioTrack) else item.media.tracks
        val job = DownloadJob(
            local.copy(tracks = files.filter { it.kind == PlannedFile.Kind.AUDIO }.mapIndexed { i, f ->
                LocalTrack(i + 1, f.name, "", tracks[i].duration, f.size, tracks[i].mimeType)
            }),
            files.map { PlannedFileDto(it.url, it.name, it.size, it.kind.name) }, folder,
        )
        dao.putDownload(DownloadRow(scope, local.key, DownloadState.QUEUED.name, AbsJson.encodeToString(DownloadJob.serializer(), job), 0, files.sumOf { it.size }, System.currentTimeMillis()))
        start(scope, local.key, cellularAllowed)
    }

    fun start(scope: String, key: String, cellularAllowed: Boolean) {
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf("scope" to scope, "key" to key))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(if (cellularAllowed) NetworkType.CONNECTED else NetworkType.UNMETERED).build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("download:$scope:$key", ExistingWorkPolicy.REPLACE, request)
    }

    /** Cancels if running and removes every file of the item. */
    suspend fun delete(scope: String, key: String) {
        WorkManager.getInstance(context).cancelUniqueWork("download:$scope:$key")
        val row = dao.download(scope, key) ?: return
        val job = decode(row).job
        withContext(Dispatchers.IO) {
            (job.item.tracks.map { it.path } + listOfNotNull(job.item.ebookPath, job.item.coverPath)).filter { it.startsWith("content:") }
                .forEach { runCatching { DocumentFile.fromSingleUri(context, Uri.parse(it))?.delete() } }
            directory(scope, job.item).deleteRecursively()
        }
        dao.deleteDownload(scope, key)
    }

    suspend fun update(scope: String, item: LocalItem) {
        val row = dao.download(scope, item.key) ?: return
        val job = decode(row).job
        dao.putDownload(row.copy(json = AbsJson.encodeToString(DownloadJob.serializer(), job.copy(item = item))))
    }

    suspend fun deleteTrack(scope: String, item: LocalItem, path: String) {
        withContext(Dispatchers.IO) {
            if (path.startsWith("content:")) DocumentFile.fromSingleUri(context, Uri.parse(path))?.delete() else File(path).delete()
        }
        update(scope, item.copy(tracks = item.tracks.filterNot { it.path == path }.mapIndexed { i, t -> t.copy(index = i + 1) },
            ebookPath = item.ebookPath.takeUnless { it == path }, chapters = emptyList()))
    }

    /** Called by the worker. Returns false when it should be retried. */
    suspend fun run(scope: String, key: String, http: OkHttpClient, base: String, onProgress: suspend (Long, Long) -> Unit) {
        val row = dao.download(scope, key) ?: return
        val job = decode(row).job
        val dir = directory(scope, job.item).apply { mkdirs() }
        var finished = 0L
        var lastReport = 0L
        dao.putDownload(row.copy(state = DownloadState.RUNNING.name))
        for (file in job.files) {
            val target = File(dir, safeFileName(file.name))
            if (!target.exists()) fetchResumable(http, base + file.url, target) { bytes ->
                val now = System.currentTimeMillis()
                if (now - lastReport > 700) {
                    lastReport = now
                    dao.putDownload(row.copy(state = DownloadState.RUNNING.name, doneBytes = finished + bytes))
                    onProgress(finished + bytes, row.totalBytes)
                }
            }
            finished += target.length()
        }
        // Move into the user's folder only once every file arrived.
        fun place(name: String, mime: String): String {
            val source = File(dir, safeFileName(name))
            val tree = job.folder?.let { DocumentFile.fromTreeUri(context, Uri.parse(it)) } ?: return source.path
            val folderName = safeFileName(job.item.title)
            val folder = tree.findFile(folderName) ?: tree.createDirectory(folderName) ?: throw IOException("Cannot write to the chosen folder")
            folder.findFile(source.name)?.delete()
            val doc = folder.createFile(mime, source.name) ?: throw IOException("Cannot create ${source.name}")
            context.contentResolver.openOutputStream(doc.uri)?.use { out -> source.inputStream().use { it.copyTo(out) } } ?: throw IOException("Cannot write ${source.name}")
            source.delete()
            return doc.uri.toString()
        }
        var audio = 0
        var item = job.item
        val tracks = item.tracks.toMutableList()
        for (file in job.files) when (PlannedFile.Kind.valueOf(file.kind)) {
            PlannedFile.Kind.AUDIO -> { val t = tracks[audio]; tracks[audio] = t.copy(path = place(file.name, t.mimeType.ifEmpty { "audio/mpeg" }), size = file.size); audio++ }
            PlannedFile.Kind.EBOOK -> item = item.copy(ebookPath = place(file.name, "application/octet-stream"))
            PlannedFile.Kind.COVER -> item = item.copy(coverPath = File(dir, file.name).path)
        }
        val done = job.copy(item = item.copy(tracks = tracks))
        dao.putDownload(row.copy(state = DownloadState.DONE.name, json = AbsJson.encodeToString(DownloadJob.serializer(), done), doneBytes = finished, totalBytes = finished))
    }

    suspend fun fail(scope: String, key: String) { dao.download(scope, key)?.let { dao.putDownload(it.copy(state = DownloadState.FAILED.name)) } }

    /** On startup: anything marked running without a live worker is queued again. */
    suspend fun resumeInterrupted(scope: String, cellularAllowed: Boolean) {
        dao.downloadsFor(scope).filter { it.state == DownloadState.RUNNING.name || it.state == DownloadState.QUEUED.name }.forEach { row ->
            val infos = withContext(Dispatchers.IO) { WorkManager.getInstance(context).getWorkInfosForUniqueWork("download:$scope:${row.key}").get() }
            // A cancelled download was stopped on purpose: offer retry instead of restarting it.
            if (infos.any { it.state == androidx.work.WorkInfo.State.CANCELLED }) fail(scope, row.key)
            else if (infos.none { !it.state.isFinished }) start(scope, row.key, cellularAllowed)
        }
    }
}

class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private fun info(done: Long, total: Long): ForegroundInfo {
        NotificationManagerCompat.from(applicationContext).createNotificationChannel(
            NotificationChannelCompat.Builder("downloads", NotificationManagerCompat.IMPORTANCE_LOW).setName("Downloads").build(),
        )
        val n = NotificationCompat.Builder(applicationContext, "downloads").setSmallIcon(R.drawable.ic_launcher).setContentTitle("Downloading")
            .addAction(0, "Cancel", androidx.work.WorkManager.getInstance(applicationContext).createCancelPendingIntent(id))
            .setProgress(100, if (total > 0) (done * 100 / total).toInt() else 0, total <= 0).setOngoing(true).build()
        val id = id.hashCode()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(id, n)
    }

    override suspend fun getForegroundInfo() = info(0, 0)

    override suspend fun doWork(): Result {
        val graph = applicationContext.graph
        val scope = inputData.getString("scope") ?: return Result.failure()
        val key = inputData.getString("key") ?: return Result.failure()
        val session = graph.session()?.takeIf { it.repo.scope == scope } ?: return Result.failure().also { graph.downloads.fail(scope, key) }
        return try {
            runCatching { setForeground(info(0, 0)) }
            graph.downloads.run(scope, key, session.http, session.api.base) { done, total -> runCatching { setForeground(info(done, total)) } }
            Result.success()
        } catch (e: CancellationException) {
            // The notification's Cancel button; other stops are retried by the system.
            if (Build.VERSION.SDK_INT >= 31 && stopReason == androidx.work.WorkInfo.STOP_REASON_CANCELLED_BY_APP)
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { graph.downloads.fail(scope, key) }
            throw e
        } catch (e: Exception) {
            graph.log("ERROR", "download", "Download failed: ${e.message}")
            if (e is IOException && runAttemptCount < 3) Result.retry() else Result.failure().also { graph.downloads.fail(scope, key) }
        }
    }
}
