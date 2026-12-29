package com.reserveboundary

import android.location.Location
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.LineString
import kotlin.math.cos

/** Projects a fix onto nearby boundary segments, measuring the winning point in meters. */
internal class NearestBoundary(private val lon: Double, private val lat: Double) {
    private val scale = cos(Math.toRadians(lat))
    var dist2 = Double.POSITIVE_INFINITY
        private set
    var x = 0.0
        private set
    var y = 0.0
        private set

    fun distanceToBounds2(minLon: Double, minLat: Double, maxLon: Double, maxLat: Double): Double {
        val dx = (lon.coerceIn(minLon, maxLon) - lon) * scale
        val dy = lat.coerceIn(minLat, maxLat) - lat
        return dx * dx + dy * dy
    }

    fun consider(boundary: Geometry) {
        for (i in 0 until boundary.numGeometries) {
            val line = (boundary.getGeometryN(i) as LineString).coordinateSequence
            for (j in 1 until line.size()) {
                consider(line.getX(j - 1), line.getY(j - 1), line.getX(j), line.getY(j))
            }
        }
    }

    fun consider(ring: DoubleArray) {
        for (i in 2 until ring.size step 2) {
            consider(ring[i - 2], ring[i - 1], ring[i], ring[i + 1])
        }
    }

    private fun consider(ax: Double, ay: Double, bx: Double, by: Double) {
        // Project in the same local metric used for ranking the candidates.
        val dx = (bx - ax) * scale
        val dy = by - ay
        val length2 = dx * dx + dy * dy
        if (length2 == 0.0) return
        val px = (lon - ax) * scale
        val py = lat - ay
        val t = ((px * dx + py * dy) / length2).coerceIn(0.0, 1.0)
        val ex = px - t * dx
        val ey = py - t * dy
        val d2 = ex * ex + ey * ey
        if (d2 < dist2) {
            dist2 = d2
            x = ax + t * (bx - ax)
            y = ay + t * dy
        }
    }

    fun meters(): Float {
        val result = FloatArray(1)
        Location.distanceBetween(lat, lon, y, x, result)
        return result[0]
    }
}
