package com.xmax.videodownload.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import com.xmax.videodownload.BuildConfig
import com.xmax.videodownload.R
import com.xmax.videodownload.data.Prefs
import com.xmax.videodownload.databinding.FragmentSettingsBinding

class SettingsFragment : Fragment() {

    private var binding: FragmentSettingsBinding? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding!!.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val views = binding ?: return
        views.apiInput.setText(Prefs.apiBase(requireContext()))
        views.versionText.text =
            "XMAX 视频下载 v${BuildConfig.VERSION_NAME}\n保存位置：系统「下载 / XMAX」"

        val local = Prefs.useLocal(requireContext())
        views.switchLocal.setChecked(local)
        applyLocal(local)

        views.switchLocal.setOnCheckedChangeListener { checked ->
            applyLocal(checked)
            Prefs.setUseLocal(requireContext(), checked)
        }

        views.btnSave.setOnClickListener {
            Prefs.setUseLocal(requireContext(), views.switchLocal.isChecked)
            if (!views.switchLocal.isChecked) {
                val value = views.apiInput.text?.toString()?.trim().orEmpty()
                if (!value.startsWith("http://") && !value.startsWith("https://")) {
                    toast("接口地址需要以 http:// 或 https:// 开头")
                    return@setOnClickListener
                }
                Prefs.setApiBase(requireContext(), value)
            }
            toast("已保存")
        }

        views.btnReset.setOnClickListener {
            views.apiInput.setText(Prefs.DEFAULT_API)
            Prefs.setApiBase(requireContext(), Prefs.DEFAULT_API)
            toast("已恢复默认接口")
        }

        bindConnections(views)
    }

    private fun bindConnections(views: FragmentSettingsBinding) {
        val saved = Prefs.downloadConnections(requireContext())
        val current = when {
            saved < 0 -> -1
            saved == 0 -> 0
            saved <= 4 -> 4
            else -> 6
        }
        val buttons = listOf(
            views.chipAuto to -1,
            views.chipSingle to 0,
            views.chipFour to 4,
            views.chipSix to 6
        )

        fun highlight(value: Int) {
            buttons.forEach { (button, option) -> button.isSelected = option == value }
        }

        highlight(current)

        buttons.forEach { (button, option) ->
            button.setOnClickListener {
                if (button.isSelected) return@setOnClickListener
                highlight(option)
                Prefs.setDownloadConnections(requireContext(), option)
                toast(if (option < 0) "已设为自动，按文件大小决定线程数" else "已设为 $option 线程")
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        binding = null
    }

    private fun applyLocal(local: Boolean) {
        val views = binding ?: return
        views.apiLayout.isVisible = !local
        views.apiInput.isEnabled = !local
        views.localHint.text = if (local) {
            "已开启 · 手机独立完成解析"
        } else {
            "已关闭 · 走你自己填的解析接口"
        }
    }

    private fun toast(message: String) {
        Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
    }
}
