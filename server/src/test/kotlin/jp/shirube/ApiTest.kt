package jp.shirube

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.*
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import jp.shirube.route.ClosureKind
import jp.shirube.route.Hazard
import jp.shirube.route.Travel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import kotlin.test.*

/** The whole server against a real PostGIS database with the generated city. scripts/check.sh prepares it. */
class ApiTest {
    companion object {
        private val url = System.getenv("SHIRUBE_DATABASE").orEmpty()
        private val db by lazy { require(Regex("/shirube_test\\?") in url) { "the tests need their own database, not $url" }; Db(url) }
        private val service by lazy { runBlocking { seed(db, "geheim-1"); Service(db, 600.0).also { it.load() } } }
    }

    private class Client(val http: HttpClient, val token: String?) {
        suspend fun send(method: String, path: String, body: String? = null): HttpResponse = http.request("/api$path") {
            this.method = HttpMethod.parse(method)
            token?.let { header("Authorization", "Bearer $it") }
            if (body != null) { contentType(ContentType.Application.Json); setBody(body) }
        }
        suspend fun json(method: String, path: String, body: String? = null): JsonElement {
            val r = send(method, path, body)
            assertTrue(r.status.isSuccess(), "$method $path: ${r.status} ${r.bodyAsText()}")
            return r.bodyAsText().takeIf { it.isNotEmpty() }?.let(Json::parseToJsonElement) ?: JsonNull
        }
        suspend fun refused(status: Int, method: String, path: String, body: String? = null): String {
            val r = send(method, path, body)
            assertEquals(status, r.status.value, "$method $path: ${r.bodyAsText()}")
            return r.bodyAsText()
        }
        suspend fun state() = json("GET", "/state").jsonObject
    }

    private fun app(test: suspend (as_: suspend (String) -> Client) -> Unit) = testApplication {
        application { shirube(service, "http://127.0.0.1:9", null) }
        val http = createClient { install(WebSockets) }
        test { login ->
            if (login.isEmpty()) Client(http, null)
            else Client(http, Client(http, null).json("POST", "/login?token=1", """{"login":"$login","password":"geheim-1"}""").jsonObject.getValue("token").jsonPrimitive.content)
        }
    }

    private fun JsonObject.list(name: String) = getValue(name).jsonArray.map { it.jsonObject }
    private fun JsonObject.int(name: String) = getValue(name).jsonPrimitive.int
    private fun JsonObject.str(name: String) = getValue(name).jsonPrimitive.content
    private fun JsonObject.at() = getValue("at").jsonObject.let { """"lon":${it.getValue("lon")},"lat":${it.getValue("lat")}""" }
    private fun JsonObject.shelter(name: String) = list("shelters").first { it.str("name") == name }

    @Test fun `without a login nothing is shown, and wrong passwords are slowed down`() = app { be ->
        val guest = be("")
        for (path in listOf("/state", "/chronology", "/site?lon=142&lat=33.49", "/export/closures.geojson")) guest.refused(401, "GET", path)
        guest.refused(401, "POST", "/routes", "{}")
        repeat(5) { guest.refused(401, "POST", "/login", """{"login":"nobody","password":"x"}""") }
        guest.refused(429, "POST", "/login", """{"login":"nobody","password":"x"}""")
        assertEquals("佐伯 恵", be("honbu").state().getValue("user").jsonObject.str("name"))
        guest.refused(400, "POST", "/login", "{")
        assertEquals(401, guest.http.get("/tiles/road/14/1/1").status.value)
    }

    @Test fun `only known host names and origins are answered`() = app { be ->
        val http = be("").http
        assertEquals(200, http.get("/healthz").status.value)
        assertEquals(421, http.get("/healthz") { header("Host", "evil.example") }.status.value)
        assertEquals(403, http.get("/healthz") { header("Origin", "http://evil.example") }.status.value)
        assertEquals(200, http.get("/healthz") { header("Origin", "http://localhost:5184") }.status.value)
    }

    @Test fun `every role may do its own work and nothing else`() = app { be ->
        be("honbu").json("POST", "/drill/flood")
        val s = be("honbu").state()
        val shelter = s.shelter("若葉台中学校").int("id")
        val incident = s.list("incidents").first().int("id")
        val open = s.list("closures").map { it.int("roadId") }
        val road = (1..3000).first { it !in open }
        be("dantai").refused(403, "POST", "/drill/quake")
        be("dantai").refused(403, "PATCH", "/shelters/$shelter", """{"occupancy":1}""")
        be("shobo").refused(403, "PATCH", "/shelters/$shelter", """{"occupancy":1}""")
        be("hinan").refused(403, "POST", "/closures", """{"roadId":$road,"cause":"flood"}""")
        be("shobo").refused(403, "POST", "/areas", """{"name":"試験","level":4,"shape":{"districts":["港町"]}}""")
        be("hinan").refused(403, "POST", "/incidents/$incident/dispatch", """{"unitId":1}""")
        be("hinan").json("PATCH", "/shelters/$shelter", """{"occupancy":500}""")
        assertEquals(500, be("honbu").state().shelter("若葉台中学校").int("occupancy"))
        val closure = be("doro").json("POST", "/closures", """{"roadId":$road,"cause":"flood"}""").jsonObject.int("id")
        assertContains(be("keisatsu").refused(409, "POST", "/closures", """{"roadId":$road,"cause":"fire"}"""), "すでに規制中")
        be("doro").json("DELETE", "/closures/$closure")
        be("doro").refused(404, "DELETE", "/closures/$closure")
    }

    @Test fun `every bridge can be chosen on the map, but the water beside it cannot`() = app { be ->
        val hq = be("honbu")
        fun Row.at(name: String) = "${double("${name}_lon")}" to "${double("${name}_lat")}"
        // The middle of each bridge, and a place in the same river 60 m beside it.
        val bridges = db.tx {
            list("""SELECT id, ST_X(m) mid_lon, ST_Y(m) mid_lat FROM road_edge, LATERAL (SELECT ST_Transform(ST_LineInterpolatePoint(geom, 0.5), 4326) m) p WHERE bridge""") { int("id") to at("mid") }
        }
        assertEquals(15, bridges.size)
        for ((id, at) in bridges) assertEquals(id, hq.json("GET", "/site?lon=${at.first}&lat=${at.second}").jsonObject.int("roadId"))
        val (lon, lat) = bridges.first().second
        assertContains(hq.refused(422, "POST", "/shelters", """{"name":"橋の上","capacity":10,"lon":$lon,"lat":$lat}"""), "陸地")
        val beside = db.tx {
            list("""SELECT ST_X(b) beside_lon, ST_Y(b) beside_lat FROM (SELECT ST_Transform(ST_ClosestPoint(ST_Intersection(g.geom, ST_Boundary(ST_Buffer(m, 60))), m), 4326) b
                    FROM ground g, (SELECT ST_LineInterpolatePoint(geom, 0.5) m FROM road_edge WHERE bridge AND name = '中央橋') c WHERE g.kind = 'river' AND ST_DWithin(g.geom, m, 60)) q WHERE b IS NOT NULL""") { at("beside") }
        }
        assertTrue(beside.isNotEmpty())
        assertContains(hq.refused(422, "GET", "/site?lon=${beside.first().first}&lat=${beside.first().second}"), "陸地")
    }

    @Test fun `bad input is refused with a reason and changes nothing`() = app { be ->
        val hq = be("honbu")
        hq.json("POST", "/drill/reset")
        val before = hq.state()
        assertContains(hq.refused(422, "POST", "/shelters", """{"name":"海の上","capacity":10,"lon":141.99,"lat":33.4655}"""), "陸地")
        hq.refused(422, "POST", "/shelters", """{"name":"港町小学校","capacity":10,"lon":142.0,"lat":33.49}""")
        hq.refused(422, "POST", "/shelters", """{"name":"定員なし","capacity":0,"lon":142.0,"lat":33.49}""")
        hq.refused(422, "POST", "/closures", """{"roadId":5,"cause":"weather"}""")
        hq.refused(404, "POST", "/closures", """{"roadId":999999,"cause":"flood"}""")
        hq.refused(422, "POST", "/reports", """{"kind":"ufo","severity":2,"body":"空に光","lon":142.0,"lat":33.49}""")
        hq.refused(422, "POST", "/reports", """{"kind":"flood","severity":2,"body":"未来","lon":142.0,"lat":33.49,"observedAt":"2099-01-01T00:00:00Z"}""")
        hq.refused(422, "POST", "/areas/impact", """{"ring":[{"lon":142.0,"lat":33.49},{"lon":142.01,"lat":33.49}]}""")
        hq.refused(422, "PATCH", "/shelters/${before.shelter("港町小学校").int("id")}", """{"occupancy":10}""")
        hq.refused(422, "POST", "/bulletins", """{"kind":"info","title":"宛先なし","to":["hq"]}""")
        val after = hq.state()
        for (part in listOf("shelters", "closures", "reports", "areas", "bulletins", "incidents")) assertEquals(before[part], after[part], part)
    }

    @Test fun `a report sent twice by the phone is kept once, and twins are found`() = app { be ->
        val hq = be("honbu"); val field = be("dantai")
        hq.json("POST", "/drill/flood")
        val body = """{"key":"phone-7-1","kind":"flood","severity":3,"body":"堤防の近くで水があふれています","lon":142.0085,"lat":33.4915,"source":"mobile"}"""
        val first = field.json("POST", "/reports", body).jsonObject.int("id")
        assertEquals(first, field.json("POST", "/reports", body).jsonObject.int("id"))
        val twin = field.json("POST", "/reports", body.replace("phone-7-1", "phone-7-2").replace("142.0085", "142.0090")).jsonObject.int("id")
        val far = field.json("POST", "/reports", body.replace("phone-7-1", "phone-7-3").replace("142.0085", "141.9800")).jsonObject.int("id")
        val reports = hq.state().list("reports").associateBy { it.int("id") }
        assertContains(reports.getValue(twin).getValue("similar").jsonArray.map { it.jsonPrimitive.int }, first)
        assertTrue(first !in reports.getValue(far).getValue("similar").jsonArray.map { it.jsonPrimitive.int })
        // The first becomes an incident and closes the road, the twin is filed with it.
        val closures = hq.state().list("closures").size
        hq.json("POST", "/reports/$first/triage", """{"action":"incident","closeRoad":true}""")
        hq.json("POST", "/reports/$twin/triage", """{"action":"duplicate","reportId":$first}""")
        hq.refused(404, "POST", "/reports/$first/triage", """{"action":"dismiss"}""")
        val s = hq.state()
        assertEquals(closures + 1, s.list("closures").size)
        val incident = s.list("incidents").first { it.str("title").startsWith("堤防の近く") }
        assertEquals(2, incident.int("reports"))
        assertEquals(1, incident.int("urgency"))
    }

    @Test fun `the way leads around closures, and a trial closure is not stored`() = app { be ->
        val hq = be("honbu")
        hq.json("POST", "/drill/reset")
        val s = hq.state()
        val from = s.shelter("駅前市民ホール").at()
        val goal = s.shelter("松ヶ丘高等学校").int("id")
        suspend fun ask(extra: String = "", more: String = "") = hq.json("POST", "/routes", """{"from":{$from},"shelterId":$goal,"travel":"car","alsoClosed":[$extra]$more}""").jsonObject
        val free = ask()
        assertEquals(0, free.list("blocked").size)
        assertEquals(free.getValue("usual").jsonObject.int("metres"), free.list("ways").first().int("metres"))
        assertTrue(free.list("ways").size >= 2)
        // Close the bridge that the best way uses.
        val bridges = db.tx { list("SELECT id, name FROM road_edge WHERE bridge") { int("id") to text("name") } }
        val used = bridges.first { it.second in free.list("ways").first().getValue("via").jsonArray.map { v -> v.jsonPrimitive.content } }
        val around = ask("${used.first}")
        assertEquals(used.first, around.list("blocked").single().int("roadId"))
        assertTrue(around.list("blocked").single().getValue("simulated").jsonPrimitive.boolean)
        assertTrue(around.list("ways").first().int("metres") > free.list("ways").first().int("metres"))
        assertTrue(around.list("ways").none { w -> used.second in w.getValue("via").jsonArray.map { it.jsonPrimitive.content } })
        assertEquals(free["ways"], ask()["ways"], "nothing may be stored")
        // All bridges over the river closed: no way is left, and the answer says so.
        val none = ask(bridges.joinToString { "${it.first}" })
        assertEquals(0, none.list("ways").size)
        assertContains(none.str("message"), "目的地に着けません")
    }

    @Test fun `with a flood people are led to dry shelters that are open and have room`() = app { be ->
        val hq = be("honbu")
        hq.json("POST", "/drill/flood")
        val s = hq.state()
        suspend fun near() = hq.json("POST", "/routes", """{"from":{${s.shelter("柳原小学校").at()}},"travel":"walk"}""").jsonObject.list("ways")
        val open = s.list("shelters").filter { it.str("status") == "open" }.associateBy { it.int("id") }
        val ways = near()
        assertEquals(3, ways.size)
        assertEquals(3, ways.map { it.str("goal") }.toSet().size)
        for (w in ways) assertEquals(0.0, open.getValue(w.int("shelterId")).getValue("depthL1").jsonPrimitive.double)
        assertTrue(ways.zipWithNext().all { (a, b) -> a.getValue("minutes").jsonPrimitive.double <= b.getValue("minutes").jsonPrimitive.double * 1.5 })
        // The nearest one fills up: it is no longer offered.
        val first = open.getValue(ways.first().int("shelterId"))
        hq.json("PATCH", "/shelters/${first.int("id")}", """{"occupancy":${first.int("capacity")}}""")
        assertTrue(near().none { it.int("shelterId") == first.int("id") })
    }

    @Test fun `the simulation finds the village that would be cut off`() = app { be ->
        val hq = be("honbu")
        hq.json("POST", "/drill/reset")
        val roads = db.tx { list("SELECT id, name FROM road_edge WHERE name IN ('峰山線', '旧峰山林道') ORDER BY id") { text("name") to int("id") } }.groupBy({ it.first }, { it.second })
        suspend fun without(vararg ids: Int) = hq.json("POST", "/simulations", """{"closed":[${ids.joinToString()}],"hazard":"flood_l1"}""").jsonObject
        val valley = roads.getValue("峰山線").last(); val old = roads.getValue("旧峰山林道").single()
        val dry = hq.json("POST", "/simulations", """{"closed":[$valley],"hazard":"none"}""").jsonObject
        assertEquals(0, dry.int("newlyCutOff"), "the old forest road is still open")
        val both = hq.json("POST", "/simulations", """{"closed":[$valley,$old],"hazard":"none"}""").jsonObject
        assertTrue(both.int("newlyCutOff") in 300..700, "${both.int("newlyCutOff")}")
        assertContains(both.list("cutOff").first().getValue("districts").jsonArray.map { it.jsonPrimitive.content }, "峰山")
        assertEquals(0, hq.state().list("cutOff").size, "a simulation changes nothing")
        // The plan never puts more people into a shelter than there is room.
        val shelters = hq.state().list("shelters").associateBy { it.int("id") }
        val plan = without().list("allocation").groupBy { it.int("shelterId") }
        assertTrue(plan.isNotEmpty())
        for ((id, moves) in plan) assertTrue(moves.sumOf { it.int("people") } <= shelters.getValue(id).int("capacity"))
    }

    @Test fun `units take the open roads, arrive and come back`() = app { be ->
        val fire = be("shobo")
        be("honbu").json("POST", "/drill/quake")
        val incident = fire.state().list("incidents").first { it.str("kind") == "rescue" }.int("id")
        val c = fire.json("GET", "/incidents/$incident/candidates").jsonArray.map { it.jsonObject }
        assertTrue(c.first().getValue("fits").jsonPrimitive.boolean)
        val minutes = c.filter { it.getValue("fits").jsonPrimitive.boolean }.map { it.getValue("minutes").jsonPrimitive.double }
        assertEquals(minutes.sorted(), minutes)
        val unit = c.first().int("unitId")
        fire.json("POST", "/incidents/$incident/dispatch", """{"unitId":$unit}""")
        assertContains(fire.refused(409, "POST", "/incidents/$incident/dispatch", """{"unitId":$unit}"""), "すでに出動")
        suspend fun wait(status: String) = withTimeout(20_000) { while (fire.state().list("units").first { it.int("id") == unit }.str("status") != status) kotlinx.coroutines.delay(200) }
        wait("onscene")
        assertTrue(fire.state().list("incidents").first { it.int("id") == incident }.list("notes").any { "到着しました" in it.str("body") })
        fire.json("PATCH", "/incidents/$incident", """{"status":"done"}""")
        wait("ready")
    }

    @Test fun `an area counts its people, and bulletins are acknowledged by those addressed`() = app { be ->
        val hq = be("honbu")
        hq.json("POST", "/drill/flood")
        val whole = hq.json("POST", "/areas/impact", """{"districts":["港町"]}""").jsonObject
        assertTrue(whole.int("residents") in 3050..3100, "${whole.int("residents")}") // all of them, except houses at the very edge
        val wet = hq.json("POST", "/areas/impact", """{"districts":["川端"],"hazard":"flood_l1"}""").jsonObject
        assertTrue(wet.int("residents") in 1..3599)
        val id = hq.json("POST", "/areas", """{"name":"港町全域","level":3,"shape":{"districts":["港町"]}}""").jsonObject.int("id")
        assertEquals(whole.int("residents"), hq.state().list("areas").first { it.int("id") == id }.int("residents"))
        val news = hq.json("POST", "/bulletins", """{"kind":"request","title":"土のうを運んでください","to":["road","hq"]}""").jsonObject.int("id")
        be("shobo").refused(403, "POST", "/bulletins/$news/ack")
        be("doro").json("POST", "/bulletins/$news/ack"); be("doro").json("POST", "/bulletins/$news/ack")
        val b = hq.state().list("bulletins").first { it.int("id") == news }
        assertEquals(listOf("road"), b.list("acks").map { it.str("org") })
        val data = hq.json("GET", "/export/areas.geojson").jsonObject
        assertEquals("FeatureCollection", data.str("type"))
        assertTrue(data.list("features").any { it.getValue("properties").jsonObject.str("name") == "港町全域" })
    }

    @Test fun `ending the exercise leaves nothing of it behind`() = app { be ->
        val hq = be("honbu")
        hq.json("POST", "/drill/reset")
        fun JsonObject.count() = listOf("closures", "incidents", "reports", "areas", "bulletins", "shelters").associateWith { list(it).size }
        val before = hq.state().count()
        hq.json("POST", "/drill/quake"); hq.json("POST", "/drill/reports")
        hq.json("POST", "/shelters", """{"name":"訓練中の避難所","capacity":50,"lon":142.0,"lat":33.4915}""")
        assertNotEquals(before, hq.state().count())
        hq.json("POST", "/drill/reset")
        assertEquals(before, hq.state().count())
        // A real event is not disturbed by an exercise.
        hq.json("PUT", "/situation", """{"mode":"typhoon","hazard":"flood_l1","title":"台風接近"}""")
        hq.refused(409, "POST", "/drill/flood")
        hq.json("PUT", "/situation", """{"mode":"normal","hazard":"none","title":"平常体制"}""")
    }

    @Test fun `every open screen hears about a change at once`() = app { be ->
        val road = be("doro"); val fire = be("shobo")
        be("honbu").json("POST", "/drill/reset")
        fire.http.webSocket("/api/live", { header("Authorization", "Bearer ${fire.token}") }) {
            suspend fun next() = withTimeout(5000) { Json.parseToJsonElement((incoming.receive() as Frame.Text).readText()).jsonObject }
            assertEquals("hello", next().str("topic"))
            road.json("POST", "/closures", """{"roadId":77,"cause":"accident"}""")
            var change = next()
            while (change.str("topic") != "closures") change = next()
            assertContains(change.str("note"), "通行止め")
            assertTrue(change.list("data").any { it.int("roadId") == 77 })
            road.json("DELETE", "/closures/${change.list("data").first { it.int("roadId") == 77 }.int("id")}")
        }
        fire.http.webSocket("/api/live") { assertNull(incoming.receiveCatching().getOrNull(), "no login, no news") }
    }

    @Test fun `the map and the server use the same limits`() {
        // web/src/map/style.ts repeats them for the colours of the roads.
        assertEquals(0.51, jp.shirube.route.Conditions.WALK_DEPTH); assertEquals(0.31, jp.shirube.route.Conditions.CAR_DEPTH)
        val rules = java.io.File("../web/src/map/style.ts").readText()
        assertContains(rules, "car ? 0.31 : 0.51")
        assertEquals(setOf("walk", "walk_slow", "car"), Travel.entries.map { Json.encodeToJsonElement(Travel.serializer(), it).jsonPrimitive.content }.toSet())
        assertEquals(4, Hazard.entries.size); assertEquals(2, ClosureKind.entries.size)
    }
}
