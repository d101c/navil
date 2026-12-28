// Adapted from https://github.com/just-era/amazfit-balance2-nav (MIT License).
package com.bandnav.android.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.bandnav.android.R
import com.bandnav.android.data.TripHistoryManager
import java.io.File
import java.io.FileOutputStream
import kotlin.concurrent.thread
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

    private lateinit var preview3D: Trip3DTerrainView
    private lateinit var btnThemeDiorama: TextView
    private lateinit var btnThemePhoto: TextView
    private lateinit var btnThemeNeon: TextView
    private lateinit var chipToggle3D: TextView
    private lateinit var chipToggleCurtain: TextView
    private lateinit var chipToggleStats: TextView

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
        setContentView(R.layout.activity_share_studio_3d)

        preview3D = findViewById(R.id.studioPreview3D)
        btnThemeDiorama = findViewById(R.id.btnThemeDiorama)
        btnThemePhoto = findViewById(R.id.btnThemePhoto)
        btnThemeNeon = findViewById(R.id.btnThemeNeon)
        chipToggle3D = findViewById(R.id.chipToggle3D)
        chipToggleCurtain = findViewById(R.id.chipToggleCurtain)
        chipToggleStats = findViewById(R.id.chipToggleStats)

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
        preview3D.setTripRecord(rec)
        preview3D.showTooltip = false
        preview3D.showShareStatsOverlay = true
        preview3D.yawDeg = intent.getFloatExtra(EXTRA_YAW, -38f)
        preview3D.pitchDeg = intent.getFloatExtra(EXTRA_PITCH, 36f)

        findViewById<View>(R.id.btnStudioBack).setOnClickListener { finish() }

        btnThemeDiorama.setOnClickListener { selectTheme(TerrainVisualTheme.DIORAMA_3D) }
        btnThemePhoto.setOnClickListener {
            if (loadedPhotoBitmap == null) {
                photoPickerLauncher.launch("image/*")
            } else {
                selectTheme(TerrainVisualTheme.PHOTO_OVERLAY)
            }
        }
        btnThemeNeon.setOnClickListener { selectTheme(TerrainVisualTheme.NEON_GRID) }

        chipToggle3D.setOnClickListener {
            show3D = !show3D
            preview3D.is3DMode = show3D
            updateChipsUI()
        }
        chipToggleCurtain.setOnClickListener {
            showCurtain = !showCurtain
            preview3D.showElevationCurtain = showCurtain
            updateChipsUI()
        }
        chipToggleStats.setOnClickListener {
            showStats = !showStats
            preview3D.showShareStatsOverlay = showStats
            updateChipsUI()
        }

        findViewById<View>(R.id.btnPickGalleryPhoto).setOnClickListener {
            try {
                photoPickerLauncher.launch("image/*")
            } catch (_: Exception) {
                Toast.makeText(this, "Could not open photo gallery", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<View>(R.id.btnShareCardNow).setOnClickListener {
            shareRenderedCard()
        }

        selectTheme(TerrainVisualTheme.DIORAMA_3D)
        updateChipsUI()
    }

    private fun selectTheme(theme: TerrainVisualTheme) {
        currentTheme = theme
        preview3D.visualTheme = theme
        val map = listOf(
            TerrainVisualTheme.DIORAMA_3D to btnThemeDiorama,
            TerrainVisualTheme.PHOTO_OVERLAY to btnThemePhoto,
            TerrainVisualTheme.NEON_GRID to btnThemeNeon
        )
        for ((t, btn) in map) {
            val active = t == theme
            btn.setBackgroundResource(if (active) R.drawable.bg_pill_teal else R.drawable.bg_pill_dark)
            btn.setTextColor(if (active) Color.WHITE else Color.parseColor("#CBD5E1"))
        }
    }

    private fun updateChipsUI() {
        val activeColor = Color.parseColor("#4DD0E1")
        val inactiveColor = Color.parseColor("#94A3B8")

        chipToggle3D.text = if (show3D) "✓ 3D View" else "2D View"
        chipToggle3D.setTextColor(if (show3D) activeColor else inactiveColor)

        chipToggleCurtain.text = if (showCurtain) "✓ Curtain" else "Curtain"
        chipToggleCurtain.setTextColor(if (showCurtain) activeColor else inactiveColor)

        chipToggleStats.text = if (showStats) "✓ Stats" else "Stats"
        chipToggleStats.setTextColor(if (showStats) activeColor else inactiveColor)
    }

    private fun loadSampledPhoto(uri: Uri) {
        thread {
            val decoded = try {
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
            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    decoded?.recycle()
                    return@runOnUiThread
                }
                if (decoded == null) {
                    Toast.makeText(this, "Failed to read photo from gallery", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val old = loadedPhotoBitmap
                loadedPhotoBitmap = decoded
                preview3D.backgroundPhoto = decoded
                if (old != null && old != decoded && !old.isRecycled) {
                    old.recycle()
                }
                selectTheme(TerrainVisualTheme.PHOTO_OVERLAY)
            }
        }
    }

    private fun shareRenderedCard() {
        Toast.makeText(this, "Rendering 3D card (1080×1920)...", Toast.LENGTH_SHORT).show()
        val bmp = try {
            preview3D.renderShareCardBitmap()
        } catch (_: Exception) {
            Toast.makeText(this, "Failed to render 3D card", Toast.LENGTH_SHORT).show()
            return
        }
        thread {
            val outUri = try {
                val dir = File(cacheDir, "shared_cards").apply { mkdirs() }
                dir.listFiles()?.forEach { old -> old.delete() }
                val file = File(dir, "navil_3d_${System.currentTimeMillis()}.png")
                FileOutputStream(file).use { out ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 95, out)
                }
                FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
            } catch (_: Exception) {
                null
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (outUri == null) {
                    Toast.makeText(this, "Failed to save share card image", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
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
                    Toast.makeText(this, "No app available to share image", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        preview3D.backgroundPhoto = null
        loadedPhotoBitmap?.let {
            if (!it.isRecycled) it.recycle()
        }
        loadedPhotoBitmap = null
    }
}
