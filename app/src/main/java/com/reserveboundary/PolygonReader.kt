package com.reserveboundary

import android.util.JsonReader
import android.util.JsonToken

/** Stream a GeoJSON geometry as polygons, each with a shell followed by any holes. */
internal fun readPolygons(r: JsonReader): List<List<DoubleArray>> {
    var type = ""
    var multi = false
    val polygons = ArrayList<List<DoubleArray>>()
    r.beginObject()
    while (r.hasNext()) {
        when (r.nextName()) {
            "type" -> type = r.nextString()
            "coordinates" -> {
                // Coordinates may precede type. After the first three '['
                // tokens, a Polygon starts its first longitude, while a
                // MultiPolygon starts another array for the first position.
                repeat(3) { r.beginArray() }
                multi = r.peek() == JsonToken.BEGIN_ARRAY
                polygons.add(readOpenPolygon(r, firstPositionOpen = !multi))
                if (multi) {
                    while (r.hasNext()) {
                        r.beginArray() // polygon
                        r.beginArray() // shell
                        polygons.add(readOpenPolygon(r, firstPositionOpen = false))
                    }
                    r.endArray()
                }
            }
            else -> r.skipValue()
        }
    }
    r.endObject()
    val expected = if (multi) "MultiPolygon" else "Polygon"
    require(type == expected) { "Expected $expected coordinates, got $type" }
    return polygons
}

private fun readOpenPolygon(r: JsonReader, firstPositionOpen: Boolean): List<DoubleArray> {
    val rings = ArrayList<DoubleArray>(1)
    rings.add(readOpenRing(r, firstPositionOpen))
    while (r.hasNext()) {
        r.beginArray()
        rings.add(readOpenRing(r))
    }
    r.endArray()
    return rings
}

private fun readOpenRing(r: JsonReader, firstPositionOpen: Boolean = false): DoubleArray {
    var coords = DoubleArray(256)
    var size = 0
    while (r.hasNext()) {
        if (size != 0 || !firstPositionOpen) r.beginArray()
        if (size == coords.size) coords = coords.copyOf(size * 2)
        coords[size++] = r.nextDouble()
        coords[size++] = r.nextDouble()
        while (r.hasNext()) r.skipValue()
        r.endArray()
    }
    r.endArray()
    require(size >= 8 && coords[0] == coords[size - 2] && coords[1] == coords[size - 1]) {
        "Expected a closed polygon ring"
    }
    return coords.copyOf(size)
}
