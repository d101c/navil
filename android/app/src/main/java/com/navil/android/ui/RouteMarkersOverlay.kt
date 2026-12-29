package com.navil.android.ui

import android.graphics.Canvas
import android.graphics.Point
import android.graphics.PointF
import com.navil.android.model.GeoCoord
import com.navil.android.service.MapFrameRenderer
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.Projection
import org.osmdroid.views.overlay.Overlay

/** Turn arrows and the rider marker on the phone map, drawn like the band frame. */
class RouteMarkersOverlay(
    private var route: List<GeoCoord> = emptyList(),
    private var rider: GeoCoord? = null,
    private var headingDegrees: Float = 0f,
    private val scale: Float
) : Overlay() {
    private val scratchPoint = Point()
    private val scratchGeoPoint = GeoPoint(0.0, 0.0)
    private val riderScreen = PointF()
    private val routeScreen = ArrayList<PointF>()

    fun update(route: List<GeoCoord>, rider: GeoCoord?, headingDegrees: Float) {
        this.route = route
        this.rider = rider
        this.headingDegrees = headingDegrees
    }

    override fun draw(canvas: Canvas, projection: Projection) {
        val currentRider = rider ?: return
        projection.toScreenInto(currentRider, riderScreen)
        canvas.save()
        canvas.scale(scale, scale)
        if (route.size > 1) {
            ensureRouteBuffer(route.size)
            for (i in route.indices) {
                projection.toScreenInto(route[i], routeScreen[i])
            }
            MapFrameRenderer.drawTurnArrows(canvas, routeScreen.subList(0, route.size), riderScreen)
        }
        // The phone map is north-up, unlike the heading-up band frame.
        canvas.rotate(headingDegrees, riderScreen.x, riderScreen.y)
        MapFrameRenderer.drawRider(canvas, riderScreen.x, riderScreen.y)
        canvas.restore()
    }

    private fun ensureRouteBuffer(size: Int) {
        while (routeScreen.size < size) {
            routeScreen.add(PointF())
        }
    }

    private fun Projection.toScreenInto(coord: GeoCoord, out: PointF) {
        scratchGeoPoint.setCoords(coord.latitude, coord.longitude)
        toPixels(scratchGeoPoint, scratchPoint)
        out.set(scratchPoint.x / scale, scratchPoint.y / scale)
    }
}
