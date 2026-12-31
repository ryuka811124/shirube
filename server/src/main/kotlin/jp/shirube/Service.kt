package jp.shirube

import jp.shirube.route.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException

@Serializable data class Entry(val at: String, val by: String, val action: String, val target: String, val detail: String)

/**
 * Everything the response consists of. A change is one transaction with an entry in the chronology;
 * after the commit the parts that changed go to every open screen.
 */
class Service(private val db: Db, private val unitSpeed: Double = 12.0) {
    lateinit var graph: RoadGraph private set
    private lateinit var router: Router
    private lateinit var quarters: List<Quarter>
    private lateinit var facilities: List<Facility>
    private lateinit var orgs: List<Org>
    private lateinit var districts: List<District>
    private val json = Json
    private val flow = MutableSharedFlow<Change>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val changes = flow.asSharedFlow()

    /** A district for planning: the junction in the middle of its residents, and how many would have to leave. */
    private class Quarter(val name: String, val node: Int, val leave: Map<Hazard, Int>)

    suspend fun load() = db.tx {
        graph = loadGraph()
        router = Router(graph)
        facilities = facilities()
        orgs = orgs()
        districts = districts()
        val district = list("SELECT id, district_id FROM road_node") { int("id") to int("district_id") }.toMap()
        val leave = list(
            """SELECT b.district_id, sum(b.residents) FILTER (WHERE depth_l1 > 0) l1, sum(b.residents) FILTER (WHERE depth_l2 > 0) l2,
                 sum(b.residents * CASE WHEN q.s >= 6.4 THEN 0.30 WHEN q.s >= 5.9 THEN 0.18 WHEN q.s >= 5.4 THEN 0.08 ELSE 0 END) quake
               FROM building_people b LEFT JOIN LATERAL (SELECT max(shaking_min) s FROM hazard_quake h WHERE ST_Intersects(h.geom, ST_Centroid(b.geom))) q ON true GROUP BY 1""",
        ) { int("district_id") to mapOf(Hazard.FLOOD_L1 to (double("l1") * SHELTER_SHARE).toInt(), Hazard.FLOOD_L2 to (double("l2") * SHELTER_SHARE).toInt(), Hazard.QUAKE to double("quake").toInt()) }.toMap()
        quarters = list("SELECT id, name FROM district ORDER BY id") {
            val id = int("id")
            val nodes = graph.places.indices.filter { district[graph.junctionIds[it]] == id }
            val people = nodes.sumOf { graph.residents[it] }.coerceAtLeast(1.0)
            val middle = Point(nodes.sumOf { graph.places[it].lon * graph.residents[it] } / people, nodes.sumOf { graph.places[it].lat * graph.residents[it] } / people)
            Quarter(text("name"), nodes.minBy { graph.places[it].distanceTo(middle) }, leave[id] ?: emptyMap())
        }
    }

    // ---------------------------------------------------------------- people

    private val attempts = Attempts()

    /** Checked also when the login does not exist, so that both answers take the same time. */
    private val nobody = Secrets.hash(Secrets.token())

    suspend fun login(l: Login): Pair<String, User> {
        if (attempts.blocked(l.login)) throw Refused(429, "続けて失敗したため、1分ほど待ってからお試しください")
        val stored = db.tx { one("SELECT password FROM app_user WHERE login = ?", l.login) { text("password") } }
        if (!Secrets.matches(l.password, stored ?: nobody) || stored == null) {
            attempts.failed(l.login)
            throw Refused(401, "ユーザー名またはパスワードが違います")
        }
        attempts.succeeded(l.login)
        val token = Secrets.token()
        val user = db.tx {
            run("DELETE FROM session WHERE expires_at < now()")
            run("INSERT INTO session (token_hash, user_id, expires_at) SELECT ?, id, now() + interval '12 hours' FROM app_user WHERE login = ?", Secrets.digest(token), l.login)
            userOf(token)!!
        }
        return token to user
    }

    suspend fun user(token: String?): User = token?.let { db.tx { userOf(it) } } ?: throw Refused(401, "ログインしてください")
    suspend fun logout(token: String) { db.tx { run("DELETE FROM session WHERE token_hash = ?", Secrets.digest(token)) } }

    private fun Tx.userOf(token: String): User? = one(
        "SELECT u.*, o.name org_name FROM session s JOIN app_user u ON u.id = s.user_id JOIN org o ON o.id = u.org_id WHERE token_hash = ? AND expires_at > now()", Secrets.digest(token),
    ) { User(text("login"), text("name"), text("org_id"), text("org_name"), text("role")) }

    // ---------------------------------------------------------------- reading

    suspend fun snapshot(user: User): Snapshot = db.tx {
        val closures = closures()
        Snapshot(Instant.now().toString(), user, orgs, facilities, districts, situation(), shelters(), closures, incidents(), reports(), units(), areas(), bulletins(), cutOff(closures.map { it.roadId }, emptySet()))
    }

    suspend fun chronology(): List<Entry> = db.tx { list("SELECT * FROM audit ORDER BY id DESC LIMIT 150") { Entry(time("at"), text("by_user"), text("action"), text("target"), text("detail")) } }
    suspend fun siteAt(p: Point): Site = db.tx { site(p) }
    suspend fun impactOf(s: AreaShape): Impact = db.tx { impact(s) }

    private fun Tx.units(): List<ResponseUnit> = list("SELECT *, extract(epoch FROM now() - departed_at) gone FROM unit ORDER BY id") {
        val line = textOrNull("route")?.let { json.decodeFromString(ListSerializer(Point.serializer()), it) } ?: emptyList()
        val total = double("seconds")
        val gone = double("gone") * unitSpeed
        val place = if (line.isEmpty()) graph.places[graph.junction(int("node_id"))] else along(line, if (total > 0) gone / total else 1.0)
        ResponseUnit(int("id"), text("call_sign"), text("kind"), text("org_id"), text("status"), intOrNull("incident_id"), place, line, if (line.isEmpty()) null else maxOf(total - gone, 0.0).toInt())
    }

    // ---------------------------------------------------------------- changing

    private inline fun <reified T> part(topic: String, items: List<T>, note: String?) = Change(topic, json.encodeToJsonElement(ListSerializer(kotlinx.serialization.serializer<T>()), items), note)

    private val publishing = Mutex()

    /** One at a time: what is read later is also sent later, so an older state never replaces a newer one. */
    suspend fun publish(topics: Set<String>, note: String? = null) = publishing.withLock {
        val parts = db.tx {
            topics.flatMap { topic ->
                when (topic) {
                    "situation" -> listOf(Change(topic, json.encodeToJsonElement(Situation.serializer(), situation()), note))
                    "shelters" -> listOf(part(topic, shelters(), note))
                    "closures" -> closures().let { c -> listOf(part(topic, c, note), part("cutOff", cutOff(c.map { it.roadId }, emptySet()), null)) }
                    "incidents" -> listOf(part(topic, incidents(), note))
                    "reports" -> listOf(part(topic, reports(), note))
                    "units" -> listOf(part(topic, units(), note))
                    "areas" -> listOf(part(topic, areas(), note))
                    "bulletins" -> listOf(part(topic, bulletins(), note))
                    else -> error(topic)
                }
            }
        }
        // The note is shown once, however many parts there are.
        parts.forEachIndexed { i, p -> flow.emit(if (i == 0) p else p.copy(note = null)) }
    }

    private fun Tx.log(by: String, action: String, target: String, detail: String = "") = run("INSERT INTO audit (by_user, action, target, detail) VALUES (?, ?, ?, ?)", by, action, target, detail)

    private val User.signature get() = "$orgShort $name"
    private val User.orgShort get() = orgs.first { it.id == org }.short

    private fun Tx.nodeNear(p: Point): Int {
        val n = graph.nearest(p)
        if (graph.places[n].distanceTo(p) > 900) refuse("市内の道路から離れすぎています")
        return graph.junctionIds[n]
    }

    private val pointSql = "ST_Transform(ST_SetSRID(ST_MakePoint(?, ?), 4326), 32654)"

    suspend fun addShelter(u: User, s: NewShelter): Int {
        Right.SHELTER.check(u)
        val name = s.name.trim()
        if (name.length !in 2..60) refuse("名称は2〜60文字で入力してください")
        if (s.capacity !in 1..20_000) refuse("収容人数は1〜20,000人で入力してください")
        val id = db.tx {
            site(Point(s.lon, s.lat), bridges = false)
            if (one("SELECT 1 x FROM shelter WHERE name = ?", name) { int("x") } != null) refuse("同じ名称の避難所が登録されています")
            log(u.signature, "避難所を登録", name, "定員 ${s.capacity} 人")
            insert("INSERT INTO shelter (name, capacity, barrier_free, pets, generator, water, note, node_id, exercise, geom) VALUES (?, ?, ?, ?, ?, ?, ?, ?, (SELECT exercise FROM situation), $pointSql)",
                name, s.capacity, s.barrierFree, s.pets, s.generator, s.water, s.note.take(300), nodeNear(Point(s.lon, s.lat)), s.lon, s.lat)
        }
        publish(setOf("shelters"), "避難所「$name」が登録されました")
        return id
    }

    suspend fun changeShelter(u: User, id: Int, c: ShelterChange) {
        Right.SHELTER.check(u)
        val note = db.tx {
            val (name, status) = one("SELECT name, status FROM shelter WHERE id = ? FOR UPDATE", id) { text("name") to text("status") } ?: missing("避難所")
            c.status?.let {
                if (it !in setOf("closed", "preparing", "open")) refuse("状態が正しくありません")
                run("UPDATE shelter SET status = ?, occupancy = CASE WHEN ? = 'closed' THEN 0 ELSE occupancy END, updated_at = now() WHERE id = ?", it, it, id)
                log(u.signature, mapOf("closed" to "避難所を閉鎖", "preparing" to "避難所の開設準備", "open" to "避難所を開設").getValue(it), name)
            }
            c.occupancy?.let {
                if ((c.status ?: status) != "open") refuse("開設中の避難所だけ人数を更新できます")
                if (it !in 0..40_000) refuse("人数が正しくありません")
                run("UPDATE shelter SET occupancy = ?, updated_at = now() WHERE id = ?", it, id)
                run("INSERT INTO shelter_count (shelter_id, occupancy, by_user) VALUES (?, ?, ?)", id, it, u.signature)
                log(u.signature, "避難者数を更新", name, "$it 人")
            }
            c.note?.let { run("UPDATE shelter SET note = ?, updated_at = now() WHERE id = ?", it.take(300), id) }
            if (c.status == "open") "「$name」が開設されました" else null
        }
        publish(setOf("shelters"), note)
    }

    suspend fun close(u: User, c: NewClosure): Int {
        Right.CLOSURE.check(u)
        val (id, name) = db.tx { val name = roadName(c.roadId); closeRoad(u, c.roadId, c.kind, c.cause, c.note) to name }
        publish(setOf("closures"), "$name が通行止めになりました")
        return id
    }

    private fun Tx.roadName(id: Int) = one("SELECT name FROM road_edge WHERE id = ?", id) { text("name") } ?: missing("道路")

    private fun Tx.closeRoad(u: User, road: Int, kind: ClosureKind, cause: String, note: String): Int {
        if (cause !in setOf("flood", "collapse", "landslide", "bridge", "works", "accident", "fire")) refuse("理由を選んでください")
        if (one("SELECT 1 x FROM closure WHERE edge_id = ? AND lifted_at IS NULL", road) { int("x") } != null) throw Refused(409, "この区間はすでに規制中です")
        log(u.signature, if (kind == ClosureKind.CLOSED) "通行止め" else "車両通行止め", roadName(road), note)
        return insert("INSERT INTO closure (edge_id, kind, cause, note, org_id, exercise) VALUES (?, ?, ?, ?, ?, (SELECT exercise FROM situation))",
            road, if (kind == ClosureKind.CLOSED) "closed" else "walk_only", cause, note.take(200), u.org)
    }

    suspend fun lift(u: User, id: Int) {
        Right.CLOSURE.check(u)
        val name = db.tx {
            val name = one("SELECT e.name FROM closure c JOIN road_edge e ON e.id = c.edge_id WHERE c.id = ? AND lifted_at IS NULL", id) { text("name") } ?: missing("規制")
            run("UPDATE closure SET lifted_at = now() WHERE id = ?", id)
            log(u.signature, "規制を解除", name)
            name
        }
        publish(setOf("closures"), "$name の規制が解除されました")
    }

    suspend fun addIncident(u: User, i: NewIncident): Int {
        Right.INCIDENT.check(u)
        val id = db.tx { insertIncident(u, i) }
        publish(setOf("incidents"), "新しい事案: ${i.title}")
        return id
    }

    private fun Tx.insertIncident(u: User, i: NewIncident): Int {
        if (i.title.trim().length !in 2..80) refuse("件名は2〜80文字で入力してください")
        if (i.urgency !in 1..4) refuse("緊急度を選んでください")
        val node = nodeNear(Point(i.lon, i.lat))
        val id = insert("INSERT INTO incident (kind, hazard, urgency, title, detail, people, caller, node_id, exercise, geom) SELECT ?, mode, ?, ?, ?, ?, ?, ?, exercise, $pointSql FROM situation",
            i.kind, i.urgency, i.title.trim(), i.detail.take(1000), i.people, i.caller.take(60), node, i.lon, i.lat)
        note(id, u, "事案を登録しました")
        log(u.signature, "事案を登録", i.title.trim(), "緊急度 ${i.urgency}")
        return id
    }

    private fun Tx.note(incident: Int, u: User?, body: String) =
        run("INSERT INTO incident_note (incident_id, by_user, org_id, body) VALUES (?, ?, ?, ?)", incident, u?.name ?: "自動記録", u?.org, body)

    suspend fun changeIncident(u: User, id: Int, c: IncidentChange) {
        Right.INCIDENT.check(u)
        val topics = mutableSetOf("incidents")
        db.tx {
            val title = one("SELECT title FROM incident WHERE id = ? FOR UPDATE", id) { text("title") } ?: missing("事案")
            c.urgency?.let {
                if (it !in 1..4) refuse("緊急度を選んでください")
                run("UPDATE incident SET urgency = ? WHERE id = ?", it, id); note(id, u, "緊急度を $it に変更しました"); log(u.signature, "緊急度を変更", title, "$it")
            }
            c.note?.trim()?.takeIf { it.isNotEmpty() }?.let { note(id, u, it.take(500)); log(u.signature, "対応を記録", title, it.take(200)) }
            c.status?.let { s ->
                if (s !in setOf("new", "active", "done")) refuse("状態が正しくありません")
                run("UPDATE incident SET status = ?, closed_at = CASE WHEN ? = 'done' THEN now() END WHERE id = ?", s, s, id)
                if (s == "done") { note(id, u, "対応を完了しました"); log(u.signature, "対応を完了", title); sendHome(id); topics += "units" }
            }
        }
        publish(topics)
    }

    // ---------------------------------------------------------------- units

    private fun Tx.roads(travel: Travel, hazard: Hazard = hazardOf(situation().hazard), extra: Collection<Int> = emptyList()): Conditions {
        val closed = list("SELECT edge_id, kind FROM closure WHERE lifted_at IS NULL") { int("edge_id") to if (text("kind") == "closed") ClosureKind.CLOSED else ClosureKind.WALK_ONLY }.toMap()
        return Conditions(travel, hazard, closed + extra.associateWith { ClosureKind.CLOSED })
    }

    private val suited = mapOf("rescue" to setOf("fire", "ambulance"), "fire" to setOf("fire"), "flood" to setOf("fire", "road"), "landslide" to setOf("fire", "road"),
        "medical" to setOf("ambulance"), "road" to setOf("road", "police"), "shelter" to setOf("police"))

    /** Units that are free, by travel time over the roads that are open now; suitable ones first. */
    suspend fun candidates(incident: Int): List<Candidate> = db.tx {
        val (node, kind) = one("SELECT node_id, kind FROM incident WHERE id = ?", incident) { graph.junction(int("node_id")) to text("kind") } ?: missing("事案")
        val now = roads(Travel.CAR)
        list("SELECT * FROM unit WHERE status = 'ready' ORDER BY id") { Triple(int("id"), graph.junction(int("node_id")), Triple(text("call_sign"), text("kind"), text("org_id"))) }.mapNotNull { (id, at, u) ->
            approach(at, node, now)?.let { (p, rest) -> Candidate(id, u.first, u.second, u.third, p.seconds / 60, p.lengthM.toInt(), u.second in suited.getValue(kind), graph.lineOf(p), rest) }
        }.sortedWith(compareBy({ !it.fits }, { it.minutes }))
    }

    /**
     * The way to a place, or as near to it as the open roads lead: into flooded streets the crews go on by boat or on foot.
     * Returns the metres that are left; null when even that would be too far.
     */
    private fun approach(from: Int, to: Int, now: Conditions): Pair<Path, Int>? {
        router.find(from, mapOf(to to 0.0), now)?.let { return it to 0 }
        val open = router.reach(listOf(from), now).weight
        val target = graph.places[to]
        val stop = graph.places.indices.filter { open[it].isFinite() }.minBy { graph.places[it].distanceTo(target) }
        val rest = graph.places[stop].distanceTo(target)
        return if (rest > MAX_ON_FOOT) null else router.find(from, mapOf(stop to 0.0), now)?.let { it to rest.toInt() }
    }

    suspend fun dispatch(u: User, incident: Int, unit: Int) {
        Right.DISPATCH.check(u)
        val message = db.tx {
            val (title, node) = one("SELECT title, node_id FROM incident WHERE id = ? AND status <> 'done' FOR UPDATE", incident) { text("title") to graph.junction(int("node_id")) } ?: missing("対応中の事案")
            val (sign, at) = one("SELECT call_sign, node_id FROM unit WHERE id = ? AND status = 'ready' FOR UPDATE", unit) { text("call_sign") to graph.junction(int("node_id")) } ?: throw Refused(409, "この隊はすでに出動しています")
            val (way, rest) = approach(at, node, roads(Travel.CAR)) ?: throw Refused(409, "$sign は現場の近くまで行けません")
            move(unit, "moving", way, incident)
            run("UPDATE incident SET status = 'active' WHERE id = ?", incident)
            note(incident, u, "$sign を出動させました（到着見込み ${maxOf(Math.round(way.seconds / 60), 1)} 分${if (rest > 0) "、手前 $rest m からは徒歩かボート" else ""}）")
            log(u.signature, "隊を出動", sign, title)
            "$sign が「$title」へ出動しました"
        }
        publish(setOf("incidents", "units"), message)
    }

    private fun Tx.move(unit: Int, status: String, way: Path, incident: Int?) = run(
        "UPDATE unit SET status = ?, incident_id = ?, route = ?::jsonb, departed_at = now(), seconds = ?, node_id = ? WHERE id = ?",
        status, incident, json.encodeToString(ListSerializer(Point.serializer()), graph.lineOf(way)), way.seconds.toFloat(), graph.junctionIds[way.goal], unit)

    /** The units of a finished incident drive back to their stations. */
    private fun Tx.sendHome(incident: Int) {
        val now = roads(Travel.CAR)
        for ((id, at, base) in list("SELECT id, node_id, base_node FROM unit WHERE incident_id = ?", incident) { Triple(int("id"), graph.junction(int("node_id")), graph.junction(int("base_node"))) }) {
            val way = router.find(at, mapOf(base to 0.0), now)
            if (way == null || way.roads.isEmpty()) run("UPDATE unit SET status = 'ready', incident_id = NULL, route = NULL, departed_at = NULL, seconds = NULL WHERE id = ?", id)
            else move(id, "returning", way, null)
        }
    }

    /** Without GPS receivers the units drive by the clock, [unitSpeed] times faster than in reality. */
    suspend fun driveUnits() {
        while (true) {
            delay(1000)
            var arrived = false
            val moving = db.tx {
                for ((id, status, incident, sign) in list("SELECT * FROM unit WHERE route IS NOT NULL AND extract(epoch FROM now() - departed_at) * ? >= seconds FOR UPDATE", unitSpeed) { listOf(int("id"), text("status"), intOrNull("incident_id"), text("call_sign")) }) {
                    arrived = true
                    run("UPDATE unit SET status = ?, route = NULL, departed_at = NULL, seconds = NULL WHERE id = ?", if (status == "moving") "onscene" else "ready", id)
                    if (status == "moving" && incident != null) note(incident as Int, null, "$sign が現場に到着しました")
                }
                arrived || one("SELECT 1 x FROM unit WHERE route IS NOT NULL LIMIT 1") { int("x") } != null
            }
            if (moving) publish(if (arrived) setOf("units", "incidents") else setOf("units"))
        }
    }

    // ---------------------------------------------------------------- reports

    suspend fun addReport(u: User, r: NewReport): Int {
        Right.REPORT.check(u)
        val body = r.body.trim()
        if (body.length !in 2..500) refuse("状況は2〜500文字で入力してください")
        if (r.severity !in 1..3) refuse("被害の程度を選んでください")
        if (r.source !in setOf("web", "mobile")) refuse("送信元が正しくありません")
        val seen = try { r.observedAt?.let(Instant::parse) ?: Instant.now() } catch (_: DateTimeParseException) { refuse("確認時刻が正しくありません") }
        if (seen.isAfter(Instant.now().plusSeconds(300)) || seen.isBefore(Instant.now().minus(Duration.ofDays(7)))) refuse("確認時刻が正しくありません")
        var known = false
        val id = db.tx {
            site(Point(r.lon, r.lat))
            // A phone that got no answer sends the report again: the key tells that it is the same one.
            one("SELECT id FROM report WHERE client_key = ? AND by_user = ?", r.key, u.signature) { int("id") }?.also { known = true } ?: run {
                log(u.signature, "被害を報告", body.take(60))
                insert("INSERT INTO report (client_key, kind, severity, body, source, by_user, org_id, observed_at, exercise, geom) VALUES (?, ?, ?, ?, ?, ?, ?, ?, (SELECT exercise FROM situation), $pointSql)",
                    r.key, r.kind, r.severity, body, r.source, u.signature, u.org, OffsetDateTime.ofInstant(seen, ZoneOffset.UTC), r.lon, r.lat)
            }
        }
        if (!known) publish(setOf("reports"), "被害報告: ${body.take(40)}")
        return id
    }

    suspend fun triage(u: User, id: Int, t: Triage) {
        Right.INCIDENT.check(u)
        val topics = mutableSetOf("reports", "incidents")
        db.tx {
            class R(val kind: String, val severity: Int, val body: String, val at: Point, val by: String)
            val r = one("SELECT r.*, ST_X(ST_Transform(geom, 4326)) lon, ST_Y(ST_Transform(geom, 4326)) lat FROM report r WHERE id = ? AND status = 'new' FOR UPDATE", id) {
                R(text("kind"), int("severity"), text("body"), Point(double("lon"), double("lat")), text("by_user"))
            } ?: missing("未処理の報告")
            when (t.action) {
                "incident" -> {
                    val kind = mapOf("building" to "rescue", "road" to "road", "flood" to "flood", "landslide" to "landslide", "fire" to "fire", "injury" to "medical", "lifeline" to "road").getValue(r.kind)
                    val new = insertIncident(u, NewIncident(kind, 4 - r.severity, r.body.lineSequence().first().take(40), r.body, null, r.by, r.at.lon, r.at.lat))
                    run("UPDATE report SET status = 'linked', incident_id = ? WHERE id = ?", new, id)
                }
                "link" -> {
                    if (one("SELECT 1 x FROM incident WHERE id = ?", t.incidentId) { int("x") } == null) missing("事案")
                    run("UPDATE report SET status = 'linked', incident_id = ? WHERE id = ?", t.incidentId, id)
                    note(t.incidentId!!, u, "報告を追加: ${r.body.take(200)}")
                }
                "duplicate" -> {
                    if (t.reportId == id) refuse("同じ報告は選べません")
                    val incident = one("SELECT incident_id FROM report WHERE id = ?", t.reportId) { listOf(intOrNull("incident_id")) } ?: missing("元の報告")
                    run("UPDATE report SET status = 'duplicate', duplicate_of = ?, incident_id = ? WHERE id = ?", t.reportId, incident.single(), id)
                    log(u.signature, "重複として整理", r.body.take(60))
                }
                "dismiss" -> { run("UPDATE report SET status = 'dismissed' WHERE id = ?", id); log(u.signature, "報告を対応不要に", r.body.take(60)) }
                else -> refuse("処理を選んでください")
            }
            if (t.closeRoad) {
                Right.CLOSURE.check(u)
                val road = site(r.at).roadId
                closeRoad(u, road, ClosureKind.CLOSED, mapOf("flood" to "flood", "landslide" to "landslide", "fire" to "fire").getOrDefault(r.kind, "collapse"), "報告 $id による")
                topics += "closures"
            }
        }
        publish(topics)
    }

    // ---------------------------------------------------------------- areas, bulletins, situation

    suspend fun addArea(u: User, a: NewArea): Int {
        Right.AREA.check(u)
        if (a.name.trim().length !in 2..60) refuse("区域の名称は2〜60文字で入力してください")
        if (a.level !in 3..5) refuse("警戒レベルを選んでください")
        val (id, message) = db.tx {
            val i = impact(a.shape)
            val label = levelLabel(a.level)
            log(u.signature, label, a.name.trim(), "対象 ${i.residents} 人")
            insert("INSERT INTO area (name, level, reason, org_id, residents, over65, buildings, exercise, geom) VALUES (?, ?, ?, ?, ?, ?, ?, (SELECT exercise FROM situation), ST_Multi(ST_Transform(ST_SetSRID(ST_GeomFromGeoJSON(?), 4326), 32654)))",
                a.name.trim(), a.level, a.reason.take(300), u.org, i.residents, i.over65, i.buildings, i.shape.toString()) to "${a.name.trim()} に$label（対象 ${"%,d".format(i.residents)} 人）"
        }
        publish(setOf("areas"), message)
        return id
    }

    suspend fun liftArea(u: User, id: Int) {
        Right.AREA.check(u)
        db.tx {
            val name = one("SELECT name FROM area WHERE id = ? AND lifted_at IS NULL", id) { text("name") } ?: missing("区域")
            run("UPDATE area SET lifted_at = now() WHERE id = ?", id)
            log(u.signature, "避難情報を解除", name)
        }
        publish(setOf("areas"))
    }

    suspend fun addBulletin(u: User, b: NewBulletin): Int {
        Right.BULLETIN.check(u)
        if (b.title.trim().length !in 2..80) refuse("件名は2〜80文字で入力してください")
        if (b.kind !in setOf("info", "request", "decision")) refuse("種類を選んでください")
        val to = b.to.distinct().filter { t -> t != u.org && orgs.any { it.id == t } }
        if (to.isEmpty()) refuse("宛先を1つ以上選んでください")
        val id = db.tx {
            log(u.signature, "情報を共有", b.title.trim(), to.joinToString("・") { t -> orgs.first { it.id == t }.short })
            insert("INSERT INTO bulletin (kind, title, body, org_id, by_user, to_orgs, exercise) VALUES (?, ?, ?, ?, ?, ?, (SELECT exercise FROM situation))", b.kind, b.title.trim(), b.body.take(2000), u.org, u.name, to)
        }
        publish(setOf("bulletins"), "${u.orgShort}から: ${b.title.trim()}")
        return id
    }

    suspend fun acknowledge(u: User, id: Int) {
        db.tx {
            val to = one("SELECT to_orgs FROM bulletin WHERE id = ?", id) { texts("to_orgs") } ?: missing("共有情報")
            if (u.org !in to) throw Refused(403, "この情報の宛先ではありません")
            run("INSERT INTO bulletin_ack (bulletin_id, org_id, by_user) VALUES (?, ?, ?) ON CONFLICT DO NOTHING", id, u.org, u.name)
        }
        publish(setOf("bulletins"))
    }

    suspend fun changeSituation(u: User, s: NewSituation) {
        Right.SITUATION.check(u)
        if (s.title.trim().length !in 2..60) refuse("体制の名称を入力してください")
        db.tx {
            run("UPDATE situation SET mode = ?, hazard = ?, title = ?, since = now()", s.mode, s.hazard, s.title.trim())
            log(u.signature, "体制を変更", s.title.trim())
        }
        publish(setOf("situation"), "体制が「${s.title.trim()}」に変わりました")
    }

    suspend fun drill(u: User, name: String) {
        Right.DRILL.check(u)
        val drill = Drill(graph)
        val message = db.tx {
            val now = situation()
            if (now.mode != "normal" && !now.exercise) throw Refused(409, "実際の災害対応中は訓練を開始できません")
            with(drill) {
                when (name) {
                    "flood" -> flood()
                    "quake" -> quake()
                    "reports" -> reports()
                    "reset" -> reset()
                    else -> missing("訓練")
                }
            }.also { log(u.signature, "訓練", it) }
        }
        publish(setOf("situation", "shelters", "closures", "incidents", "reports", "units", "areas", "bulletins"), "【訓練】$message")
    }

    // ---------------------------------------------------------------- routes and plans

    suspend fun route(q: RouteRequest): RouteAnswer {
        class Data(val now: Conditions, val shelters: List<Pair<Shelter, Int>>, val real: Set<Int>)
        val d = db.tx {
            val now = roads(q.travel, q.hazard ?: hazardOf(situation().hazard), q.alsoClosed)
            val nodes = list("SELECT id, node_id FROM shelter") { int("id") to graph.junction(int("node_id")) }.toMap()
            Data(now, shelters().map { it to nodes.getValue(it.id) }, list("SELECT edge_id FROM closure WHERE lifted_at IS NULL") { int("edge_id") }.toSet())
        }
        val began = System.nanoTime()
        val now = d.now
        val free = Conditions(q.travel, Hazard.NONE, emptyMap())
        val start = snap(q.from)
        val chosen = q.shelterId?.let { id -> d.shelters.find { it.first.id == id } ?: missing("避難所") }
        val target = chosen?.second ?: q.to?.let(::snap)
        val found: List<Pair<Path, Shelter?>>
        val usual: Path?
        if (target != null) {
            found = router.alternatives(start, target, now, 3).map { it to chosen?.first }
            usual = router.find(start, mapOf(target to 0.0), free)
        } else {
            // No goal given: the nearest shelters that are open, usable under this hazard and not full.
            val open = d.shelters.filter { (s, _) -> s.status == "open" && s.occupancy < s.capacity && s.usable(now.hazard) }.toMutableList()
            if (open.isEmpty()) refuse("この想定で使える、開設中の避難所がありません")
            // A shelter that is nearly full counts as ten minutes further away.
            fun goals(l: List<Pair<Shelter, Int>>) = l.associate { (s, n) -> n to if (s.occupancy > s.capacity * 0.9) 600.0 else 0.0 }
            usual = router.find(start, goals(open), free)
            found = buildList {
                while (size < 3 && open.isNotEmpty()) {
                    val p = router.find(start, goals(open), now) ?: break
                    val hit = open.first { it.second == p.goal }
                    add(p to hit.first)
                    open.remove(hit)
                }
            }
        }
        val blocked = usual?.roads?.map { graph.roads[it] }?.mapNotNull { r ->
            now.obstacle(r)?.let { why -> Blocked(r.id, r.name, why, now.depth(r), along(r.line, 0.5), why == Obstacle.CLOSED && r.id !in d.real) }
        } ?: emptyList()
        val label = chosen?.first?.name ?: "指定した地点"
        val answer = RouteAnswer(
            usual?.let { p -> graph.describe(p, free, router, emptyList(), null, d.shelters.find { target == null && it.second == p.goal }?.first?.name ?: label) },
            found.mapIndexed { i, (p, s) -> graph.describe(p, now, router, found.take(i).map { it.first }, s?.id, s?.name ?: label) },
            blocked, now.hazard, q.travel, (System.nanoTime() - began) / 1e6,
            if (found.isNotEmpty()) null else if (start.let { n -> var any = false; graph.eachLink(n) { r, _ -> if (now.obstacle(graph.roads[r]) == null) any = true }; any }) "通れる道路だけでは目的地に着けません。救助または規制の見直しが必要です"
            else "出発地の周りの道路がすべて通れません。浸水前の移動か、救助が必要です",
        )
        return answer
    }

    private fun snap(p: Point): Int = graph.nearest(p).also { if (graph.places[it].distanceTo(p) > 600) refuse("道路の近くを選んでください") }

    /** Groups of junctions that vehicles cannot reach from the city hall or a hospital. */
    private fun Tx.cutOff(closed: List<Int>, extra: Set<Int>, hazard: Hazard = Hazard.NONE): List<CutOff> {
        val now = roads(Travel.CAR, hazard, extra)
        val centres = facilities.filter { it.kind == "hq" || it.kind == "hospital" }.map { graph.nearest(it.at) }
        if (closed.isEmpty() && extra.isEmpty() && hazard == Hazard.NONE) return emptyList()
        val weight = router.reach(centres, now).weight
        val seen = BooleanArray(graph.size)
        return graph.places.indices.mapNotNull { s ->
            if (weight[s].isFinite() || seen[s]) return@mapNotNull null
            val group = arrayListOf(s); seen[s] = true
            var k = 0
            while (k < group.size) graph.eachLink(group[k++]) { r, m -> if (!seen[m] && weight[m].isInfinite() && now.obstacle(graph.roads[r]) == null) { seen[m] = true; group += m } }
            val people = group.sumOf { graph.residents[it] }
            if (people < 1) return@mapNotNull null
            val ids = group.map { graph.junctionIds[it] }
            one("""SELECT ST_AsGeoJSON(ST_Transform(ST_Simplify(ST_Buffer(ST_Buffer(ST_Collect(geom), 110), -30), 5), 4326), 6) shape,
                     ARRAY(SELECT DISTINCT d.name FROM road_node n JOIN district d ON d.id = n.district_id WHERE n.id = ANY(?)) names FROM road_node WHERE id = ANY(?)""", ids, ids) {
                CutOff(Math.round(people).toInt(), Math.round(group.sumOf { graph.over65[it] }).toInt(), texts("names"), json.parseToJsonElement(text("shape")))
            }
        }.sortedByDescending { it.residents }
    }

    /** What would happen if these roads were closed too? Nothing is stored. */
    suspend fun simulate(q: Simulation): SimulationAnswer {
        if (q.closed.size > 200) refuse("一度に試せるのは200区間までです")
        q.closed.forEach { graph.road(it) ?: missing("道路") }
        val began = System.nanoTime()
        return db.tx {
            val assumed = q.hazard ?: hazardOf(situation().hazard)
            val nodes = list("SELECT id, node_id FROM shelter") { int("id") to graph.junction(int("node_id")) }.toMap()
            val all = shelters().filter { it.usable(assumed) }
            val shelters = all.filter { it.status == "open" }.ifEmpty { all }
            // People leave before the water comes, so the plan reckons with dry roads; an earthquake gives no warning.
            val walking = if (assumed == Hazard.QUAKE) Hazard.QUAKE else Hazard.NONE
            val before = roads(Travel.WALK, walking)
            val now = roads(Travel.WALK, walking, q.closed)
            val goals = shelters.map { nodes.getValue(it.id) }
            fun nearest(c: Conditions, from: Int) = router.find(from, goals.associateWith { 0.0 }, c)?.let { it.seconds / 60 }
            val longer = quarters.mapNotNull { w -> val a = nearest(before, w.node); val b = nearest(now, w.node); if (a != null && (b == null || b > a + 0.5)) Longer(w.name, a, b) else null }
            val groups = quarters.map { it.leave[assumed] ?: 0 }.toIntArray()
            val minutes = Array(quarters.size) { i -> DoubleArray(shelters.size) { j -> router.find(quarters[i].node, mapOf(goals[j] to 0.0), now)?.let { it.seconds / 60 } ?: Double.POSITIVE_INFINITY } }
            val plan = allocate(groups, shelters.map { it.capacity - it.occupancy }.toIntArray(), minutes)
            val moves = quarters.indices.flatMap { i -> shelters.indices.filter { plan.people[i][it] > 0 }.map { j -> Move(quarters[i].name, shelters[j].name, shelters[j].id, plan.people[i][j], minutes[i][j]) } }
            val active = list("SELECT edge_id FROM closure WHERE lifted_at IS NULL") { int("edge_id") }
            val cut = cutOff(active, q.closed.toSet())
            SimulationAnswer(cut, cut.sumOf { it.residents } - cutOff(active, emptySet()).sumOf { it.residents }, longer.size, longer, moves, plan.left.sum(), (System.nanoTime() - began) / 1e6)
        }
    }

    // ---------------------------------------------------------------- open data for partners

    suspend fun export(name: String): JsonElement = db.tx {
        val sql = when (name) {
            "closures" -> "SELECT ST_Transform(e.geom, 4326) geom, e.name, c.kind, c.cause, c.note, c.org_id AS org, c.since FROM closure c JOIN road_edge e ON e.id = c.edge_id WHERE lifted_at IS NULL"
            "shelters" -> "SELECT ST_Transform(geom, 4326) geom, name, status, capacity, occupancy, barrier_free, pets, generator, water, updated_at FROM shelter"
            "areas" -> "SELECT ST_Transform(geom, 4326) geom, name, level, reason, issued_at FROM area WHERE lifted_at IS NULL"
            else -> missing("データ")
        }
        json.parseToJsonElement(one("SELECT json_build_object('type', 'FeatureCollection', 'features', coalesce(json_agg(ST_AsGeoJSON(t.*, 'geom', 6)::json), '[]'::json)) j FROM ($sql) t") { text("j") }!!)
    }
}

/** Of the people who leave a flooded area, this share is expected to need a public shelter; the others go to relatives or hotels. */
const val SHELTER_SHARE = 0.4
const val MAX_ON_FOOT = 800.0

fun levelLabel(level: Int) = when (level) { 3 -> "高齢者等避難"; 4 -> "避難指示"; else -> "緊急安全確保" }
