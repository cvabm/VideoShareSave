package com.cvabm.videosharesave

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.MediaController
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.cvabm.videosharesave.databinding.ActivityMainBinding
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private val viewModel: ShareViewModel by viewModels()
    private var playing = false
    private var loadedPath: String? = null

    private val requestStorage = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) viewModel.saveAll()
        else viewModel.permissionDenied()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setSupportActionBar(binding.toolbar)

        binding.saveButton.setOnClickListener { ensurePermissionThenSave() }
        binding.openButton.setOnClickListener { openLastSaved() }
        binding.playButton.setOnClickListener { togglePlay() }
        binding.videoView.setOnCompletionListener {
            playing = false
            binding.playButton.setImageResource(R.drawable.ic_play)
            binding.playButton.contentDescription = getString(R.string.play)
            binding.thumbnail.isVisible = binding.thumbnail.drawable != null
            binding.playButton.isVisible = true
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { render(it) }
            }
        }

        handleIntent(intent, isNewLaunch = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent, isNewLaunch = false)
    }

    override fun onPause() {
        super.onPause()
        if (binding.videoView.isPlaying) {
            binding.videoView.pause()
            playing = false
            binding.playButton.setImageResource(R.drawable.ic_play)
            binding.playButton.isVisible = true
        }
    }

    override fun onDestroy() {
        binding.videoView.stopPlayback()
        super.onDestroy()
    }

    private fun handleIntent(intent: Intent?, isNewLaunch: Boolean) {
        if (ShareImport.isShareIntent(intent) && ShareImport.extractUris(intent).isNotEmpty()) {
            stopPlayback()
            viewModel.importShare(intent)
        } else if (isNewLaunch) {
            viewModel.resetIdle()
        }
    }

    private fun render(state: UiState) {
        val hasVideos = state.videos.isNotEmpty()
        binding.emptyPanel.isVisible = !hasVideos && !state.loading
        binding.sharePanel.isVisible = hasVideos || state.loading || state.status.isNotEmpty()

        binding.progress.isVisible = state.loading
        binding.progress.isIndeterminate = true
        binding.saveButton.isEnabled = hasVideos && !state.loading
        binding.saveButton.text = when {
            state.loading -> getString(R.string.saving)
            state.videos.size > 1 -> getString(R.string.save_all)
            else -> getString(R.string.save_to_gallery)
        }

        binding.status.isVisible = state.status.isNotEmpty()
        binding.status.text = state.status
        binding.status.setTextColor(
            ContextCompat.getColor(
                this,
                if (state.error) R.color.error else R.color.text_secondary
            )
        )
        if (state.lastSavedUri != null && !state.error) {
            binding.status.setTextColor(ContextCompat.getColor(this, R.color.success))
        }

        binding.openButton.isVisible = state.lastSavedUri != null && !state.loading

        val first = state.videos.firstOrNull()
        if (first != null) {
            binding.fileName.text = first.displayName
            binding.fileMeta.text = formatMeta(first)
            binding.extraCount.isVisible = state.videos.size > 1
            if (state.videos.size > 1) {
                binding.extraCount.text = "另外还有 ${state.videos.size - 1} 部影片将一并保存"
            }
            if (state.thumbnail != null) {
                binding.thumbnail.setImageBitmap(state.thumbnail)
                if (!playing) binding.thumbnail.isVisible = true
            } else if (!playing) {
                binding.thumbnail.setImageDrawable(null)
                binding.thumbnail.isVisible = false
            }
            val path = first.cacheFile.absolutePath
            if (loadedPath != path) {
                loadedPath = path
                binding.videoView.setVideoPath(path)
            }
        }
    }

    private fun formatMeta(video: CachedVideo): String {
        val size = formatSize(video.sizeBytes)
        return "$size · ${video.mimeType}"
    }

    private fun formatSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format("%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format("%.1f MB", mb)
        return String.format("%.2f GB", mb / 1024.0)
    }

    private fun togglePlay() {
        val first = viewModel.state.value.videos.firstOrNull() ?: return
        if (playing || binding.videoView.isPlaying) {
            binding.videoView.pause()
            playing = false
            binding.playButton.setImageResource(R.drawable.ic_play)
            binding.playButton.contentDescription = getString(R.string.play)
            return
        }
        if (binding.videoView.duration <= 0) {
            binding.videoView.setVideoPath(first.cacheFile.absolutePath)
            if (binding.videoView.parent != null) {
                val controller = MediaController(this)
                controller.setAnchorView(binding.videoView)
                binding.videoView.setMediaController(controller)
            }
        }
        binding.thumbnail.isVisible = false
        binding.playButton.setImageResource(R.drawable.ic_pause)
        binding.playButton.contentDescription = getString(R.string.pause)
        binding.videoView.start()
        playing = true
    }

    private fun stopPlayback() {
        playing = false
        loadedPath = null
        binding.videoView.stopPlayback()
        binding.playButton.setImageResource(R.drawable.ic_play)
        binding.thumbnail.isVisible = true
    }

    private fun ensurePermissionThenSave() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            viewModel.saveAll()
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) viewModel.saveAll()
        else requestStorage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    private fun openLastSaved() {
        val uri = viewModel.state.value.lastSavedUri ?: return
        val mime = viewModel.state.value.videos.firstOrNull()?.mimeType ?: "video/*"
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(view) }
    }
}
