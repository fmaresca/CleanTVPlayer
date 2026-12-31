package com.frank.cleantvplayer.ui

import android.app.AlertDialog
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.frank.cleantvplayer.data.ImportedChannelRepository
import com.frank.cleantvplayer.data.M3uParser
import com.frank.cleantvplayer.databinding.ActivityImportM3uBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class ImportM3uActivity : AppCompatActivity() {

    private lateinit var binding: ActivityImportM3uBinding
    private lateinit var repository: ImportedChannelRepository

    private val filePickerLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            importFromFile(uri)
        }
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.frank.cleantvplayer.util.AccessibilityShortcutsHelper.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityImportM3uBinding.inflate(layoutInflater)
        setContentView(binding.root)
        if (!com.frank.cleantvplayer.util.DeviceModeManager.isTv(this)) {
            com.frank.cleantvplayer.util.WindowInsetsHelper.applyEdgeToEdge(this, binding.root)
        }

        repository = ImportedChannelRepository.getInstance(this)

        setupUI()
        refreshStatus()
    }

    private fun setupUI() {
        binding.btnBack.setOnClickListener {
            finish()
        }

        // Pre-fill per decision (a)(i)
        val existingSource = repository.getSourceUrl()
        binding.etPlaylistUrl.setText(
            if (!existingSource.isNullOrBlank() && existingSource.startsWith("http")) existingSource
            else "https://iptv-org.github.io/iptv/countries/th.m3u"
        )

        binding.btnImportNewsEnglish.setOnClickListener {
            importNewsEnglish()
        }

        binding.btnImportThailand.setOnClickListener {
            val thUrl = "https://iptv-org.github.io/iptv/countries/th.m3u"
            binding.etPlaylistUrl.setText(thUrl)
            importFromUrl(thUrl, playlistTag = "thailand")
        }
        binding.btnImportThailand.setOnLongClickListener {
            showPresetPlaylistsDialog()
            true
        }
        binding.btnImportPresets.setOnClickListener {
            showPresetPlaylistsDialog()
        }
        binding.btnImportPresets.setOnLongClickListener {
            com.frank.cleantvplayer.util.LanQrSetupDialog.show(
                activity = this,
                title = "Setup Playlist via Phone QR",
                fieldLabel = "Paste M3U Playlist URL"
            ) { pastedUrl ->
                binding.etPlaylistUrl.setText(pastedUrl)
            }
            true
        }

        binding.btnImportUrl.setOnClickListener {
            val urlString = binding.etPlaylistUrl.text?.toString()?.trim()
            if (urlString.isNullOrBlank()) {
                Toast.makeText(this, "Please enter a playlist URL", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            importFromUrl(urlString)
        }

        binding.btnImportFile.setOnClickListener {
            try {
                filePickerLauncher.launch(arrayOf("*/*"))
            } catch (e: Exception) {
                Toast.makeText(this, "Unable to launch file picker: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
            }
        }

        binding.btnRefresh.setOnClickListener {
            val source = repository.getSourceUrl()
            when (source) {
                "news-english" -> importNewsEnglish()
                "thailand" -> importFromUrl("https://iptv-org.github.io/iptv/countries/th.m3u", playlistTag = "thailand")
                else -> {
                    if (!source.isNullOrBlank() && source.startsWith("http")) {
                        importFromUrl(source)
                    } else {
                        val options = arrayOf("Refresh News — English (built-in)", "Refresh Thailand (iptv-org)")
                        AlertDialog.Builder(this)
                            .setTitle("Refresh Playlist")
                            .setItems(options) { _, which ->
                                if (which == 0) importNewsEnglish()
                                else importFromUrl("https://iptv-org.github.io/iptv/countries/th.m3u", playlistTag = "thailand")
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                }
            }
        }

        binding.btnViewChannels.setOnClickListener {
            showChannelListDialog()
        }

        binding.btnClearAll.setOnClickListener {
            val count = repository.getChannels().size
            if (count == 0) {
                Toast.makeText(this, "No imported channels to remove", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            AlertDialog.Builder(this)
                .setTitle("Remove All Imported Channels")
                .setMessage("Are you sure you want to remove all $count imported channels? This cannot be undone.")
                .setPositiveButton("Remove All") { _, _ ->
                    repository.clearAll()
                    refreshStatus()
                    Toast.makeText(this, "All imported channels removed", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun refreshStatus() {
        val channels = repository.getChannels()
        val count = channels.size
        binding.tvStatusChannels.text = "Imported Channels: $count"

        val source = repository.getSourceUrl()
        binding.tvStatusSource.text = "Source: ${source ?: "None"}"

        val lastUpdated = repository.getLastUpdated()
        if (lastUpdated > 0L) {
            val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            binding.tvStatusUpdated.text = "Last Updated: ${sdf.format(Date(lastUpdated))}"
        } else {
            binding.tvStatusUpdated.text = "Last Updated: Never"
        }

        binding.btnRefresh.isEnabled = channels.isNotEmpty()
        binding.btnViewChannels.text = "View List ($count)"
    }

    private fun setLoading(loading: Boolean) {
        binding.progressBar.visibility = if (loading) View.VISIBLE else View.GONE
        binding.btnImportNewsEnglish.isEnabled = !loading
        binding.btnImportThailand.isEnabled = !loading
        binding.btnImportPresets.isEnabled = !loading
        binding.btnImportUrl.isEnabled = !loading
        binding.btnImportFile.isEnabled = !loading
        binding.btnRefresh.isEnabled = !loading && repository.getChannels().isNotEmpty()
        binding.btnClearAll.isEnabled = !loading
    }

    private fun importNewsEnglish() {
        setLoading(true)
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val content = assets.open("DaoTV_News_English.m3u").bufferedReader(Charsets.UTF_8).use { it.readText() }
                val result = M3uParser.parse(content, sourceUrl = "news-english", requireHttps = true)
                repository.saveOrUpdatePlaylist(result.imported, playlistTag = "news-english")

                withContext(Dispatchers.Main) {
                    setLoading(false)
                    refreshStatus()
                    showImportSummary(result)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    setLoading(false)
                    showErrorDialog("Import Failed", e.localizedMessage ?: "Unable to read bundled asset")
                }
            }
        }
    }

    private fun showPresetPlaylistsDialog() {
        val presets = com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.PRESET_PLAYLISTS
        val labels = presets.map { it.first }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Open Playlist Presets")
            .setItems(labels) { _, idx ->
                val (label, url) = presets[idx]
                if (url.startsWith("asset://")) {
                    val assetName = url.removePrefix("asset://")
                    importFromBundledAsset(
                        assetName = assetName,
                        playlistTag = com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.MASTER_US_PRESET_TAG
                    )
                } else {
                    binding.etPlaylistUrl.setText(url)
                    importFromUrl(url, playlistTag = label.lowercase(Locale.US).replace(" ", "-"))
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun importFromBundledAsset(assetName: String, playlistTag: String) {
        setLoading(true)
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val content = assets.open(assetName).bufferedReader(Charsets.UTF_8).use { it.readText() }
                val result = M3uParser.parse(content, sourceUrl = playlistTag, requireHttps = true)
                repository.saveOrUpdatePlaylist(result.imported, playlistTag = playlistTag)

                withContext(Dispatchers.Main) {
                    setLoading(false)
                    refreshStatus()
                    showImportSummary(result)
                }

                // Trigger non-blocking background remote check if stale (>= 24h)
                com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.enqueueMasterRefreshIfStale(applicationContext)

                // Non-blocking background health probe in batches of 20
                result.imported.chunked(20).forEach { batch ->
                    com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.probeChannelsBounded(
                        batch,
                        maxConcurrency = 5
                    )
                    com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.saveHealthCache(applicationContext)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    setLoading(false)
                    showErrorDialog("Import Failed", e.localizedMessage ?: "Unable to read bundled asset")
                }
            }
        }
    }

    private fun importFromUrl(urlString: String, playlistTag: String? = null) {
        val tag = playlistTag ?: if (urlString.contains("/th.m3u")) "thailand" else urlString
        setLoading(true)
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val (code, content) = com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.fetchBounded(
                    url = urlString,
                    requireHttps = true,
                    maxBytes = com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.MAX_PLAYLIST_BYTES
                )
                if (code !in 200..299) {
                    withContext(Dispatchers.Main) {
                        setLoading(false)
                        showErrorDialog("HTTP Error", "Server responded with HTTP $code")
                    }
                    return@launch
                }

                val result = M3uParser.parse(content, sourceUrl = tag, requireHttps = true)
                repository.saveOrUpdatePlaylist(result.imported, playlistTag = tag)

                withContext(Dispatchers.Main) {
                    setLoading(false)
                    refreshStatus()
                    showImportSummary(result)
                }

                // Non-blocking background health probe across ALL imported channels in batches of 20
                result.imported.chunked(20).forEach { batch ->
                    com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.probeChannelsBounded(
                        batch,
                        maxConcurrency = 5
                    )
                    com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.saveHealthCache(applicationContext)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    setLoading(false)
                    showErrorDialog("Import Failed", e.localizedMessage ?: "Network or connection error")
                }
            }
        }
    }

    private fun importFromFile(uri: Uri) {
        setLoading(true)
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val inputStream = contentResolver.openInputStream(uri)
                if (inputStream == null) {
                    withContext(Dispatchers.Main) {
                        setLoading(false)
                        showErrorDialog("File Error", "Could not open selected file")
                    }
                    return@launch
                }
                val reader = BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8))
                val content = reader.readText()
                reader.close()

                val fileName = uri.lastPathSegment ?: "Local File"
                val result = M3uParser.parse(content, sourceUrl = fileName, requireHttps = true)
                repository.saveOrUpdatePlaylist(result.imported, playlistTag = fileName)

                withContext(Dispatchers.Main) {
                    setLoading(false)
                    refreshStatus()
                    showImportSummary(result)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    setLoading(false)
                    showErrorDialog("Import Failed", e.localizedMessage ?: "Failed reading local file")
                }
            }
        }
    }

    private fun showImportSummary(result: M3uParser.ParseResult) {
        val message = StringBuilder()
        message.append("• Channels found: ${result.totalFound}\n")
        message.append("• Channels imported: ${result.imported.size}\n")
        message.append("• Channels skipped: ${result.skippedCount}\n\n")

        if (result.skippedReasons.isNotEmpty()) {
            message.append("Reasons for skipped entries:\n")
            result.skippedReasons.forEach { (reason, count) ->
                message.append("  - $reason: $count\n")
            }
        }

        AlertDialog.Builder(this)
            .setTitle("Import Complete")
            .setMessage(message.toString())
            .setPositiveButton("OK", null)
            .show()
    }

    private fun showErrorDialog(title: String, message: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun showChannelListDialog() {
        val channels = repository.getChannels()
        if (channels.isEmpty()) {
            Toast.makeText(this, "No imported channels to display", Toast.LENGTH_SHORT).show()
            return
        }

        val names = channels.map {
            val tag = when (it.sourceUrl) {
                "news-english" -> "[News] "
                "thailand" -> "[TH] "
                null -> ""
                else -> "[${it.sourceUrl}] "
            }
            "$tag${it.name} (${it.groupTitle})"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Imported Channels (${channels.size})")
            .setItems(names) { _, which ->
                val selected = channels[which]
                showChannelActionDialog(selected)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showChannelActionDialog(channel: com.frank.cleantvplayer.data.ImportedChannel) {
        val options = arrayOf("Play Channel", "Delete Channel", "Cancel")
        AlertDialog.Builder(this)
            .setTitle(channel.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        val intent = android.content.Intent(this, PlaybackActivity::class.java).apply {
                            putExtra(PlaybackActivity.EXTRA_STREAM_URL, channel.streamUrl)
                            putExtra(PlaybackActivity.EXTRA_TITLE, channel.name)
                            putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                            putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "LIVE")
                            putExtra(PlaybackActivity.EXTRA_MEDIA_ID, channel.id)
                            putExtra(PlaybackActivity.EXTRA_POSTER_URL, channel.logoUrl)
                            putExtra(PlaybackActivity.EXTRA_IS_IMPORTED, true)
                            putExtra(PlaybackActivity.EXTRA_USER_AGENT, channel.userAgent)
                            putExtra(PlaybackActivity.EXTRA_REFERRER, channel.httpReferrer)
                        }
                        startActivity(intent)
                    }
                    1 -> {
                        repository.removeChannel(channel.id)
                        refreshStatus()
                        Toast.makeText(this, "Removed ${channel.name}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }
}
