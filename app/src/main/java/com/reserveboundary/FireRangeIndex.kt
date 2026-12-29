package com.reserveboundary

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import java.io.InputStreamReader

/** Military fire ranges published by GovMap, with a separate boundary for each range. */
class FireRangeIndex(private val features: List<Feature>) {

    data class Feature(
        val name: String,
        val remarks: String,
        val minLon: Double,
        val minLat: Double,
        val maxLon: Double,
        val maxLat: Double,
        /** Rings stored as (lon, lat, lon, lat, ...) double arrays. */
        val rings: List<DoubleArray>,
    )

    data class Match(val name: String, val remarks: String)

    fun query(lon: Double, lat: Double): List<Match> {
        val out = ArrayList<Match>(1)
        for (f in features) {
            if (lon < f.minLon || lon > f.maxLon || lat < f.minLat || lat > f.maxLat) continue
            var inCount = 0
            for (ring in f.rings) {
                if (pointInRing(lon, lat, ring)) inCount++
            }
            if (inCount and 1 == 1) {
                out.add(Match(f.name, f.remarks))
            }
        }
        return out
    }

    // A change in any range can change the applicable warnings and contact details.
    fun nearestBoundaryMeters(lon: Double, lat: Double): Float? {
        val best = NearestBoundary(lon, lat)
        for (f in features) {
            if (best.distanceToBounds2(f.minLon, f.minLat, f.maxLon, f.maxLat) >= best.dist2) continue
            for (ring in f.rings) best.consider(ring)
        }
        return if (best.dist2.isFinite()) best.meters() else null
    }

    companion object {
        @Volatile private var cached: FireRangeIndex? = null

        /** Ray casting: counts edge crossings of a rightward horizontal ray from (lon, lat). */
        private fun pointInRing(lon: Double, lat: Double, ring: DoubleArray): Boolean {
            var inside = false
            val n = ring.size
            if (n < 6) return false
            var j = n - 2
            var i = 0
            while (i < n) {
                val xi = ring[i]
                val yi = ring[i + 1]
                val xj = ring[j]
                val yj = ring[j + 1]
                val intersects = ((yi > lat) != (yj > lat)) &&
                    (lon < (xj - xi) * (lat - yi) / (yj - yi) + xi)
                if (intersects) inside = !inside
                j = i
                i += 2
            }
            return inside
        }

        fun loadFromAssets(ctx: Context, assetPath: String = "fire_ranges.geojson"): FireRangeIndex {
            cached?.let { return it }
            synchronized(this) {
                cached?.let { return it }
                ctx.assets.open(assetPath).use { input ->
                    JsonReader(InputStreamReader(input, Charsets.UTF_8)).use { r ->
                        val features = ArrayList<Feature>(256)
                        r.beginObject()
                        while (r.hasNext()) {
                            if (r.nextName() == "features") {
                                r.beginArray()
                                while (r.hasNext()) features.add(readFeature(r))
                                r.endArray()
                            } else r.skipValue()
                        }
                        r.endObject()
                        features.trimToSize()
                        val idx = FireRangeIndex(features)
                        cached = idx
                        return idx
                    }
                }
            }
        }

        private fun readFeature(r: JsonReader): Feature {
            var name = ""
            var remarks = ""
            var rings: List<DoubleArray> = emptyList()
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "properties" -> {
                        r.beginObject()
                        while (r.hasNext()) {
                            when (r.nextName()) {
                                "name", "orders_nam" -> name = readStringOrEmpty(r)
                                "remarks" -> remarks = readStringOrEmpty(r)
                                else -> r.skipValue()
                            }
                        }
                        r.endObject()
                    }
                    "geometry" -> rings = readPolygons(r).flatten()
                    else -> r.skipValue()
                }
            }
            r.endObject()

            require(rings.isNotEmpty()) { "Missing fire range geometry" }
            var minLon = Double.MAX_VALUE
            var minLat = Double.MAX_VALUE
            var maxLon = -Double.MAX_VALUE
            var maxLat = -Double.MAX_VALUE
            for (ring in rings) {
                var i = 0
                while (i < ring.size) {
                    val lon = ring[i]
                    val lat = ring[i + 1]
                    if (lon < minLon) minLon = lon
                    if (lat < minLat) minLat = lat
                    if (lon > maxLon) maxLon = lon
                    if (lat > maxLat) maxLat = lat
                    i += 2
                }
            }
            return Feature(name, remarks, minLon, minLat, maxLon, maxLat, rings)
        }

        private fun readStringOrEmpty(r: JsonReader): String {
            return if (r.peek() == JsonToken.NULL) {
                r.nextNull()
                ""
            } else {
                r.nextString().trim()
            }
        }
    }
}
