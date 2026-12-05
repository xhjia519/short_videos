package com.xmax.videodownload

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.animation.DecelerateInterpolator
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.xmax.videodownload.databinding.ActivityMainBinding
import com.xmax.videodownload.ui.ParseFragment
import com.xmax.videodownload.ui.SettingsFragment
import com.xmax.videodownload.ui.TasksFragment

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    companion object {
        private const val TAG_PARSE = "page_parse"
        private const val TAG_TASKS = "page_tasks"
        private const val TAG_SETTINGS = "page_settings"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.headerBadge.text = "v" + BuildConfig.VERSION_NAME

        if (supportFragmentManager.findFragmentByTag(TAG_PARSE) == null) {
            val parse = ParseFragment()
            val tasks = TasksFragment()
            val settings = SettingsFragment()
            supportFragmentManager.beginTransaction()
                .add(R.id.container, parse, TAG_PARSE)
                .add(R.id.container, tasks, TAG_TASKS)
                .hide(tasks)
                .add(R.id.container, settings, TAG_SETTINGS)
                .hide(settings)
                .commit()
        }

        binding.bottomNav.setOnItemSelectedListener { item ->
            showPage(item.itemId)
            true
        }

        if (savedInstanceState == null) {
            binding.bottomNav.selectedItemId = R.id.nav_parse
        }

        requestLegacyStorage()
    }

    private fun showPage(itemId: Int) {
        val target = when (itemId) {
            R.id.nav_tasks -> TAG_TASKS
            R.id.nav_settings -> TAG_SETTINGS
            else -> TAG_PARSE
        }
        val manager = supportFragmentManager
        val transaction = manager.beginTransaction()
        listOf(TAG_PARSE, TAG_TASKS, TAG_SETTINGS).forEach { tag ->
            val fragment: Fragment = manager.findFragmentByTag(tag) ?: return@forEach
            if (tag == target) transaction.show(fragment) else transaction.hide(fragment)
        }
        transaction.commit()
        playPageEnter(target)
    }

    private fun playPageEnter(tag: String) {
        val view = supportFragmentManager.findFragmentByTag(tag)?.view ?: return
        view.alpha = 0f
        view.translationY = 18f
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(240L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    fun openTasks() {
        binding.bottomNav.selectedItemId = R.id.nav_tasks
        showPage(R.id.nav_tasks)
    }

    private fun requestLegacyStorage() {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 100)
        }
    }
}
