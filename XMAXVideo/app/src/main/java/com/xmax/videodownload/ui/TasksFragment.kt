package com.xmax.videodownload.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.xmax.videodownload.databinding.FragmentTasksBinding
import com.xmax.videodownload.download.DownloadCenter
import kotlinx.coroutines.launch

class TasksFragment : Fragment() {

    private var binding: FragmentTasksBinding? = null
    private val adapter = TaskAdapter()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        binding = FragmentTasksBinding.inflate(inflater, container, false)
        return binding!!.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val views = binding ?: return
        views.taskList.layoutManager = LinearLayoutManager(requireContext())
        views.taskList.adapter = adapter

        views.btnClearFinished.setOnClickListener { DownloadCenter.clearFinished() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                DownloadCenter.tasks.collect { tasks ->
                    adapter.submitList(tasks)
                    views.emptyText.isVisible = tasks.isEmpty()
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        binding = null
    }
}
