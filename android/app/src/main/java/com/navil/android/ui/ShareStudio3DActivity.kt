// Adapted from https://github.com/just-era/amazfit-balance2-nav (MIT License).
package com.navil.android.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.navil.android.R
import com.navil.android.data.TripHistoryManager
import com.navil.android.databinding.ActivityShareStudio3dBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Interactive 3D share card studio.
 * Supports 3D Diorama, gallery photo overlay, and Neon Grid themes with 1080x1920 PNG export.
 */
class ShareStudio3DActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TRIP_ID = TripReportActivity.EXTRA_TRIP_ID
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_YAW = "extra_yaw"
        const val EXTRA_PITCH = "extra_pitch"
    }

    private lateinit var binding: ActivityShareStudio3dBinding

    private var loadedPhotoBitmap: Bitmap? = null
    private var currentTheme = TerrainVisualTheme.DIORAMA_3D
    private var show3D = true
    private var showCurtain = true
    private var showStats = true

    private val photoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        loadSampledPhoto(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityShareStudio3dBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val tripId = intent.getStringExtra(EXTRA_TRIP_ID)
        val extraTitle = intent.getStringExtra(EXTRA_TITLE)
        val baseRec = if (!tripId.isNullOrBlank()) {
            TripHistoryManager.getTripById(this, tripId)
        } else {
            TripHistoryManager.loadTrips(this).firstOrNull()
        }

        if (baseRec == null) {
            Toast.makeText(this, "No trip data available", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val rec = if (!extraTitle.isNullOrBlank()) baseRec.copy(title = extraTitle) else baseRec
        binding.studioPreview3D.setTripRecord(rec)
        binding.studioPreview3D.showTooltip = false
        binding.studioPreview3D.showShareStatsOverlay = true
        binding.studioPreview3D.yawDeg = intent.getFloatExtra(EXTRA_YAW, -38f)
        binding.studioPreview3D.pitchDeg = intent.getFloatExtra(EXTRA_PITCH, 36f)

        binding.btnStudioBack.setOnClickListener { finish() }

        binding.btnThemeDiorama.setOnClickListener { selectTheme(TerrainVisualTheme.DIORAMA_3D) }
        binding.btnThemePhoto.setOnClickListener {
            if (loadedPhotoBitmap == null) {
                launchPhotoPicker()
            } else {
                selectTheme(TerrainVisualTheme.PHOTO_OVERLAY)
            }
        }
        binding.btnThemeNeon.setOnClickListener { selectTheme(TerrainVisualTheme.NEON_GRID) }

        binding.chipToggle3D.setOnClickListener {
            show3D = !show3D
            binding.studioPreview3D.is3DMode = show3D
            updateChipsUI()
        }
        binding.chipToggleCurtain.setOnClickListener {
            showCurtain = !showCurtain
            binding.studioPreview3D.showElevationCurtain = showCurtain
            updateChipsUI()
        }
        binding.chipToggleStats.setOnClickListener {
            showStats = !showStats
            binding.studioPreview3D.showShareStatsOverlay = showStats
            updateChipsUI()
        }

        binding.btnPickGalleryPhoto.setOnClickListener { launchPhotoPicker() }

        binding.btnShareCardNow.setOnClickListener {
            shareRenderedCard()
        }

        selectTheme(TerrainVisualTheme.DIORAMA_3D)
        updateChipsUI()
    }

    private fun launchPhotoPicker() {
        try {
            photoPickerLauncher.launch("image/*")
        } catch (_: Exception) {
            Toast.makeText(this, "Could not open photo gallery", Toast.LENGTH_SHORT).show()
        }
    }

    private fun selectTheme(theme: TerrainVisualTheme) {
        currentTheme = theme
        binding.studioPreview3D.visualTheme = theme
        val inactiveColor = ContextCompat.getColor(this, R.color.navil_report_text_secondary)
        val map = listOf(
            TerrainVisualTheme.DIORAMA_3D to binding.btnThemeDiorama,
            TerrainVisualTheme.PHOTO_OVERLAY to binding.btnThemePhoto,
            TerrainVisualTheme.NEON_GRID to binding.btnThemeNeon
        )
        for ((t, btn) in map) {
            val active = t == theme
            btn.setBackgroundResource(if (active) R.drawable.bg_pill_teal else R.drawable.bg_pill_dark)
            btn.setTextColor(if (active) Color.WHITE else inactiveColor)
        }
    }

    private fun updateChipsUI() {
        val activeColor = ContextCompat.getColor(this, R.color.navil_report_accent_chip)
        val inactiveColor = ContextCompat.getColor(this, R.color.navil_report_text_muted)

        binding.chipToggle3D.text = if (show3D) "✓ 3D View" else "2D View"
        binding.chipToggle3D.setTextColor(if (show3D) activeColor else inactiveColor)

        binding.chipToggleCurtain.text = if (showCurtain) "✓ Curtain" else "Curtain"
        binding.chipToggleCurtain.setTextColor(if (showCurtain) activeColor else inactiveColor)

        binding.chipToggleStats.text = if (showStats) "✓ Stats" else "Stats"
        binding.chipToggleStats.setTextColor(if (showStats) activeColor else inactiveColor)
    }

    private fun loadSampledPhoto(uri: Uri) {
        lifecycleScope.launch {
            val decoded = withContext(Dispatchers.IO) {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        val src = ImageDecoder.createSource(contentResolver, uri)
                        ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                            val w = info.size.width
                            val h = info.size.height
                            val maxSide = max(w, h)
                            if (maxSide > 1600) {
                                val scale = 1600f / maxSide.toFloat()
                                decoder.setTargetSize(
                                    (w * scale).roundToInt().coerceAtLeast(1),
                                    (h * scale).roundToInt().coerceAtLeast(1)
                                )
                            }
                        }
                    } else {
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                        val maxSide = max(opts.outWidth, opts.outHeight)
                        var sample = 1
                        while (maxSide / sample > 1600) sample *= 2
                        val loadOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, loadOpts) }
                    }
                } catch (_: Exception) {
                    null
                }
            }
            if (isFinishing || isDestroyed) {
                decoded?.recycle()
                return@launch
            }
            if (decoded == null) {
                Toast.makeText(this@ShareStudio3DActivity, "Failed to read photo from gallery", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val old = loadedPhotoBitmap
            loadedPhotoBitmap = decoded
            binding.studioPreview3D.backgroundPhoto = decoded
            if (old != null && old != decoded && !old.isRecycled) {
                old.recycle()
            }
            selectTheme(TerrainVisualTheme.PHOTO_OVERLAY)
        }
    }

    private fun shareRenderedCard() {
        Toast.makeText(this, "Rendering 3D card (1080×1920)...", Toast.LENGTH_SHORT).show()
        val snapshot = binding.studioPreview3D.captureShareCardSnapshot()
        lifecycleScope.launch {
            val outUri = withContext(Dispatchers.IO) {
                val bmp = try {
                    Trip3DTerrainView.renderShareCardFromSnapshot(snapshot)
                } catch (_: Exception) {
                    return@withContext null
                }
                try {
                    val dir = File(cacheDir, "shared_cards").apply { mkdirs() }
                    dir.listFiles()?.forEach { old -> old.delete() }
                    val file = File(dir, "navil_3d_${System.currentTimeMillis()}.png")
                    FileOutputStream(file).use { out ->
                        bmp.compress(Bitmap.CompressFormat.PNG, 95, out)
                    }
                    FileProvider.getUriForFile(this@ShareStudio3DActivity, "${packageName}.fileprovider", file)
                } catch (_: Exception) {
                    null
                } finally {
                    if (!bmp.isRecycled) bmp.recycle()
                }
            }
            if (isFinishing || isDestroyed) return@launch
            if (outUri == null) {
                Toast.makeText(this@ShareStudio3DActivity, "Failed to render or save 3D card", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, outUri)
                putExtra(Intent.EXTRA_TEXT, "3D trip replay via Navil")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                startActivity(Intent.createChooser(shareIntent, "Share 3D Card"))
            } catch (_: Exception) {
                Toast.makeText(this@ShareStudio3DActivity, "No app available to share image", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        binding.studioPreview3D.backgroundPhoto = null
        loadedPhotoBitmap?.let {
            if (!it.isRecycled) it.recycle()
        }
        loadedPhotoBitmap = null
    }
}
