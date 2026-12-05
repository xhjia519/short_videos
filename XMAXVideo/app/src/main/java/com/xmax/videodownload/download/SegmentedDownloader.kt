package com.xmax.videodownload.download

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * 分段并发下载：多路网络并发取，磁盘单队列顺序落。
 *
 * 关键点（与 v1.10 桌面端内核同一思路）：
 *  - 网络侧开 N 条连接并行拉不同区间，充分利用带宽；
 *  - 磁盘侧只保留一个写入者，按 offset 严格递增顺序追加，绝不随机定位写；
 *  - 段缓冲先进内存，乱序到达的段在 writer 里按序重排，避免写大文件时来回跳。
 */
object SegmentedDownloader {

    /** 小于该体积不做分段，单流更快也省内存。 */
    private const val MIN_SIZE = 2L * 1024 * 1024
    private const val SEG_MIN = 512L * 1024
    private const val SEG_MAX = 4L * 1024 * 1024
    private const val MAX_CONN = 6

    /** 内存里最多堆这么多待写数据，超过就让取数协程等待（背压）。 */
    private const val MAX_PENDING_BYTES = 48L * 1024 * 1024

    /** 允许服务器忽略 Range 时的判定窗口：段起点必须与请求一致。 */
    class RangeUnsupported(message: String) : IOException(message)

    fun planConnection(total: Long, requested: Int = -1): Int {
        if (total < MIN_SIZE) return 1
        if (requested == 0) return 1
        val bySize = (total / (768L * 1024)).toInt().coerceAtLeast(1)
        val wanted = if (requested > 0) requested else MAX_CONN
        return minOf(wanted, MAX_CONN, bySize).coerceAtLeast(1)
    }

    fun segmentSize(total: Long, conn: Int): Long {
        val raw = total / (conn.toLong() * 4L)
        return raw.coerceIn(SEG_MIN, SEG_MAX)
    }

    /**
     * 下载到 [target]（会被覆盖）。总时长进度通过 [onProgress] 回调，
     * 参数为「已写入字节数 / 瞬时速度（字节每秒）」。
     */
    suspend fun download(
        client: OkHttpClient,
        base: Request,
        total: Long,
        connections: Int,
        target: File,
        cancelled: () -> Boolean,
        partDir: File? = null,
        onProgress: (received: Long, speed: Long) -> Unit
    ) {
        val conn = connections.coerceIn(1, MAX_CONN)
        val segSize = segmentSize(total, conn)

        val segments = ArrayList<Segment>()
        var cursor = 0L
        var index = 0
        while (cursor < total) {
            val end = minOf(cursor + segSize - 1, total - 1)
            segments += Segment(index++, cursor, end)
            cursor = end + 1
        }

        val permits = maxOf(conn, (MAX_PENDING_BYTES / segSize).toInt().coerceAtLeast(conn * 2))
        val gate = Semaphore(permits)
        val channel = Channel<Chunk>(Channel.UNLIMITED)
        val cursorIndex = AtomicInteger(0)
        val stash = HashMap<Int, Chunk>()

        target.parentFile?.mkdirs()

        // v1.4：每段单独落一个小文件，重连时只补没下完的段；
        // meta 记录总长度，换链接后长度变了就整批作废，避免拼错文件。
        val meta = partDir?.let { dir ->
            dir.mkdirs()
            val metaFile = File(dir, "meta.txt")
            val cachedTotal = metaFile.readTextOrNull()?.toLongOrNull()
            if (cachedTotal != total) {
                dir.listFiles()?.forEach { it.delete() }
                metaFile.writeText(total.toString())
            }
            dir
        }
        fun segFile(index: Int): File? = meta?.let { File(it, "seg-$index") }

        coroutineScope {
            repeat(conn) {
                launch(Dispatchers.IO) {
                    while (true) {
                        if (cancelled()) throw CancelledException()
                        val idx = cursorIndex.getAndIncrement()
                        if (idx >= segments.size) break
                        val seg = segments[idx]
                        val cached = segFile(seg.index)?.takeIf { file ->
                            file.exists() && file.length() == seg.end - seg.start + 1
                        }?.readBytes()
                        if (cached != null) {
                            // 已完成的段直接从磁盘回灌写队列，不再走网络（也没占信号量）
                            channel.send(Chunk(seg.index, cached, holdsPermit = false))
                            continue
                        }
                        gate.acquire()
                        val data = fetchSegment(client, base, seg, cancelled, segFile(seg.index))
                        channel.send(Chunk(seg.index, data, holdsPermit = true))
                    }
                }
            }

            launch(Dispatchers.IO) {
                var nextIndex = 0
                var written = 0L
                var lastBytes = 0L
                var lastAt = System.currentTimeMillis()
                FileOutputStream(target, false).use { out ->
                    while (nextIndex < segments.size) {
                        if (cancelled()) throw CancelledException()
                        val chunk = channel.receive()
                        if (chunk.index != nextIndex) {
                            stash[chunk.index] = chunk
                            continue
                        }
                        out.write(chunk.data)
                        written += chunk.data.size
                        if (chunk.holdsPermit) gate.release()
                        nextIndex++
                        while (true) {
                            val cached = stash.remove(nextIndex) ?: break
                            out.write(cached.data)
                            written += cached.data.size
                            if (cached.holdsPermit) gate.release()
                            nextIndex++
                        }
                        val now = System.currentTimeMillis()
                        val elapsed = now - lastAt
                        if (elapsed >= 300) {
                            val speed = (written - lastBytes) * 1000L / elapsed.coerceAtLeast(1)
                            lastAt = now
                            lastBytes = written
                            onProgress(written, speed)
                        }
                    }
                    out.flush()
                    out.fd.sync()
                    onProgress(written, 0)
                }
            }
        }
    }

    private fun fetchSegment(
        client: OkHttpClient,
        base: Request,
        seg: Segment,
        cancelled: () -> Boolean,
        segFile: File? = null
    ): ByteArray {
        val length = (seg.end - seg.start + 1).toInt()
        val request = base.newBuilder()
            .header("Range", "bytes=${seg.start}-${seg.end}")
            .header("Accept-Encoding", "identity")
            .build()
        client.newCall(request).execute().use { response ->
            if (response.code == 200 && seg.start > 0) {
                throw RangeUnsupported("服务器不支持分段下载")
            }
            if (response.code != 206 && response.code != 200) {
                throw IOException("下载失败：HTTP ${response.code}（直链可能已过期，请重新解析）")
            }
            val body = response.body ?: throw IOException("响应内容为空")
            val buffer = ByteArray(length)
            var offset = 0
            body.byteStream().use { input ->
                while (offset < length) {
                    if (cancelled()) throw CancelledException()
                    val read = input.read(buffer, offset, length - offset)
                    if (read < 0) break
                    offset += read
                }
            }
            if (offset != length) {
                throw IOException("分片数据不完整（${offset}/${length} 字节）")
            }
            segFile?.writeBytes(buffer)
            return buffer
        }
    }

    /** 清空断点缓存（切换直链后长度不一致或用户取消时调用）。 */
    fun clearParts(partDir: File?) {
        if (partDir == null) return
        partDir.listFiles()?.forEach { it.delete() }
        partDir.delete()
    }

    private fun File.readTextOrNull(): String? = try { readText() } catch (_: Exception) { null }

    private data class Segment(val index: Int, val start: Long, val end: Long)

    /** holdsPermit：这段是否走过网络取数（占用了信号量），决定写完要不要归还。 */
    private data class Chunk(val index: Int, val data: ByteArray, val holdsPermit: Boolean)
}
