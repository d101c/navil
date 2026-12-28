// Adapted from https://github.com/just-era/amazfit-balance2-nav (MIT License).
package com.bandnav.android.ui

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
import com.bandnav.android.R
import com.bandnav.android.data.TripHistoryManager
import com.bandnav.android.data.TripRecord
import com.bandnav.android.data.TripRecorder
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
    }

    private lateinit var terrain3DView: Trip3DTerrainView
    private lateinit var interactiveChartView: TripInteractiveChartView
    private lateinit var btnMode2D: TextView
    private lateinit var btnMode3D: TextView
    private lateinit var btnFlyover3D: TextView
    private lateinit var tvReportTitle: TextView
    private lateinit var tvReportSubtitle: TextView
    private lateinit var tabInteractive: TextView
    private lateinit var tabSplits: TextView
    private lateinit var tabBadges: TextView
    private lateinit var panelInteractive: LinearLayout
    private lateinit var panelSplits: LinearLayout
    private lateinit var panelBadges: LinearLayout

    private var currentRecord: TripRecord? = null
    private var pendingGpxXml: String? = null

    private val gpxExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/gpx+xml")
    ) { uri ->
        val xml = pendingGpxXml
        pendingGpxXml = null
        if (uri == null || xml.isNullOrBlank()) return@registerForActivityResult
        try {
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(xml.toByteArray(Charsets.UTF_8))
            }
            Toast.makeText(this, "GPX file saved", Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
            Toast.makeText(this, "Failed to save GPX file", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_trip_report)

        terrain3DView = findViewById(R.id.terrain3DView)
        interactiveChartView = findViewById(R.id.interactiveChartView)
        btnMode2D = findViewById(R.id.btnMode2D)
        btnMode3D = findViewById(R.id.btnMode3D)
        btnFlyover3D = findViewById(R.id.btnFlyover3D)
        tvReportTitle = findViewById(R.id.tvReportTitle)
        tvReportSubtitle = findViewById(R.id.tvReportSubtitle)
        tabInteractive = findViewById(R.id.tabInteractive)
        tabSplits = findViewById(R.id.tabSplits)
        tabBadges = findViewById(R.id.tabBadges)
        panelInteractive = findViewById(R.id.panelInteractive)
        panelSplits = findViewById(R.id.panelSplits)
        panelBadges = findViewById(R.id.panelBadges)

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
        terrain3DView.setTripRecord(rec)
        interactiveChartView.setTripRecord(rec)

        tvReportTitle.text = rec.title
        val dateStr = if (rec.endTimeMs > 0L) {
            SimpleDateFormat("dd MMM yyyy • HH:mm", Locale.US).format(Date(rec.endTimeMs))
        } else {
            "Completed"
        }
        val distStr = formatDist(rec.distanceMeters)
        tvReportSubtitle.text = "${rec.modeLabel} • $distStr • $dateStr"

        findViewById<TextView>(R.id.tvStatDist).text = distStr
        findViewById<TextView>(R.id.tvStatClimb).text = "+${rec.climbMeters} m"
        findViewById<TextView>(R.id.tvStatDuration).text =
            TripHistoryManager.formatCompactDuration(rec.durationSeconds.coerceAtLeast(0L))
        findViewById<TextView>(R.id.tvStatMaxSpeed).text = "${rec.maxSpeedKmh} km/h"

        populateSplitsTab(rec)
        populateBadgesTab(rec)
    }

    private fun wireInteractions() {
        findViewById<View>(R.id.btnReportBack).setOnClickListener { finish() }

        btnMode2D.setOnClickListener {
            terrain3DView.is3DMode = false
            update2D3DToggle(is3D = false)
        }
        btnMode3D.setOnClickListener {
            terrain3DView.is3DMode = true
            update2D3DToggle(is3D = true)
        }

        findViewById<View>(R.id.btnReset360).setOnClickListener {
            terrain3DView.resetCamera()
            update2D3DToggle(is3D = true)
        }

        btnFlyover3D.setOnClickListener {
            terrain3DView.toggleFlyover()
        }

        findViewById<View>(R.id.btnZoomIn3D).setOnClickListener {
            terrain3DView.zoomScale *= 1.18f
        }
        findViewById<View>(R.id.btnZoomOut3D).setOnClickListener {
            terrain3DView.zoomScale /= 1.18f
        }

        interactiveChartView.onScrubIndexChanged = { idx ->
            terrain3DView.selectedIndex = idx
        }
        terrain3DView.onFlyoverIndexChanged = { idx ->
            interactiveChartView.selectedIndex = idx
        }
        terrain3DView.onFlyoverStateChanged = { running ->
            btnFlyover3D.text = if (running) "Pause 3D" else "Flyover 3D"
        }

        tabInteractive.setOnClickListener { selectTab(0) }
        tabSplits.setOnClickListener { selectTab(1) }
        tabBadges.setOnClickListener { selectTab(2) }

        findViewById<View>(R.id.btnEditTitle).setOnClickListener {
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
                        tvReportTitle.text = updated
                        TripHistoryManager.updateTitle(this, rec.id, updated)
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        findViewById<View>(R.id.btnOpenShareStudio).setOnClickListener {
            val rec = currentRecord ?: return@setOnClickListener
            val intent = Intent(this, ShareStudio3DActivity::class.java).apply {
                putExtra(EXTRA_TRIP_ID, rec.id)
                putExtra(ShareStudio3DActivity.EXTRA_TITLE, rec.title)
                putExtra(ShareStudio3DActivity.EXTRA_YAW, terrain3DView.yawDeg)
                putExtra(ShareStudio3DActivity.EXTRA_PITCH, terrain3DView.pitchDeg)
            }
            startActivity(intent)
        }

        findViewById<View>(R.id.btnExportReportGpx).setOnClickListener {
            val rec = currentRecord ?: return@setOnClickListener
            val xml = TripRecorder.exportPointsToGpx(rec.points, rec.title)
            if (xml == null) {
                Toast.makeText(this, "Not enough GPS data to export GPX", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            pendingGpxXml = xml
            val safeName = rec.title.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(32).ifBlank { "trip" } + ".gpx"
            try {
                gpxExportLauncher.launch(safeName)
            } catch (_: Exception) {
                Toast.makeText(this, "Could not open save dialog", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun update2D3DToggle(is3D: Boolean) {
        if (is3D) {
            btnMode3D.setBackgroundResource(R.drawable.bg_pill_teal)
            btnMode3D.setTextColor(Color.WHITE)
            btnMode2D.background = null
            btnMode2D.setTextColor(Color.parseColor("#94A3B8"))
        } else {
            btnMode2D.setBackgroundResource(R.drawable.bg_pill_teal)
            btnMode2D.setTextColor(Color.WHITE)
            btnMode3D.background = null
            btnMode3D.setTextColor(Color.parseColor("#94A3B8"))
        }
    }

    private fun selectTab(index: Int) {
        val tabs = listOf(tabInteractive, tabSplits, tabBadges)
        val panels = listOf(panelInteractive, panelSplits, panelBadges)
        for (i in tabs.indices) {
            val active = i == index
            tabs[i].setBackgroundResource(if (active) R.drawable.bg_pill_teal else R.drawable.bg_pill_dark)
            tabs[i].setTextColor(if (active) Color.WHITE else Color.parseColor("#94A3B8"))
            panels[i].visibility = if (active) View.VISIBLE else View.GONE
        }
    }

    private fun populateSplitsTab(rec: TripRecord) {
        panelSplits.removeAllViews()
        val splits = TripHistoryManager.computeKmSplits(rec)
        val ds = resources.displayMetrics.density
        if (splits.isEmpty()) {
            val tv = TextView(this).apply {
                text = "No kilometer split data available."
                setTextColor(Color.parseColor("#94A3B8"))
                setPadding(0, (16 * ds).roundToInt(), 0, (16 * ds).roundToInt())
            }
            panelSplits.addView(tv)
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
                setTextColor(Color.parseColor("#CBD5E1"))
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
                setBackgroundColor(if (s.climbMeters >= 35) Color.parseColor("#FF7043") else Color.parseColor("#00E5FF"))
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
            panelSplits.addView(row)
        }
    }

    private fun populateBadgesTab(rec: TripRecord) {
        panelBadges.removeAllViews()
        val badges = TripHistoryManager.computeBadges(rec)
        val ds = resources.displayMetrics.density
        if (badges.isEmpty()) {
            val tv = TextView(this).apply {
                text = "No badges earned for this trip yet."
                setTextColor(Color.parseColor("#94A3B8"))
                setPadding(0, (16 * ds).roundToInt(), 0, (16 * ds).roundToInt())
            }
            panelBadges.addView(tv)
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
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
            }
            val tvSub = TextView(this).apply {
                text = b.subtitle
                setTextColor(Color.parseColor("#CBD5E1"))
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
                        Color.parseColor("#00E5FF")
                    }
                )
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
            }
            card.addView(tvIcon)
            card.addView(col)
            card.addView(tvVal)
            panelBadges.addView(card)
        }
    }

    private fun formatDist(meters: Double): String =
        if (meters >= 1000.0) String.format(Locale.US, "%.1f km", meters / 1000.0)
        else "${meters.coerceAtLeast(0.0).roundToInt()} m"
}
