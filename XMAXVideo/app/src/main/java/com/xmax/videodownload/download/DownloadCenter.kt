package com.xmax.videodownload.download

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 进程内下载队列。界面只读 [tasks]，由 DownloadService 负责消费队列并回写进度。
 */
object DownloadCenter {
    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    private val pending = ArrayDeque<String>()
    private val cancelled = mutableSetOf<String>()

    @Synchronized
    fun enqueue(items: List<DownloadTask>) {
        if (items.isEmpty()) return
        _tasks.update { it + items }
        items.forEach { pending.addLast(it.id) }
    }

    @Synchronized
    fun poll(): DownloadTask? {
        while (pending.isNotEmpty()) {
            val id = pending.removeFirst()
            val task = _tasks.value.firstOrNull { it.id == id } ?: continue
            if (task.status == TaskStatus.QUEUED) return task
        }
        return null
    }

    fun update(id: String, transform: (DownloadTask) -> DownloadTask) {
        _tasks.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    fun cancel(id: String) {
        cancelled += id
        update(id) {
            if (it.status == TaskStatus.QUEUED || it.status == TaskStatus.RUNNING) {
                it.copy(status = TaskStatus.CANCELLED, speed = 0, message = "已取消")
            } else {
                it
            }
        }
    }

    fun isCancelled(id: String): Boolean = cancelled.contains(id)

    fun remove(id: String) {
        cancelled -= id
        _tasks.update { list -> list.filterNot { it.id == id } }
    }

    fun clearFinished() {
        _tasks.update { list -> list.filter { it.status == TaskStatus.QUEUED || it.status == TaskStatus.RUNNING } }
    }

    fun hasPending(): Boolean = _tasks.value.any {
        it.status == TaskStatus.QUEUED || it.status == TaskStatus.RUNNING
    }
}
