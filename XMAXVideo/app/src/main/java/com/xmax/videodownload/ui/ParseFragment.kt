package com.xmax.videodownload.ui

import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import coil.load
import com.xmax.videodownload.MainActivity
import com.xmax.videodownload.data.Names
import com.xmax.videodownload.data.Prefs
import com.xmax.videodownload.databinding.FragmentParseBinding
import com.xmax.videodownload.download.DownloadCenter
import com.xmax.videodownload.download.DownloadService
import com.xmax.videodownload.download.DownloadTask
import com.xmax.videodownload.net.ParseApi
import com.xmax.videodownload.net.ParsedContent
import com.xmax.videodownload.net.QualityOption
import com.xmax.videodownload.parse.LocalParseEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class ParseFragment : Fragment() {

    private var binding: FragmentParseBinding? = null
    private var parsed: ParsedContent? = null
    private var lastClipText: String? = null
    private var selectedQuality: QualityOption? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        binding = FragmentParseBinding.inflate(inflater, container, false)
        return binding!!.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val views = binding ?: return
        views.btnPaste.setOnClickListener { pasteFromClipboard() }
        views.btnParse.setOnClickListener { parseLink() }
        views.btnDownloadVideo.setOnClickListener { downloadVideo() }
        views.btnDownloadMedia.setOnClickListener { downloadMedia() }
    }

    override fun onResume() {
        super.onResume()
        autoFillFromClipboard()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        binding = null
    }

    /** 前台时如果剪贴板里是受支持的分享链接，自动填好；输入框为空则直接解析。 */
    private fun autoFillFromClipboard() {
        val views = binding ?: return
        val text = readClipboard() ?: return
        if (text == lastClipText) return
        lastClipText = text
        if (Names.extractUrl(text).isNullOrBlank()) return
        if (views.inputText.text?.toString() == text) return
        val wasEmpty = views.inputText.text.isNullOrBlank()
        views.inputText.setText(text)
        views.inputText.setSelection(text.length)
        if (wasEmpty) {
            parseLink()
        } else {
            toast("已从剪贴板填入链接，点「解析」开始")
        }
    }

    private fun readClipboard(): String? {
        val manager = requireContext()
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        return manager.primaryClip?.getItemAt(0)?.coerceToText(requireContext())?.toString()
    }

    private fun pasteFromClipboard() {
        val views = binding ?: return
        val manager = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = manager.primaryClip?.getItemAt(0)?.coerceToText(requireContext())?.toString()
        if (text.isNullOrBlank()) {
            toast("剪贴板为空")
            return
        }
        views.inputText.setText(text)
        views.inputText.setSelection(text.length)
        if (!Names.extractUrl(text).isNullOrBlank()) parseLink()
    }

    private fun parseLink() {
        val views = binding ?: return
        val text = views.inputText.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) {
            toast("请先粘贴分享链接")
            return
        }

        setLoading(true)
        views.resultCard.isVisible = false
        val context = requireContext()
        val useLocal = Prefs.useLocal(context)
        val apiBase = Prefs.apiBase(context)
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    if (useLocal) LocalParseEngine.parse(text) else ParseApi.parse(apiBase, text)
                }
                parsed = result
                showResult(result)
            } catch (err: Exception) {
                parsed = null
                toast(err.message ?: "解析失败")
            } finally {
                setLoading(false)
            }
        }
    }

    private fun setLoading(loading: Boolean) {
        val views = binding ?: return
        views.parseProgress.isVisible = loading
        views.btnParse.isEnabled = !loading
        views.btnPaste.isEnabled = !loading
        views.btnParse.text = if (loading) "解析中…" else getString(com.xmax.videodownload.R.string.parse_action)
    }

    private fun showResult(result: ParsedContent) {
        val views = binding ?: return
        views.resultCard.isVisible = true

        val hasCover = result.cover.isNotBlank()
        views.coverCard.isVisible = hasCover
        if (hasCover) {
            views.coverImage.isVisible = true
            views.coverImage.load(result.cover) { crossfade(true) }
        } else {
            views.coverImage.isVisible = false
        }

        views.titleText.text = result.title
        views.metaText.text = listOf(result.platform, result.author)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        views.descText.text = result.description
        views.descText.isVisible = result.description.isNotBlank()

        val summary = mutableListOf<String>()
        if (result.videos.size > 1) summary += "视频 ${result.videos.size} 段"
        else if (result.hasVideo) summary += "视频 1 段"
        if (result.images.isNotEmpty()) summary += "图集 ${result.images.size} 张"
        if (result.livePhotos.isNotEmpty()) summary += "实况 ${result.livePhotos.size} 组"
        views.mediaText.text = if (summary.isEmpty()) "没有可下载的媒体" else summary.joinToString(" · ")

        // v1.4：抖音等平台的多档码流，选小档位能省一大半体积
        selectedQuality = null
        val qualities = result.qualities.filter { it.url.isNotBlank() }
        views.qualityRow.isVisible = qualities.size > 1 && result.hasVideo
        if (views.qualityRow.isVisible) {
            val labels = qualities.map { option ->
                val size = if (option.size > 0) {
                    " · ${if (option.estimated) "约 " else ""}${formatSize(option.size)}"
                } else ""
                "${option.label}$size"
            }
            val adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, labels)
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            views.qualitySpinner.adapter = adapter
            val remembered = Prefs.videoQuality(requireContext())
            val rememberedIndex = qualities.indexOfFirst { it.key == remembered }
            views.qualitySpinner.setSelection(if (rememberedIndex >= 0) rememberedIndex else 0, false)
            selectedQuality = qualities[views.qualitySpinner.selectedItemPosition]
            views.qualitySpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    selectedQuality = qualities.getOrNull(position)
                    selectedQuality?.let { Prefs.setVideoQuality(requireContext(), it.key) }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }

        views.btnDownloadVideo.isVisible = result.hasVideo
        views.btnDownloadMedia.isVisible = result.hasMedia
    }

    private fun downloadVideo() {
        val content = parsed ?: return
        val base = Names.safeName(content.title, "video")
        val tasks = mutableListOf<DownloadTask>()

        if (content.videos.size > 1) {
            content.videos.forEachIndexed { index, part ->
                val url = part.url.ifBlank { content.url }
                if (url.isNotBlank()) {
                    tasks += newTask(url, "${base}_P${index + 1}", "video")
                }
            }
        } else {
            val quality = selectedQuality
            val url = quality?.url?.takeIf { it.isNotBlank() }
                ?: content.url.ifBlank { content.videos.firstOrNull()?.url.orEmpty() }
            val tag = if (quality != null && quality.key != "original") "_${quality.label}" else ""
            if (url.isNotBlank()) {
                tasks += newTask(
                    url = url,
                    baseName = base + tag,
                    kind = "video",
                    sourceUrl = content.sourceUrl,
                    qualityKey = quality?.key.orEmpty()
                )
            }
        }
        enqueue(tasks)
    }

    private fun downloadMedia() {
        val content = parsed ?: return
        val base = Names.safeName(content.title, "media")
        val tasks = mutableListOf<DownloadTask>()

        if (content.livePhotos.isNotEmpty()) {
            content.livePhotos.forEachIndexed { index, photo ->
                val group = "${base}_实况${Names.pad2(index + 1)}"
                if (photo.image.isNotBlank()) {
                    tasks += newTask(photo.image, "${group}_照片", "image")
                }
                if (photo.video.isNotBlank()) {
                    tasks += newTask(photo.video, "${group}_视频", "video")
                }
            }
        } else {
            content.images.forEachIndexed { index, image ->
                tasks += newTask(image, "${base}_${Names.pad2(index + 1)}", "image")
            }
        }
        enqueue(tasks)
    }

    private fun newTask(
        url: String,
        baseName: String,
        kind: String,
        sourceUrl: String = "",
        qualityKey: String = ""
    ): DownloadTask {
        return DownloadTask(
            id = UUID.randomUUID().toString(),
            url = url,
            fileName = Names.fileNameWithExt(baseName, url, kind),
            kind = kind,
            referer = Names.refererFor(url),
            sourceUrl = sourceUrl,
            qualityKey = qualityKey
        )
    }

    private fun formatSize(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024 && unit < units.lastIndex) {
            value /= 1024
            unit++
        }
        return if (unit == 0) "${value.toLong()} B" else String.format("%.1f %s", value, units[unit])
    }

    private fun enqueue(tasks: List<DownloadTask>) {
        if (tasks.isEmpty()) {
            toast("这条内容没有可下载的直链")
            return
        }
        DownloadCenter.enqueue(tasks)
        DownloadService.start(requireContext())
        toast("已加入下载队列（${tasks.size} 个文件）")
        (activity as? MainActivity)?.openTasks()
    }

    private fun toast(message: String) {
        Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
    }
}
