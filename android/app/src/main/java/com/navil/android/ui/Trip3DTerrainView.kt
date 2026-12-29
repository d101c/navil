// Adapted from https://github.com/just-era/amazfit-balance2-nav (MIT License).
package com.navil.android.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.LinearInterpolator
import com.navil.android.data.TripHistoryManager
import com.navil.android.data.TripRecord
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

enum class TerrainVisualTheme {
    DIORAMA_3D,
    PHOTO_OVERLAY,
    NEON_GRID
}

/**
 * Offline 3D isometric terrain diorama and route ribbon view.
 * Supports 1-finger orbit/tilt, 2-finger pinch zoom, flyover animation,
 * and offscreen 1080x1920 share card rendering.
 */
class Trip3DTerrainView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private data class Vec3(val x: Float, val y: Float, val z: Float)
    private data class ProjPt(val sx: Float, val sy: Float, val depth: Float)

    private var record: TripRecord? = null
    private var normPoints: List<Vec3> = emptyList()
    private var cumKm: FloatArray = FloatArray(0)
    private var pointColors: IntArray = IntArray(0)
    private var pointEleM: FloatArray = FloatArray(0)
    private var pointSpeedKmh: FloatArray = FloatArray(0)

    private val gridN = 14
    private var gridHeights: Array<FloatArray> = Array(gridN + 1) { FloatArray(gridN + 1) }

    var yawDeg: Float = -38f
        set(value) {
            field = ((value % 360f) + 360f) % 360f
            invalidate()
        }
    var pitchDeg: Float = 36f
        set(value) {
            field = value.coerceIn(10f, 88f)
            invalidate()
        }
    var zoomScale: Float = 1.0f
        set(value) {
            field = value.coerceIn(0.65f, 2.4f)
            invalidate()
        }
    var is3DMode: Boolean = true
        set(value) {
            field = value
            if (!value) {
                pitchDeg = 88f
                yawDeg = 0f
            } else if (pitchDeg > 75f) {
                pitchDeg = 36f
                yawDeg = -38f
            }
            invalidate()
        }

    var visualTheme: TerrainVisualTheme = TerrainVisualTheme.DIORAMA_3D
        set(value) {
            field = value
            invalidate()
        }
    var showElevationCurtain: Boolean = true
        set(value) {
            field = value
            invalidate()
        }
    var showTooltip: Boolean = true
        set(value) {
            field = value
            invalidate()
        }
    var showShareStatsOverlay: Boolean = false
        set(value) {
            field = value
            invalidate()
        }
    var backgroundPhoto: Bitmap? = null
        set(value) {
            field = value
            invalidate()
        }

    var selectedIndex: Int = -1
        set(value) {
            val pts = normPoints
            field = if (pts.isEmpty()) -1 else value.coerceIn(-1, pts.lastIndex)
            invalidate()
        }

    var onFlyoverIndexChanged: ((Int) -> Unit)? = null
    var onFlyoverStateChanged: ((Boolean) -> Unit)? = null

    private var flyoverAnimator: ValueAnimator? = null
    private var isFlyoverRunning: Boolean = false

    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var isDragging = false
    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoomScale *= detector.scaleFactor
                return true
            }
        }
    )

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val triFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val wirePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f
    }
    private val skirtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val curtainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val routeGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val routeCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }
    private val tooltipBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E60F172A")
        style = Paint.Style.FILL
    }
    private val tooltipBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6638BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private val tmpPath = Path()
    private val tmpRect = Rect()
    private val tmpRectF = RectF()
    private val projGrid: Array<Array<ProjPt>> = Array(gridN + 1) {
        Array(gridN + 1) { ProjPt(0f, 0f, 0f) }
    }
    private val meshCells = ArrayList<MeshCell>(gridN * gridN).apply {
        for (gx in 0 until gridN) {
            for (gy in 0 until gridN) {
                add(MeshCell(gx, gy, 0f))
            }
        }
    }
    private val routeProjBuf = ArrayList<ProjPt>()
    private val groundProjBuf = ArrayList<ProjPt>()
    private var cachedViewDioramaShader: LinearGradient? = null
    private var cachedViewNeonShader: LinearGradient? = null
    private var cachedViewPhotoOverlayShader: LinearGradient? = null
    private var cachedExportDioramaShader: LinearGradient? = null
    private var cachedExportNeonShader: LinearGradient? = null
    private var cachedExportPhotoOverlayShader: LinearGradient? = null
    private val skirtIndices = intArrayOf(0, 1, 2, 3)

    private class MeshCell(val gx: Int, val gy: Int, var depth: Float)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (h <= 0) {
            cachedViewDioramaShader = null
            cachedViewNeonShader = null
            cachedViewPhotoOverlayShader = null
            return
        }
        val hf = h.toFloat()
        cachedViewDioramaShader = makeBgShader(hf, "#0A1221", "#101B2E")
        cachedViewNeonShader = makeBgShader(hf, "#050914", "#0B162C")
        cachedViewPhotoOverlayShader = makePhotoOverlayShader(hf)
    }

    private fun makeBgShader(h: Float, topHex: String, botHex: String): LinearGradient =
        LinearGradient(0f, 0f, 0f, h, Color.parseColor(topHex), Color.parseColor(botHex), Shader.TileMode.CLAMP)

    private fun makePhotoOverlayShader(h: Float): LinearGradient =
        LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(
                Color.parseColor("#550B1220"),
                Color.parseColor("#180B1220"),
                Color.parseColor("#CC0B1220")
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )

    fun setTripRecord(trip: TripRecord) {
        stopFlyover()
        record = trip
        buildNormalizedGeometry(trip)
        selectedIndex = when {
            normPoints.size >= 3 -> (normPoints.size * 0.42f).roundToInt()
            normPoints.isNotEmpty() -> 0
            else -> -1
        }
        invalidate()
    }

    fun resetCamera() {
        stopFlyover()
        is3DMode = true
        yawDeg = -38f
        pitchDeg = 36f
        zoomScale = 1.0f
    }

    fun toggleFlyover() {
        if (isFlyoverRunning) stopFlyover() else startFlyover()
    }

    fun startFlyover() {
        val pts = normPoints
        if (pts.size < 2) return
        stopFlyover()
        is3DMode = true
        isFlyoverRunning = true
        onFlyoverStateChanged?.invoke(true)
        val startYaw = yawDeg
        flyoverAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 9000L
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val frac = anim.animatedValue as Float
                val idx = (frac * (pts.size - 1)).roundToInt().coerceIn(0, pts.lastIndex)
                selectedIndex = idx
                yawDeg = startYaw + frac * 115f
                onFlyoverIndexChanged?.invoke(idx)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    isFlyoverRunning = false
                    onFlyoverStateChanged?.invoke(false)
                }
            })
            start()
        }
    }

    fun stopFlyover() {
        flyoverAnimator?.cancel()
        flyoverAnimator = null
        if (isFlyoverRunning) {
            isFlyoverRunning = false
            onFlyoverStateChanged?.invoke(false)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopFlyover()
    }

    private fun buildNormalizedGeometry(trip: TripRecord) {
        val pts = trip.points.filter { it.lat.isFinite() && it.lon.isFinite() }
        if (pts.size < 2) {
            normPoints = emptyList()
            cumKm = FloatArray(0)
            pointEleM = FloatArray(0)
            pointSpeedKmh = FloatArray(0)
            pointColors = IntArray(0)
            return
        }

        var minLat = Double.MAX_VALUE
        var maxLat = -Double.MAX_VALUE
        var minLon = Double.MAX_VALUE
        var maxLon = -Double.MAX_VALUE
        var minEle = Double.MAX_VALUE
        var maxEle = -Double.MAX_VALUE

        for (p in pts) {
            if (p.lat < minLat) minLat = p.lat
            if (p.lat > maxLat) maxLat = p.lat
            if (p.lon < minLon) minLon = p.lon
            if (p.lon > maxLon) maxLon = p.lon
            if (p.eleM.isFinite()) {
                if (p.eleM < minEle) minEle = p.eleM
                if (p.eleM > maxEle) maxEle = p.eleM
            }
        }
        val hasEle = minEle <= maxEle && minEle != Double.MAX_VALUE
        if (!hasEle) {
            minEle = 0.0
            maxEle = 100.0
        }

        val midLat = (minLat + maxLat) * 0.5
        val midLon = (minLon + maxLon) * 0.5
        val cosLat = cos(midLat * PI / 180.0).coerceAtLeast(0.2)
        val latSpan = (maxLat - minLat).coerceAtLeast(0.0005)
        val lonSpan = ((maxLon - minLon) * cosLat).coerceAtLeast(0.0005)
        val maxSpan = max(latSpan, lonSpan)
        val eleSpan = (maxEle - minEle).coerceAtLeast(15.0)

        val cumMeters = TripHistoryManager.computeCumulativeMeters(pts)
        val cumKmArr = FloatArray(pts.size)
        val eleArr = FloatArray(pts.size)
        val spdArr = FloatArray(pts.size)
        val colors = IntArray(pts.size)
        val outPts = ArrayList<Vec3>(pts.size)

        var lastValidEle = if (hasEle) minEle else 0.0
        for (i in pts.indices) {
            val p = pts[i]
            val nx = (((p.lon - midLon) * cosLat) / maxSpan).toFloat() * 1.48f
            val ny = (-((p.lat - midLat) / maxSpan)).toFloat() * 1.48f
            val e = if (p.eleM.isFinite()) {
                lastValidEle = p.eleM
                p.eleM
            } else {
                lastValidEle
            }
            val nz = if (hasEle) {
                (((e - minEle) / eleSpan).toFloat() * 0.62f).coerceIn(0.02f, 0.68f)
            } else {
                0.08f
            }
            outPts.add(Vec3(nx, ny, nz))
            cumKmArr[i] = (cumMeters[i] / 1000.0).toFloat()
            eleArr[i] = e.toFloat()
            spdArr[i] = if (p.speedKmh.isFinite()) p.speedKmh.coerceAtLeast(0f) else 0f

            val gradPct = if (i > 0 && hasEle) {
                val dist = (cumMeters[i] - cumMeters[i - 1]).coerceAtLeast(5.0)
                val de = e - eleArr[i - 1]
                (de / dist) * 100.0
            } else {
                0.0
            }
            colors[i] = when {
                gradPct >= 7.5 -> Color.parseColor("#FF5252")
                gradPct >= 3.5 -> Color.parseColor("#FF9100")
                gradPct >= 1.2 -> Color.parseColor("#FFD740")
                else -> Color.parseColor("#00E5FF")
            }
        }

        normPoints = outPts
        cumKm = cumKmArr
        pointEleM = eleArr
        pointSpeedKmh = spdArr
        pointColors = colors

        val newGrid = Array(gridN + 1) { FloatArray(gridN + 1) }
        val sampleStep = max(1, outPts.size / 48)
        for (gx in 0..gridN) {
            val wx = -1.0f + (gx.toFloat() / gridN.toFloat()) * 2.0f
            for (gy in 0..gridN) {
                val wy = -1.0f + (gy.toFloat() / gridN.toFloat()) * 2.0f
                var wSum = 0.0001f
                var zSum = 0f
                var i = 0
                while (i < outPts.size) {
                    val tp = outPts[i]
                    val dx = wx - tp.x
                    val dy = wy - tp.y
                    val d2 = dx * dx + dy * dy + 0.045f
                    val w = 1f / (d2 * d2)
                    wSum += w
                    zSum += w * tp.z
                    i += sampleStep
                }
                val ridge = (sin(wx * 3.1f + wy * 2.2f) * cos(wy * 2.7f - wx * 1.9f)) * 0.035f
                val edgeFade = (1f - max(abs(wx), abs(wy)) * 0.25f).coerceIn(0.45f, 1f)
                newGrid[gx][gy] = ((zSum / wSum) * 0.72f + ridge) * edgeFade
            }
        }
        gridHeights = newGrid
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (normPoints.size < 2) return super.onTouchEvent(event)
        scaleDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopFlyover()
                lastTouchX = event.x
                lastTouchY = event.y
                isDragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging && !scaleDetector.isInProgress && event.pointerCount == 1) {
                    val dx = event.x - lastTouchX
                    val dy = event.y - lastTouchY
                    lastTouchX = event.x
                    lastTouchY = event.y
                    yawDeg += dx * 0.45f
                    if (is3DMode) {
                        pitchDeg = (pitchDeg + dy * 0.30f).coerceIn(14f, 82f)
                    }
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        renderScene(canvas, width.toFloat(), height.toFloat(), isExport = false)
    }

    fun renderShareCardBitmap(): Bitmap {
        val outW = 1080
        val outH = 1920
        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        renderScene(canvas, outW.toFloat(), outH.toFloat(), isExport = true)
        return bmp
    }

    data class ShareCardSnapshot(
        val record: TripRecord?,
        val normPoints: List<Pair<Float, Pair<Float, Float>>>,
        val cumKm: FloatArray,
        val pointColors: IntArray,
        val pointEleM: FloatArray,
        val pointSpeedKmh: FloatArray,
        val gridHeights: Array<FloatArray>,
        val yawDeg: Float,
        val pitchDeg: Float,
        val zoomScale: Float,
        val is3DMode: Boolean,
        val visualTheme: TerrainVisualTheme,
        val showElevationCurtain: Boolean,
        val showShareStatsOverlay: Boolean,
        val backgroundPhoto: Bitmap?
    )

    fun captureShareCardSnapshot(): ShareCardSnapshot = ShareCardSnapshot(
        record = record,
        normPoints = normPoints.map { it.x to (it.y to it.z) },
        cumKm = cumKm.copyOf(),
        pointColors = pointColors.copyOf(),
        pointEleM = pointEleM.copyOf(),
        pointSpeedKmh = pointSpeedKmh.copyOf(),
        gridHeights = Array(gridHeights.size) { gridHeights[it].copyOf() },
        yawDeg = yawDeg,
        pitchDeg = pitchDeg,
        zoomScale = zoomScale,
        is3DMode = is3DMode,
        visualTheme = visualTheme,
        showElevationCurtain = showElevationCurtain,
        showShareStatsOverlay = showShareStatsOverlay,
        backgroundPhoto = backgroundPhoto
    )

    companion object {
        fun renderShareCardFromSnapshot(snapshot: ShareCardSnapshot): Bitmap {
            val outW = 1080
            val outH = 1920
            val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            renderSnapshotScene(canvas, outW.toFloat(), outH.toFloat(), snapshot)
            return bmp
        }

        private fun renderSnapshotScene(canvas: Canvas, w: Float, h: Float, snap: ShareCardSnapshot) {
            val ds = w / 390f
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            val photo = snap.backgroundPhoto
            if (snap.visualTheme == TerrainVisualTheme.PHOTO_OVERLAY && photo != null && !photo.isRecycled) {
                val srcRatio = photo.width.toFloat() / photo.height.toFloat().coerceAtLeast(1f)
                val dstRatio = w / h.coerceAtLeast(1f)
                val srcRect = if (srcRatio > dstRatio) {
                    val cropW = (photo.height * dstRatio).roundToInt().coerceIn(1, photo.width)
                    val left = ((photo.width - cropW) / 2).coerceAtLeast(0)
                    Rect(left, 0, left + cropW, photo.height)
                } else {
                    val cropH = (photo.width / dstRatio).roundToInt().coerceIn(1, photo.height)
                    val top = ((photo.height - cropH) / 2).coerceAtLeast(0)
                    Rect(0, top, photo.width, top + cropH)
                }
                canvas.drawBitmap(photo, srcRect, RectF(0f, 0f, w, h), null)
                bgPaint.shader = LinearGradient(
                    0f, 0f, 0f, h,
                    intArrayOf(
                        Color.parseColor("#550B1220"),
                        Color.parseColor("#180B1220"),
                        Color.parseColor("#CC0B1220")
                    ),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, w, h, bgPaint)
                bgPaint.shader = null
            } else {
                val topCol = if (snap.visualTheme == TerrainVisualTheme.NEON_GRID) "#050914" else "#0A1221"
                val botCol = if (snap.visualTheme == TerrainVisualTheme.NEON_GRID) "#0B162C" else "#101B2E"
                bgPaint.shader = LinearGradient(0f, 0f, 0f, h, Color.parseColor(topCol), Color.parseColor(botCol), Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, w, h, bgPaint)
                bgPaint.shader = null
                val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(26, 0, 229, 255) }
                canvas.drawCircle(w * 0.5f, h * 0.42f, w * 0.42f, glow)
            }

            val pts = snap.normPoints
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#CBD5E1")
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
            if (pts.size < 2) {
                textPaint.color = Color.parseColor("#CBD5E1")
                textPaint.textSize = 15f * ds
                textPaint.textAlign = Paint.Align.CENTER
                canvas.drawText("No GPS track data", w * 0.5f, h * 0.5f, textPaint)
                if (snap.showShareStatsOverlay) {
                    drawStatsStatic(canvas, snap.record, w, h, ds, textPaint, subTextPaint)
                }
                return
            }

            val gridN = snap.gridHeights.size - 1
            val cx = w * 0.5f
            val cy = if (snap.showShareStatsOverlay) h * 0.46f else h * 0.54f
            val baseScale = min(w, h) * (if (snap.visualTheme == TerrainVisualTheme.PHOTO_OVERLAY) 0.34f else 0.38f) * snap.zoomScale
            val yawRad = Math.toRadians(snap.yawDeg.toDouble()).toFloat()
            val pitchRad = Math.toRadians(snap.pitchDeg.toDouble()).toFloat()
            val cosY = cos(yawRad)
            val sinY = sin(yawRad)
            val sinP = sin(pitchRad)
            val cosP = cos(pitchRad)
            val zExag = if (snap.is3DMode) 1.0f else 0.0f

            fun proj(vx: Float, vy: Float, vz: Float): ProjPt {
                val rx = vx * cosY - vy * sinY
                val ry = vx * sinY + vy * cosY
                return ProjPt(cx + rx * baseScale, cy + ry * sinP * baseScale - (vz * zExag) * cosP * baseScale, ry)
            }

            fun sampleH(wx: Float, wy: Float): Float {
                val fx = ((wx + 1f) * 0.5f * gridN).coerceIn(0f, gridN.toFloat())
                val fy = ((wy + 1f) * 0.5f * gridN).coerceIn(0f, gridN.toFloat())
                val ix = fx.toInt().coerceIn(0, gridN - 1)
                val iy = fy.toInt().coerceIn(0, gridN - 1)
                val tx = fx - ix
                val ty = fy - iy
                val gh = snap.gridHeights
                val h0 = gh[ix][iy] + (gh[ix + 1][iy] - gh[ix][iy]) * tx
                val h1 = gh[ix][iy + 1] + (gh[ix + 1][iy + 1] - gh[ix][iy + 1]) * tx
                return h0 + (h1 - h0) * ty
            }

            val path = Path()
            val wirePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
            val triPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            if (snap.visualTheme != TerrainVisualTheme.PHOTO_OVERLAY && gridN >= 1) {
                val isNeon = snap.visualTheme == TerrainVisualTheme.NEON_GRID
                wirePaint.strokeWidth = (if (isNeon) 1.25f else 0.9f) * ds
                wirePaint.color = if (isNeon) Color.parseColor("#5500E5FF") else Color.parseColor("#384E6884")
                val pg = Array(gridN + 1) { gx ->
                    val wx = -1.0f + (gx.toFloat() / gridN.toFloat()) * 2.0f
                    Array(gridN + 1) { gy ->
                        val wy = -1.0f + (gy.toFloat() / gridN.toFloat()) * 2.0f
                        proj(wx, wy, snap.gridHeights[gx][gy])
                    }
                }
                val cells = ArrayList<MeshCell>(gridN * gridN)
                for (gx in 0 until gridN) {
                    for (gy in 0 until gridN) {
                        val d = (pg[gx][gy].depth + pg[gx + 1][gy].depth + pg[gx][gy + 1].depth + pg[gx + 1][gy + 1].depth) * 0.25f
                        cells.add(MeshCell(gx, gy, d))
                    }
                }
                cells.sortBy { it.depth }
                for (c in cells) {
                    val p00 = pg[c.gx][c.gy]; val p10 = pg[c.gx + 1][c.gy]
                    val p01 = pg[c.gx][c.gy + 1]; val p11 = pg[c.gx + 1][c.gy + 1]
                    if (!isNeon) {
                        val h00 = snap.gridHeights[c.gx][c.gy]; val h10 = snap.gridHeights[c.gx + 1][c.gy]
                        val h01 = snap.gridHeights[c.gx][c.gy + 1]; val h11 = snap.gridHeights[c.gx + 1][c.gy + 1]
                        triPaint.color = shadedTerrainColorStatic(((h10 - h00) * 1.4f + (h01 - h00) * 0.9f + (h00 + h10 + h01) * 0.35f).coerceIn(-0.4f, 0.8f))
                        path.reset(); path.moveTo(p00.sx, p00.sy); path.lineTo(p10.sx, p10.sy); path.lineTo(p01.sx, p01.sy); path.close()
                        canvas.drawPath(path, triPaint); canvas.drawPath(path, wirePaint)
                        triPaint.color = shadedTerrainColorStatic(((h11 - h01) * 1.4f + (h11 - h10) * 0.9f + (h10 + h01 + h11) * 0.35f).coerceIn(-0.4f, 0.8f))
                        path.reset(); path.moveTo(p10.sx, p10.sy); path.lineTo(p11.sx, p11.sy); path.lineTo(p01.sx, p01.sy); path.close()
                        canvas.drawPath(path, triPaint); canvas.drawPath(path, wirePaint)
                    } else {
                        path.reset(); path.moveTo(p00.sx, p00.sy); path.lineTo(p10.sx, p10.sy); path.lineTo(p11.sx, p11.sy); path.lineTo(p01.sx, p01.sy); path.close()
                        canvas.drawPath(path, wirePaint)
                    }
                }
            }

            val routeLift = if (snap.visualTheme == TerrainVisualTheme.PHOTO_OVERLAY) 0.14f else 0.08f
            val rProj = ArrayList<ProjPt>(pts.size)
            val gProj = ArrayList<ProjPt>(pts.size)
            for (p in pts) {
                val x = p.first; val y = p.second.first; val z = p.second.second
                val gz = sampleH(x, y)
                rProj.add(proj(x, y, max(z + routeLift, gz + 0.06f)))
                gProj.add(proj(x, y, gz))
            }

            if (snap.showElevationCurtain && snap.is3DMode) {
                val curtainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
                for (i in 0 until rProj.size - 1) {
                    val col = snap.pointColors[i]
                    curtainPaint.color = Color.argb(68, Color.red(col), Color.green(col), Color.blue(col))
                    path.reset()
                    path.moveTo(rProj[i].sx, rProj[i].sy)
                    path.lineTo(rProj[i + 1].sx, rProj[i + 1].sy)
                    path.lineTo(gProj[i + 1].sx, gProj[i + 1].sy)
                    path.lineTo(gProj[i].sx, gProj[i].sy)
                    path.close()
                    canvas.drawPath(path, curtainPaint)
                }
            }

            val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 9.5f * ds
            }
            val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 3.4f * ds
            }
            for (i in 0 until rProj.size - 1) {
                val col = snap.pointColors[i]
                glowPaint.color = Color.argb(72, Color.red(col), Color.green(col), Color.blue(col))
                canvas.drawLine(rProj[i].sx, rProj[i].sy, rProj[i + 1].sx, rProj[i + 1].sy, glowPaint)
                corePaint.color = col
                canvas.drawLine(rProj[i].sx, rProj[i].sy, rProj[i + 1].sx, rProj[i + 1].sy, corePaint)
            }

            val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            drawPinStatic(canvas, rProj.first(), gProj.first(), "START", Color.parseColor("#00E676"), ds, wirePaint, pinPaint, textPaint)
            drawPinStatic(canvas, rProj.last(), gProj.last(), "FINISH", Color.parseColor("#FF6D00"), ds, wirePaint, pinPaint, textPaint)

            if (snap.showShareStatsOverlay) {
                drawStatsStatic(canvas, snap.record, w, h, ds, textPaint, subTextPaint)
            }
        }

        private fun shadedTerrainColorStatic(shade: Float): Int {
            val t = ((shade + 0.35f) / 1.15f).coerceIn(0f, 1f)
            val r = (18 + t * 24).roundToInt().coerceIn(0, 255)
            val g = (34 + t * 44).roundToInt().coerceIn(0, 255)
            val b = (52 + t * 48).roundToInt().coerceIn(0, 255)
            return Color.rgb(r, g, b)
        }

        private fun drawPinStatic(
            canvas: Canvas,
            top: ProjPt,
            ground: ProjPt,
            label: String,
            color: Int,
            ds: Float,
            wirePaint: Paint,
            pinPaint: Paint,
            textPaint: Paint
        ) {
            wirePaint.color = Color.argb(180, Color.red(color), Color.green(color), Color.blue(color))
            wirePaint.strokeWidth = 1.8f * ds
            canvas.drawLine(top.sx, top.sy, ground.sx, ground.sy, wirePaint)
            pinPaint.color = Color.argb(90, Color.red(color), Color.green(color), Color.blue(color))
            canvas.drawCircle(top.sx, top.sy, 9.5f * ds, pinPaint)
            pinPaint.color = color
            canvas.drawCircle(top.sx, top.sy, 4.5f * ds, pinPaint)
            textPaint.color = Color.WHITE
            textPaint.textSize = 9.5f * ds
            textPaint.textAlign = Paint.Align.CENTER
            val tw = textPaint.measureText(label) + 14f * ds
            val th = 18f * ds
            val py = top.sy - 14f * ds
            pinPaint.color = Color.argb(220, Color.red(color), Color.green(color), Color.blue(color))
            canvas.drawRoundRect(RectF(top.sx - tw * 0.5f, py - th, top.sx + tw * 0.5f, py), 9f * ds, 9f * ds, pinPaint)
            canvas.drawText(label, top.sx, py - th * 0.28f, textPaint)
        }

        private fun drawStatsStatic(
            canvas: Canvas,
            rec: TripRecord?,
            w: Float,
            h: Float,
            ds: Float,
            textPaint: Paint,
            subTextPaint: Paint
        ) {
            if (rec == null) return
            val pad = 22f * ds
            val baseY = h - 30f * ds
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.textSize = 21f * ds
            textPaint.color = Color.WHITE
            canvas.drawText(rec.title.uppercase(Locale.US).take(28), pad, baseY - 62f * ds, textPaint)
            subTextPaint.textAlign = Paint.Align.RIGHT
            subTextPaint.textSize = 11f * ds
            subTextPaint.color = Color.parseColor("#94A3B8")
            canvas.drawText("Navil 3D", w - pad, baseY - 65f * ds, subTextPaint)
            val distStr = if (rec.distanceMeters >= 1000.0) {
                String.format(Locale.US, "%.1f KM", rec.distanceMeters / 1000.0)
            } else {
                "${rec.distanceMeters.roundToInt()} M"
            }
            val labels = arrayOf("DISTANCE", "ELEVATION", "DURATION", "TOP SPEED")
            val values = arrayOf(distStr, "+${rec.climbMeters} M", TripHistoryManager.formatCompactDuration(rec.durationSeconds), "${rec.maxSpeedKmh} KM/H")
            val colW = (w - pad * 2f) / labels.size
            for (i in labels.indices) {
                val x = pad + i * colW
                textPaint.textAlign = Paint.Align.LEFT
                textPaint.textSize = 15.5f * ds
                textPaint.color = if (i == 0) Color.parseColor("#FF7043") else Color.WHITE
                canvas.drawText(values[i], x, baseY - 22f * ds, textPaint)
                subTextPaint.textAlign = Paint.Align.LEFT
                subTextPaint.textSize = 9.5f * ds
                subTextPaint.color = Color.parseColor("#94A3B8")
                canvas.drawText(labels[i], x, baseY - 6f * ds, subTextPaint)
            }
        }
    }

    private fun renderScene(canvas: Canvas, w: Float, h: Float, isExport: Boolean) {
        if (w <= 1f || h <= 1f) return
        val densityScale = if (isExport) w / 390f else resources.displayMetrics.density

        drawBackground(canvas, w, h, isExport)

        val pts = normPoints
        if (pts.size < 2) {
            textPaint.color = Color.parseColor("#CBD5E1")
            textPaint.textSize = 15f * densityScale
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("No GPS track data", w * 0.5f, h * 0.5f, textPaint)
            if (showShareStatsOverlay) {
                drawShareCardStats(canvas, w, h, densityScale)
            }
            return
        }

        val cx = w * 0.5f
        val cy = if (showShareStatsOverlay) h * 0.46f else h * 0.54f
        val baseScale = min(w, h) * (if (visualTheme == TerrainVisualTheme.PHOTO_OVERLAY) 0.34f else 0.38f) * zoomScale
        val yawRad = Math.toRadians(yawDeg.toDouble()).toFloat()
        val pitchRad = Math.toRadians(pitchDeg.toDouble()).toFloat()
        val cosY = cos(yawRad)
        val sinY = sin(yawRad)
        val sinP = sin(pitchRad)
        val cosP = cos(pitchRad)
        val zExaggeration = if (is3DMode) 1.0f else 0.0f

        fun project(vx: Float, vy: Float, vz: Float): ProjPt {
            val rx = vx * cosY - vy * sinY
            val ry = vx * sinY + vy * cosY
            val sx = cx + rx * baseScale
            val sy = cy + ry * sinP * baseScale - (vz * zExaggeration) * cosP * baseScale
            return ProjPt(sx, sy, ry)
        }

        if (visualTheme != TerrainVisualTheme.PHOTO_OVERLAY) {
            drawTerrainMesh(canvas, ::project, densityScale)
        }

        routeProjBuf.clear()
        groundProjBuf.clear()
        val routeLift = if (visualTheme == TerrainVisualTheme.PHOTO_OVERLAY) 0.14f else 0.08f
        for (p in pts) {
            val gz = sampleGridHeight(p.x, p.y)
            val rz = max(p.z + routeLift, gz + 0.06f)
            routeProjBuf.add(project(p.x, p.y, rz))
            groundProjBuf.add(project(p.x, p.y, gz))
        }
        val routeProj = routeProjBuf
        val groundProj = groundProjBuf

        if (showElevationCurtain && is3DMode) {
            for (i in 0 until routeProj.size - 1) {
                val r0 = routeProj[i]
                val r1 = routeProj[i + 1]
                val g0 = groundProj[i]
                val g1 = groundProj[i + 1]
                val col = pointColors[i]
                curtainPaint.color = Color.argb(68, Color.red(col), Color.green(col), Color.blue(col))
                tmpPath.reset()
                tmpPath.moveTo(r0.sx, r0.sy)
                tmpPath.lineTo(r1.sx, r1.sy)
                tmpPath.lineTo(g1.sx, g1.sy)
                tmpPath.lineTo(g0.sx, g0.sy)
                tmpPath.close()
                canvas.drawPath(tmpPath, curtainPaint)
            }
        }

        routeGlowPaint.strokeWidth = 9.5f * densityScale
        routeCorePaint.strokeWidth = 3.4f * densityScale
        for (i in 0 until routeProj.size - 1) {
            val r0 = routeProj[i]
            val r1 = routeProj[i + 1]
            val col = pointColors[i]
            routeGlowPaint.color = Color.argb(72, Color.red(col), Color.green(col), Color.blue(col))
            canvas.drawLine(r0.sx, r0.sy, r1.sx, r1.sy, routeGlowPaint)

            routeCorePaint.color = col
            canvas.drawLine(r0.sx, r0.sy, r1.sx, r1.sy, routeCorePaint)
        }

        drawPin(canvas, routeProj.first(), groundProj.first(), "START", Color.parseColor("#00E676"), densityScale)
        drawPin(canvas, routeProj.last(), groundProj.last(), "FINISH", Color.parseColor("#FF6D00"), densityScale)

        if (showTooltip && !isExport && selectedIndex in routeProj.indices) {
            val sp = routeProj[selectedIndex]
            val gp = groundProj[selectedIndex]
            wirePaint.color = Color.argb(170, 255, 255, 255)
            wirePaint.strokeWidth = 1.4f * densityScale
            canvas.drawLine(sp.sx, sp.sy, gp.sx, gp.sy, wirePaint)

            pinPaint.color = Color.argb(95, 255, 112, 67)
            canvas.drawCircle(sp.sx, sp.sy, 11f * densityScale, pinPaint)
            pinPaint.color = Color.WHITE
            canvas.drawCircle(sp.sx, sp.sy, 5.5f * densityScale, pinPaint)
            pinPaint.color = Color.parseColor("#FF6D00")
            canvas.drawCircle(sp.sx, sp.sy, 3.2f * densityScale, pinPaint)

            val km = cumKm.getOrElse(selectedIndex) { 0f }
            val ele = pointEleM.getOrElse(selectedIndex) { 0f }.roundToInt()
            val spd = pointSpeedKmh.getOrElse(selectedIndex) { 0f }.roundToInt()
            val tipText = String.format(Locale.US, "KM %.1f • %d m • %d km/h", km, ele, spd)
            textPaint.color = Color.WHITE
            textPaint.textSize = 11.5f * densityScale
            textPaint.textAlign = Paint.Align.CENTER
            val tw = textPaint.measureText(tipText) + 22f * densityScale
            val th = 26f * densityScale
            val tx = sp.sx.coerceIn(tw * 0.5f + 10f * densityScale, (w - tw * 0.5f - 10f * densityScale).coerceAtLeast(tw * 0.5f + 10f * densityScale))
            val ty = (sp.sy - 26f * densityScale).coerceAtLeast(th + 8f * densityScale)
            tmpRectF.set(tx - tw * 0.5f, ty - th, tx + tw * 0.5f, ty)
            canvas.drawRoundRect(tmpRectF, 10f * densityScale, 10f * densityScale, tooltipBgPaint)
            canvas.drawRoundRect(tmpRectF, 10f * densityScale, 10f * densityScale, tooltipBorderPaint)
            canvas.drawText(tipText, tx, ty - th * 0.30f, textPaint)
        }

        if (showShareStatsOverlay) {
            drawShareCardStats(canvas, w, h, densityScale)
        }
    }

    private fun drawBackground(canvas: Canvas, w: Float, h: Float, isExport: Boolean) {
        val photo = backgroundPhoto
        if (visualTheme == TerrainVisualTheme.PHOTO_OVERLAY && photo != null && !photo.isRecycled) {
            val srcRatio = photo.width.toFloat() / photo.height.toFloat().coerceAtLeast(1f)
            val dstRatio = w / h.coerceAtLeast(1f)
            if (srcRatio > dstRatio) {
                val cropW = (photo.height * dstRatio).roundToInt().coerceIn(1, photo.width)
                val left = ((photo.width - cropW) / 2).coerceAtLeast(0)
                tmpRect.set(left, 0, left + cropW, photo.height)
            } else {
                val cropH = (photo.width / dstRatio).roundToInt().coerceIn(1, photo.height)
                val top = ((photo.height - cropH) / 2).coerceAtLeast(0)
                tmpRect.set(0, top, photo.width, top + cropH)
            }
            tmpRectF.set(0f, 0f, w, h)
            canvas.drawBitmap(photo, tmpRect, tmpRectF, null)
            bgPaint.shader = if (isExport) {
                cachedExportPhotoOverlayShader ?: makePhotoOverlayShader(h).also { cachedExportPhotoOverlayShader = it }
            } else {
                cachedViewPhotoOverlayShader ?: makePhotoOverlayShader(h).also { cachedViewPhotoOverlayShader = it }
            }
            canvas.drawRect(0f, 0f, w, h, bgPaint)
            bgPaint.shader = null
        } else {
            val isNeon = visualTheme == TerrainVisualTheme.NEON_GRID
            bgPaint.shader = if (isExport) {
                if (isNeon) cachedExportNeonShader ?: makeBgShader(h, "#050914", "#0B162C").also { cachedExportNeonShader = it }
                else cachedExportDioramaShader ?: makeBgShader(h, "#0A1221", "#101B2E").also { cachedExportDioramaShader = it }
            } else {
                if (isNeon) cachedViewNeonShader ?: makeBgShader(h, "#050914", "#0B162C").also { cachedViewNeonShader = it }
                else cachedViewDioramaShader ?: makeBgShader(h, "#0A1221", "#101B2E").also { cachedViewDioramaShader = it }
            }
            canvas.drawRect(0f, 0f, w, h, bgPaint)
            bgPaint.shader = null
            if (isExport) {
                pinPaint.color = Color.argb(26, 0, 229, 255)
                canvas.drawCircle(w * 0.5f, h * 0.42f, w * 0.42f, pinPaint)
            }
        }
    }

    private fun drawTerrainMesh(
        canvas: Canvas,
        project: (Float, Float, Float) -> ProjPt,
        densityScale: Float
    ) {
        for (gx in 0..gridN) {
            val wx = -1.0f + (gx.toFloat() / gridN.toFloat()) * 2.0f
            for (gy in 0..gridN) {
                val wy = -1.0f + (gy.toFloat() / gridN.toFloat()) * 2.0f
                projGrid[gx][gy] = project(wx, wy, gridHeights[gx][gy])
            }
        }

        for (i in meshCells.indices) {
            val c = meshCells[i]
            val gx = c.gx
            val gy = c.gy
            c.depth = (projGrid[gx][gy].depth + projGrid[gx + 1][gy].depth +
                projGrid[gx][gy + 1].depth + projGrid[gx + 1][gy + 1].depth) * 0.25f
        }
        meshCells.sortBy { it.depth }
        val cells = meshCells

        val isNeon = visualTheme == TerrainVisualTheme.NEON_GRID
        wirePaint.strokeWidth = (if (isNeon) 1.25f else 0.9f) * densityScale
        wirePaint.color = if (isNeon) Color.parseColor("#5500E5FF") else Color.parseColor("#384E6884")

        for (c in cells) {
            val gx = c.gx
            val gy = c.gy
            val p00 = projGrid[gx][gy]
            val p10 = projGrid[gx + 1][gy]
            val p01 = projGrid[gx][gy + 1]
            val p11 = projGrid[gx + 1][gy + 1]

            val h00 = gridHeights[gx][gy]
            val h10 = gridHeights[gx + 1][gy]
            val h01 = gridHeights[gx][gy + 1]
            val h11 = gridHeights[gx + 1][gy + 1]

            if (!isNeon) {
                val shade1 = ((h10 - h00) * 1.4f + (h01 - h00) * 0.9f + (h00 + h10 + h01) * 0.35f).coerceIn(-0.4f, 0.8f)
                triFillPaint.color = shadedTerrainColor(shade1)
                tmpPath.reset()
                tmpPath.moveTo(p00.sx, p00.sy)
                tmpPath.lineTo(p10.sx, p10.sy)
                tmpPath.lineTo(p01.sx, p01.sy)
                tmpPath.close()
                canvas.drawPath(tmpPath, triFillPaint)
                canvas.drawPath(tmpPath, wirePaint)

                val shade2 = ((h11 - h01) * 1.4f + (h11 - h10) * 0.9f + (h10 + h01 + h11) * 0.35f).coerceIn(-0.4f, 0.8f)
                triFillPaint.color = shadedTerrainColor(shade2)
                tmpPath.reset()
                tmpPath.moveTo(p10.sx, p10.sy)
                tmpPath.lineTo(p11.sx, p11.sy)
                tmpPath.lineTo(p01.sx, p01.sy)
                tmpPath.close()
                canvas.drawPath(tmpPath, triFillPaint)
                canvas.drawPath(tmpPath, wirePaint)
            } else {
                tmpPath.reset()
                tmpPath.moveTo(p00.sx, p00.sy)
                tmpPath.lineTo(p10.sx, p10.sy)
                tmpPath.lineTo(p11.sx, p11.sy)
                tmpPath.lineTo(p01.sx, p01.sy)
                tmpPath.close()
                canvas.drawPath(tmpPath, wirePaint)
            }
        }

        if (is3DMode && !isNeon) {
            val baseZ = -0.14f
            var best0 = -1
            var best1 = -1
            var bestDepth0 = -Float.MAX_VALUE
            var bestDepth1 = -Float.MAX_VALUE
            for (edgeIdx in skirtIndices) {
                var sum = 0f
                for (i in 0..gridN) {
                    val gx = edgeGx(edgeIdx, i)
                    val gy = edgeGy(edgeIdx, i)
                    sum += projGrid[gx][gy].depth
                }
                val avg = sum / (gridN + 1)
                if (avg > bestDepth0) {
                    bestDepth1 = bestDepth0; best1 = best0
                    bestDepth0 = avg; best0 = edgeIdx
                } else if (avg > bestDepth1) {
                    bestDepth1 = avg; best1 = edgeIdx
                }
            }
            for (idx in 0..1) {
                val edgeIdx = if (idx == 0) best0 else best1
                if (edgeIdx < 0) continue
                skirtPaint.color = if (idx == 0) Color.parseColor("#111C2C") else Color.parseColor("#0D1522")
                tmpPath.reset()
                for (i in 0..gridN) {
                    val tp = projGrid[edgeGx(edgeIdx, i)][edgeGy(edgeIdx, i)]
                    if (i == 0) tmpPath.moveTo(tp.sx, tp.sy) else tmpPath.lineTo(tp.sx, tp.sy)
                }
                for (i in gridN downTo 0) {
                    val gx = edgeGx(edgeIdx, i)
                    val gy = edgeGy(edgeIdx, i)
                    val wx = -1.0f + (gx.toFloat() / gridN.toFloat()) * 2.0f
                    val wy = -1.0f + (gy.toFloat() / gridN.toFloat()) * 2.0f
                    val bp = project(wx, wy, baseZ)
                    tmpPath.lineTo(bp.sx, bp.sy)
                }
                tmpPath.close()
                canvas.drawPath(tmpPath, skirtPaint)
                wirePaint.color = Color.parseColor("#5538BDF8")
                canvas.drawPath(tmpPath, wirePaint)
            }
        }
    }

    private fun edgeGx(edgeIdx: Int, i: Int): Int = when (edgeIdx) {
        0, 2 -> i
        1 -> gridN
        else -> 0
    }

    private fun edgeGy(edgeIdx: Int, i: Int): Int = when (edgeIdx) {
        0 -> gridN
        2 -> 0
        else -> i
    }

    private fun shadedTerrainColor(shade: Float): Int {
        val t = ((shade + 0.35f) / 1.15f).coerceIn(0f, 1f)
        val r = (18 + t * 24).roundToInt().coerceIn(0, 255)
        val g = (34 + t * 44).roundToInt().coerceIn(0, 255)
        val b = (52 + t * 48).roundToInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    private fun sampleGridHeight(wx: Float, wy: Float): Float {
        val fx = ((wx + 1f) * 0.5f * gridN).coerceIn(0f, gridN.toFloat())
        val fy = ((wy + 1f) * 0.5f * gridN).coerceIn(0f, gridN.toFloat())
        val ix = fx.toInt().coerceIn(0, gridN - 1)
        val iy = fy.toInt().coerceIn(0, gridN - 1)
        val tx = fx - ix
        val ty = fy - iy
        val h00 = gridHeights[ix][iy]
        val h10 = gridHeights[ix + 1][iy]
        val h01 = gridHeights[ix][iy + 1]
        val h11 = gridHeights[ix + 1][iy + 1]
        val h0 = h00 + (h10 - h00) * tx
        val h1 = h01 + (h11 - h01) * tx
        return h0 + (h1 - h0) * ty
    }

    private fun drawPin(
        canvas: Canvas,
        top: ProjPt,
        ground: ProjPt,
        label: String,
        color: Int,
        densityScale: Float
    ) {
        wirePaint.color = Color.argb(180, Color.red(color), Color.green(color), Color.blue(color))
        wirePaint.strokeWidth = 1.8f * densityScale
        canvas.drawLine(top.sx, top.sy, ground.sx, ground.sy, wirePaint)

        pinPaint.color = Color.argb(90, Color.red(color), Color.green(color), Color.blue(color))
        canvas.drawCircle(top.sx, top.sy, 9.5f * densityScale, pinPaint)
        pinPaint.color = color
        canvas.drawCircle(top.sx, top.sy, 4.5f * densityScale, pinPaint)

        textPaint.color = Color.WHITE
        textPaint.textSize = 9.5f * densityScale
        textPaint.textAlign = Paint.Align.CENTER
        val tw = textPaint.measureText(label) + 14f * densityScale
        val th = 18f * densityScale
        val py = top.sy - 14f * densityScale
        val rect = RectF(top.sx - tw * 0.5f, py - th, top.sx + tw * 0.5f, py)
        pinPaint.color = Color.argb(220, Color.red(color), Color.green(color), Color.blue(color))
        canvas.drawRoundRect(rect, 9f * densityScale, 9f * densityScale, pinPaint)
        canvas.drawText(label, top.sx, py - th * 0.28f, textPaint)
    }

    private fun drawShareCardStats(canvas: Canvas, w: Float, h: Float, ds: Float) {
        val rec = record ?: return
        val pad = 22f * ds
        val baseY = h - 30f * ds

        textPaint.textAlign = Paint.Align.LEFT
        textPaint.textSize = 21f * ds
        textPaint.color = Color.WHITE
        val cleanTitle = rec.title.uppercase(Locale.US).take(28)
        canvas.drawText(cleanTitle, pad, baseY - 62f * ds, textPaint)

        subTextPaint.textAlign = Paint.Align.RIGHT
        subTextPaint.textSize = 11f * ds
        subTextPaint.color = Color.parseColor("#94A3B8")
        canvas.drawText("Navil 3D", w - pad, baseY - 65f * ds, subTextPaint)

        val distStr = if (rec.distanceMeters >= 1000.0) {
            String.format(Locale.US, "%.1f KM", rec.distanceMeters / 1000.0)
        } else {
            "${rec.distanceMeters.roundToInt()} M"
        }
        val elevStr = "+${rec.climbMeters} M"
        val durStr = TripHistoryManager.formatCompactDuration(rec.durationSeconds)
        val spdStr = "${rec.maxSpeedKmh} KM/H"

        val items = listOf(
            Pair(distStr, "DISTANCE"),
            Pair(elevStr, "ELEVATION"),
            Pair(durStr, "DURATION"),
            Pair(spdStr, "TOP SPEED")
        )
        val colW = (w - pad * 2f) / items.size
        for (i in items.indices) {
            val x = pad + i * colW
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.textSize = 15.5f * ds
            textPaint.color = if (i == 0) Color.parseColor("#FF7043") else Color.WHITE
            canvas.drawText(items[i].first, x, baseY - 22f * ds, textPaint)

            subTextPaint.textAlign = Paint.Align.LEFT
            subTextPaint.textSize = 9.5f * ds
            subTextPaint.color = Color.parseColor("#94A3B8")
            canvas.drawText(items[i].second, x, baseY - 6f * ds, subTextPaint)
        }
    }
}
