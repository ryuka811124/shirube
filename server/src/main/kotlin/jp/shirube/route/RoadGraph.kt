package jp.shirube.route

import kotlinx.serialization.Serializable
import kotlin.math.cos
import kotlin.math.hypot

/** A stretch of road between two junctions. The line runs from [a] to [b]. */
class Road(
    val id: Int, val a: Int, val b: Int, val name: String, val main: Boolean, val local: Boolean,
    val widthM: Double, val lengthM: Double, val bridge: Boolean, val underpass: Boolean,
    val depthL1: Double, val depthL2: Double, val shaking: Double, val steep: Boolean,
    val line: List<Point>,
)

@Serializable
data class Point(val lon: Double, val lat: Double) {
    /** Metres, good enough within one city. */
    fun distanceTo(other: Point): Double =
        hypot((lon - other.lon) * cos(Math.toRadians(lat)) * 111_320, (lat - other.lat) * 111_320)
}

/** The road network. Junctions and roads are addressed by their position in the lists; ids belong to the database. */
class RoadGraph(val junctionIds: IntArray, val places: List<Point>, val roads: List<Road>, val residents: DoubleArray, val over65: DoubleArray) {
    val size get() = places.size
    private val indexOfJunction = junctionIds.withIndex().associate { it.value to it.index }
    private val indexOfRoad = roads.withIndex().associate { it.value.id to it.index }

    // Roads at junction n: links[start[n] until start[n + 1]], each as road * 2 + (1 when driven from b to a).
    private val start = IntArray(size + 1)
    private val links = IntArray(roads.size * 2)

    /** The two ends of every road as positions. */
    val from = IntArray(roads.size) { junction(roads[it].a) }
    val to = IntArray(roads.size) { junction(roads[it].b) }

    init {
        for (r in roads.indices) { start[from[r] + 1]++; start[to[r] + 1]++ }
        for (n in 0 until size) start[n + 1] += start[n]
        val next = start.copyOf()
        for (r in roads.indices) { links[next[from[r]]++] = r * 2; links[next[to[r]]++] = r * 2 + 1 }
    }

    fun junction(id: Int): Int = indexOfJunction[id] ?: throw IllegalArgumentException("交差点 $id はありません")
    fun road(id: Int): Int? = indexOfRoad[id]
    fun nearest(p: Point): Int = places.indices.minBy { places[it].distanceTo(p) }

    inline fun eachLink(n: Int, use: (road: Int, neighbour: Int) -> Unit) {
        for (k in linkStart(n) until linkStart(n + 1)) {
            val road = link(k) shr 1
            use(road, if (link(k) and 1 == 0) to[road] else from[road])
        }
    }

    @PublishedApi internal fun linkStart(n: Int) = start[n]
    @PublishedApi internal fun link(k: Int) = links[k]
}
