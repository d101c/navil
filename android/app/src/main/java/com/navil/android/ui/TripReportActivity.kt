// Adapted from https://github.com/just-era/amazfit-balance2-nav (MIT License).
package com.navil.android.ui

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.navil.android.R
import com.navil.android.data.TripHistoryManager
import com.navil.android.data.TripRecord
import com.navil.android.data.TripRecorder
import com.navil.android.databinding.ActivityTripReportBinding
import com.navil.android.model.formatDistanceMeters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Interactive 3D post-trip report with terrain diorama, flyover animation,
 * elevation/speed scrubber chart, per-km splits, badges, GPX export, and Share Studio launch.
 */
class TripReportActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TRIP_ID = "extra_trip_id"
        private const val KEY_PENDING_GPX_TRIP_ID = "pending_gpx_trip_id"
    }

    private lateinit var binding: ActivityTripReportBinding

    private var currentRecord: TripRecord? = null
    private var pendingGpxTripId: String? = null

    private val gpxExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/gpx+xml")
    ) { uri ->
        val tripId = pendingGpxTripId
        pendingGpxTripId = null
        if (uri == null || tripId.isNullOrBlank()) return@registerForActivityResult
        val rec = currentRecord?.takeIf { it.id == tripId } ?: TripHistoryManager.getTripById(this, tripId)
        val xml = rec?.let { TripRecorder.exportPointsToGpx(it.points, it.title) }
        if (xml.isNullOrBlank()) {
            Toast.makeText(this, "Not enough GPS data to export GPX", Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                try {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(xml.toByteArray(Charsets.UTF_8))
                    } != null
                } catch (_: Exception) {
                    false
                }
            }
            val msg = if (saved) "GPX file saved" else "Failed to save GPX file"
            Toast.makeText(this@TripReportActivity, msg, if (saved) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(KEY_PENDING_GPX_TRIP_ID, pendingGpxTripId)
        super.onSaveInstanceState(outState)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTripReportBinding.inflate(layoutInflater)
        setContentView(binding.root)
        pendingGpxTripId = savedInstanceState?.getString(KEY_PENDING_GPX_TRIP_ID)

        val tripId = intent.getStringExtra(EXTRA_TRIP_ID)
        val rec = if (!tripId.isNullOrBlank()) {
            TripHistoryManager.getTripById(this, tripId)
        } else {
            TripHistoryManager.loadTrips(this).firstOrNull()
        }

        if (rec == null) {
            Toast.makeText(this, "No trip data available", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        currentRecord = rec
        bindTripRecord(rec)
        wireInteractions()
    }

    private fun bindTripRecord(rec: TripRecord) {
        binding.terrain3DView.setTripRecord(rec)
        binding.interactiveChartView.setTripRecord(rec)

        binding.tvReportTitle.text = rec.title
        val dateStr = if (rec.endTimeMs > 0L) {
            SimpleDateFormat("dd MMM yyyy • HH:mm", Locale.US).format(Date(rec.endTimeMs))
        } else {
            "Completed"
        }
        val distStr = formatDistanceMeters(rec.distanceMeters)
        binding.tvReportSubtitle.text = "${rec.modeLabel} • $distStr • $dateStr"

        binding.tvStatDist.text = distStr
        binding.tvStatClimb.text = "+${rec.climbMeters} m"
        binding.tvStatDuration.text =
            TripHistoryManager.formatCompactDuration(rec.durationSeconds.coerceAtLeast(0L))
        binding.tvStatMaxSpeed.text = "${rec.maxSpeedKmh} km/h"

        populateSplitsTab(rec)
        populateBadgesTab(rec)
    }

    private fun wireInteractions() {
        binding.btnReportBack.setOnClickListener { finish() }

        binding.btnMode2D.setOnClickListener {
            binding.terrain3DView.is3DMode = false
            update2D3DToggle(is3D = false)
        }
        binding.btnMode3D.setOnClickListener {
            binding.terrain3DView.is3DMode = true
            update2D3DToggle(is3D = true)
        }

        binding.btnReset360.setOnClickListener {
            binding.terrain3DView.resetCamera()
            update2D3DToggle(is3D = true)
        }

        binding.btnFlyover3D.setOnClickListener {
            binding.terrain3DView.toggleFlyover()
        }

        binding.btnZoomIn3D.setOnClickListener {
            binding.terrain3DView.zoomScale *= 1.18f
        }
        binding.btnZoomOut3D.setOnClickListener {
            binding.terrain3DView.zoomScale /= 1.18f
        }

        binding.interactiveChartView.onScrubIndexChanged = { idx ->
            binding.terrain3DView.selectedIndex = idx
        }
        binding.terrain3DView.onFlyoverIndexChanged = { idx ->
            binding.interactiveChartView.selectedIndex = idx
        }
        binding.terrain3DView.onFlyoverStateChanged = { running ->
            binding.btnFlyover3D.text = if (running) "Pause 3D" else "Flyover 3D"
        }

        binding.tabInteractive.setOnClickListener { selectTab(0) }
        binding.tabSplits.setOnClickListener { selectTab(1) }
        binding.tabBadges.setOnClickListener { selectTab(2) }

        binding.btnEditTitle.setOnClickListener {
            val rec = currentRecord ?: return@setOnClickListener
            val input = EditText(this).apply {
                setText(rec.title)
                setSelection(rec.title.length)
            }
            AlertDialog.Builder(this)
                .setTitle("Rename Trip")
                .setView(input)
                .setPositiveButton("Save") { _, _ ->
                    val updated = input.text.toString().trim()
                    if (updated.isNotBlank()) {
                        currentRecord = rec.copy(title = updated)
                        binding.tvReportTitle.text = updated
                        TripHistoryManager.updateTitle(this, rec.id, updated)
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        binding.btnOpenShareStudio.setOnClickListener {
            val rec = currentRecord ?: return@setOnClickListener
            val intent = Intent(this, ShareStudio3DActivity::class.java).apply {
                putExtra(EXTRA_TRIP_ID, rec.id)
                putExtra(ShareStudio3DActivity.EXTRA_TITLE, rec.title)
                putExtra(ShareStudio3DActivity.EXTRA_YAW, binding.terrain3DView.yawDeg)
                putExtra(ShareStudio3DActivity.EXTRA_PITCH, binding.terrain3DView.pitchDeg)
            }
            startActivity(intent)
        }

        binding.btnExportReportGpx.setOnClickListener {
            val rec = currentRecord ?: return@setOnClickListener
            if (rec.points.size < 2) {
                Toast.makeText(this, "Not enough GPS data to export GPX", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            pendingGpxTripId = rec.id
            val safeName = rec.title.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(32).ifBlank { "trip" } + ".gpx"
            try {
                gpxExportLauncher.launch(safeName)
            } catch (_: Exception) {
                pendingGpxTripId = null
                Toast.makeText(this, "Could not open save dialog", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun update2D3DToggle(is3D: Boolean) {
        val muted = ContextCompat.getColor(this, R.color.navil_report_text_muted)
        if (is3D) {
            binding.btnMode3D.setBackgroundResource(R.drawable.bg_pill_teal)
            binding.btnMode3D.setTextColor(Color.WHITE)
            binding.btnMode2D.background = null
            binding.btnMode2D.setTextColor(muted)
        } else {
            binding.btnMode2D.setBackgroundResource(R.drawable.bg_pill_teal)
            binding.btnMode2D.setTextColor(Color.WHITE)
            binding.btnMode3D.background = null
            binding.btnMode3D.setTextColor(muted)
        }
    }

    private fun selectTab(index: Int) {
        val muted = ContextCompat.getColor(this, R.color.navil_report_text_muted)
        val tabs = listOf(binding.tabInteractive, binding.tabSplits, binding.tabBadges)
        val panels = listOf(binding.panelInteractive, binding.panelSplits, binding.panelBadges)
        for (i in tabs.indices) {
            val active = i == index
            tabs[i].setBackgroundResource(if (active) R.drawable.bg_pill_teal else R.drawable.bg_pill_dark)
            tabs[i].setTextColor(if (active) Color.WHITE else muted)
            panels[i].visibility = if (active) View.VISIBLE else View.GONE
        }
    }

    private fun populateSplitsTab(rec: TripRecord) {
        binding.panelSplits.removeAllViews()
        val splits = TripHistoryManager.computeKmSplits(rec)
        val ds = resources.displayMetrics.density
        val muted = ContextCompat.getColor(this, R.color.navil_report_text_muted)
        val secondary = ContextCompat.getColor(this, R.color.navil_report_text_secondary)
        val eleColor = ContextCompat.getColor(this, R.color.navil_report_accent_ele)
        val spdColor = ContextCompat.getColor(this, R.color.navil_report_accent_spd)
        if (splits.isEmpty()) {
            val tv = TextView(this).apply {
                text = "No kilometer split data available."
                setTextColor(muted)
                setPadding(0, (16 * ds).roundToInt(), 0, (16 * ds).roundToInt())
            }
            binding.panelSplits.addView(tv)
            return
        }
        val maxSpd = splits.maxOf { it.avgSpeedKmh }.coerceAtLeast(1.0)
        for (s in splits) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_report_card)
                setPadding((12 * ds).roundToInt(), (10 * ds).roundToInt(), (12 * ds).roundToInt(), (10 * ds).roundToInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (6 * ds).roundToInt() }
            }
            val tvKm = TextView(this).apply {
                text = "KM ${s.kmIndex}"
                setTextColor(Color.WHITE)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams((54 * ds).roundToInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            val barContainer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (10 * ds).roundToInt()
                }
            }
            val tvMeta = TextView(this).apply {
                text = String.format(
                    Locale.US,
                    "%.1f km/h • %s • +%d m",
                    s.avgSpeedKmh,
                    TripHistoryManager.formatCompactDuration(s.durationSeconds.coerceAtLeast(0L)),
                    s.climbMeters
                )
                setTextColor(secondary)
                textSize = 11.5f
            }
            val barTrack = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setBackgroundColor(Color.parseColor("#0F172A"))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (6 * ds).roundToInt()).apply {
                    topMargin = (5 * ds).roundToInt()
                }
            }
            val ratio = (s.avgSpeedKmh / maxSpd).toFloat().coerceIn(0.08f, 1f)
            val barFill = View(this).apply {
                setBackgroundColor(if (s.climbMeters >= 35) eleColor else spdColor)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, ratio)
            }
            val barRest = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, (1f - ratio).coerceAtLeast(0.001f))
            }
            barTrack.addView(barFill)
            barTrack.addView(barRest)
            barContainer.addView(tvMeta)
            barContainer.addView(barTrack)

            row.addView(tvKm)
            row.addView(barContainer)
            binding.panelSplits.addView(row)
        }
    }

    private fun populateBadgesTab(rec: TripRecord) {
        binding.panelBadges.removeAllViews()
        val badges = TripHistoryManager.computeBadges(rec)
        val ds = resources.displayMetrics.density
        val muted = ContextCompat.getColor(this, R.color.navil_report_text_muted)
        val secondary = ContextCompat.getColor(this, R.color.navil_report_text_secondary)
        val spdColor = ContextCompat.getColor(this, R.color.navil_report_accent_spd)
        if (badges.isEmpty()) {
            val tv = TextView(this).apply {
                text = "No badges earned for this trip yet."
                setTextColor(muted)
                setPadding(0, (16 * ds).roundToInt(), 0, (16 * ds).roundToInt())
            }
            binding.panelBadges.addView(tv)
            return
        }
        for (b in badges) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_report_card)
                setPadding((14 * ds).roundToInt(), (12 * ds).roundToInt(), (14 * ds).roundToInt(), (12 * ds).roundToInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * ds).roundToInt() }
            }
            val tvIcon = TextView(this).apply {
                text = b.icon
                textSize = 24f
                layoutParams = LinearLayout.LayoutParams((42 * ds).roundToInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tvTitle = TextView(this).apply {
                text = b.title
                setTextColor(muted)
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
            }
            val tvSub = TextView(this).apply {
                text = b.subtitle
                setTextColor(secondary)
                textSize = 11.5f
            }
            col.addView(tvTitle)
            col.addView(tvSub)

            val tvVal = TextView(this).apply {
                text = b.value
                setTextColor(
                    try {
                        Color.parseColor(b.accentColorHex)
                    } catch (_: Exception) {
                        spdColor
                    }
                )
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
            }
            card.addView(tvIcon)
            card.addView(col)
            card.addView(tvVal)
            binding.panelBadges.addView(card)
        }
    }
}
