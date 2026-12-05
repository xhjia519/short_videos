package com.xmax.videodownload.ui

import android.content.Intent
import android.net.Uri
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.xmax.videodownload.data.Names
import com.xmax.videodownload.databinding.ItemTaskBinding
import com.xmax.videodownload.download.DownloadCenter
import com.xmax.videodownload.download.DownloadTask
import com.xmax.videodownload.download.TaskStatus

class TaskAdapter : ListAdapter<DownloadTask, TaskAdapter.Holder>(DIFF) {

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<DownloadTask>() {
            override fun areItemsTheSame(oldItem: DownloadTask, newItem: DownloadTask): Boolean {
                return oldItem.id == newItem.id
            }

            override fun areContentsTheSame(oldItem: DownloadTask, newItem: DownloadTask): Boolean {
                return oldItem == newItem
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemTaskBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class Holder(private val binding: ItemTaskBinding) : RecyclerView.ViewHolder(binding.root) {

        fun bind(task: DownloadTask) {
            val context = binding.root.context
            binding.taskName.text = task.fileName

            val active = task.status == TaskStatus.QUEUED || task.status == TaskStatus.RUNNING
            binding.btnCancel.isVisible = active
            binding.btnCancel.setOnClickListener { DownloadCenter.cancel(task.id) }

            binding.taskProgress.isVisible =
                task.status != TaskStatus.FAILED && task.status != TaskStatus.CANCELLED

            when (task.status) {
                TaskStatus.QUEUED -> {
                    binding.taskProgress.isIndeterminate = false
                    binding.taskProgress.progress = 0
                    binding.taskStatus.text = "等待下载…"
                }

                TaskStatus.RUNNING -> {
                    val percent = if (task.total > 0) {
                        ((task.received * 100) / task.total).toInt().coerceIn(0, 100)
                    } else {
                        0
                    }
                    binding.taskProgress.isIndeterminate = task.total <= 0
                    binding.taskProgress.progress = percent
                    binding.taskStatus.text = if (task.total > 0) {
                        "$percent% · ${Names.formatBytes(task.received)} / ${Names.formatBytes(task.total)} · ${Names.formatBytes(task.speed)}/s"
                    } else {
                        "已下载 ${Names.formatBytes(task.received)} · ${Names.formatBytes(task.speed)}/s"
                    }
                }

                TaskStatus.DONE -> {
                    binding.taskProgress.isIndeterminate = false
                    binding.taskProgress.progress = 100
                    binding.taskStatus.text = "已完成 · ${Names.formatBytes(task.received)} · 点击打开"
                }

                TaskStatus.FAILED -> {
                    binding.taskStatus.text = "失败：${task.message}"
                }

                TaskStatus.CANCELLED -> {
                    binding.taskStatus.text = "已取消"
                }
            }

            binding.root.setOnClickListener {
                if (task.status == TaskStatus.DONE) open(task)
            }
        }

        private fun open(task: DownloadTask) {
            val context = binding.root.context
            val uri = task.savedUri?.let(Uri::parse) ?: return
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, Names.mimeOf(task.fileName))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }
                .onFailure { Toast.makeText(context, "没有可打开该文件的应用", Toast.LENGTH_SHORT).show() }
        }
    }
}
