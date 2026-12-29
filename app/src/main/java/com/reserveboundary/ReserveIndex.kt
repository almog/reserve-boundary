package com.reserveboundary

import android.content.Context
import android.util.JsonReader
import org.locationtech.jts.algorithm.locate.SimplePointInAreaLocator
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.impl.PackedCoordinateSequence
import org.locationtech.jts.geom.util.GeometryFixer
import org.locationtech.jts.operation.union.UnaryUnionOp
import java.io.InputStreamReader

/** Declared reserves and parks. Each polygon keeps its own shell and holes. */
class ReserveIndex(private val features: List<Feature>) {

    data class Feature(
        val name: String,
        val nameEn: String,
        val type: Type,
        val minLon: Double,
        val minLat: Double,
        val maxLon: Double,
        val maxLat: Double,
        /** Shell followed by holes, in (longitude, latitude) pairs. Keep the original
         *  doubles: rounding before union can open gaps along shared edges. */
        val rings: List<DoubleArray>,
    ) {
        fun contains(lon: Double, lat: Double): Boolean =
            lon >= minLon && lon <= maxLon && lat >= minLat && lat <= maxLat &&
                SimplePointInAreaLocator.isContained(Coordinate(lon, lat), polygon)

        fun overlapsBounds(other: Feature): Boolean =
            minLon <= other.maxLon && maxLon >= other.minLon &&
                minLat <= other.maxLat && maxLat >= other.minLat

        val polygon: Geometry by lazy {
            fun ring(coords: DoubleArray) = factory.createLinearRing(
                PackedCoordinateSequence.Double(coords, 2, 0)
            )
            val polygon = factory.createPolygon(
                ring(rings.first()), Array(rings.size - 1) { ring(rings[it + 1]) }
            )
            if (polygon.isValid) polygon else GeometryFixer.fix(polygon)
        }
    }

    enum class Type { RESERVE, PARK }

    data class Match(val name: String, val nameEn: String, val type: Type)
    data class ExitPoint(val lon: Double, val lat: Double, val distanceMeters: Float)
    data class NearbyReserve(
        val name: String,
        val nameEn: String,
        val type: Type,
        val lon: Double,
        val lat: Double,
        val distanceMeters: Float,
    )

    fun query(lon: Double, lat: Double): List<Match> = features.asSequence()
        .filter { it.contains(lon, lat) }
        .map { Match(it.name, it.nameEn, it.type) }
        .distinct()
        .toList()

    // Only polygons connected by overlapping bounding boxes can cover one another's
    // edges. Build their union on first use and share its boundary across fixes.
    private val boundaries = arrayOfNulls<Geometry>(features.size)

    @Synchronized
    private fun boundaryFor(start: Int): Geometry {
        boundaries[start]?.let { return it }
        val included = BooleanArray(features.size)
        val group = arrayListOf(start)
        included[start] = true
        var cursor = 0
        while (cursor < group.size) {
            val current = features[group[cursor++]]
            for (i in features.indices) {
                if (!included[i] && current.overlapsBounds(features[i])) {
                    included[i] = true
                    group.add(i)
                }
            }
        }
        val boundary = UnaryUnionOp.union(group.map { features[it].polygon }).boundary
        for (i in group) boundaries[i] = boundary
        return boundary
    }

    fun nearestExit(lon: Double, lat: Double): ExitPoint? {
        val start = features.indexOfFirst { it.contains(lon, lat) }
        if (start < 0) return null
        val best = NearestBoundary(lon, lat)
        best.consider(boundaryFor(start))
        return if (best.dist2.isFinite()) ExitPoint(best.x, best.y, best.meters()) else null
    }

    fun nearestReserve(lon: Double, lat: Double): NearbyReserve? {
        val best = NearestBoundary(lon, lat)
        var nearest: Feature? = null
        for (f in features) {
            if (best.distanceToBounds2(f.minLon, f.minLat, f.maxLon, f.maxLat) >= best.dist2) continue
            val previous = best.dist2
            best.consider(f.polygon.boundary)
            if (best.dist2 < previous) nearest = f
        }
        val f = nearest ?: return null
        return NearbyReserve(f.name, f.nameEn, f.type, best.x, best.y, best.meters())
    }

    companion object {
        private val factory = GeometryFactory()
        @Volatile private var cached: ReserveIndex? = null

        private const val DEFAULT_ASSET = "inpa_reserves.geojson"

        fun loadFromAssets(ctx: Context, assetPath: String = DEFAULT_ASSET): ReserveIndex {
            fun load() = ctx.assets.open(assetPath).use { input ->
                JsonReader(InputStreamReader(input, Charsets.UTF_8)).use { read(it) }
            }
            if (assetPath != DEFAULT_ASSET) return load()
            cached?.let { return it }
            return synchronized(this) { cached ?: load().also { cached = it } }
        }

        internal fun read(r: JsonReader): ReserveIndex {
            val features = ArrayList<Feature>(1024)
            r.beginObject()
            while (r.hasNext()) {
                if (r.nextName() == "features") {
                    r.beginArray()
                    while (r.hasNext()) readFeature(r, features)
                    r.endArray()
                } else r.skipValue()
            }
            r.endObject()
            require(features.isNotEmpty()) { "No declared reserve or park polygons" }
            return ReserveIndex(features)
        }

        private fun readFeature(r: JsonReader, features: MutableList<Feature>) {
            var name = ""
            var nameEn = ""
            var type = Type.RESERVE
            var declared: Boolean? = null
            var polygons: List<List<DoubleArray>> = emptyList()
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "properties" -> {
                        r.beginObject()
                        while (r.hasNext()) {
                            when (r.nextName()) {
                                "name" -> name = r.nextString()
                                "nameEn" -> nameEn = r.nextString()
                                "type" -> type = if (r.nextString() == "park") Type.PARK else Type.RESERVE
                                "status" -> declared = when (val status = r.nextString().trim()) {
                                    "מוכרז", "מוכרז יו\"ש עם צו אלוף" -> true
                                    "מאושר", "מאושר יו\"ש" -> false
                                    else -> error("Unknown INPA status: $status")
                                }
                                else -> r.skipValue()
                            }
                        }
                        r.endObject()
                    }
                    "geometry" -> if (declared == false) r.skipValue() else polygons = readPolygons(r)
                    else -> r.skipValue()
                }
            }
            r.endObject()
            if (!requireNotNull(declared) { "Missing INPA status" }) return
            require(polygons.isNotEmpty()) { "Missing reserve geometry" }
            for (rings in polygons) {
                val shell = rings.first()
                var minLon = Double.MAX_VALUE
                var minLat = Double.MAX_VALUE
                var maxLon = -Double.MAX_VALUE
                var maxLat = -Double.MAX_VALUE
                for (i in shell.indices step 2) {
                    minLon = minOf(minLon, shell[i])
                    minLat = minOf(minLat, shell[i + 1])
                    maxLon = maxOf(maxLon, shell[i])
                    maxLat = maxOf(maxLat, shell[i + 1])
                }
                features.add(Feature(name, nameEn, type, minLon, minLat, maxLon, maxLat, rings))
            }
        }
    }
}
