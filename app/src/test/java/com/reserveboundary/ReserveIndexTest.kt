package com.reserveboundary

import android.util.JsonReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReserveIndexTest {
    private fun box(left: Double, bottom: Double, right: Double, top: Double) = ReserveIndex.Feature(
        "test", "test", ReserveIndex.Type.RESERVE, left, bottom, right, top,
        listOf(doubleArrayOf(left, bottom, right, bottom, right, top, left, top, left, bottom))
    )

    @Test fun crossingEdgesProduceAnExitAtTheirIntersection() {
        val index = ReserveIndex(listOf(box(-5.0, -1.0, 5.0, 1.0), box(-1.0, -5.0, 1.0, 5.0)))
        val exit = index.nearestExit(0.0, 0.0)!!
        assertEquals(1.0, abs(exit.lon), 1e-8)
        assertEquals(1.0, abs(exit.lat), 1e-8)
    }

    @Test fun adjacentAndOverlappingPolygonsHaveNoInternalExit() {
        val index = ReserveIndex(
            listOf(box(-5.0, -5.0, 1.0, 5.0), box(1.0, -5.0, 2.0, 5.0), box(1.5, -5.0, 3.0, 5.0))
        )
        assertEquals(3.0, index.nearestExit(0.0, 0.0)!!.lon, 1e-8)
        assertEquals(3.0, index.nearestExit(1.7, 0.0)!!.lon, 1e-8)
    }

    @Test fun narrowGapIsAnExitEvenWhenAnotherReserveStartsWithinFiveMeters() {
        val index = ReserveIndex(listOf(box(-1.0, -1.0, 0.0, 1.0), box(.00002, -1.0, 1.0, 1.0)))
        assertEquals(0.0, index.nearestExit(-.0001, 0.0)!!.lon, 1e-8)
        assertEquals(0f, index.nearestExit(0.0, 0.0)!!.distanceMeters, .01f)
    }

    @Test fun diagonalProjectionUsesLongitudeScaleInsideAndOutside() {
        // At 60 degrees latitude the longitude scale is 0.5. The projection
        // of (1, 60) onto y = 60 + x has x = 0.25 / (1 + 0.25).
        val triangle = box(-3.0, 57.0, 3.0, 63.0).copy(
            rings = listOf(doubleArrayOf(-3.0, 57.0, 3.0, 63.0, -3.0, 63.0, -3.0, 57.0))
        )
        val index = ReserveIndex(listOf(triangle))
        val outside = index.nearestReserve(1.0, 60.0)!!
        val inside = index.nearestExit(-1.0, 60.0)!!
        assertEquals(.2, outside.lon, 1e-8)
        assertEquals(60.2, outside.lat, 1e-8)
        assertEquals(-.2, inside.lon, 1e-8)
        assertEquals(59.8, inside.lat, 1e-8)
    }

    @Test fun multipolygonsKeepHolesAndOnlyDeclaredFeaturesParticipate() {
        val data = """
            {"features":[
              {"geometry":{"coordinates":[
                 [[[0,0],[4,0],[4,4],[0,4],[0,0]],[[1,1],[2,1],[2,2],[1,2],[1,1]]],
                 [[[5,0],[6,0],[6,1],[5,1],[5,0]]]
               ],"type":"MultiPolygon"},"properties":{"status":"מוכרז יו\"ש עם צו אלוף","name":"declared"}},
              {"geometry":{"type":"Polygon","coordinates":[[[3,0],[5,0],[5,3],[3,3],[3,0]]]},
               "properties":{"status":"מאושר","name":"approved"}}
            ]}
        """.trimIndent()
        val index = ReserveIndex.read(JsonReader(data.reader()))
        assertTrue(index.query(1.5, 1.5).isEmpty())
        assertEquals(1.0, index.nearestExit(.9, 1.5)!!.lon, 1e-8)
        assertEquals("declared", index.query(5.5, .5).single().name)
        assertTrue(index.query(4.5, 1.5).isEmpty())
        assertEquals(4.0, index.nearestExit(3.9, 1.5)!!.lon, 1e-8)
        assertEquals(4.0, index.nearestReserve(4.1, 1.5)!!.lon, 1e-8)
    }

    @Test fun bundledFireRangesIncludeRepairedPolygonsAndMultipolygons() {
        val index = FireRangeIndex.loadFromAssets(RuntimeEnvironment.getApplication())
        assertEquals("1000", index.query(34.84429, 30.20470).single().name)
        assertEquals("106", index.query(35.37353, 32.61555).single().name)
    }

    @Test fun fireRangeDistanceIncludesHolesAndProjectsOntoEdges() {
        val shell = doubleArrayOf(0.0, 0.0, 2.0, 0.0, 2.0, 2.0, 0.0, 2.0, 0.0, 0.0)
        val hole = doubleArrayOf(0.5, 0.5, 1.5, 0.5, 1.5, 1.5, 0.5, 1.5, 0.5, 0.5)
        val range = FireRangeIndex.Feature("range", "", 0.0, 0.0, 2.0, 2.0, listOf(shell, hole))
        val index = FireRangeIndex(listOf(range))
        assertTrue(index.query(1.0, 0.50005).isEmpty())
        assertEquals("range", index.query(1.0, 0.49995).single().name)
        assertEquals(5.53f, index.nearestBoundaryMeters(1.0, 0.50005)!!, 0.05f)
        assertEquals(5.53f, index.nearestBoundaryMeters(1.0, 0.49995)!!, 0.05f)
        assertEquals(0f, index.nearestBoundaryMeters(1.0, 0.5)!!, 0.01f)
    }

    @Test fun bundledAdjacentReservesHaveNoExitsAlongRoundedSeams() {
        val index = ReserveIndex.loadFromAssets(RuntimeEnvironment.getApplication())
        // Compare both the distance and the compass target to the full-precision
        // union of the declared source polygons.
        fun checkExit(
            name: String, lon: Double, lat: Double, expectedMeters: Float,
            expectedLon: Double, expectedLat: Double,
        ) {
            val exit = index.nearestExit(lon, lat)!!
            assertEquals(name, expectedMeters, exit.distanceMeters, 1f)
            assertEquals(name, expectedLon, exit.lon, 1e-6)
            assertEquals(name, expectedLat, exit.lat, 1e-6)
        }
        checkExit("Zippori", 35.2639098, 32.753294, 559f, 35.25796, 32.75363)
        checkExit("Yotveta", 35.0055819, 29.8596048, 494f, 35.00376855, 29.85543929)
        checkExit("Nahal Og", 35.4615564, 31.7609158, 262f, 35.46163, 31.76328)
        checkExit("Har Meron", 35.4773697, 32.9564285, 235f, 35.47593, 32.95469)
    }

    @Test fun bundledHarTavorAndApprovedOnlyLocation() {
        val index = ReserveIndex.loadFromAssets(RuntimeEnvironment.getApplication())
        val exit = index.nearestExit(35.386715, 32.684290)!!
        assertEquals(35.384824, exit.lon, .00001)
        assertEquals(32.680710, exit.lat, .00001)
        assertEquals(435f, exit.distanceMeters, 2f)
        assertTrue(index.query(35.072364, 30.690530).isEmpty())
        assertNull(index.nearestExit(35.072364, 30.690530))
    }
}
