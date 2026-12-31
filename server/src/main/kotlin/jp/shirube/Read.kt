package jp.shirube

import jp.shirube.route.Point
import kotlinx.serialization.json.Json

private val json = Json
private const val LL = "ST_X(ST_Transform(%s, 4326)) lon, ST_Y(ST_Transform(%s, 4326)) lat"
private fun at(column: String) = LL.replace("%s", column)
private fun Row.point() = Point(double("lon"), double("lat"))
private const val DISTRICT = "(SELECT name FROM district d ORDER BY d.geom <-> x.geom LIMIT 1) district"
private const val ROAD = "(SELECT name FROM road_edge e ORDER BY e.geom <-> x.geom LIMIT 1) road"

fun Tx.situation(): Situation = one("SELECT * FROM situation") { Situation(text("mode"), text("hazard"), text("title"), time("since"), bool("exercise")) }!!
fun Tx.orgs(): List<Org> = list("SELECT * FROM org ORDER BY sort") { Org(text("id"), text("name"), text("short")) }
fun Tx.facilities(): List<Facility> = list("SELECT name, kind, ${at("geom")} FROM facility ORDER BY id") { Facility(text("name"), text("kind"), point()) }

fun Tx.districts(): List<District> = list("SELECT name, ${at("ST_PointOnSurface(geom)")} FROM district ORDER BY id") { District(text("name"), point()) }

/** Depth, shaking and slope at the point x.geom. */
private const val EXPOSURE = """
  coalesce((SELECT max(depth_max) FROM hazard_flood h WHERE scenario = 'l1' AND ST_Intersects(h.geom, x.geom)), 0) l1,
  coalesce((SELECT max(depth_max) FROM hazard_flood h WHERE scenario = 'l2' AND ST_Intersects(h.geom, x.geom)), 0) l2,
  coalesce((SELECT max(shaking_min) FROM hazard_quake h WHERE ST_Intersects(h.geom, x.geom)), 0) shaking,
  EXISTS (SELECT 1 FROM ground g WHERE kind = 'steep' AND ST_Intersects(g.geom, x.geom)) steep"""

fun Tx.shelters(): List<Shelter> = list("SELECT x.*, ${at("x.geom")}, $DISTRICT, $EXPOSURE FROM shelter x ORDER BY id") {
    Shelter(int("id"), text("name"), int("capacity"), int("occupancy"), text("status"), bool("barrier_free"), bool("pets"), bool("generator"), bool("water"),
        text("note"), point(), text("district"), double("l1"), double("l2"), shakingLabel(double("shaking")), bool("steep"), time("updated_at"))
}

fun Tx.closures(): List<Closure> = list(
    """SELECT c.*, e.name road, ST_AsText(ST_Transform(e.geom, 4326), 7) wkt,
         (SELECT coalesce(round(sum(p.residents)), 0) FROM building_people p WHERE ST_DWithin(p.geom, e.geom, 60)) people
       FROM closure c JOIN road_edge e ON e.id = c.edge_id WHERE lifted_at IS NULL ORDER BY c.id DESC""",
) { Closure(int("id"), int("edge_id"), text("road"), text("kind"), text("cause"), text("note"), text("org_id"), time("since"), bool("exercise"), parseLine(text("wkt")), int("people")) }

fun Tx.incidents(): List<Incident> {
    val notes = list("SELECT * FROM incident_note ORDER BY id DESC") { int("incident_id") to Note(time("at"), text("by_user"), textOrNull("org_id"), text("body")) }.groupBy({ it.first }, { it.second })
    return list(
        """SELECT x.*, ${at("x.geom")}, $DISTRICT, $ROAD, (SELECT count(*) FROM report r WHERE r.incident_id = x.id) reports FROM incident x
           WHERE status <> 'done' OR closed_at > now() - interval '12 hours' ORDER BY status = 'done', urgency, opened_at DESC""",
    ) {
        Incident(int("id"), text("kind"), text("hazard"), int("urgency"), text("title"), text("detail"), intOrNull("people"), text("caller"), text("status"),
            time("opened_at"), timeOrNull("closed_at"), point(), text("district"), text("road"), bool("exercise"), int("reports"), notes[int("id")] ?: emptyList())
    }
}

/** Reports of the same kind, close by and at nearly the same time are probably about the same thing. */
fun Tx.reports(): List<Report> = list(
    """SELECT x.*, ${at("x.geom")}, $DISTRICT, $ROAD,
         CASE WHEN x.status = 'new' THEN ARRAY(SELECT o.id FROM report o WHERE o.id <> x.id AND o.kind = x.kind AND o.status IN ('new','linked') AND o.exercise = x.exercise
           AND ST_DWithin(o.geom, x.geom, $NEAR_M) AND abs(extract(epoch FROM o.observed_at - x.observed_at)) < 10800 ORDER BY o.geom <-> x.geom LIMIT 5) END similar
       FROM report x WHERE status = 'new' OR received_at > now() - interval '12 hours' ORDER BY status = 'new' DESC, received_at DESC, id DESC LIMIT 200""",
) {
    Report(int("id"), text("kind"), int("severity"), text("body"), text("source"), text("by_user"), text("org_id"), time("observed_at"), time("received_at"),
        text("status"), intOrNull("incident_id"), intOrNull("duplicate_of"), point(), text("district"), text("road"), bool("exercise"), ints("similar"))
}

const val NEAR_M = 250
private const val BRIDGE_M = 25

fun Tx.areas(): List<Area> = list("SELECT *, ST_AsGeoJSON(ST_Transform(ST_SimplifyPreserveTopology(geom, 3), 4326), 6) shape FROM area WHERE lifted_at IS NULL ORDER BY level DESC, id DESC") {
    Area(int("id"), text("name"), int("level"), text("reason"), text("org_id"), time("issued_at"), bool("exercise"), int("residents"), int("over65"), int("buildings"), json.parseToJsonElement(text("shape")))
}

fun Tx.bulletins(): List<Bulletin> {
    val acks = list("SELECT * FROM bulletin_ack ORDER BY at") { int("bulletin_id") to Ack(text("org_id"), text("by_user"), time("at")) }.groupBy({ it.first }, { it.second })
    return list("SELECT * FROM bulletin ORDER BY id DESC LIMIT 60") {
        Bulletin(int("id"), text("kind"), text("title"), text("body"), text("org_id"), text("by_user"), time("at"), texts("to_orgs"), acks[int("id")] ?: emptyList(), bool("exercise"))
    }
}

/** What is known about a place on land, or on a bridge: that is where a bridge is closed or reported as damaged. */
fun Tx.site(p: Point, bridges: Boolean = true): Site {
    val x = "(SELECT ST_Transform(ST_SetSRID(ST_MakePoint(?, ?), 4326), 32654) geom) x"
    val site = one(
        """SELECT $DISTRICT, $EXPOSURE, r.id road_id, r.name road, ST_Distance(r.geom, x.geom) road_m, r.bridge, ST_AsText(ST_Transform(r.geom, 4326), 7) wkt,
             EXISTS (SELECT 1 FROM ground g WHERE kind IN ('sea','river') AND ST_Intersects(g.geom, x.geom)) water,
             EXISTS (SELECT 1 FROM district d WHERE ST_DWithin(d.geom, x.geom, 50)) inside,
             (SELECT coalesce(sum(p.residents), 0) FROM building_people p WHERE ST_DWithin(p.geom, x.geom, 500)) near
           FROM $x CROSS JOIN LATERAL (SELECT * FROM road_edge e ORDER BY e.geom <-> x.geom LIMIT 1) r""", p.lon, p.lat,
    ) {
        val onBridge = bridges && bool("bridge") && double("road_m") <= BRIDGE_M
        if (!bool("inside") || bool("water") && !onBridge) refuse("市内の陸地を選んでください")
        val warnings = buildList {
            if (double("l1") > 0) add("計画規模の洪水でも浸水します（最大 ${meters(double("l1"))}）") else if (double("l2") > 0) add("想定最大規模の洪水で浸水します（最大 ${meters(double("l2"))}）")
            if (double("shaking") >= 5.9) add("想定地震で震度 ${shakingLabel(double("shaking"))} の揺れが見込まれます")
            if (bool("steep")) add("土砂災害のおそれがある急傾斜地です")
            if (double("road_m") > 120) add("最寄りの道路まで ${double("road_m").toInt()} m あります")
        }
        Site(text("district"), text("road"), int("road_id"), double("road_m").toInt(), parseLine(text("wkt")), double("l1"), double("l2"), shakingLabel(double("shaking")), bool("steep"), double("near").toInt(), warnings)
    }
    return site!!
}

private fun meters(m: Double) = "%.1f m".format(m)

/** The shape somebody drew or chose, as an SQL expression with its parameters. */
fun shapeSql(s: AreaShape): Pair<String, Array<Any?>> = when {
    s.ring != null -> {
        if (s.ring.size !in 3..200) refuse("区域は3点以上で囲んでください")
        val ring = s.ring + s.ring.first()
        "ST_MakeValid(ST_Transform(ST_GeomFromText(?, 4326), 32654))" to arrayOf("POLYGON((${ring.joinToString(",") { "${it.lon} ${it.lat}" }}))")
    }
    !s.districts.isNullOrEmpty() -> {
        val deep = when (s.hazard) { "flood_l1" -> "l1"; "flood_l2" -> "l2"; null -> null; else -> refuse("浸水想定の種類が正しくありません") }
        // Whole districts, or only the part of them that would be under water (rounded off, small islands included).
        if (deep == null) "(SELECT ST_Union(geom) FROM district WHERE name = ANY(?))" to arrayOf(s.districts)
        else "(SELECT ST_Buffer(ST_Buffer(ST_Intersection((SELECT ST_Union(geom) FROM district WHERE name = ANY(?)), (SELECT ST_Union(geom) FROM hazard_flood WHERE scenario = '$deep')), 60), -45))" to arrayOf(s.districts)
    }
    else -> refuse("区域を選んでください")
}

fun Tx.impact(shape: AreaShape): Impact {
    val (sql, args) = shapeSql(shape)
    return one(
        """WITH a AS MATERIALIZED (SELECT ST_Multi(ST_CollectionExtract(ST_Intersection($sql, (SELECT ST_Union(geom) FROM district)), 3)) geom)
           SELECT ST_Area(geom) m2, p.*, (SELECT coalesce(sum(ST_Length(ST_Intersection(e.geom, a.geom))), 0) FROM road_edge e WHERE ST_Intersects(e.geom, a.geom)) road,
             ARRAY(SELECT name FROM shelter s WHERE ST_Intersects(s.geom, a.geom) ORDER BY id) shelters,
             (SELECT count(*) FROM closure c JOIN road_edge e ON e.id = c.edge_id WHERE lifted_at IS NULL AND ST_Intersects(e.geom, a.geom)) closures,
             ST_AsGeoJSON(ST_Transform(ST_SimplifyPreserveTopology(geom, 3), 4326), 6) shape
           FROM a CROSS JOIN LATERAL (SELECT count(*) buildings, coalesce(sum(residents), 0) residents, coalesce(sum(over65), 0) over65
             FROM building_people b WHERE ST_Intersects(ST_Centroid(b.geom), a.geom)) p""", *args,
    ) {
        if (double("m2") < 100) refuse("市内の陸地を囲んでください")
        Impact(Math.round(double("residents")).toInt(), Math.round(double("over65")).toInt(), int("buildings"), double("m2") / 1e6, double("road") / 1000, texts("shelters"), int("closures"), json.parseToJsonElement(text("shape")))
    }!!
}
