package com.xmax.videodownload.download

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.xmax.videodownload.App
import com.xmax.videodownload.MainActivity
import com.xmax.videodownload.data.Names
import com.xmax.videodownload.data.Prefs
import com.xmax.videodownload.net.ParseApi
import com.xmax.videodownload.parse.LocalParseEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class CancelledException : Exception("已取消")

private data class Meta(val total: Long, val ranged: Boolean)

class DownloadService : Service() {

    companion object {
        const val ACTION_CANCEL = "com.xmax.videodownload.action.CANCEL"
        const val EXTRA_ID = "task_id"
        private const val NOTIF_ID = 1001
        private const val TASK_NOTIF_BASE = 2000
        private const val COPY_BUFFER = 256 * 1024
        private const val MAX_REFRESH = 3

        /** 同时下载的任务数：手机网络与存储有限，2 个足够跑满带宽又不互相拖慢 */
        private const val MAX_PARALLEL = 2

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, DownloadService::class.java)
            )
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var worker: Job? = null
    /** 每个任务单独节流，避免两个并发任务互相压制通知刷新 */
    private val lastNotifyAt = ConcurrentHashMap<String, Long>()
    private val gate = Semaphore(MAX_PARALLEL)
    private val notificationManager by lazy {
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    }
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        App.createDownloadChannel(this)
        startForeground(NOTIF_ID, buildNotification("准备下载…", 0, true))
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            intent.getStringExtra(EXTRA_ID)?.let { DownloadCenter.cancel(it) }
        }
        startWorker()
        return START_NOT_STICKY
    }

    private fun startWorker() {
        if (worker?.isActive == true) return
        worker = scope.launch {
            try {
                while (true) {
                    // 最多 MAX_PARALLEL 个任务同时在跑，其余排队
                    coroutineScope {
                        while (true) {
                            val task = DownloadCenter.poll() ?: break
                            gate.acquire()
                            launch {
                                try {
                                    runTask(task)
                                } finally {
                                    gate.release()
                                }
                            }
                        }
                    }
                    // 子任务全部结束后，若期间又进来新任务，再跑一轮
                    if (!DownloadCenter.hasPending()) break
                }
            } finally {
                withContext(Dispatchers.Main) {
                    stopForeground(true)
                    stopSelf()
                }
            }
        }
    }

    private suspend fun runTask(task: DownloadTask) {
        DownloadCenter.update(task.id) { it.copy(status = TaskStatus.RUNNING, message = "连接中…") }
        notifyTask(task, 0, 0)
        notifySummary()

        // 每个任务一个独立的断点目录，失败/重连后段文件保留，下次只补缺的段
        val partDir = File(File(cacheDir, "xmax_dl"), "parts-${task.id}")
        var currentUrl = task.url
        var refreshed = 0

        while (true) {
            val request = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", Names.UA)
                .header("Referer", task.referer)
                .header("Accept", "*/*")
                .build()

            try {
                val meta = probe(request)
                val requested = Prefs.downloadConnections(this)
                val connections =
                    if (meta.total > 0 && meta.ranged) {
                        SegmentedDownloader.planConnection(meta.total, requested)
                    } else {
                        1
                    }

                if (connections > 1) {
                    try {
                        downloadSegmented(task, request, meta.total, connections, partDir)
                        return
                    } catch (_: SegmentedDownloader.RangeUnsupported) {
                        // 服务器其实不支持 Range，退回单流；断点段不再可用
                        SegmentedDownloader.clearParts(partDir)
                    }
                }
                downloadSingle(task, request)
                return
            } catch (_: CancelledException) {
                markCancelled(task)
                return
            } catch (err: Exception) {
                if (DownloadCenter.isCancelled(task.id)) {
                    markCancelled(task)
                    return
                }
                if (!shouldRetry(err) || refreshed >= MAX_REFRESH || task.sourceUrl.isBlank()) {
                    markFailed(task, err)
                    return
                }
                refreshed += 1
                DownloadCenter.update(task.id) {
                    it.copy(speed = 0, message = "连接中断，正在重新解析（$refreshed/$MAX_REFRESH）…")
                }
                notifyTask(task, 0, 0)
                val fresh = refreshUrl(task)
                if (fresh.isNullOrBlank()) {
                    markFailed(task, err)
                    return
                }
                currentUrl = fresh
            }
        }
    }

    /** 只对网络类错误重连；磁盘写入 / 文件保存失败换链接也没用。 */
    private fun shouldRetry(err: Exception): Boolean {
        val message = err.message.orEmpty()
        return listOf("HTTP 403", "HTTP 404", "HTTP 410", "超时", "不完整", "中断", "连接", "timeout")
            .any { message.contains(it, ignoreCase = true) }
    }

    /** 用原始分享链接重新解析，并按用户选中的档位取新直链。 */
    private suspend fun refreshUrl(task: DownloadTask): String? = withContext(Dispatchers.IO) {
        try {
            val content = if (Prefs.useLocal(this@DownloadService)) {
                LocalParseEngine.parse(task.sourceUrl)
            } else {
                ParseApi.parse(Prefs.apiBase(this@DownloadService), task.sourceUrl)
            }
            val byQuality = content.qualities.firstOrNull { it.key == task.qualityKey }?.url
            byQuality?.takeIf { it.isNotBlank() }
                ?: content.url.takeIf { it.isNotBlank() }
                ?: content.videos.firstOrNull()?.url?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    /** 用一次 1 字节的 Range 请求问出总长度与是否支持分段。 */
    private fun probe(request: Request): Meta {
        val probeRequest = request.newBuilder()
            .header("Range", "bytes=0-0")
            .header("Accept-Encoding", "identity")
            .build()
        client.newCall(probeRequest).execute().use { response ->
            when {
                response.code == 206 -> {
                    val contentRange = response.header("Content-Range").orEmpty()
                    val total = contentRange.substringAfterLast('/', "").trim().toLongOrNull() ?: -1L
                    response.body?.close()
                    return Meta(total, total > 0)
                }
                response.code == 200 -> {
                    val total = response.body?.contentLength() ?: -1L
                    response.body?.close()
                    return Meta(total, false)
                }
                response.code == 416 -> {
                    response.body?.close()
                    return Meta(-1L, false)
                }
                else -> throw IOException("下载失败：HTTP ${response.code}（直链可能已过期，请重新解析）")
            }
        }
    }

    /** 多路并发取 + 顺序落盘，先写应用私有临时文件，完成后再入库相册。 */
    private suspend fun downloadSegmented(
        task: DownloadTask,
        request: Request,
        total: Long,
        connections: Int,
        partDir: File
    ) {
        val dir = File(cacheDir, "xmax_dl").apply { mkdirs() }
        val part = File(dir, "${task.id}.part")
        if (part.exists()) part.delete()

        DownloadCenter.update(task.id) {
            it.copy(total = total, message = "$connections 线程并发下载")
        }

        try {
            SegmentedDownloader.download(
                client = client,
                base = request,
                total = total,
                connections = connections,
                target = part,
                cancelled = { DownloadCenter.isCancelled(task.id) },
                partDir = partDir
            ) { received, speed ->
                DownloadCenter.update(task.id) {
                    it.copy(received = received, total = total, speed = speed)
                }
                notifyProgress(task, received, total)
            }

            if (part.length() != total) {
                throw IOException("文件不完整（${part.length()}/$total 字节）")
            }

            DownloadCenter.update(task.id) { it.copy(speed = 0, message = "正在保存…") }
            val uri = MediaSaver.create(
                this,
                MediaSaver.uniqueName(this, task.fileName),
                Names.mimeOf(task.fileName)
            )
            try {
                copyInto(part, uri, task)
                MediaSaver.finish(this, uri)
                SegmentedDownloader.clearParts(partDir)
                DownloadCenter.update(task.id) {
                    it.copy(
                        status = TaskStatus.DONE,
                        received = total,
                        total = total,
                        speed = 0,
                        message = "已保存到 下载/XMAX",
                        savedUri = uri.toString()
                    )
                }
                notifyFinish(task, true)
                notifySummary()
            } catch (err: Exception) {
                MediaSaver.delete(this, uri)
                throw err
            }
        } finally {
            part.delete()
        }
    }

    /** 不支持分段时的单流下载，直接写入系统下载目录。 */
    private fun downloadSingle(task: DownloadTask, request: Request) {
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("下载失败：HTTP ${response.code}（直链可能已过期，请重新解析）")
            }
            val body = response.body ?: throw IOException("响应内容为空")
            val total = body.contentLength()
            val target: Uri = MediaSaver.create(
                this,
                MediaSaver.uniqueName(this, task.fileName),
                Names.mimeOf(task.fileName)
            )

            try {
                var received = 0L
                val output = contentResolver.openOutputStream(target)
                    ?: throw IOException("无法写入系统下载目录")
                output.use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        var lastTick = 0L
                        val startedAt = SystemClock.elapsedRealtime()
                        while (true) {
                            if (DownloadCenter.isCancelled(task.id)) throw CancelledException()
                            val read = input.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            received += read
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastTick >= 300) {
                                lastTick = now
                                val speed = received * 1000 / (now - startedAt).coerceAtLeast(1)
                                DownloadCenter.update(task.id) {
                                    it.copy(
                                        received = received,
                                        total = if (total > 0) total else received,
                                        speed = speed
                                    )
                                }
                                notifyProgress(task, received, total)
                            }
                        }
                    }
                }

                if (received < 512) {
                    throw IOException("文件仅 $received 字节，可能不是有效的媒体文件")
                }

                MediaSaver.finish(this, target)
                DownloadCenter.update(task.id) {
                    it.copy(
                        status = TaskStatus.DONE,
                        received = received,
                        total = if (total > 0) total else received,
                        speed = 0,
                        message = "已保存到 下载/XMAX",
                        savedUri = target.toString()
                    )
                }
                notifyFinish(task, true)
                notifySummary()
            } catch (err: Exception) {
                MediaSaver.delete(this, target)
                throw err
            }
        }
    }

    private fun copyInto(src: File, uri: Uri, task: DownloadTask) {
        val output = contentResolver.openOutputStream(uri)
            ?: throw IOException("无法写入系统下载目录")
        output.use { out ->
            src.inputStream().use { input ->
                val buffer = ByteArray(COPY_BUFFER)
                while (true) {
                    if (DownloadCenter.isCancelled(task.id)) throw CancelledException()
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                }
                out.flush()
            }
        }
    }

    /** 单任务进度通知：500ms 节流，按任务 id 独立计时 */
    private fun notifyProgress(task: DownloadTask, received: Long, total: Long) {
        val now = SystemClock.elapsedRealtime()
        val last = lastNotifyAt[task.id] ?: 0L
        if (now - last < 500) return
        lastNotifyAt[task.id] = now
        notifyTask(task, received, total)
    }

    private fun notifyTask(task: DownloadTask, received: Long, total: Long) {
        notificationManager.notify(
            taskNotifId(task.id),
            buildNotification(task.fileName, received, total)
        )
    }

    /** 前台常驻通知：汇总所有在跑任务的总体进度 */
    private fun notifySummary() {
        val running = DownloadCenter.tasks.value.filter { it.status == TaskStatus.RUNNING }
        if (running.isEmpty()) return
        val total = running.sumOf { it.total }
        val received = running.sumOf { it.received }
        val text = if (running.size == 1) running.first().fileName else "${running.size} 个任务下载中"
        val percent = if (total > 0) (received * 100 / total).toInt().coerceIn(0, 100) else 0
        notificationManager.notify(
            NOTIF_ID,
            buildNotification(text, percent, total <= 0)
        )
    }

    /** 完成后把进度通知换成一次性结果通知，下拉栏可点开 App */
    private fun notifyFinish(task: DownloadTask, ok: Boolean) {
        lastNotifyAt.remove(task.id)
        // 失败文案刚写回 DownloadCenter，这里按 id 取最新状态
        val current = DownloadCenter.tasks.value.firstOrNull { it.id == task.id } ?: task
        val note = NotificationCompat.Builder(this, App.CHANNEL_DOWNLOAD)
            .setSmallIcon(
                if (ok) android.R.drawable.stat_sys_download_done
                else android.R.drawable.stat_notify_error
            )
            .setContentTitle(if (ok) "下载完成" else "下载失败")
            .setContentText(if (ok) current.fileName else current.message.ifBlank { current.fileName })
            .setContentIntent(appIntent())
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        notificationManager.notify(taskNotifId(task.id), note)
    }

    private fun markCancelled(task: DownloadTask) {
        lastNotifyAt.remove(task.id)
        notificationManager.cancel(taskNotifId(task.id))
        DownloadCenter.update(task.id) {
            it.copy(status = TaskStatus.CANCELLED, speed = 0, message = "已取消")
        }
        notifySummary()
    }

    private fun markFailed(task: DownloadTask, err: Exception) {
        DownloadCenter.update(task.id) {
            it.copy(
                status = TaskStatus.FAILED,
                speed = 0,
                message = err.message ?: "下载失败"
            )
        }
        notifyFinish(task, false)
        notifySummary()
    }

    private fun taskNotifId(taskId: String): Int = TASK_NOTIF_BASE + (taskId.hashCode() and 0x7FF)

    private fun appIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun buildNotification(fileName: String, progress: Long, total: Long): Notification {
        val indeterminate = total <= 0
        val percent = if (total > 0) ((progress * 100) / total).toInt().coerceIn(0, 100) else 0
        return buildNotification(fileName, percent, indeterminate)
    }

    private fun buildNotification(text: String, percent: Int, indeterminate: Boolean): Notification {
        return NotificationCompat.Builder(this, App.CHANNEL_DOWNLOAD)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("XMAX 下载")
            .setContentText(text)
            .setContentIntent(appIntent())
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, percent, indeterminate)
            .build()
    }
}
