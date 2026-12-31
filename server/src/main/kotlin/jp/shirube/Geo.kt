package jp.shirube

import jp.shirube.route.Conditions
import jp.shirube.route.Hazard
import jp.shirube.route.Path
import jp.shirube.route.Point
import jp.shirube.route.Road
import jp.shirube.route.RoadGraph
import jp.shirube.route.Router
import jp.shirube.route.Travel
import kotlin.math.roundToInt

private val NUMBER = Regex("-?[0-9.]+ -?[0-9.]+")

/** Reads the coordinates of a WKT line or ring. */
fun parseLine(wkt: String): List<Point> = NUMBER.findAll(wkt).map { m -> m.value.split(' ').let { Point(it[0].toDouble(), it[1].toDouble()) } }.toList()

fun Tx.loadGraph(): RoadGraph {
    class N(val id: Int, val at: Point, val residents: Double, val over65: Double)
    // Every resident belongs to the junction next to the house.
    val nodes = list(
        """WITH home AS (SELECT n.id, sum(p.residents) residents, sum(p.over65) over65 FROM building_people p
             CROSS JOIN LATERAL (SELECT id FROM road_node n ORDER BY n.geom <-> ST_Centroid(p.geom) LIMIT 1) n GROUP BY n.id)
           SELECT n.id, ST_AsText(ST_Transform(n.geom, 4326), 7) wkt, coalesce(h.residents, 0) residents, coalesce(h.over65, 0) over65
           FROM road_node n LEFT JOIN home h USING (id) ORDER BY n.id""",
    ) { N(int("id"), parseLine(text("wkt")).first(), double("residents"), double("over65")) }
    val roads = list("SELECT *, ST_AsText(ST_Transform(geom, 4326), 7) wkt FROM road_edge ORDER BY id") {
        Road(int("id"), int("a"), int("b"), text("name"), text("class") == "main", text("class") == "local", double("width_m"), double("length_m"),
            bool("bridge"), bool("underpass"), double("depth_l1"), double("depth_l2"), double("shaking"), bool("steep"), parseLine(text("wkt")))
    }
    return RoadGraph(nodes.map { it.id }.toIntArray(), nodes.map { it.at }, roads, nodes.map { it.residents }.toDoubleArray(), nodes.map { it.over65 }.toDoubleArray())
}

/** The coordinates of a way from start to goal. */
fun RoadGraph.lineOf(path: Path): List<Point> {
    val line = arrayListOf(places[path.start])
    var at = path.start
    for (r in path.roads) {
        val forward = from[r] == at
        val piece = if (forward) roads[r].line else roads[r].line.asReversed()
        for (k in 1 until piece.size) line += piece[k]
        at = if (forward) to[r] else from[r]
    }
    return line
}

/** Position after [share] (0 to 1) of a line. */
fun along(line: List<Point>, share: Double): Point {
    if (line.size < 2 || share <= 0) return line.first()
    if (share >= 1) return line.last()
    val steps = line.zipWithNext { a, b -> a.distanceTo(b) }
    var left = steps.sum() * share
    for ((i, d) in steps.withIndex()) {
        if (left <= d) { val t = if (d == 0.0) 0.0 else left / d; return Point(line[i].lon + (line[i + 1].lon - line[i].lon) * t, line[i].lat + (line[i + 1].lat - line[i].lat) * t) }
        left -= d
    }
    return line.last()
}

fun shakingLabel(value: Double) = when { value >= 6.4 -> "7"; value >= 5.9 -> "6強"; value >= 5.4 -> "6弱"; value >= 4.9 -> "5強"; value >= 4.4 -> "5弱"; else -> "4以下" }

/** A way with the facts a person needs to judge it. */
fun RoadGraph.describe(path: Path, now: Conditions, router: Router, others: List<Path>, shelterId: Int?, goal: String): Way {
    val used = path.roads.map { roads[it] }
    fun metres(which: (Road) -> Boolean) = used.filter(which).sumOf { it.lengthM }.roundToInt()
    // Main streets and bridges on the way, longest first, in the order they are met.
    val names = used.filter { !it.name.startsWith("市道") }.groupBy { it.name }.entries.sortedByDescending { e -> e.value.sumOf { it.lengthM } }.take(4).map { it.key }.toSet()
    return Way(
        lineOf(path), path.seconds / 60, path.lengthM.roundToInt(), shelterId, goal,
        shared = ((others.maxOfOrNull { router.shared(path, it) } ?: 0.0) * 100).roundToInt(),
        wetMetres = metres { now.depth(it) > 0 },
        narrowMetres = if (now.hazard == Hazard.QUAKE) metres { it.shaking >= 5.5 && it.widthM < 6 } else 0,
        steepMetres = if (now.hazard == Hazard.NONE) 0 else metres { it.steep },
        via = used.map { it.name }.filter { it in names }.distinct(),
    )
}

fun hazardOf(name: String): Hazard = when (name) { "flood_l1" -> Hazard.FLOOD_L1; "flood_l2" -> Hazard.FLOOD_L2; "quake" -> Hazard.QUAKE; else -> Hazard.NONE }

/** Can the building be used as a shelter while this hazard is assumed? */
fun Shelter.usable(hazard: Hazard): Boolean = when (hazard) {
    Hazard.FLOOD_L1 -> depthL1 == 0.0 && !steep
    Hazard.FLOOD_L2 -> depthL2 == 0.0 && !steep
    Hazard.QUAKE, Hazard.NONE -> true
}

val Travel.onFoot get() = this != Travel.CAR
