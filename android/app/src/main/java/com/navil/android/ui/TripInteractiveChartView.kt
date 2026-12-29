// Adapted from https://github.com/just-era/amazfit-balance2-nav (MIT License).
package com.navil.android.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.navil.android.data.RecordedTrackPoint
import com.navil.android.data.TripHistoryManager
import com.navil.android.data.TripRecord
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Dual-layer interactive touch-scrubber chart for elevation and speed.
 * Dragging horizontally syncs the active marker on [Trip3DTerrainView].
 */
class TripInteractiveChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var points: List<RecordedTrackPoint> = emptyList()
    private var eleValues: FloatArray = FloatArray(0)
    private var spdValues: FloatArray = FloatArray(0)
    private var cumKm: FloatArray = FloatArray(0)
    private var minEle = 0f
    private var maxEle = 100f
    private var maxSpd = 60f

    var selectedIndex: Int = -1
        set(value) {
            field = if (points.isEmpty()) -1 else value.coerceIn(0, points.lastIndex)
            invalidate()
        }

    var onScrubIndexChanged: ((Int) -> Unit)? = null

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1F2937")
        strokeWidth = 1.5f
    }
    private val eleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val eleLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF7043")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val spdLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E5FF")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CCFFFFFF")
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(8f, 6f), 0f)
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#94A3B8")
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }
    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E61E293B")
    }
    private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    private val elePath = Path()
    private val eleFillPath = Path()
    private val spdPath = Path()
    private val pillRect = RectF()
    private var eleFillShader: LinearGradient? = null

    private fun padLeftPx(ds: Float) = 38f * ds
    private fun padRightPx(ds: Float) = 34f * ds
    private fun padTopPx(ds: Float) = 26f * ds
    private fun padBotPx(ds: Float) = 20f * ds

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (h <= 0) {
            eleFillShader = null
            return
        }
        val ds = resources.displayMetrics.density
        val topPad = padTopPx(ds)
        val bottomY = h - padBotPx(ds)
        eleFillShader = LinearGradient(
            0f, topPad, 0f, bottomY,
            Color.parseColor("#88FF7043"),
            Color.parseColor("#08FF7043"),
            Shader.TileMode.CLAMP
        )
    }

    fun setTripRecord(trip: TripRecord) {
        points = trip.points
        if (points.size < 2) {
            eleValues = FloatArray(0)
            spdValues = FloatArray(0)
            cumKm = FloatArray(0)
            selectedIndex = -1
            invalidate()
            return
        }
        val cumM = TripHistoryManager.computeCumulativeMeters(points)
        cumKm = FloatArray(points.size) { (cumM[it] / 1000.0).toFloat() }
        eleValues = FloatArray(points.size)
        spdValues = FloatArray(points.size)

        var mnE = Float.MAX_VALUE
        var mxE = -Float.MAX_VALUE
        var mxS = 10f
        var lastE = 0f
        for (i in points.indices) {
            val e = points[i].eleM
            val ef = if (e.isFinite()) {
                lastE = e.toFloat()
                lastE
            } else {
                lastE
            }
            eleValues[i] = ef
            if (ef < mnE) mnE = ef
            if (ef > mxE) mxE = ef

            val rawSpd = points[i].speedKmh
            val s = if (rawSpd.isFinite()) rawSpd.coerceAtLeast(0f) else 0f
            spdValues[i] = s
            if (s > mxS) mxS = s
        }
        if (mnE == Float.MAX_VALUE) {
            mnE = 0f
            mxE = 100f
        }
        minEle = mnE
        maxEle = max(mxE, mnE + 20f)
        maxSpd = max(mxS * 1.12f, 20f)
        selectedIndex = (points.size * 0.42f).roundToInt().coerceIn(0, points.lastIndex)
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (points.size < 2) return super.onTouchEvent(event)
        val ds = resources.displayMetrics.density
        val leftPad = padLeftPx(ds)
        val rightPad = padRightPx(ds)
        val chartW = (width - leftPad - rightPad).coerceAtLeast(1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val frac = ((event.x - leftPad) / chartW).coerceIn(0f, 1f)
                val idx = (frac * (points.size - 1)).roundToInt().coerceIn(0, points.lastIndex)
                if (idx != selectedIndex) {
                    selectedIndex = idx
                    onScrubIndexChanged?.invoke(idx)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        val ds = resources.displayMetrics.density
        val n = points.size
        if (n < 2 || eleValues.size < n || spdValues.size < n || cumKm.size < n) {
            labelPaint.color = Color.parseColor("#94A3B8")
            labelPaint.textSize = 12f * ds
            labelPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("No GPS track data", width * 0.5f, height * 0.5f, labelPaint)
            return
        }

        val leftPad = padLeftPx(ds)
        val rightPad = padRightPx(ds)
        val topPad = padTopPx(ds)
        val botPad = padBotPx(ds)
        val chartW = (width - leftPad - rightPad).coerceAtLeast(1f)
        val chartH = (height - topPad - botPad).coerceAtLeast(1f)
        val bottomY = topPad + chartH

        labelPaint.textSize = 9.5f * ds
        for (step in 0..3) {
            val frac = step / 3f
            val y = topPad + chartH * frac
            canvas.drawLine(leftPad, y, leftPad + chartW, y, gridPaint)

            val eleVal = (maxEle - (maxEle - minEle) * frac).roundToInt()
            labelPaint.textAlign = Paint.Align.RIGHT
            labelPaint.color = Color.parseColor("#FF8A65")
            canvas.drawText("${eleVal}m", leftPad - 5f * ds, y + 3f * ds, labelPaint)

            val spdVal = (maxSpd * (1f - frac)).roundToInt()
            labelPaint.textAlign = Paint.Align.LEFT
            labelPaint.color = Color.parseColor("#4DD0E1")
            canvas.drawText("$spdVal", leftPad + chartW + 5f * ds, y + 3f * ds, labelPaint)
        }

        elePath.reset()
        eleFillPath.reset()
        spdPath.reset()
        val eleSpan = (maxEle - minEle).coerceAtLeast(1f)

        for (i in 0 until n) {
            val x = leftPad + (i.toFloat() / (n - 1).toFloat()) * chartW
            val ey = bottomY - ((eleValues[i] - minEle) / eleSpan).coerceIn(0f, 1f) * chartH
            val sy = bottomY - (spdValues[i] / maxSpd).coerceIn(0f, 1f) * chartH
            if (i == 0) {
                elePath.moveTo(x, ey)
                eleFillPath.moveTo(x, bottomY)
                eleFillPath.lineTo(x, ey)
                spdPath.moveTo(x, sy)
            } else {
                elePath.lineTo(x, ey)
                eleFillPath.lineTo(x, ey)
                spdPath.lineTo(x, sy)
            }
        }
        eleFillPath.lineTo(leftPad + chartW, bottomY)
        eleFillPath.close()

        eleFillPaint.shader = eleFillShader
        canvas.drawPath(eleFillPath, eleFillPaint)
        eleFillPaint.shader = null

        eleLinePaint.strokeWidth = 2.4f * ds
        spdLinePaint.strokeWidth = 2.0f * ds
        canvas.drawPath(elePath, eleLinePaint)
        canvas.drawPath(spdPath, spdLinePaint)

        labelPaint.color = Color.parseColor("#94A3B8")
        labelPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("0 km", leftPad, height - 4f * ds, labelPaint)
        val totalKm = cumKm.lastOrNull() ?: 0f
        labelPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(String.format(Locale.US, "%.1f km", totalKm), leftPad + chartW, height - 4f * ds, labelPaint)

        if (selectedIndex in 0 until n) {
            val sx = leftPad + (selectedIndex.toFloat() / (n - 1).toFloat()) * chartW
            val ey = bottomY - ((eleValues[selectedIndex] - minEle) / eleSpan).coerceIn(0f, 1f) * chartH
            val sy = bottomY - (spdValues[selectedIndex] / maxSpd).coerceIn(0f, 1f) * chartH

            needlePaint.strokeWidth = 1.5f * ds
            canvas.drawLine(sx, topPad, sx, bottomY, needlePaint)

            dotPaint.color = Color.WHITE
            canvas.drawCircle(sx, ey, 5.2f * ds, dotPaint)
            dotPaint.color = Color.parseColor("#FF7043")
            canvas.drawCircle(sx, ey, 3.2f * ds, dotPaint)

            dotPaint.color = Color.WHITE
            canvas.drawCircle(sx, sy, 4.8f * ds, dotPaint)
            dotPaint.color = Color.parseColor("#00E5FF")
            canvas.drawCircle(sx, sy, 2.8f * ds, dotPaint)

            val pillTxt = String.format(
                Locale.US,
                "%.1f km  •  %d m  •  %d km/h",
                cumKm[selectedIndex],
                eleValues[selectedIndex].roundToInt(),
                spdValues[selectedIndex].roundToInt()
            )
            pillTextPaint.textSize = 10.5f * ds
            pillTextPaint.textAlign = Paint.Align.CENTER
            val pw = pillTextPaint.measureText(pillTxt) + 18f * ds
            val ph = 20f * ds
            val px = sx.coerceIn(leftPad + pw * 0.5f, (leftPad + chartW - pw * 0.5f).coerceAtLeast(leftPad + pw * 0.5f))
            pillRect.set(px - pw * 0.5f, 2f * ds, px + pw * 0.5f, 2f * ds + ph)
            canvas.drawRoundRect(pillRect, 8f * ds, 8f * ds, pillBgPaint)
            pillTextPaint.color = Color.WHITE
            canvas.drawText(pillTxt, px, 2f * ds + ph * 0.72f, pillTextPaint)
        }
    }
}
